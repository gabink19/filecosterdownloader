package com.example.fcdownloader;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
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
            "adspyglass.com", "adbrn.com", "adexchangegate.com", "adhigh.net", "adsterra.net",
            "effectivegatecpm.com", "highperformanceformat.com", "topcreativeformat.com",
            "profitablecpmrate.com", "profitableratecpm.com", "highcpmrevenuegate.com",
            "revenuecpmgate.com", "highcpmgate.com", "highrevenuegate.com", "highrevenuenetwork.com",
            "directcpmfwr.com", "popads.com", "onclkds.com", "onclckbn.com", "onclickads.net",
            "onclickperformance.com", "propellerads.net", "push.house", "pushground.com",
            "adsterratools.com", "realsrv.com", "exdynsrv.com", "adtng.com", "adcolony.com",
            "admob.com", "adpushup.com", "adnow.com", "popmyads.com", "popunderjs.com",
            "adskeeper.co.uk"));
    private static final Pattern AD_HOST = Pattern.compile(
            "^(?:ads?\\d*|adserver\\d*|adservice|popunder|adclick|adnetwork|adtech)\\..+");
    private static final Pattern AD_PATH = Pattern.compile(
            "/(?:ads?|adsbygoogle|adserver|advertising|adverts?|adservice|popunder|clickunder|"
            + "popads|popcash|prebid|preroll|pre-roll|vast|vpaid|iklan|banners?[-_]ads?|"
            + "ads?[-_]?(?:overlay|popup|banner|frame|manager|scripts?|player|network|rotator)|"
            + "pop[-_]?(?:under|ads?)|clickadu|adsterra|exoclick|juicyads|propellerads|monetag)(?:[/_.-]|$)", Pattern.CASE_INSENSITIVE);
    private static final Pattern SCHEME = Pattern.compile("^[a-zA-Z][a-zA-Z0-9+.-]*:");
    private static final Pattern HOST_PORT = Pattern.compile("^[\\w.-]+:\\d{1,5}(?:[/?#].*)?$");

    private BrowserPolicy() { }

    // Daftar AdAway berisi nama host tertentu. Jangan perluas ke domain induk atau CDN tetangga.
    private static final class HostList {
        static final Set<String> EXACT = new HashSet<>(8192);
        static {
            try (BufferedReader in = resource("adaway.txt")) {
                String host;
                while ((host = in.readLine()) != null) {
                    if (!host.isEmpty() && !host.startsWith("#")) EXACT.add(host);
                }
            } catch (IOException ignored) { /* Aturan bawaan tetap aktif. */ }
        }
    }

    private static BufferedReader resource(String name) throws IOException {
        InputStream stream = BrowserPolicy.class.getResourceAsStream("/fcbrowser/" + name);
        if (stream == null) throw new IOException(name);
        return new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
    }

    static String filterScript() {
        try (BufferedReader in = resource("filter.js")) {
            StringBuilder js = new StringBuilder();
            String line;
            while ((line = in.readLine()) != null) js.append(line).append('\n');
            return js.toString();
        } catch (IOException ignored) {
            return "";
        }
    }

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
        if (HostList.EXACT.contains(host) || AD_HOST.matcher(host).matches()) return true;
        String path = url.encodedPath();
        if (AD_PATH.matcher(path).find()) return true;
        if (path.indexOf('%') >= 0) {
            for (String part : url.pathSegments()) {
                if (AD_PATH.matcher("/" + part).find()) return true;
            }
        }
        while (true) {
            if (AD_DOMAINS.contains(host)) return true;
            int dot = host.indexOf('.');
            if (dot < 0) return false;
            host = host.substring(dot + 1);
        }
    }

    enum Navigation { ALLOW, ASK, BLOCK }

    // Ketukan asli juga bisa ditangkap lapisan iklan. Hanya UI aplikasi boleh memilih
    // host baru untuk halaman utama. Iframe, media, dan CDN tetap boleh lintas situs.
    static Navigation navigation(HttpUrl site, HttpUrl target, boolean mainFrame, String method) {
        if (!allowed(target)) return Navigation.BLOCK;
        if (!mainFrame) return Navigation.ALLOW;
        if (site == null) return Navigation.BLOCK;
        String from = site.host(), to = target.host();
        boolean sameHost = from.equals(to) || from.equals("www." + to) || to.equals("www." + from);
        boolean sameEndpoint = site.scheme().equals(target.scheme()) && site.port() == target.port();
        boolean upgrade = !site.isHttps() && target.isHttps() && site.port() == 80 && target.port() == 443;
        if (sameHost && (sameEndpoint || upgrade)) return Navigation.ALLOW;
        // Jangan mengulang POST atau mengirim isi formulir ke situs lain.
        return "GET".equalsIgnoreCase(method) ? Navigation.ASK : Navigation.BLOCK;
    }

    static boolean allowed(HttpUrl url) {
        return url != null && !isAd(url);
    }
}
