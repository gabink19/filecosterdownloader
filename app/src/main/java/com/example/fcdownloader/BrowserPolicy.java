package com.example.fcdownloader;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

import okhttp3.HttpUrl;

/** Periksa host dan jalur saja. Teks pencarian dan parameter URL bukan aturan blokir. */
final class BrowserPolicy {
    private static final Set<String> AD_DOMAINS = new HashSet<>(Arrays.asList(
            "doubleclick.net", "doubleclick.com", "googlesyndication.com", "googleadservices.com",
            "adservice.google.com", "imasdk.googleapis.com", "googletagservices.com",
            "amazon-adsystem.com", "adnxs.com", "adsrvr.org", "adform.net", "adroll.com",
            "ads-twitter.com", "pubmatic.com", "rubiconproject.com", "openx.net", "criteo.com",
            "criteo.net", "casalemedia.com", "smartadserver.com", "adsafeprotected.com",
            "taboola.com", "outbrain.com", "mgid.com", "adskeeper.com", "revcontent.com",
            "popads.net", "popcash.net", "popunder.net", "propellerads.com", "adsterra.com",
            "exoclick.com", "exosrv.com", "juicyads.com", "trafficjunky.net", "trafficstars.com",
            "tsyndicate.com", "hilltopads.com", "hilltopads.net", "clickadu.com", "adcash.com",
            "a-ads.com", "monetag.com", "onclicka.com", "onclickalgo.com", "richads.com",
            "galaksion.com", "ad-maven.com", "bidvertiser.com", "ad-delivery.net",
            "adspyglass.com", "adbrn.com", "adexchangegate.com", "adhigh.net"));
    private static final Pattern AD_HOST = Pattern.compile(
            "^(?:ads?\\d*|adserver\\d*|adservice|popunder|adclick|adnetwork|adtech)\\..+");
    private static final Pattern AD_PATH = Pattern.compile(
            "/(?:ads?|adsbygoogle|adserver|advertising|adverts?|adservice|popunder|clickunder|"
            + "popads|prebid|preroll|pre-roll|vast|vpaid)(?:[/_.-]|$)", Pattern.CASE_INSENSITIVE);
    private static final Pattern SCHEME = Pattern.compile("^[a-zA-Z][a-zA-Z0-9+.-]*:");
    private static final Pattern HOST_PORT = Pattern.compile("^[\\w.-]+:\\d{1,5}(?:[/?#].*)?$");

    private BrowserPolicy() { }

    static HttpUrl parse(String url) {
        if (url == null || url.indexOf('\\') >= 0) return null;
        HttpUrl parsed = HttpUrl.parse(url);
        if (parsed == null || !parsed.username().isEmpty() || !parsed.password().isEmpty()) return null;
        return parsed;
    }

    static HttpUrl address(String input) {
        String value = input.trim();
        if (value.isEmpty()) return null;
        if (SCHEME.matcher(value).find() && !HOST_PORT.matcher(value).matches()) {
            return parse(value);
        }
        if (value.contains(" ") || !(value.contains(".") || value.startsWith("[")
                || value.equals("localhost") || HOST_PORT.matcher(value).matches())) {
            return new HttpUrl.Builder().scheme("https").host("www.google.com")
                    .addPathSegment("search").addQueryParameter("q", value).build();
        }
        return parse("https://" + value);
    }

    static boolean isAd(HttpUrl url) {
        String host = url.host();
        if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        if (AD_HOST.matcher(host).matches() || AD_PATH.matcher(url.encodedPath()).find()) return true;
        while (true) {
            if (AD_DOMAINS.contains(host)) return true;
            int dot = host.indexOf('.');
            if (dot < 0) return false;
            host = host.substring(dot + 1);
        }
    }

    static boolean allowed(HttpUrl url) {
        return url != null && !isAd(url);
    }
}
