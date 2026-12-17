package com.example.fcdownloader;

import android.content.Context;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Pengunduh file video langsung (MP4/WebM/MKV/dll.) berbasis HttpURLConnection.
 * Menggantikan Android DownloadManager yang sering gagal pada CDN/filehost akibat
 * redirect lintas protokol, header Referer/Origin/Cookie, atau custom folder SAF.
 */
final class DirectDownloader {

    interface Listener {
        void onProgress(long downloaded, long total);
    }

    static final int RETRIES = 3;

    final String ua, referer, origin;
    final AtomicBoolean cancel;
    final Listener ls;

    DirectDownloader(String ua, String referer, String origin, AtomicBoolean cancel, Listener ls) {
        this.ua = ua;
        this.referer = referer;
        this.origin = origin;
        this.cancel = cancel;
        this.ls = ls;
    }

    HlsDownloader.Result run(Context ctx, String url, String baseDir, String sub, String name) throws Exception {
        String mime = mimeForName(name);
        HlsDownloader.Out out = null;
        long downloaded = 0;
        long total = -1;
        String activeRef = referer;
        String activeOrigin = origin;
        IOException lastErr = null;

        try {
            for (int attempt = 0; attempt < RETRIES; attempt++) {
                if (cancel.get()) throw new IOException("dibatalkan");
                HttpURLConnection c = null;
                try {
                    String range = downloaded > 0 ? ("bytes=" + downloaded + "-") : null;
                    c = openWithHeaderFallback(url, activeRef, activeOrigin, range);
                    int code = c.getResponseCode();

                    if (code == 416 && downloaded > 0 && total > 0 && downloaded >= total) {
                        break;
                    }
                    if (code >= 400) {
                        throw new HttpStatusException(code);
                    }

                    String contentType = c.getContentType();
                    if (contentType != null && contentType.toLowerCase(Locale.ROOT).startsWith("text/html")) {
                        throw new IOException("Server mengembalikan halaman HTML, bukan video (link mungkin kedaluwarsa)");
                    }

                    if (downloaded > 0 && code != 206) {
                        // Server tidak mendukung resume Range: mulai ulang dari awal
                        if (out != null) {
                            out.abort(ctx);
                            out = null;
                        }
                        downloaded = 0;
                        total = -1;
                    }

                    long contentLen = c.getContentLengthLong();
                    if (code == 206) {
                        long parsedTotal = parseContentRangeTotal(c.getHeaderField("Content-Range"));
                        if (parsedTotal > 0) total = parsedTotal;
                        else if (contentLen > 0) total = downloaded + contentLen;
                    } else if (contentLen > 0) {
                        total = contentLen;
                    }

                    if (out == null) {
                        out = HlsDownloader.Out.open(ctx, baseDir, sub, name, mime);
                    }

                    try (InputStream in = c.getInputStream()) {
                        byte[] buf = new byte[64 * 1024];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            if (cancel.get()) throw new IOException("dibatalkan");
                            out.os.write(buf, 0, n);
                            downloaded += n;
                            if (ls != null) ls.onProgress(downloaded, total);
                        }
                    }

                    if (total > 0 && downloaded < total) {
                        throw new IOException("koneksi terputus (" + downloaded + "/" + total + " byte)");
                    }
                    lastErr = null;
                    break;
                } catch (HttpStatusException e) {
                    lastErr = e;
                    // Error 4xx permanen (kecuali 408/429) tidak perlu diulang lagi
                    if (e.code >= 400 && e.code < 500 && e.code != 408 && e.code != 429) {
                        throw e;
                    }
                    if (attempt + 1 < RETRIES) Thread.sleep(1200L * (attempt + 1));
                } catch (IOException e) {
                    lastErr = e;
                    if (cancel.get()) throw e;
                    if (attempt + 1 < RETRIES) Thread.sleep(1200L * (attempt + 1));
                } finally {
                    if (c != null) c.disconnect();
                }
            }

            if (lastErr != null) throw lastErr;
            if (out == null || downloaded == 0) throw new IOException("file kosong (0 byte)");

            out.commit(ctx);
            HlsDownloader.Result res = new HlsDownloader.Result();
            res.location = out.label;
            res.uri = out.uri != null ? out.uri.toString() : (out.file != null ? out.file.toURI().toString() : null);
            res.bytes = downloaded;
            return res;
        } catch (Exception e) {
            if (out != null) out.abort(ctx);
            throw e;
        }
    }

    private HttpURLConnection openWithHeaderFallback(String url, String ref, String orig, String range)
            throws IOException {
        HttpURLConnection c = HlsDownloader.openFollowingRedirects(url, ua, ref, orig, range);
        int code = c.getResponseCode();
        if ((code == 400 || code == 403) && orig != null && !orig.isEmpty()) {
            c.disconnect();
            c = HlsDownloader.openFollowingRedirects(url, ua, ref, null, range);
            code = c.getResponseCode();
        }
        if ((code == 400 || code == 403) && ref != null && !ref.isEmpty()) {
            c.disconnect();
            c = HlsDownloader.openFollowingRedirects(url, ua, null, null, range);
        }
        return c;
    }

    static long parseContentRangeTotal(String cr) {
        if (cr == null) return -1;
        int slash = cr.lastIndexOf('/');
        if (slash < 0 || slash + 1 >= cr.length()) return -1;
        String tail = cr.substring(slash + 1).trim();
        if ("*".equals(tail)) return -1;
        try {
            return Long.parseLong(tail);
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    static String mimeForName(String name) {
        if (name == null) return "video/mp4";
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".webm")) return "video/webm";
        if (lower.endsWith(".mkv")) return "video/x-matroska";
        if (lower.endsWith(".mov")) return "video/quicktime";
        if (lower.endsWith(".ts")) return "video/mp2t";
        if (lower.endsWith(".m4v")) return "video/x-m4v";
        return "video/mp4";
    }

    static final class HttpStatusException extends IOException {
        final int code;

        HttpStatusException(int code) {
            super(describe(code));
            this.code = code;
        }

        private static String describe(int code) {
            switch (code) {
                case 401:
                case 403:
                case 404:
                case 410:
                    return "Link ditolak atau sudah kedaluwarsa. Ambil ulang link (HTTP " + code + ")";
                default:
                    return "Server menolak unduhan (HTTP " + code + ")";
            }
        }
    }
}
