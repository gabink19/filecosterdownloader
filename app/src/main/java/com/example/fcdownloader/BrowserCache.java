package com.example.fcdownloader;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

import okhttp3.Cache;
import okhttp3.CacheControl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** Untuk dokumen awal lewat DoH. Chromium tetap menangani aset, media, dan navigasi situs. */
final class BrowserCache {
    private static final Map<File, Cache> STORES = new HashMap<>();
    private static final long LIMIT = 16L * 1024 * 1024;

    // OkHttp mengharuskan satu pemilik direktori, termasuk saat Activity dibuat ulang.
    static synchronized Cache store(File root, String profile) {
        File directory = new File(root, "documents-" + profile);
        return STORES.computeIfAbsent(directory, dir -> new Cache(dir, LIMIT));
    }

    static OkHttpClient attach(OkHttpClient base, Cache store) {
        return base.newBuilder().cache(store)
                .addInterceptor(chain -> {
                    Request request = chain.request();
                    // Jangan baca entri anonim untuk permintaan yang sudah membawa sesi.
                    if (!eligible(request)) request = request.newBuilder()
                            .cacheControl(new CacheControl.Builder().noCache().noStore().build()).build();
                    return chain.proceed(request);
                })
                .addNetworkInterceptor(chain -> {
                    Response response = chain.proceed(chain.request());
                    if (cacheable(response) || response.code() == 304) return response;
                    return response.newBuilder().header("Cache-Control", "no-store").build();
                }).build();
    }

    private static boolean eligible(Request r) {
        return r.method().equals("GET") && r.url().query() == null
                && r.header("Cookie") == null && r.header("Authorization") == null
                && r.header("Range") == null && !r.cacheControl().noStore();
    }

    private static boolean cacheable(Response r) {
        CacheControl policy = r.cacheControl();
        return r.code() == 200 && !Net.isChallenge(r) && policy.isPublic() && !policy.isPrivate()
                && policy.maxAgeSeconds() > 0 && !policy.noStore() && !policy.noCache()
                && r.header("Set-Cookie") == null && r.header("Set-Cookie2") == null
                && r.header("Content-Disposition") == null
                && "text/html".equalsIgnoreCase(r.header("Content-Type", "")
                        .split(";", 2)[0].trim());
    }
}
