package com.example.fcdownloader;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.ServiceWorkerClient;
import android.webkit.WebBackForwardList;
import android.webkit.WebChromeClient;
import android.webkit.WebHistoryItem;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.webkit.Profile;
import androidx.webkit.WebSettingsCompat;
import androidx.webkit.WebStorageCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;
import androidx.webkit.WebViewRenderProcess;
import androidx.webkit.WebViewRenderProcessClient;

import java.io.IOException;
import java.net.UnknownHostException;
import java.util.Collections;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Response;

/** Satu tab per profil PIN, terpisah dari WebView pratinjau dan pekerja unduhan. */
final class BrowserTab extends LinearLayout {
    // Controller hidup lebih lama dari Activity. Jangan simpan referensi ke tab di dalamnya.
    private static final ServiceWorkerClient WORKER_FILTER = new ServiceWorkerClient() {
        @Override public WebResourceResponse shouldInterceptRequest(WebResourceRequest request) {
            HttpUrl target = BrowserPolicy.parse(request.getUrl().toString());
            return target != null && BrowserPolicy.isAd(target) ? Net.blocked() : null;
        }
    };

    private static final Executor COOKIE_WRITER = Executors.newSingleThreadExecutor();
    private static final String FILTER = BrowserPolicy.filterScript();
    private final String profileName;
    private final SharedPreferences state;
    private final Consumer<String> sendLink;
    private final EditText address;
    private final TextView previous, next, transfer, message;
    private final ProgressBar progress;
    private final LinearLayout siteBar;
    private final TextView siteLabel, siteStatus, stayButton, moveButton;
    private final BrowserNavigation navigation = new BrowserNavigation();
    private HttpUrl pendingSite;
    Call.Factory shortLinks;
    private Call resolving;
    private final Runnable resolveTimeout = () -> finishLookup(resolving, null);
    private boolean retrySite, stalled;
    private final Runnable expireSite = this::dismissSite;
    private final Runnable loadTimeout = () -> failOpening("Waktu muat habis");
    private WebView web;
    private Profile profile;
    private OkHttpClient network;
    private boolean destroyed, active;
    private String pendingDownload;

