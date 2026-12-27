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

    static HttpUrl destination(Response response) throws IOException {
        String raw;
        if (response.isRedirect()) raw = response.header("Location");
        else if (response.code() == 200 && response.body() != null)
            raw = fromHtml(response.peekBody(32768).string());
        else return null;
        HttpUrl target = BrowserPolicy.parse(raw);
        // Jangan ikuti putaran t.co atau melewati daftar blokir.
        return BrowserPolicy.allowed(target) && !"t.co".equals(target.host()) ? target : null;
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
