package com.example.fcdownloader;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.TextView;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** Uji sentuhan di emulator kosong. Halaman lokal disediakan oleh tests/browser-pages.py. */
public final class BrowserSmokeRunner extends Instrumentation {
    private static final String LANDING = "http://localhost:18762/landing";
    private MainActivity app;
    private String stage = "startup";
    private String detail = "";
    private int round;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            Context context = getTargetContext();
            context.getSharedPreferences("fc", Context.MODE_PRIVATE).edit()
                    .putBoolean("pinAsked", true).putBoolean("autoupd", false).commit();
            app = (MainActivity) startActivitySync(new Intent(context, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            await("activity focus", () -> app.hasWindowFocus());
            tap(app.navBar, .7f, .5f);
            await("browser visible", () -> app.browser != null && app.browser.isShown());
            await("WebView profile", () -> find(app.browser, WebView.class, null) != null);
            onUi(() -> {
                // Hanya APK pengujian yang mengganti jawaban t.co. WebView dan sentuhan tetap asli.
                app.browser.shortLinks = new OkHttpClient.Builder().addInterceptor(chain -> {
                    String path = chain.request().url().encodedPath();
                    Response.Builder reply = new Response.Builder().request(chain.request())
                            .protocol(Protocol.HTTP_1_1).message("test");
                    if (path.equals("/slow")) SystemClock.sleep(1400);
                    if (path.equals("/verify"))
                        return reply.code(403).header("cf-mitigated", "challenge")
                                .body(ResponseBody.create("", null)).build();
                    if (path.equals("/missing"))
                        return reply.code(404).body(ResponseBody.create("", null)).build();
                    if (path.equals("/html"))
                        return reply.code(200).body(ResponseBody.create(
                                "<noscript><META http-equiv='refresh' content='0;URL=" + LANDING
                                + "'></noscript>", null)).build();
                    return reply.code(301).header("Location", LANDING)
                            .body(ResponseBody.create("", null)).build();
                }).build();
                find(app.browser, EditText.class, null).setText("http://127.0.0.1:18761/start");
                return true;
            });
            tapLabel("Buka");
            waitPage("source");
            for (int i = 0; i < 3; ++i) {
                round = i + 1;
                if (i == 1) {
                    shortAnchor("slow");
                    tapControl("A");
                    tapLabel("Batal");
                    SystemClock.sleep(1500);
                    if (onUi(() -> find(app.browser, TextView.class, "Pindah") != null))
                        throw new AssertionError("late redirect");
                    shortAnchor("direct");
                }
                if (i == 2) shortAnchor("html");
                tapControl("A");
                if (i > 0) await("preview real host", () ->
                        find(app.browser, TextView.class, LANDING) != null
                        && "source".equals(find(app.browser, WebView.class, null).getTitle()));
                tapLabel("Pindah");
                waitPage("destination");
                tapControl("BUTTON");
                await("Play click", () -> "clicked".equals(find(app.browser, WebView.class, null).getTitle()));
                tap(app.navBar, .1f, .5f);
                await("Unduh", () -> app.currentPage == MainActivity.PAGE_HOME);
                tap(app.navBar, .7f, .5f);
                await("Browser", () -> app.currentPage == MainActivity.PAGE_BROWSER);
                tapLabel("←");
                waitPage("source");
            }
            onUi(() -> {
                find(app.browser, EditText.class, null).setText("https://t.co/missing");
                return true;
            });
            tapLabel("Buka");
            await("missing link", () -> find(app.browser, TextView.class, "Tautan t.co tidak ditemukan") != null);
            tapLabel("Tutup");
            shortAnchor("verify");
            tapControl("A");
            await("challenge offered", () -> find(app.browser, TextView.class, "Verifikasi Cloudflare di t.co") != null
                    && find(app.browser, TextView.class, "Lanjut") != null);
            checkInteractiveRedirect();
            checkBookmarks();
            result.putString("stream", "PASS_BROWSER_SWITCH: 3 round trips, t.co, touch, tabs, back, bookmarks, cache and session");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable e) {
            String failure = stage;
            try { detail += " after=" + inspect(); } catch (Throwable ignored) {}
            result.putString("stream", "FAIL_BROWSER_SWITCH: round=" + round + " " + failure + " "
                    + e.getClass().getSimpleName() + " " + detail);
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private void checkInteractiveRedirect() throws Exception {
        // Sajikan halaman interaktif lokal di URL pengujian tanpa menghubungi t.co.
        WebView current = web();
        WebViewClient original = onUi(current::getWebViewClient);
        onUi(() -> {
            current.setWebViewClient(new WebViewClient() {
                @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                    if (!"https://t.co/verify".equals(request.getUrl().toString())) return Net.blocked();
                    WebResourceResponse blocked = original.shouldInterceptRequest(view, request);
                    if (blocked != null) return blocked;
                    String html = "<!doctype html><meta name='viewport' content='width=device-width'>"
                            + "<title>verify</title><button style='width:100%;height:40vh' "
                            + "onclick=\"location.replace('" + LANDING + "')\">Continue</button>";
                    return new WebResourceResponse("text/html", "utf-8",
                            new ByteArrayInputStream(html.getBytes(StandardCharsets.UTF_8)));
                }

                @Override public void onPageCommitVisible(WebView view, String url) {
                    original.onPageCommitVisible(view, url);
                }

                @Override public void onPageFinished(WebView view, String url) {
                    original.onPageFinished(view, url);
                }
            });
            return true;
        });
        tapLabel("Lanjut");
        waitPage("verify");
        onUi(() -> { current.setWebViewClient(original); return true; });
        tapControl("BUTTON");
        await("confirm after verification", () -> find(app.browser, TextView.class, LANDING) != null
                && "verify".equals(current.getTitle()));
        tapLabel("Pindah");
        waitPage("destination");
    }

    private void checkBookmarks() throws Exception {
        String page = "http://127.0.0.1:18762/destination";
        onUi(() -> {
            find(app.browser, EditText.class, null).setText(page);
            return true;
        });
        tapLabel("Buka");
        waitPage("destination");
        await("bookmark ready", () -> {
            TextView star = find(app.browser, TextView.class, "☆");
            return star != null && star.isEnabled();
        });
        tapLabel("Bersihkan iklan");
        tapLabel("☆");
        tapLabel("⋮");
        tapDialog("Bookmark");
        await("saved title", () -> find(app.browser, TextView.class, "destination") != null);
        tapLabel("Edit");
        await("edit dialog", () -> dialogView(EditText.class, null) != null);
        onUi(() -> {
            dialogView(EditText.class, null).setText("Video favorit");
            return true;
        });
        tapDialog("Simpan");
        await("renamed", () -> find(app.browser, TextView.class, "Video favorit") != null);
        onUi(() -> {
            BrowserBookmarks list = find(app.browser, BrowserBookmarks.class, null);
            find(list, EditText.class, null).setText("tidak cocok");
            return true;
        });
        await("empty search", () -> find(app.browser, TextView.class, "Bookmark tidak ditemukan") != null);
        onUi(() -> {
            BrowserBookmarks list = find(app.browser, BrowserBookmarks.class, null);
            find(list, EditText.class, null).setText("FAVORIT");
            return true;
        });
        tapLabel("Video favorit");
        waitPage("destination");
        await("saved star", () -> find(app.browser, TextView.class, "★") != null);
        tapLabel("⋮");
        tapDialog("Hapus cache");
        tapDialog("Hapus");
        await("after cache clear", () -> app.hasWindowFocus()
                && find(app.browser, TextView.class, "★") != null);
        WebView before = web();
        tapLabel("⋮");
        tapDialog("Hapus sesi");
        tapDialog("Hapus");
        await("new session", () -> {
            WebView now = find(app.browser, WebView.class, null);
            return now != null && now != before && !now.isShown();
        });
        onUi(() -> {
            app.showPage(MainActivity.PAGE_HOME);
            app.closeBrowser();
            app.showPage(MainActivity.PAGE_BROWSER);
            return true;
        });
        tapLabel("Video favorit");
        waitPage("destination");
        tapLabel("★");
        tapDialog("Hapus");
        tapDialog("Hapus");
        await("removed", () -> app.hasWindowFocus() && find(app.browser, TextView.class, "☆") != null);
    }

    private <T extends View> T dialogView(Class<T> type, String label) {
        for (View root : WindowInspector.getGlobalWindowViews()) {
            if (root == app.getWindow().getDecorView() || !root.hasWindowFocus()) continue;
            T item = find(root, type, label);
            if (item != null) return item;
        }
        return null;
    }

    private void tapDialog(String text) throws Exception {
        await("dialog " + text, () -> dialogView(TextView.class, text) != null);
        SystemClock.sleep(300);
        tap(onUi(() -> dialogView(TextView.class, text)), .5f, .5f);
    }

    private <T> T onUi(Supplier<T> read) throws Exception {
        CompletableFuture<T> result = new CompletableFuture<>();
        app.runOnUiThread(() -> {
            try { result.complete(read.get()); }
            catch (Throwable t) { result.completeExceptionally(t); }
        });
        return result.get(5, TimeUnit.SECONDS);
    }

    private void await(String step, Supplier<Boolean> predicate) throws Exception {
        stage = step;
        long end = SystemClock.uptimeMillis() + 18000;
        while (SystemClock.uptimeMillis() < end) {
            if (onUi(predicate)) return;
            SystemClock.sleep(100);
        }
        throw new AssertionError(step);
    }

    private WebView web() throws Exception {
        return onUi(() -> find(app.browser, WebView.class, null));
    }

    // Ukur kesiapan gambar dan elemen secara terpisah dari judul halaman.
    // Diagnostik hanya berupa geometri dan penghitung dari server loopback pengujian.
    private String inspect() throws Exception {
        CompletableFuture<String> result = new CompletableFuture<>();
        WebView current = web();
        onUi(() -> {
            current.evaluateJavascript("JSON.stringify([document.readyState,innerWidth,innerHeight,"
                    + "document.elementFromPoint(innerWidth*.5,innerHeight*.18)?.tagName,"
                    + "window.testDown||0,window.testClick||0,document.title==='clicked',scrollY])",
                    result::complete);
            return true;
        });
        return result.get(5, TimeUnit.SECONDS);
    }

    private void shortAnchor(String slug) throws Exception {
        stage = "prepare t.co " + slug;
        CompletableFuture<String> ready = new CompletableFuture<>();
        WebView current = web();
        onUi(() -> {
            current.evaluateJavascript("document.querySelector('a').href='https://t.co/" + slug + "'",
                    ready::complete);
            return true;
        });
        ready.get(5, TimeUnit.SECONDS);
    }

    private void tapControl(String tag) throws Exception {
        stage = "draw " + tag;
        WebView current = web();
        CompletableFuture<Boolean> visible = new CompletableFuture<>();
        onUi(() -> {
            current.postVisualStateCallback(1, new WebView.VisualStateCallback() {
                @Override public void onComplete(long id) { visible.complete(true); }
            });
            return true;
        });
        visible.get(6, TimeUnit.SECONDS);
        detail = "before=" + inspect();
        if (!detail.contains(tag)) throw new AssertionError("unexpected hit target");
        stage = "tap " + tag;
        tap(current, .5f, .18f);
    }

    private void waitPage(String title) throws Exception {
        await("page " + title, () -> {
            WebView current = find(app.browser, WebView.class, null);
            return current != null && current.isShown() && title.equals(current.getTitle());
        });
        SystemClock.sleep(450);
    }

    private <T extends View> T find(View root, Class<T> type, String label) {
        if (type.isInstance(root) && (label == null || (root.isShown() && root instanceof TextView
                && label.contentEquals(((TextView) root).getText())))) return type.cast(root);
        if (root instanceof ViewGroup && !(root instanceof WebView)) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                T hit = find(group.getChildAt(i), type, label);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    private void tapLabel(String text) throws Exception {
        await(text, () -> find(app.browser, TextView.class, text) != null);
        SystemClock.sleep(200);
        tap(onUi(() -> find(app.browser, TextView.class, text)), .5f, .5f);
    }

    private void tap(View view, float x, float y) throws Exception {
        int[] p = onUi(() -> {
            int[] point = new int[2];
            view.getLocationOnScreen(point);
            point[0] += Math.round(view.getWidth() * x);
            point[1] += Math.round(view.getHeight() * y);
            return point;
        });
        long down = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, p[0], p[1], 0);
            e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            sendPointerSync(e);
            e.recycle();
            SystemClock.sleep(55);
        }
    }
}
