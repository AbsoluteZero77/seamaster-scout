package com.matthew.seamasterscout;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Iterator;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public class SmpcWorker extends Worker {
    public SmpcWorker(@NonNull Context c, @NonNull WorkerParameters p) {
        super(c, p);
    }

    // Fetches pages in parallel (8 at a time) and hands each result back to the page.
    static class Http {
        final WebView w;
        final ExecutorService pool = Executors.newFixedThreadPool(5);
        final Handler main = new Handler(Looper.getMainLooper());
        volatile boolean dead = false;

        Http(WebView w) {
            this.w = w;
        }

        @JavascriptInterface
        public void fetch(final String u, final int id) {
            pool.execute(new Runnable() {
                @Override
                public void run() {
                    final String b = load(u, "");
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (!dead) {
                                w.evaluateJavascript("window.__nh(" + id + "," + JSONObject.quote(b) + ")", null);
                            }
                        }
                    });
                }
            });
        }

        @JavascriptInterface
        public void fetchRef(final String u, final String ref, final int id) {
            pool.execute(new Runnable() {
                @Override
                public void run() {
                    final String b = load(u, ref);
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (!dead) {
                                w.evaluateJavascript("window.__nh(" + id + "," + JSONObject.quote(b) + ")", null);
                            }
                        }
                    });
                }
            });
        }

        static String load(String u, String ref) {
            try {
                HttpURLConnection h = (HttpURLConnection) new URL(u).openConnection();
                h.setConnectTimeout(12000);
                h.setReadTimeout(20000);
                h.setInstanceFollowRedirects(true);
                h.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36");
                h.setRequestProperty("Accept-Language", "ja,en;q=0.8");
                boolean img = ref != null && ref.length() > 0;
                h.setRequestProperty("Accept", img ? "image/webp,image/*,*/*;q=0.8" : "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
                if (img) {
                    h.setRequestProperty("Referer", ref);
                }
                if (h.getResponseCode() >= 400) {
                    return "";
                }
                InputStream in = h.getInputStream();
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                byte[] b = new byte[8192];
                int n;
                while ((n = in.read(b)) > 0) {
                    o.write(b, 0, n);
                }
                in.close();
                return Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP);
            } catch (java.net.UnknownHostException e) {
                if (ref != null && ref.length() > 0) {
                    byte[] d = DohHttp.bytes(u, ref);
                    if (d != null) {
                        return Base64.encodeToString(d, Base64.NO_WRAP);
                    }
                }
                return "";
            } catch (Exception e) {
                return "";
            }
        }
    }

    static class Bridge {
        final Context c;
        final CountDownLatch done;

        Bridge(Context c, CountDownLatch done) {
            this.c = c;
            this.done = done;
        }

        @JavascriptInterface
        public void report(String json) {
            try {
                JSONObject o = new JSONObject(json);
                JSONObject multi = o.optJSONObject("multi");
                if (multi != null) {
                    Iterator<String> it = multi.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        JSONObject one = multi.optJSONObject(k);
                        if (one != null) {
                            WidgetCore.save(c, k, one.toString());
                        }
                    }
                }
            } catch (Exception e) {
                // ignore a bad report
            }
            WidgetCore.draw(c, false);
            done.countDown();
        }
    }

    @NonNull
    @Override
    public Result doWork() {
        final Context c = getApplicationContext();
        c.getSharedPreferences("smpc", 0).edit().putLong("lastRun", System.currentTimeMillis()).apply();
        String[] cats = WidgetCore.activeCats(c);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < cats.length; i++) {
            if (i > 0) {
                sb.append(",");
            }
            sb.append(cats[i]);
        }
        final String list = sb.toString();
        final CountDownLatch done = new CountDownLatch(1);
        final WebView[] holder = new WebView[1];
        final Http[] http = new Http[1];
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                WebView w = new WebView(c);
                holder[0] = w;
                http[0] = new Http(w);
                WebSettings s = w.getSettings();
                s.setJavaScriptEnabled(true);
                s.setDomStorageEnabled(true);
                s.setAllowFileAccess(true);
                w.addJavascriptInterface(http[0], "NativeHttp");
                w.addJavascriptInterface(new Bridge(c, done), "Android");
                w.loadUrl("file:///android_asset/public/index.html?widget=1&cats=" + list);
                w.onResume();
                w.resumeTimers();
            }
        });
        try {
            done.await(5, TimeUnit.MINUTES);
        } catch (InterruptedException e) {
            // fall through
        }
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                if (http[0] != null) {
                    http[0].dead = true;
                    http[0].pool.shutdownNow();
                }
                if (holder[0] != null) {
                    holder[0].destroy();
                }
            }
        });
        WidgetCore.schedule(c);
        WidgetCore.draw(c, false);
        boolean retry = false;
        for (int n = 0; n < cats.length; n++) {
            SharedPreferences sp = WidgetCore.sp(c, cats[n]);
            int ok = sp.getInt("ok", -1);
            if (ok == -1 || (ok == 0 && sp.getInt("failed", 0) * 4 > sp.getInt("sites", 0))) {
                retry = true;
            }
        }
        if (retry && getRunAttemptCount() < 2) {
            return Result.retry();
        }
        return Result.success();
    }
}
