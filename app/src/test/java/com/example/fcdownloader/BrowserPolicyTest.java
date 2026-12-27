package com.example.fcdownloader;

import org.junit.Test;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.HttpUrl;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;

import static com.example.fcdownloader.BrowserPolicy.Navigation.*;
import static org.junit.Assert.*;

public class BrowserPolicyTest {
    private HttpUrl shortDestination(int status, String answer) throws Exception {
        return shortResult(status, answer, false).target;
    }

    private BrowserShortLink.Result shortResult(int status, String answer, boolean challenge) throws Exception {
        Response.Builder reply = new Response.Builder()
                .request(BrowserShortLink.request(HttpUrl.get("http://t.co/Example123?s=2#top")))
                .protocol(Protocol.HTTP_1_1).message("test").code(status);
        if (challenge) reply.header("CF-Mitigated", "challenge");
        if (status >= 300) reply.header("Location", answer);
        try (Response response = reply.body(ResponseBody.create(answer, null)).build()) {
            assertEquals("https://t.co/Example123?s=2", response.request().url().toString());
            assertNull(response.request().header("Cookie"));
            return BrowserShortLink.inspect(response);
        }
    }

    @Test public void readsShortLinkRedirectsWithoutLoadingTheIntermediatePage() throws Exception {
        HttpUrl target = HttpUrl.get("https://example.org/play?a=1&b=2#time");
        for (int status : new int[]{301, 302, 303, 307, 308})
            assertEquals(target, shortDestination(status, target.toString()));
        assertEquals(target, shortDestination(200, "<head><meta name=\"referrer\" content=\"always\">"
                + "<noscript><META http-equiv=\"refresh\" content=\"0;URL=https://example.org/play?a=1&amp;b=2#time\">"
                + "</noscript></head>"));
        assertEquals(target, shortDestination(200, "<meta content='0; url=https://example.org/play?a=1&b=2#time' http-equiv=refresh>"));
        assertEquals(target, shortDestination(200,
                "<script>window.opener = null; location.replace(\"https:\\/\\/example.org\\/play?a=1\\u0026b=2#time\")</script>"));
    }

    @Test public void ignoresSpoofedShortenersAndUnsafeResponses() throws Exception {
        for (String input : new String[]{"https://t.co.example.org/link", "https://t.co:444/link",
                "https://t.co/", "https://t.co/x/y", "https://user@t.co/test", "https://example.org/?t.co/abc"})
            assertFalse(BrowserShortLink.matches(BrowserPolicy.parse(input)));
        for (String url : new String[]{"https://t.co/loop", "https://doubleclick.net/ad",
                "https://user@example.org/", "javascript:void(0)", "intent://app", "/relative"}) {
            assertNull(shortDestination(302, url));
            assertNull(shortDestination(200, "<meta http-equiv='refresh' content='0;URL=" + url + "'>"));
        }
        assertNull(shortDestination(200, "<a href='https://example.org/'>Continue</a>"));
        assertNull(shortDestination(403, "https://example.org/"));
    }

    @Test public void distinguishesInteractiveShortLinksFromMissingOrBlockedLinks() throws Exception {
        assertEquals(BrowserShortLink.Outcome.VERIFY,
                shortResult(403, "Just a moment", true).outcome);
        assertEquals(BrowserShortLink.Outcome.VERIFY,
                shortResult(200, "<meta http-equiv='refresh' content='0;URL=https://example.org/'>", true).outcome);
        assertEquals(BrowserShortLink.Outcome.WEBVIEW, shortResult(403, "", false).outcome);
        assertEquals(BrowserShortLink.Outcome.WEBVIEW, shortResult(200, "<script></script>", false).outcome);
        for (int status : new int[]{404, 410})
            assertEquals(BrowserShortLink.Outcome.MISSING, shortResult(status, "", false).outcome);
        for (String url : new String[]{"https://doubleclick.net/", "javascript:alert(1)", "https://t.co/loop"})
            assertEquals(BrowserShortLink.Outcome.BLOCKED, shortResult(302, url, false).outcome);
    }

    @Test public void normalizesAddressesAndSearches() {
        assertEquals("https://example.org/watch", BrowserPolicy.address(" example.org/watch ").toString());
        assertEquals("http://localhost:8090/", BrowserPolicy.address("http://localhost:8090").toString());
        assertEquals("https://example.org:8080/", BrowserPolicy.address("example.org:8080").toString());
        HttpUrl query = BrowserPolicy.address("musik & film + game");
        assertEquals("www.google.com", query.host());
        assertEquals("musik & film + game", query.queryParameter("q"));
    }

