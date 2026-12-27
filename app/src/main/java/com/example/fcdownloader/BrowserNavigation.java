package com.example.fcdownloader;

import okhttp3.HttpUrl;

/** Pisahkan URL yang sudah tampil dari tujuan yang masih dimuat. Hanya UI yang menulis. */
final class BrowserNavigation {
    private volatile HttpUrl visible;
    private volatile HttpUrl loading;
    private volatile boolean nativeLoad;

    HttpUrl visible() { return visible; }
    HttpUrl loading() { return loading; }
    boolean useWebViewNetwork() { return loading != null && nativeLoad; }

    // Google DoH hanya untuk dokumen awal yang diminta langsung lewat bilah alamat.
    // Pindah, navigasi situs, dan pengulangan menggunakan satu jalur jaringan WebView.
    boolean useDirectDns(HttpUrl target, boolean cookieHeaders, String method) {
        HttpUrl requested = loading;
        return cookieHeaders && requested != null && !nativeLoad && visible == null
                && "GET".equalsIgnoreCase(method) && requested.equals(target);
    }

    void begin(HttpUrl target, boolean retry) {
        if (!BrowserPolicy.allowed(target)) throw new IllegalArgumentException("Tujuan tidak valid");
        // Biarkan WebView mengurus redirect dan cookie dokumen perpindahan dalam satu permintaan.
        nativeLoad = retry || (visible != null && !acceptsFrom(visible, target));
        loading = target;
    }

    BrowserPolicy.Navigation decide(HttpUrl target, boolean mainFrame, String method) {
        HttpUrl pending = loading;
        return BrowserPolicy.navigation(pending != null ? pending : visible, target, mainFrame, method);
    }

    boolean accepts(HttpUrl target) {
        return decide(target, true, "GET") == BrowserPolicy.Navigation.ALLOW;
    }

    boolean commit(HttpUrl target) {
        if (!accepts(target)) return false;
        visible = target;
        loading = null;
        return true;
    }

    void cancel() { loading = null; }

    void clear() {
        loading = null;
        visible = null;
    }

    static boolean acceptsFrom(HttpUrl source, HttpUrl target) {
        return BrowserPolicy.navigation(source, target, true, "GET") == BrowserPolicy.Navigation.ALLOW;
    }

    static String preview(HttpUrl target) {
        // Jangan ikut menampilkan kueri, fragmen, atau data sesi dalam pemberitahuan.
        return target.newBuilder().query(null).fragment(null).build().toString();
    }
}
