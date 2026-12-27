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

import java.net.UnknownHostException;
import java.util.Collections;
import java.util.function.Consumer;

import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;

/** Satu tab per profil PIN, terpisah dari WebView pratinjau dan pekerja unduhan. */
final class BrowserTab extends LinearLayout {
    // Controller hidup lebih lama dari Activity. Jangan simpan referensi ke tab di dalamnya.
    private static final ServiceWorkerClient WORKER_FILTER = new ServiceWorkerClient() {
        @Override public WebResourceResponse shouldInterceptRequest(WebResourceRequest request) {
            HttpUrl target = BrowserPolicy.parse(request.getUrl().toString());
            return target != null && BrowserPolicy.isAd(target) ? Net.blocked() : null;
        }
    };

    private static final String FILTER = BrowserPolicy.filterScript();
    private final String profileName;
    private final SharedPreferences state;
    private final Consumer<String> sendLink;
    private final EditText address;
    private final TextView previous, next, transfer, message;
    private final ProgressBar progress;
    private final LinearLayout siteBar;
    private final TextView siteLabel;
    private volatile HttpUrl site;
    private HttpUrl pendingSite;
    private final Runnable expireSite = this::dismissSite;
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
        siteLabel = Ui.text(context, "", 13, Ui.TEXT, Ui.MEDIUM);
        siteLabel.setSingleLine(true);
        siteLabel.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        siteBar.addView(siteLabel, Ui.weight(1));
        siteButton("Tetap", Ui.MUTED, this::dismissSite);
        siteButton("Pindah", Ui.ION, () -> {
            if (active && web != null && pendingSite != null) open(pendingSite);
        });
        addView(siteBar);

        LinearLayout tools = Ui.row(context);
        tools.setPadding(pad, 0, pad, 0);
        previous = tool(tools, "←", "Kembali", 1, this::back);
        next = tool(tools, "→", "Maju", 1, () -> history(1));
        tool(tools, "↻", "Muat ulang", 1, () -> { dismissSite(); web.reload(); });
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

    private void siteButton(String label, int color, Runnable action) {
        TextView button = Ui.text(getContext(), label, 14, color, Ui.MEDIUM);
        button.setGravity(Gravity.CENTER);
        button.setFocusable(true);
        button.setOnClickListener(v -> action.run());
        siteBar.addView(button, Ui.lp(Ui.dp(getContext(), 68), Ui.dp(getContext(), 48)));
    }

    private void offerSite(HttpUrl target) {
        // Jangan ganti tujuan saat pengguna sedang membaca atau menekan tombol.
        if (!active || pendingSite != null) return;
        pendingSite = target;
        String destination = (target.isHttps() ? "" : "http://") + target.host();
        if (target.port() != HttpUrl.defaultPort(target.scheme())) destination += ":" + target.port();
        siteLabel.setText(destination);
        siteLabel.setContentDescription("Pindah ke " + destination + "?");
        siteBar.setVisibility(VISIBLE);
        siteBar.postDelayed(expireSite, 12000);
    }

    private void dismissSite() {
        siteBar.removeCallbacks(expireSite);
        siteBar.setVisibility(GONE);
        pendingSite = null;
    }

    private void openProfile() {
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
        profile.getServiceWorkerController().setServiceWorkerClient(WORKER_FILTER);
        boolean earlyFilter = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT);
        if (earlyFilter) WebViewCompat.addDocumentStartJavaScript(web, FILTER, Collections.singleton("*"));
        web.setWebViewClient(new PageClient(network, cookies, supportsCookies, earlyFilter));
        web.setWebChromeClient(new Chrome());
        WebView owner = web;
        web.setDownloadListener((url, ua, disposition, mime, length) -> {
            if (web != owner || !BrowserPolicy.allowed(BrowserPolicy.parse(url))) return;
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
        HttpUrl last = BrowserPolicy.parse(state.getString(profileName, null));
        if (BrowserPolicy.allowed(last)) open(last);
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
        dismissSite();
        site = url;
        hideKeyboard();
        message.setVisibility(GONE);
        web.setVisibility(VISIBLE);
        address.setText(url.toString());
        web.loadUrl(url.toString());
    }

    private void hideKeyboard() {
        setFocusableInTouchMode(true);
        requestFocus();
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
        dismissSite();
        site = target;
        web.goBackOrForward(step);
        return true;
    }

    boolean back() {
        if (pendingSite == null) return history(-1);
        dismissSite();
        return true;
    }

    void setActive(boolean active) {
        if (this.active == active) return;
        this.active = active;
        if (web == null) return;
        if (active) web.onResume();
        else {
            dismissSite();
            hideKeyboard();
            web.onPause();
            profile.getCookieManager().flush();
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
        site = null;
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
        private final CookieManager cookies;
        private final boolean cookieHeaders, earlyFilter;

        PageClient(OkHttpClient client, CookieManager cookies, boolean cookieHeaders, boolean earlyFilter) {
            this.earlyFilter = earlyFilter;
            this.client = client;
            this.cookies = cookies;
            this.cookieHeaders = cookieHeaders;
        }

        @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            if (view != web) return true;
            HttpUrl target = BrowserPolicy.parse(request.getUrl().toString());
            BrowserPolicy.Navigation action = BrowserPolicy.navigation(
                    site, target, request.isForMainFrame(), request.getMethod());
            if (action == BrowserPolicy.Navigation.ASK) offerSite(target);
            return action != BrowserPolicy.Navigation.ALLOW;
        }

        @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            String url = request.getUrl().toString();
            HttpUrl target = BrowserPolicy.parse(url);
            // WebView melewati shouldOverrideUrlLoading untuk POST.
            if (request.isForMainFrame() && BrowserPolicy.navigation(site, target, true, request.getMethod())
                    != BrowserPolicy.Navigation.ALLOW) return Net.stayOnPage();
            if (target == null) {
                String scheme = request.getUrl().getScheme();
                return "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)
                        ? Net.blocked() : null; // Sumber daya internal (data:, blob:).
            }
            if (!request.isForMainFrame() && BrowserPolicy.isAd(target)) return Net.blocked();
            // WebView lama: serahkan permintaan dengan sesi ke Chromium agar SameSite tetap berlaku.
            if (client == null || (!cookieHeaders && cookies.getCookie(url) != null)) return null;
            return Net.fetch(request, client, cookieHeaders);
        }

        @Override public void onPageStarted(WebView view, String url, Bitmap icon) {
            if (view != web) return;
            if (BrowserPolicy.navigation(site, BrowserPolicy.parse(url), true, "GET")
                    != BrowserPolicy.Navigation.ALLOW) {
                view.stopLoading();
                return;
            }
            dismissSite();
            if (!earlyFilter) view.evaluateJavascript(FILTER, null);
            pendingDownload = null;
            transfer.setText("Ke Unduh");
            transfer.setContentDescription("Kirim alamat ke Unduh");
            if (!address.hasFocus()) address.setText(url);
            updateControls();
        }

        @Override public void doUpdateVisitedHistory(WebView view, String url, boolean reload) {
            HttpUrl target = BrowserPolicy.parse(url);
            if (view != web || BrowserPolicy.navigation(site, target, true, "GET")
                    != BrowserPolicy.Navigation.ALLOW) return;
            if (target.isHttps() && !site.isHttps()) site = target;
            if (!address.hasFocus()) address.setText(url);
            state.edit().putString(profileName, url).apply();
            updateControls();
        }

        @Override public void onPageFinished(WebView view, String url) {
            if (view != web) return;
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