    @Test public void rejectsExternalSchemesAndCredentials() {
        for (String input : new String[]{"", "intent://app", "javascript:alert(1)",
                "file:///data", "content://media", "data:text/html,x", "ftp://example.org",
                "https://user@example.org/", "https://example.org\\@second.org/"}) {
            assertNull(input, BrowserPolicy.address(input));
        }
    }

    @Test public void blocksHostAndSubdomainIncludingCaseAndRootDot() {
        for (String url : new String[]{"https://DOUBLECLICK.net/", "https://cdn.popads.net./",
                "https://x.y.googlesyndication.com/a", "https://ads2.example.org/video",
                "https://example.org/ads/banner.png", "https://example.org/player/VAST.xml"}) {
            assertFalse(url, BrowserPolicy.allowed(BrowserPolicy.parse(url)));
        }
    }

    @Test public void allowsLookalikesMediaAndQueryStrings() {
        for (String url : new String[]{"https://notdoubleclick.net/", "https://popads.net.example.org/",
                "https://www.google.com/search?q=doubleclick.net", "https://example.org/downloads/playlist.m3u8",
                "https://example.org/videos/movie.mp4?next=/ads/banner", "https://example.org/adventures"}) {
            assertTrue(url, BrowserPolicy.allowed(BrowserPolicy.parse(url)));
        }
    }

    @Test public void bundledFilterBlocksExactHostsNotTheirNeighbors() {
        assertFalse(BrowserPolicy.filterScript().isEmpty());
        for (String host : new String[]{"api4.1mobile.com", "iad.g.163.com", "ANALYTICS.163.com."}) {
            assertFalse(host, BrowserPolicy.allowed(BrowserPolicy.parse("https://" + host + "/")));
        }
        for (String host : new String[]{"163.com", "localhost", "api4.1mobile.com.example.org",
                "example.org", "cdn.1mobile.com", "youtube.com", "github.com"}) {
            assertTrue(host, BrowserPolicy.allowed(BrowserPolicy.parse("https://" + host + "/")));
        }
    }

    @Test public void filtersAdOverlaysAndEncodedPathsWithoutBlockingContent() {
        for (String path : new String[]{"/script/pop-under.js", "/iklan/frame", "/%61ds/banner",
                "/assets/adOverlay.js", "/img/banner_ads.png", "/media/ad-popup.html"}) {
            assertFalse(path, BrowserPolicy.allowed(BrowserPolicy.parse("https://example.org" + path)));
        }
        assertFalse(BrowserPolicy.allowed(BrowserPolicy.parse("https://cdn.highperformanceformat.com/a.js")));
        for (String path : new String[]{"/popup/login", "/popular", "/content/iklanisasi",
                "/search?q=/iklan/banner", "/media/player.js", "/file%20video.mp4", "/embed/123"}) {
            assertTrue(path, BrowserPolicy.allowed(BrowserPolicy.parse("https://example.org" + path)));
        }
    }

    @Test public void mainPageStaysOnChosenHostEvenForUnknownAdDomains() {
        HttpUrl site = BrowserPolicy.parse("https://video.example.org/watch");
        for (String url : new String[]{"https://video.example.org/next", "https://www.video.example.org/"}) {
            assertEquals(ALLOW, BrowserPolicy.navigation(site, BrowserPolicy.parse(url), true, "GET"));
        }
        for (String url : new String[]{"https://promo.example.org/", "https://video.example.org.other.test/",
                "https://another.test/?from=video.example.org", "https://video.example.org:8081/",
                "http://video.example.org/", "https://login.example.org/"}) {
            HttpUrl target = BrowserPolicy.parse(url);
            assertEquals(url, ASK, BrowserPolicy.navigation(site, target, true, "GET"));
            assertEquals(url, BLOCK, BrowserPolicy.navigation(site, target, true, "POST"));
            assertEquals(url, ALLOW, BrowserPolicy.navigation(site, target, false, "GET"));
        }
    }

    @Test public void explicitChoiceMovesLockAndInternalFormsAndSecureUpgradesWork() {
        HttpUrl first = BrowserPolicy.parse("http://example.org/");
        HttpUrl secure = BrowserPolicy.parse("https://www.example.org/home");
        HttpUrl chosen = BrowserPolicy.parse("https://other.test/article");
        assertEquals(ALLOW, BrowserPolicy.navigation(first, secure, true, "GET"));
        assertEquals(ALLOW, BrowserPolicy.navigation(secure, secure, true, "POST"));
        assertEquals(ASK, BrowserPolicy.navigation(secure, chosen, true, "GET"));
        assertEquals(ALLOW, BrowserPolicy.navigation(chosen, chosen, true, "GET"));
        assertEquals(ASK, BrowserPolicy.navigation(chosen, secure, true, "GET"));
        assertEquals(BLOCK, BrowserPolicy.navigation(null, chosen, true, "GET"));
    }

