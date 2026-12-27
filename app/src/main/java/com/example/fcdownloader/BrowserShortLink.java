package com.example.fcdownloader;

import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.HttpUrl;
import okhttp3.Request;
import okhttp3.Response;

/** Baca satu jawaban t.co tanpa menjalankan skrip atau menghubungi situs tujuan. */
final class BrowserShortLink {
    private static final Pattern META = Pattern.compile("(?i)<meta\\s+[^>]*>");
    private static final Pattern REFRESH = Pattern.compile(
            "(?i)\\shttp-equiv\\s*=\\s*[\"']?refresh(?:[\"'\\s>])");
    private static final Pattern URL = Pattern.compile(
            "(?i)\\scontent\\s*=\\s*([\"'])\\s*0\\s*;\\s*url\\s*=\\s*(.*?)\\1");
    private static final Pattern REPLACE = Pattern.compile(
            "(?i)\\blocation\\.replace\\(\\s*([\"'])(https?:[^\\s<>]+?)\\1\\s*\\)");

    private BrowserShortLink() {}

    static boolean matches(HttpUrl url) {
        return url != null && "t.co".equals(url.host()) && url.port() == (url.isHttps() ? 443 : 80)
                && url.encodedPath().matches("/[a-zA-Z0-9]{1,64}/?");
    }

    static Request request(HttpUrl url) {
        if (!matches(url)) throw new IllegalArgumentException();
        return new Request.Builder().url(url.newBuilder().scheme("https").port(443)
                .fragment(null).build()).build();
    }

    enum Outcome { DESTINATION, VERIFY, WEBVIEW, MISSING, BLOCKED }

    static final class Result {
        final Outcome outcome;
        final HttpUrl target;

        Result(Outcome outcome, HttpUrl target) {
            this.outcome = outcome;
            this.target = target;
        }
    }

    static Result inspect(Response response) throws IOException {
        if (Net.isChallenge(response)) return new Result(Outcome.VERIFY, null);
        if (response.code() == 404 || response.code() == 410)
            return new Result(Outcome.MISSING, null);
        String raw;
        if (response.isRedirect()) raw = response.header("Location");
        else if (response.code() == 200 && response.body() != null)
            raw = fromHtml(response.peekBody(32768).string());
        else raw = null;
        // Tanpa pengalihan yang dikenali, biarkan pengguna membuka halaman interaktif
        // di profil WebView. Tujuan yang sudah diketahui berbahaya tetap ditolak.
        if (raw == null) return new Result(Outcome.WEBVIEW, null);
        HttpUrl target = BrowserPolicy.parse(raw);
        // Jangan ikuti putaran t.co atau melewati daftar blokir.
        if (!BrowserPolicy.allowed(target) || "t.co".equals(target.host()))
            return new Result(Outcome.BLOCKED, null);
        return new Result(Outcome.DESTINATION, target);
    }

    private static String fromHtml(String html) {
        Matcher tags = META.matcher(html);
        while (tags.find()) {
            String tag = tags.group();
            Matcher content = URL.matcher(tag);
            if (REFRESH.matcher(tag).find() && content.find())
                return content.group(2).replace("&amp;", "&").replace("&#38;", "&");
        }
        Matcher js = REPLACE.matcher(html);
        return js.find() ? js.group(2).replace("\\/", "/").replace("\\u0026", "&") : null;
    }
}
