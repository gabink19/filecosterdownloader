package com.example.fcdownloader;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.text.InputFilter;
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

import okhttp3.Cache;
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

    private static final Executor STORAGE_WRITER = Executors.newSingleThreadExecutor();
    private static final String FILTER = BrowserPolicy.filterScript();
    private final String profileName;
    private final SharedPreferences state;
    private final Consumer<String> sendLink;
    private final EditText address;
    private final TextView previous, next, transfer, message, star, reloadButton, cleanButton;
    private final BrowserBookmarks bookmarks;
    private final Cache documents;
    private AlertDialog dialog;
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
        documents = BrowserCache.store(context.getCacheDir(), profileName);
        setOrientation(VERTICAL);
        setBackgroundColor(Ui.ABYSS);
        int pad = Ui.dp(context, 8);
        LinearLayout bar = Ui.row(context);
        bar.setPadding(pad, pad, pad, pad);
        address = Ui.input(context, "Cari atau ketik alamat");
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        address.setSelectAllOnFocus(true);
        address.setTextDirection(TEXT_DIRECTION_LTR);
        address.setHintTextColor(Ui.MUTED);
        address.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_GO && (event == null
                    || event.getKeyCode() != KeyEvent.KEYCODE_ENTER || event.getAction() != KeyEvent.ACTION_UP)) {
                return false;
            }
            navigate();
            return true;
        });
        bar.addView(address, Ui.weight(1));
        star = tool(bar, "☆", "Simpan bookmark", 1, this::bookmarkPage);
        star.setTextSize(26);
        TextView go = Ui.primary(context, "Buka");
        go.setMinHeight(0);
        go.setOnClickListener(v -> navigate());
        bar.addView(go, Ui.lp(Ui.dp(context, 62), Ui.dp(context, 48)));
        addView(bar);

        progress = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        progress.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.ION));
        progress.setVisibility(INVISIBLE);
        addView(progress, Ui.lp(LayoutParams.MATCH_PARENT, Ui.dp(context, 3)));
        message = Ui.hint(context, "");
        message.setGravity(Gravity.CENTER);
        message.setPadding(pad * 2, pad, pad * 2, pad);
        addView(message, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));

        bookmarks = new BrowserBookmarks(context, state, name, this::open, this::editBookmark, this::closeBookmarks);
        addView(bookmarks, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));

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
        tools.setBackgroundColor(Ui.PANEL);
        previous = tool(tools, "←", "Kembali", 1, this::back);
        next = tool(tools, "→", "Maju", 1, () -> history(1));
        reloadButton = tool(tools, "↻", "Muat ulang. Tekan lama untuk memulihkan Browser", 1, this::reload);
        reloadButton.setOnLongClickListener(v -> {
            if (web == null) return false;
            recoverBrowser();
            return true;
        });
        cleanButton = tool(tools, "Bersihkan iklan", "Bersihkan iklan melayang", 3, this::cleanPage);
        transfer = tool(tools, "Ke Unduh", "Kirim alamat ke Unduh", 2, this::transferLink);
        transfer.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x334FE3D4),
                Ui.box(context, Ui.ION_DEEP, 10, 0), null));
        tool(tools, "⋮", "Menu browser", 1, this::menu);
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
        item.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x334FE3D4), null,
                Ui.box(getContext(), Ui.TEXT, 10, 0)));
        if (weight > 1 && android.os.Build.VERSION.SDK_INT >= 26) {
            item.setMaxLines(1);
            item.setAutoSizeTextTypeUniformWithConfiguration(9, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        }
        item.setContentDescription(description);
        item.setFocusable(true);
        item.setOnClickListener(v -> { if (web != null) action.run(); });
        int size = Ui.dp(getContext(), 48);
        row.addView(item, weight == 1 ? Ui.lp(size, size) : new LayoutParams(0, size, weight));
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

    private boolean onShortLink() {
        HttpUrl current = navigation.loading() != null ? navigation.loading() : navigation.visible();
        return current != null && "t.co".equals(current.host());
    }

    private void offerSite(HttpUrl target, boolean gesture) {
        if (!active || stalled || web.getVisibility() != VISIBLE) return;
        if (pendingSite != null) {
            // Ketukan baru boleh mengganti tawaran lama. Skrip tidak boleh menggantinya.
            if (!gesture) return;
            dismissSite();
        }
        // Pengalihan ke host lain masih perlu persetujuan, termasuk saat sedang memuat.
        boolean fromShortLink = onShortLink();
        if (navigation.loading() != null) cancelOpening();
        if (BrowserShortLink.matches(target)) {
            if (gesture) resolveLink(target);
            else {
                // Jangan menghubungi t.co otomatis atas permintaan skrip.
                pendingSite = target;
                showDestination(target, "Tautan pendek t.co", "Tetap", "Periksa");
                siteBar.postDelayed(expireSite, 12000);
            }
        } else confirmSite(target, !fromShortLink);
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
                    BrowserShortLink.Result result = BrowserShortLink.inspect(closeable);
                    post(() -> finishLookup(call, result));
                } catch (IOException e) {
                    onFailure(call, e);
                }
            }
        });
    }

    private void finishLookup(Call call, BrowserShortLink.Result result) {
        if (call == null || resolving != call) return;
        removeCallbacks(resolveTimeout);
        resolving = null;
        if (result == null) call.cancel();
        BrowserShortLink.Outcome outcome = result == null ? BrowserShortLink.Outcome.WEBVIEW : result.outcome;
        switch (outcome) {
            case DESTINATION:
                confirmSite(result.target, false);
                break;
            case MISSING:
                showDestination(pendingSite, "Tautan t.co tidak ditemukan", "Tutup", null);
                break;
            case BLOCKED:
                showDestination(pendingSite, "Tujuan t.co diblokir", "Tutup", null);
                break;
            default:
                // Lanjut hanya membuka t.co lewat HTTPS. Host tujuan tetap perlu persetujuan.
                pendingSite = call.request().url();
                retrySite = true;
                showDestination(pendingSite, outcome == BrowserShortLink.Outcome.VERIFY
                        ? "Verifikasi Cloudflare di t.co" : "Buka t.co di Browser?",
                        "Tutup", "Lanjut");
        }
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
        // Pengalihan HTTP pertama bisa meminta konfirmasi sebelum halaman apa pun tampil.
        boolean restore = retrySite || navigation.loading() != null || navigation.visible() == null;
        if (navigation.loading() != null) {
            cancelOpening();
            web.stopLoading();
        }
        dismissSite();
        HttpUrl previousUrl = navigation.visible();
        if (!restore) return;
        if (previousUrl == null) {
            showBookmarks();
            return;
        }
        // Jika WebView sudah menampilkan halaman galat, pulihkan halaman terakhir.
        if (!previousUrl.equals(BrowserPolicy.parse(web.getUrl()))) open(previousUrl, true);
        else updateControls();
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
        // Pemeriksaan t.co selalu memakai klien tanpa cache dokumen.
        if (network != null) network = BrowserCache.attach(network, documents);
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
            updateControls();
        });
        web.setVisibility(GONE);
        addView(web, indexOfChild(message) + 1, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
        message.setVisibility(GONE);
        if (BrowserPolicy.allowed(initial)) open(initial);
        else showBookmarks();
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
        bookmarks.setVisibility(GONE);
        web.setVisibility(VISIBLE);
        web.requestFocus();
        address.setText(url.toString());
        address.setSelection(0);
        progress.setProgress(0);
        progress.setVisibility(VISIBLE);
        showLoading();
        updateControls();
    }

    private void open(HttpUrl url, boolean retry) {
        if (!retry && BrowserShortLink.matches(url)) {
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
        else {
            setFocusableInTouchMode(true);
            requestFocus();
        }
        InputMethodManager keyboard = getContext().getSystemService(InputMethodManager.class);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(getWindowToken(), 0);
    }

    private void cleanPage() {
        if (web.getVisibility() != VISIBLE) return;
        WebView owner = web;
        owner.evaluateJavascript("typeof window.__fcClean === 'function' ? window.__fcClean() : -1", result -> {
            if (web != owner || !active) return;
            String text = result != null && result.matches("[0-9]+")
                    ? "Pembersihan iklan aktif sampai halaman dimuat ulang."
                    : "Pembersihan tidak tersedia di halaman ini.";
            Toast.makeText(getContext(), text, Toast.LENGTH_SHORT).show();
        });
    }

    private void transferLink() {
        HttpUrl url = pendingDownload != null ? BrowserPolicy.parse(pendingDownload) : currentPage();
        if (BrowserPolicy.allowed(url)) sendLink.accept(url.toString());
    }

    private HttpUrl currentPage() {
        HttpUrl visible = navigation.visible();
        return web != null && navigation.loading() == null && visible != null
                && visible.equals(BrowserPolicy.parse(web.getUrl())) ? visible : null;
    }

    private void updateControls() {
        boolean listing = bookmarks.getVisibility() == VISIBLE;
        HttpUrl current = currentPage();
        boolean saved = bookmarks.title(current) != null;
        star.setText(saved ? "★" : "☆");
        star.setTextColor(saved ? Ui.AMBER : Ui.ION);
        star.setContentDescription(saved ? "Edit bookmark halaman ini" : "Simpan bookmark");
        star.setEnabled(!listing && current != null);
        cleanButton.setEnabled(!listing && current != null);
        previous.setEnabled(listing ? navigation.visible() != null : web.canGoBack());
        next.setEnabled(!listing && web.canGoForward());
        reloadButton.setEnabled(!listing && (navigation.visible() != null || navigation.loading() != null || retrySite));
        transfer.setEnabled(pendingDownload != null || (!listing && current != null));
        for (TextView item : new TextView[]{previous, next, transfer, star, reloadButton, cleanButton}) {
            item.setAlpha(item.isEnabled() ? 1f : 0.35f);
        }
    }

    private void showBookmarks() {
        hideKeyboard();
        web.setVisibility(GONE);
        progress.setVisibility(INVISIBLE);
        bookmarks.showList(navigation.visible() != null);
        address.setText("");
        updateControls();
    }

    private void openBookmarks() {
        if (navigation.loading() != null) {
            cancelOpening();
            web.stopLoading();
        }
        dismissSite();
        showBookmarks();
    }

    private void closeBookmarks() {
        if (navigation.visible() == null) return;
        bookmarks.setVisibility(GONE);
        web.setVisibility(VISIBLE);
        hideKeyboard();
        if (currentPage() == null) open(navigation.visible(), true);
        else {
            address.setText(navigation.visible().toString());
            updateControls();
        }
    }

    private void bookmarkPage() {
        HttpUrl url = currentPage();
        if (url == null) return;
        hideKeyboard();
        if (bookmarks.title(url) != null) {
            editBookmark(url);
            return;
        }
        bookmarks.save(url, web.getTitle());
        updateControls();
        Toast.makeText(getContext(), "Bookmark disimpan", Toast.LENGTH_SHORT).show();
    }

    private void editBookmark(HttpUrl url) {
        hideKeyboard();
        Context c = getContext();
        LinearLayout form = Ui.col(c);
        int pad = Ui.dp(c, 20);
        form.setPadding(pad, pad, pad, 0);
        EditText name = Ui.input(c, "Nama bookmark");
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(120)});
        name.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_ACTION_DONE);
        name.setText(bookmarks.title(url));
        name.setSelectAllOnFocus(true);
        form.addView(name);
        TextView link = Ui.hint(c, BrowserNavigation.preview(url));
        link.setMaxLines(2);
        link.setTextDirection(TEXT_DIRECTION_LTR);
        form.addView(link, Ui.fill(c, 8));
        dialog = new AlertDialog.Builder(c).setTitle("Edit bookmark").setView(form)
                .setPositiveButton("Simpan", (d, which) -> {
                    bookmarks.save(url, name.getText().toString());
                    updateControls();
                })
                .setNeutralButton("Hapus", (d, which) -> confirmRemove(url))
                .setNegativeButton("Batal", null).show();
    }

    private void confirmRemove(HttpUrl url) {
        dialog = new AlertDialog.Builder(getContext()).setTitle("Hapus bookmark?")
                .setMessage(bookmarks.title(url))
                .setNegativeButton("Batal", null)
                .setPositiveButton("Hapus", (d, which) -> {
                    bookmarks.remove(url);
                    updateControls();
                }).show();
    }

    private void menu() {
        hideKeyboard();
        HttpUrl page = web.getVisibility() == VISIBLE ? currentPage() : null;
        java.util.LinkedHashMap<String, Runnable> actions = new java.util.LinkedHashMap<>();
        if (bookmarks.getVisibility() != VISIBLE) actions.put("Bookmark", this::openBookmarks);
        if (page != null) actions.put("Salin alamat", () -> copyAddress(page));
        actions.put("Hapus cache", this::confirmCache);
        actions.put("Hapus sesi", this::confirmClear);
        String[] items = actions.keySet().toArray(new String[0]);
        dialog = new AlertDialog.Builder(getContext()).setTitle("Browser")
                .setItems(items, (d, index) -> {
                    if (!active || web == null) return;
                    actions.get(items[index]).run();
                }).show();
    }

    private void copyAddress(HttpUrl url) {
        ClipboardManager clipboard = getContext().getSystemService(ClipboardManager.class);
        ClipData clip = ClipData.newPlainText("Alamat", url.toString());
        if (android.os.Build.VERSION.SDK_INT >= 33 && (url.query() != null || url.fragment() != null)) {
            android.os.PersistableBundle extras = new android.os.PersistableBundle();
            extras.putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true);
            clip.getDescription().setExtras(extras);
        }
        clipboard.setPrimaryClip(clip);
        if (android.os.Build.VERSION.SDK_INT < 33)
            Toast.makeText(getContext(), "Alamat disalin", Toast.LENGTH_SHORT).show();
    }

    private void confirmCache() {
        dialog = new AlertDialog.Builder(getContext()).setTitle("Hapus cache?")
                .setMessage("Browser menyimpan halaman dan aset sesuai izin situs agar lebih cepat dibuka lagi. "
                        + "Menghapus cache tidak menghapus login, bookmark, atau unduhan.")
                .setNegativeButton("Batal", null)
                .setPositiveButton("Hapus", (d, which) -> clearCache(true)).show();
    }

    private void clearCache(boolean notify) {
        web.clearCache(true);
        STORAGE_WRITER.execute(() -> {
            try {
                documents.evictAll();
                if (notify) post(() -> showCacheResult("Cache dihapus"));
            } catch (IOException e) {
                post(() -> showCacheResult("Sebagian cache gagal dihapus"));
            }
        });
    }

    private void showCacheResult(String text) {
        if (active && !destroyed) Toast.makeText(getContext(), text, Toast.LENGTH_SHORT).show();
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
        if (pendingSite == null && web != null && bookmarks.getVisibility() == VISIBLE && navigation.visible() != null) {
            closeBookmarks();
            return true;
        }
        if (pendingSite == null && navigation.loading() == null) return history(-1);
        stayHere();
        return true;
    }

    void setActive(boolean active) {
        if (this.active == active) return;
        this.active = active;
        if (!active) dismissDialog();
        if (web == null) return;
        if (active) web.onResume();
        else {
            if (pendingSite != null && !retrySite && !stalled) dismissSite();
            hideKeyboard();
            web.onPause();
            CookieManager cookies = profile.getCookieManager();
            STORAGE_WRITER.execute(cookies::flush);
        }
    }

    private void dismissDialog() {
        if (dialog != null) dialog.dismiss();
        dialog = null;
    }

    private void confirmClear() {
        dialog = new AlertDialog.Builder(getContext())
                .setTitle("Hapus sesi Browser?")
                .setMessage("Login, cache, data situs, dan halaman terakhir profil ini akan dihapus. "
                        + "Bookmark dan unduhan tetap tersimpan.")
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
        bookmarks.setVisibility(GONE);
        message.setText("Menghapus sesi…");
        message.setVisibility(VISIBLE);
        boolean fullClear = WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA);
        clearCache(false);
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
        dismissDialog();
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
            String url = request.getUrl().toString();
            if (!request.isForMainFrame() && ("about:blank".equals(url) || "about:srcdoc".equals(url)))
                return false;
            HttpUrl target = BrowserPolicy.parse(url);
            BrowserPolicy.Navigation action = navigation.decide(
                    target, request.isForMainFrame(), request.getMethod());
            if (action == BrowserPolicy.Navigation.ASK &&
                    (navigation.loading() == null || request.isRedirect() || request.hasGesture() || onShortLink()))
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
            if (!Net.enabled || client == null || !navigation.useDirectDns(target, cookieHeaders, request.getMethod()))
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
            if (!address.hasFocus() && web.getVisibility() == VISIBLE) address.setText(url);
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
            if (web.getVisibility() == VISIBLE && !address.hasFocus() && !url.contentEquals(address.getText()))
                address.setText(url);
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
            if (!navigation.accepts(BrowserPolicy.parse(request.getUrl().toString()))) return;
            switch (error.getErrorCode()) {
                case ERROR_FAILED_SSL_HANDSHAKE:
                    failOpening("Koneksi aman ke situs gagal");
                    break;
                case ERROR_HOST_LOOKUP:
                    failOpening("Alamat situs tidak ditemukan oleh DNS");
                    break;
                case ERROR_TIMEOUT:
                    failOpening("Waktu muat habis");
                    break;
                default:
                    failOpening("Halaman gagal dimuat");
            }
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
            if (view != web || web.getVisibility() != VISIBLE) return;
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