    @Test public void adsAndExternalAppsNeverOfferToLeave() {
        HttpUrl site = BrowserPolicy.parse("https://video.example.org/");
        for (String url : new String[]{"https://cdn.doubleclick.net/", "https://video.example.org/ad/banner",
                "intent://player", "javascript:alert(1)", "market://details", "https://user@other.test/"}) {
            for (boolean main : new boolean[]{true, false}) {
                assertEquals(url, BLOCK, BrowserPolicy.navigation(site, BrowserPolicy.parse(url), main, "GET"));
            }
        }
    }

    @Test public void approvedMoveIgnoresLateEventsFromOldPageUntilDestinationAppears() {
        BrowserNavigation nav = new BrowserNavigation();
        HttpUrl source = BrowserPolicy.parse("https://video.example.org/watch");
        HttpUrl next = BrowserPolicy.parse("https://read.example.net/story");
        HttpUrl landing = BrowserPolicy.parse("https://read.example.net/story/42");
        nav.begin(source, false);
        assertTrue(nav.commit(source));
        assertEquals(ASK, nav.decide(next, true, "GET"));
        nav.begin(next, false);
        assertTrue(nav.useWebViewNetwork());
        assertFalse(nav.commit(source));
        assertSame(source, nav.visible());
        assertSame(next, nav.loading());
        assertEquals(ALLOW, nav.decide(next, true, "GET"));
        assertEquals(ASK, nav.decide(BrowserPolicy.parse("https://other.test/"), true, "GET"));
        assertTrue(nav.commit(landing));
        assertNull(nav.loading());
        assertSame(landing, nav.visible());
        assertFalse(nav.useWebViewNetwork());
        assertFalse(nav.commit(source));
    }

    @Test public void cancelTimeoutAndRetryKeepTheLastVisiblePage() {
        BrowserNavigation nav = new BrowserNavigation();
        HttpUrl source = BrowserPolicy.parse("https://video.example.org/watch");
        HttpUrl next = BrowserPolicy.parse("https://read.example.net/article");
        nav.begin(source, false);
        assertFalse(nav.useWebViewNetwork());
        nav.commit(source);
        nav.begin(next, false);
        nav.cancel();
        assertSame(source, nav.visible());
        assertNull(nav.loading());
        assertTrue(nav.accepts(source));
        assertFalse(nav.commit(next));
        nav.begin(next, true);
        assertTrue(nav.useWebViewNetwork());
        assertTrue(nav.commit(next));
        nav.clear();
        assertNull(nav.visible());
        assertFalse(nav.commit(next));
    }

    @Test public void previewShowsDestinationPathWithoutQueryOrFragment() {
        HttpUrl target = BrowserPolicy.parse("https://example.net:8443/w/42?ref=home#view");
        assertEquals("https://example.net:8443/w/42", BrowserNavigation.preview(target));
        assertEquals("home", target.queryParameter("ref"));
        assertThrows(IllegalArgumentException.class, () ->
                new BrowserNavigation().begin(BrowserPolicy.parse("https://doubleclick.net/"), false));
    }

    @Test public void dnsCachesSuccessAndRetriesAfterFailure() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        Net.CachingDns dns = new Net.CachingDns(host -> {
            if (calls.incrementAndGet() == 1) throw new UnknownHostException(host);
            return Collections.singletonList(InetAddress.getLoopbackAddress());
        });
        assertThrows(UnknownHostException.class, () -> dns.lookup("example.org"));
        assertEquals(dns.lookup("example.org"), dns.lookup("example.org"));
        assertEquals(2, calls.get());
        dns.lookup("example.com");
        assertEquals(3, calls.get());
    }

    @Test public void isolatedClientDoesNotFollowOrStoreCookies() throws Exception {
        okhttp3.OkHttpClient client = Net.browserClient();
        assertFalse(client.followRedirects());
        assertFalse(client.followSslRedirects());
        assertSame(okhttp3.CookieJar.NO_COOKIES, client.cookieJar());
        assertNotSame(Net.client().connectionPool(), client.connectionPool());
        assertSame(Net.client().dns(), client.dns());
        assertEquals("8.8.8.8", Net.BOOTSTRAP[0]);
        assertEquals("https://dns.google/dns-query", Net.DOH_URL);
    }
}
