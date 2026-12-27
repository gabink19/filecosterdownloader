package com.example.fcdownloader;

import com.sun.net.httpserver.HttpServer;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.Cache;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import static org.junit.Assert.*;

public class BrowserCacheTest {
    @Rule public final TemporaryFolder root = new TemporaryFolder();
    private final AtomicInteger hits = new AtomicInteger();
    private HttpServer server;
    private OkHttpClient client;
    private Cache first, second;
    private String base;

    @Before public void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String policy = "public, max-age=300";
            if (path.equals("/private")) policy = "private, max-age=300";
            if (path.equals("/no-store")) policy += ", no-store";
            if (path.equals("/expired")) policy = "public, max-age=0";
            if (path.equals("/challenge")) exchange.getResponseHeaders().set("cf-mitigated", "challenge");
            if (path.equals("/session")) exchange.getResponseHeaders().set("Set-Cookie", "test=1");
            exchange.getResponseHeaders().set("Cache-Control", policy);
            exchange.getResponseHeaders().set("Content-Type", path.equals("/video") ? "video/mp4" : "text/html; charset=utf-8");
            byte[] body = Integer.toString(hits.incrementAndGet()).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (java.io.OutputStream out = exchange.getResponseBody()) { out.write(body); }
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        first = BrowserCache.store(root.getRoot(), "browser");
        second = BrowserCache.store(root.getRoot(), "d_browser");
        client = BrowserCache.attach(new OkHttpClient(), first);
    }

    @After public void stop() throws Exception {
        server.stop(0);
        first.close();
        second.close();
        client.connectionPool().evictAll();
    }

    private String get(OkHttpClient network, String path, String header) throws Exception {
        Request.Builder request = new Request.Builder().url(base + path);
        if (header != null) request.header(header, "test");
        try (Response response = network.newCall(request.build()).execute()) {
            assertEquals(200, response.code());
            return response.body().string();
        }
    }

    @Test public void reusesOnlyFreshPublicHtmlWithinOneProfileAndEvicts() throws Exception {
        assertSame(first, BrowserCache.store(root.getRoot(), "browser"));
        assertEquals("1", get(client, "/", null));
        assertEquals("1", get(BrowserCache.attach(new OkHttpClient(), first), "/", null));
        assertEquals("2", get(BrowserCache.attach(new OkHttpClient(), second), "/", null));
        assertEquals("1", get(client, "/", null));
        first.evictAll();
        assertEquals("3", get(client, "/", null));
    }

    @Test public void bypassesSensitiveRequestsEvenAfterAnonymousHit() throws Exception {
        String saved = get(client, "/", null);
        for (String header : new String[]{"Authorization", "Cookie", "Range"}) {
            String result = get(client, "/", header);
            assertNotEquals(saved, result);
            assertNotEquals(result, get(client, "/", header));
            assertEquals(saved, get(client, "/", null));
        }
    }

    @Test public void ignoresQueriesCookiesPrivateExpiredAndMediaResponses() throws Exception {
        for (String path : new String[]{"/?q=1", "/session", "/private", "/expired", "/no-store", "/video", "/challenge"})
            assertNotEquals(path, get(client, path, null), get(client, path, null));
    }
}
