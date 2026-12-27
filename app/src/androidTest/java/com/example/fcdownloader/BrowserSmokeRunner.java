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
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.TextView;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** Uji sentuhan di emulator kosong. Halaman lokal disediakan oleh tests/browser-pages.py. */
public final class BrowserSmokeRunner extends Instrumentation {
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
                find(app.browser, EditText.class, null).setText("http://127.0.0.1:18761/start");
                return true;
            });
            tapLabel("Buka");
            waitPage("source");
            for (int i = 0; i < 3; ++i) {
                round = i + 1;
                tapControl("A");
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
            result.putString("stream", "PASS_BROWSER_SWITCH: 3 round trips, touch, tabs, back");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable e) {
            String failure = stage;
            try { detail += " after=" + inspect(); } catch (Throwable ignored) {}
            result.putString("stream", "FAIL_BROWSER_SWITCH: round=" + round + " " + failure + " "
                    + e.getClass().getSimpleName() + " " + detail);
            finish(Activity.RESULT_CANCELED, result);
        }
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