    BrowserTab(Context context, String name, Consumer<String> sendLink) {
        super(context);
        profileName = name;
        state = context.getSharedPreferences("browser_state", Context.MODE_PRIVATE);
        this.sendLink = sendLink;
        setOrientation(VERTICAL);
        setBackgroundColor(Ui.ABYSS);
        int pad = Ui.dp(context, 8);
        LinearLayout bar = Ui.row(context);
        bar.setPadding(pad, pad, pad, pad);
        address = Ui.input(context, "Cari atau ketik alamat");
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        address.setSelectAllOnFocus(true);
        address.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_GO && (event == null
                    || event.getKeyCode() != KeyEvent.KEYCODE_ENTER || event.getAction() != KeyEvent.ACTION_UP)) {
                return false;
            }
            navigate();
            return true;
        });
        bar.addView(address, Ui.weight(1));
        TextView go = Ui.primary(context, "Buka");
        go.setMinHeight(0);
        go.setOnClickListener(v -> navigate());
        LayoutParams goSize = Ui.lp(Ui.dp(context, 62), Ui.dp(context, 46));
        goSize.leftMargin = pad;
        bar.addView(go, goSize);
        addView(bar);

        progress = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        progress.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.ION));
        progress.setVisibility(INVISIBLE);
        addView(progress, Ui.lp(LayoutParams.MATCH_PARENT, Ui.dp(context, 3)));
        message = Ui.hint(context, "");
        message.setGravity(Gravity.CENTER);
        message.setPadding(pad * 2, pad, pad * 2, pad);
        addView(message, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));

        // Bilah native di luar WebView. Skrip halaman tidak bisa menekan tombol Pindah.
        siteBar = Ui.row(context);
        siteBar.setBackgroundColor(Ui.PANEL_HI);
        siteBar.setPadding(pad, 0, pad, 0);
        siteBar.setVisibility(GONE);
        LinearLayout destination = Ui.col(context);
        destination.setPadding(0, pad, 0, pad);
        siteStatus = Ui.text(context, "", 12, Ui.AMBER, Ui.DISPLAY);
        destination.addView(siteStatus);
        siteLabel = Ui.text(context, "", 13, Ui.TEXT, Ui.MEDIUM);
        siteLabel.setMaxLines(2);
        siteLabel.setTextDirection(TEXT_DIRECTION_LTR);
        siteLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        destination.addView(siteLabel);
        siteBar.addView(destination, Ui.weight(1));
        stayButton = siteButton(Ui.MUTED, this::stayHere);
        moveButton = siteButton(Ui.ION, () -> {
            if (!active || web == null || pendingSite == null) return;
            if (stalled) recoverBrowser();
            else open(pendingSite, retrySite);
        });
        addView(siteBar);

        LinearLayout tools = Ui.row(context);
        tools.setPadding(pad, 0, pad, 0);
        previous = tool(tools, "←", "Kembali", 1, this::back);
        next = tool(tools, "→", "Maju", 1, () -> history(1));
        TextView reload = tool(tools, "↻", "Muat ulang. Tekan lama untuk memulihkan Browser", 1, this::reload);
        reload.setOnLongClickListener(v -> {
            if (web == null) return false;
            recoverBrowser();
            return true;
        });
        tool(tools, "Bersihkan", "Singkirkan iklan melayang di halaman ini", 2, this::cleanPage);
        transfer = tool(tools, "Ke Unduh", "Kirim alamat ke Unduh", 2, this::transferLink);
        tool(tools, "Hapus sesi", "Hapus sesi browser", 2, this::confirmClear);
        addView(tools);
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            bar.setVisibility(GONE);
            tools.setVisibility(GONE);
            message.setText("Perbarui Android System WebView atau Chrome untuk memakai Browser "
                    + "dengan sesi terpisah di perangkat ini.");
            return;
        }
        openProfile();
    }

    private TextView tool(LinearLayout row, String label, String description, int weight, Runnable action) {
        TextView item = Ui.text(getContext(), label, weight == 1 ? 22 : 13, Ui.ION, Ui.MEDIUM);
        item.setGravity(Gravity.CENTER);
        if (weight > 1 && android.os.Build.VERSION.SDK_INT >= 26) {
            item.setMaxLines(1);
            item.setAutoSizeTextTypeUniformWithConfiguration(9, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        }
        item.setContentDescription(description);
        item.setFocusable(true);
        item.setOnClickListener(v -> { if (web != null) action.run(); });
        row.addView(item, new LayoutParams(0, Ui.dp(getContext(), 48), weight));
        return item;
    }

    private TextView siteButton(int color, Runnable action) {
        TextView button = Ui.text(getContext(), "", 14, color, Ui.MEDIUM);
        button.setGravity(Gravity.CENTER);
        button.setFocusable(true);
        button.setOnClickListener(v -> action.run());
        siteBar.addView(button, Ui.lp(Ui.dp(getContext(), 74), Ui.dp(getContext(), 48)));
        return button;
    }

    private void showDestination(HttpUrl target, String status, String cancel, String action) {
        siteStatus.setText(status);
        siteLabel.setText(BrowserNavigation.preview(target));
        stayButton.setText(cancel);
        moveButton.setVisibility(action == null ? GONE : VISIBLE);
        moveButton.setText(action);
        siteBar.setVisibility(VISIBLE);
    }

    private void offerSite(HttpUrl target, boolean gesture) {
        if (!active || stalled) return;
        if (pendingSite != null) {
            // Ketukan baru boleh mengganti tawaran lama. Skrip tidak boleh menggantinya.
            if (!gesture) return;
            dismissSite();
        }
        // Pengalihan ke host lain masih perlu persetujuan, termasuk saat sedang memuat.
        if (navigation.loading() != null) cancelOpening();
        if (BrowserShortLink.matches(target)) {
            if (gesture) resolveLink(target);
            else {
                // Jangan menghubungi t.co otomatis atas permintaan skrip.
                pendingSite = target;
                showDestination(target, "Tautan pendek t.co", "Tetap", "Periksa");
                siteBar.postDelayed(expireSite, 12000);
            }
        } else confirmSite(target, true);
    }

    private void confirmSite(HttpUrl target, boolean expire) {
        pendingSite = target;
        retrySite = false;
        showDestination(target, "Buka situs lain?", "Tetap", "Pindah");
        if (expire) siteBar.postDelayed(expireSite, 12000);
    }

    private void resolveLink(HttpUrl link) {
        dismissSite();
        hideKeyboard();
        pendingSite = link;
        showDestination(link, "Memeriksa tujuan t.co…", "Batal", null);
        resolving = shortLinks.newCall(BrowserShortLink.request(link));
        // Batasi waktu tunggu UI juga saat DNS belum selesai.
        postDelayed(resolveTimeout, 10000);
        resolving.enqueue(new Callback() {
            @Override public void onFailure(Call call, IOException error) {
                post(() -> finishLookup(call, null));
            }

            @Override public void onResponse(Call call, Response response) {
                try (Response closeable = response) {
                    HttpUrl target = BrowserShortLink.destination(closeable);
                    post(() -> finishLookup(call, target));
                } catch (IOException e) {
                    onFailure(call, e);
                }
            }
        });
    }

    private void finishLookup(Call call, HttpUrl target) {
        if (call == null || resolving != call) return;
        removeCallbacks(resolveTimeout);
        resolving = null;
        if (target == null) {
            call.cancel();
            retrySite = true;
            showDestination(pendingSite, "Tujuan t.co tidak tersedia", "Tutup", "Coba lagi");
            return;
        }
        confirmSite(target, false);
    }

    private void dismissSite() {
        removeCallbacks(resolveTimeout);
        if (resolving != null) {
            resolving.cancel();
            resolving = null;
        }
        siteBar.removeCallbacks(expireSite);
        siteBar.setVisibility(GONE);
        pendingSite = null;
        retrySite = false;
        stalled = false;
    }

    private void showLoading() {
        dismissSite();
        removeCallbacks(loadTimeout);
        if (navigation.loading() == null) return;
        showDestination(navigation.loading(), "Memuat halaman…", "Batal", null);
        postDelayed(loadTimeout, 15000);
    }

    private void stayHere() {
        if (web == null) return;
        if (stalled) {
            showLoading();
            return;
        }
        boolean restore = retrySite || navigation.loading() != null;
        if (navigation.loading() != null) {
            cancelOpening();
            web.stopLoading();
        }
        dismissSite();
        HttpUrl previousUrl = navigation.visible();
        if (!restore) return;
        if (previousUrl == null) {
            web.setVisibility(GONE);
            message.setVisibility(VISIBLE);
            return;
        }
        // Jika WebView sudah menampilkan halaman galat, pulihkan halaman terakhir.
        if (!previousUrl.equals(BrowserPolicy.parse(web.getUrl()))) open(previousUrl, true);
    }

    private void cancelOpening() {
        removeCallbacks(loadTimeout);
        navigation.cancel();
        progress.setVisibility(INVISIBLE);
        if (navigation.visible() != null) address.setText(navigation.visible().toString());
    }

    private void failOpening(String reason) {
        HttpUrl failed = navigation.loading();
        if (failed == null || web == null || stalled) return;
        cancelOpening();
        web.stopLoading();
        pendingSite = failed;
        retrySite = true;
        showDestination(failed, reason, navigation.visible() == null ? "Tutup" : "Kembali", "Coba lagi");
        updateControls();
    }

    private void reload() {
        HttpUrl target = navigation.loading() != null ? navigation.loading() : pendingSite;
        if (target != null && (retrySite || navigation.loading() != null)) open(target, true);
        else {
            dismissSite();
            web.reload();
        }
    }

    private void recoverBrowser() {
        // Buat ulang tampilan saja. Profil WebView dan cookie tetap tersimpan.
        HttpUrl target = navigation.loading();
        if (target == null) target = (retrySite || stalled) ? pendingSite : navigation.visible();
        releaseWeb();
        progress.setVisibility(INVISIBLE);
        pendingDownload = null;
        transfer.setText("Ke Unduh");
        openProfile(target);
        Toast.makeText(getContext(), "Browser dimuat ulang. Sesi tetap tersimpan.", Toast.LENGTH_SHORT).show();
    }

    private void openProfile() {
        openProfile(BrowserPolicy.parse(state.getString(profileName, null)));
    }

    private void openProfile(HttpUrl initial) {
        if (destroyed) return;
        web = new WebView(getContext());
        WebViewCompat.setProfile(web, profileName);
        profile = WebViewCompat.getProfile(web);
        CookieManager cookies = profile.getCookieManager();
        cookies.setAcceptCookie(true);
        cookies.setAcceptThirdPartyCookies(web, false);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setGeolocationEnabled(false);
        // Buka tautan target="_blank" di tab ini. Pop-up otomatis tetap diblokir.
        settings.setSupportMultipleWindows(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setMediaPlaybackRequiresUserGesture(true);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        boolean supportsCookies = WebViewFeature.isFeatureSupported(WebViewFeature.COOKIE_INTERCEPT);
        if (supportsCookies) WebSettingsCompat.setCookiesIncludedInShouldInterceptRequest(settings, true);
        try {
            network = Net.browserClient();
        } catch (UnknownHostException ignored) {
            network = null;
        }
        shortLinks = network != null && Net.enabled ? network : new OkHttpClient.Builder()
                .followRedirects(false).followSslRedirects(false).build();
        profile.getServiceWorkerController().setServiceWorkerClient(WORKER_FILTER);
        boolean earlyFilter = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT);
        if (earlyFilter) WebViewCompat.addDocumentStartJavaScript(web, FILTER, Collections.singleton("*"));
        web.setWebViewClient(new PageClient(network, supportsCookies, earlyFilter));
        web.setWebChromeClient(new Chrome());
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_VIEW_RENDERER_CLIENT_BASIC_USAGE)) {
            WebViewCompat.setWebViewRenderProcessClient(web, new WebViewRenderProcessClient() {
                @Override public void onRenderProcessUnresponsive(WebView view, WebViewRenderProcess process) {
                    if (view != web || stalled) return;
                    HttpUrl target = navigation.loading() != null ? navigation.loading() : navigation.visible();
                    if (target == null) return;
                    dismissSite();
                    stalled = true;
                    pendingSite = target;
                    showDestination(target, "Halaman tidak merespons", "Tunggu", "Pulihkan");
                }

                @Override public void onRenderProcessResponsive(WebView view, WebViewRenderProcess process) {
                    if (view == web && stalled) showLoading();
                }
            });
        }
        WebView owner = web;
        web.setDownloadListener((url, ua, disposition, mime, length) -> {
            if (web != owner || !BrowserPolicy.allowed(BrowserPolicy.parse(url))) return;
            if (navigation.loading() != null) {
                cancelOpening();
                dismissSite();
            }
            pendingDownload = url;
            transfer.setText("Kirim link");
            transfer.setContentDescription("Kirim link file ke Unduh");
            transfer.setEnabled(true);
            transfer.setAlpha(1f);
        });
        web.setVisibility(GONE);
        addView(web, indexOfChild(message) + 1, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
        message.setVisibility(VISIBLE);
        message.setText("Browser terisolasi\n\nLogin dan halaman terakhir disimpan di aplikasi.\n"
                + "Pencarian memakai Google. Hanya alamat yang dikirim ke Unduh.\n\n"
                + "Filter iklan dan pop-up aktif"
                + (network == null ? "" : "\nDNS Google 8.8.8.8 untuk permintaan yang didukung"));
        updateControls();
        if (BrowserPolicy.allowed(initial)) open(initial);
        if (!active) web.onPause();
    }

    private void navigate() {
        if (web == null) return;
        HttpUrl target = BrowserPolicy.address(address.getText().toString());
        if (!BrowserPolicy.allowed(target)) {
            address.setError(target == null ? "Gunakan alamat HTTP atau HTTPS" : "Alamat iklan diblokir");
            return;
        }
        open(target);
    }

    private void open(HttpUrl url) {
        open(url, false);
    }

    private void beginOpening(HttpUrl url, boolean retry) {
        navigation.begin(url, retry);
        hideKeyboard();
        message.setVisibility(GONE);
        web.setVisibility(VISIBLE);
        web.requestFocus();
        address.setText(url.toString());
        address.setSelection(0);
        progress.setProgress(0);
        progress.setVisibility(VISIBLE);
        showLoading();
    }

    private void open(HttpUrl url, boolean retry) {
        if (BrowserShortLink.matches(url)) {
            if (navigation.loading() != null) {
                cancelOpening();
                web.stopLoading();
            }
            resolveLink(url);
            return;
        }
        WebView owner = web;
        // loadUrl mengganti permintaan lama. stopLoading di sini ikut membatalkan
        // navigasi saat callback halaman sebelumnya belum selesai.
        beginOpening(url, retry);
        // Tampilkan bilah tujuan dan lepaskan callback navigasi sebelumnya dulu.
        owner.post(() -> {
            if (web == owner && navigation.loading() == url) owner.loadUrl(url.toString());
        });
    }

    private void hideKeyboard() {
        address.clearFocus();
        if (web != null && web.isShown()) web.requestFocus();
        InputMethodManager keyboard = getContext().getSystemService(InputMethodManager.class);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(getWindowToken(), 0);
    }

    private void cleanPage() {
        if (web.getVisibility() != VISIBLE) return;
        WebView owner = web;
        owner.evaluateJavascript("typeof window.__fcClean === 'function' ? window.__fcClean() : 0", result -> {
            if (web != owner || !active) return;
            String text = result != null && result.matches("[1-9][0-9]*")
                    ? "Lapisan disembunyikan. Muat ulang untuk mengembalikan tampilan."
                    : "Tidak ada lapisan iklan tambahan yang terdeteksi.";
            Toast.makeText(getContext(), text, Toast.LENGTH_SHORT).show();
        });
    }

    private void transferLink() {
        String url = pendingDownload != null ? pendingDownload : web.getUrl();
        if (BrowserPolicy.allowed(BrowserPolicy.parse(url))) sendLink.accept(url);
    }

    private void updateControls() {
        previous.setEnabled(web.canGoBack());
        next.setEnabled(web.canGoForward());
        transfer.setEnabled(pendingDownload != null || BrowserPolicy.allowed(BrowserPolicy.parse(web.getUrl())));
        for (TextView item : new TextView[]{previous, next, transfer}) {
            item.setAlpha(item.isEnabled() ? 1f : 0.35f);
        }
    }

    private boolean history(int step) {
        if (web == null || !web.canGoBackOrForward(step)) return false;
        WebBackForwardList list = web.copyBackForwardList();
        WebHistoryItem item = list.getItemAtIndex(list.getCurrentIndex() + step);
        HttpUrl target = item == null ? null : BrowserPolicy.parse(item.getUrl());
        if (!BrowserPolicy.allowed(target)) return false;
        // Riwayat dalam dokumen yang sama bisa hanya memicu doUpdateVisitedHistory.
        if (navigation.loading() == null && navigation.accepts(target)) dismissSite();
        else beginOpening(target, false);
        web.goBackOrForward(step);
        return true;
    }

    boolean back() {
        if (pendingSite == null && navigation.loading() == null) return history(-1);
        stayHere();
        return true;
    }

    void setActive(boolean active) {
        if (this.active == active) return;
        this.active = active;
        if (web == null) return;
        if (active) web.onResume();
        else {
            if (pendingSite != null && !retrySite && !stalled) dismissSite();
            hideKeyboard();
            web.onPause();
            CookieManager cookies = profile.getCookieManager();
            COOKIE_WRITER.execute(cookies::flush);
        }
    }

    private void confirmClear() {
        new AlertDialog.Builder(getContext())
                .setTitle("Hapus sesi Browser?")
                .setMessage("Login, data situs dan halaman terakhir profil ini akan dihapus. "
                        + "Daftar unduhan tetap tersimpan.")
                .setNegativeButton("Batal", null)
                .setPositiveButton("Hapus", (dialog, which) -> clearSession())
                .show();
    }

    private void clearSession() {
        if (destroyed || web == null) return;
        state.edit().remove(profileName).apply();
        pendingDownload = null;
        transfer.setText("Ke Unduh");
        transfer.setContentDescription("Kirim alamat ke Unduh");
        address.setText("");
        progress.setVisibility(INVISIBLE);
        message.setText("Menghapus sesi…");
        message.setVisibility(VISIBLE);
        boolean fullClear = WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA);
        if (!fullClear) web.clearCache(true);
        releaseWeb();
        if (fullClear) WebStorageCompat.deleteBrowsingData(profile.getWebStorage(), this::openProfile);
        else {
            profile.getWebStorage().deleteAllData();
            profile.getCookieManager().removeAllCookies(done -> openProfile());
        }
    }

    private void releaseWeb() {
        if (web == null) return;
        dismissSite();
        removeCallbacks(loadTimeout);
        navigation.clear();
        WebView old = web;
        web = null;
        old.stopLoading();
        removeView(old);
        old.destroy();
        if (network != null) {
            network.dispatcher().cancelAll();
            network.connectionPool().evictAll();
        }
    }

    void destroy() {
        destroyed = true;
        releaseWeb();
    }

    private final class PageClient extends WebViewClient {
        private final OkHttpClient client;
        private final boolean cookieHeaders, earlyFilter;

        PageClient(OkHttpClient client, boolean cookieHeaders, boolean earlyFilter) {
            this.earlyFilter = earlyFilter;
            this.client = client;
            this.cookieHeaders = cookieHeaders;
        }

        @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            if (view != web) return true;
            HttpUrl target = BrowserPolicy.parse(request.getUrl().toString());
            BrowserPolicy.Navigation action = navigation.decide(
                    target, request.isForMainFrame(), request.getMethod());
            if (action == BrowserPolicy.Navigation.ASK &&
                    (navigation.loading() == null || request.isRedirect() || request.hasGesture()))
                offerSite(target, request.hasGesture());
            return action != BrowserPolicy.Navigation.ALLOW;
        }

        @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            String url = request.getUrl().toString();
            HttpUrl target = BrowserPolicy.parse(url);
            if (!request.isForMainFrame()) {
                // Tidak ada akses CookieManager, DNS, atau soket dari callback aset.
                // Biarkan Chromium mengatur cache, pembatalan, iframe, dan stream video.
                if (target != null) return BrowserPolicy.isAd(target) ? Net.blocked() : null;
                String scheme = request.getUrl().getScheme();
                return "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)
                        ? Net.blocked() : null;
            }
            // Jaga juga POST yang tidak melalui shouldOverrideUrlLoading.
            if (navigation.decide(target, true, request.getMethod()) != BrowserPolicy.Navigation.ALLOW)
                return Net.stayOnPage();
            if (client == null || !navigation.useDirectDns(target, cookieHeaders, request.getMethod()))
                return null;
            return Net.fetch(request, client, true);
        }

        @Override public void onPageStarted(WebView view, String url, Bitmap icon) {
            if (view != web) return;
            HttpUrl target = BrowserPolicy.parse(url);
            if (!navigation.accepts(target)) {
                // Callback halaman lama bisa tiba sesudah Pindah. stopLoading juga akan
                // membatalkan permintaan baru, jadi abaikan callback lama saat transisi.
                if (navigation.loading() == null && url != null && url.equals(view.getUrl())) view.stopLoading();
                return;
            }
            if (navigation.loading() == null) dismissSite();
            pendingDownload = null;
            transfer.setText("Ke Unduh");
            transfer.setContentDescription("Kirim alamat ke Unduh");
            if (!address.hasFocus()) address.setText(url);
            updateControls();
        }

        private long visualRequest;

        private void recordPage(WebView view, String url) {
            if (view != web || retrySite) return;
            HttpUrl target = BrowserPolicy.parse(url);
            if (target == null || !target.equals(BrowserPolicy.parse(view.getUrl()))) return;
            HttpUrl opening = navigation.loading();
            if (!navigation.commit(target)) return;
            if (opening != null || stalled) {
                removeCallbacks(loadTimeout);
                dismissSite();
                // Bilah tujuan mengubah tinggi WebView. Tunggu tata letak baru dan
                // sinkronkan frame yang sudah digambar sebelum mengembalikan fokus.
                long request = ++visualRequest;
                view.postOnAnimation(() -> {
                    if (view != web || request != visualRequest || navigation.loading() != null) return;
                    view.postVisualStateCallback(request, new WebView.VisualStateCallback() {
                        @Override public void onComplete(long id) {
                            if (view != web || id != visualRequest || !active || navigation.loading() != null) return;
                            if (!address.hasFocus()) view.requestFocus();
                            view.invalidate();
                        }
                    });
                });
            }
            if (!address.hasFocus() && !url.contentEquals(address.getText())) address.setText(url);
            state.edit().putString(profileName, url).apply();
            updateControls();
        }

        @Override public void onPageCommitVisible(WebView view, String url) {
            recordPage(view, url);
        }

        @Override public void doUpdateVisitedHistory(WebView view, String url, boolean reload) {
            if (navigation.loading() == null && !retrySite) recordPage(view, url);
        }

        @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            if (view != web || !request.isForMainFrame() || navigation.loading() == null) return;
            if (navigation.accepts(BrowserPolicy.parse(request.getUrl().toString())))
                failOpening("Halaman gagal dimuat");
        }

        @Override public void onPageFinished(WebView view, String url) {
            if (view != web || retrySite || !navigation.accepts(BrowserPolicy.parse(url))) return;
            if (navigation.loading() != null) recordPage(view, url);
            updateControls();
            if (!earlyFilter) view.evaluateJavascript(FILTER, null);
        }
    }

    private final class Chrome extends WebChromeClient {
        @Override public void onProgressChanged(WebView view, int value) {
            if (view != web) return;
            progress.setProgress(value);
            progress.setVisibility(value < 100 ? VISIBLE : INVISIBLE);
        }

        @Override public boolean onJsAlert(WebView v, String url, String text, JsResult result) {
            result.confirm();
            return true;
        }

        @Override public boolean onJsConfirm(WebView v, String url, String text, JsResult result) {
            result.cancel();
            return true;
        }

        @Override public boolean onJsPrompt(WebView v, String url, String text, String value, JsPromptResult result) {
            result.cancel();
            return true;
        }

        @Override public boolean onJsBeforeUnload(WebView v, String url, String text, JsResult result) {
            result.confirm();
            return true;
        }
    }
}
