package com.matthew.seamasterscout;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.net.Uri;
import android.util.Base64;
import android.os.Build;
import android.widget.RemoteViews;

import androidx.work.Constraints;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;

public class WidgetCore {
    static final String REFRESH = "com.matthew.seamasterscout.REFRESH";
    static final String DAILY = "com.matthew.seamasterscout.DAILY";
    static final String MODE = "com.matthew.seamasterscout.MODE";
    static final String MODEW = "com.matthew.seamasterscout.MODEW";
    static final String[] CATS = {"all", "pre", "post", "smpc", "wave", "aqua", "speed"};
    static final String[] LABELS = {"All Diver 300M", "Pre-ceramic", "Post-ceramic", "SMPc 41mm", "Wave dial 2018+", "Aqua Terra", "Speedmaster"};

    static String cat(Context c, int id) {
        SharedPreferences p = c.getSharedPreferences("smpc", 0);
        String x = p.getString("cat_" + id, "");
        if (idx(x) >= 0) {
            return x;
        }
        // A new widget starts on a choice the other widgets are not showing.
        ArrayList<String> used = new ArrayList<String>();
        int[] ids = AppWidgetManager.getInstance(c).getAppWidgetIds(new ComponentName(c, SmpcWidgetProvider.class));
        for (int o : ids) {
            if (o != id) {
                String y = p.getString("cat_" + o, "");
                if (idx(y) >= 0) {
                    used.add(y);
                }
            }
        }
        String pick = "all";
        for (String k : CATS) {
            if (!used.contains(k)) {
                pick = k;
                break;
            }
        }
        p.edit().putString("cat_" + id, pick).apply();
        return pick;
    }

    // The distinct choices currently on the home screen (the worker checks each one).
    static String[] activeCats(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        ArrayList<String> out = new ArrayList<String>();
        int[] ids = m.getAppWidgetIds(new ComponentName(c, SmpcWidgetProvider.class));
        for (int id : ids) {
            String x = cat(c, id);
            if (!out.contains(x)) {
                out.add(x);
            }
        }
        int[] wids = m.getAppWidgetIds(new ComponentName(c, WideWidgetProvider.class));
        for (int id : wids) {
            for (int h = 1; h <= 2; h++) {
                String x = catW(c, id, h);
                if (!out.contains(x)) {
                    out.add(x);
                }
            }
        }
        if (out.isEmpty()) {
            out.add("all");
        }
        return out.toArray(new String[0]);
    }

    // Start a check only if something has no result yet and one has not just run.
    static void runIfMissing(Context c) {
        long last = c.getSharedPreferences("smpc", 0).getLong("lastRun", 0);
        if (System.currentTimeMillis() - last < 180000) {
            return;
        }
        String[] cs = activeCats(c);
        for (int n = 0; n < cs.length; n++) {
            if (sp(c, cs[n]).getInt("ok", -1) == -1) {
                runNow(c);
                return;
            }
        }
    }

    static int idx(String cat) {
        for (int i = 0; i < CATS.length; i++) {
            if (CATS[i].equals(cat)) {
                return i;
            }
        }
        return -1;
    }

    static SharedPreferences sp(Context c, String cat) {
        return c.getSharedPreferences("smpc_" + cat, 0);
    }

    static void cycle(Context c, int id) {
        String next = CATS[(idx(cat(c, id)) + 1) % CATS.length];
        c.getSharedPreferences("smpc", 0).edit().putString("cat_" + id, next).apply();
        draw(c);
        runNow(c);
    }

    static int flags() {
        return PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
    }

    // Next 6:00 pm New Zealand time (daylight saving handled by the time zone).
    static void schedule(Context c) {
        Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("Pacific/Auckland"));
        cal.set(Calendar.HOUR_OF_DAY, 18);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        if (cal.getTimeInMillis() <= System.currentTimeMillis() + 60000) {
            cal.add(Calendar.DAY_OF_MONTH, 1);
        }
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        Intent in = new Intent(c, DailyReceiver.class);
        in.setAction(DAILY);
        PendingIntent pi = PendingIntent.getBroadcast(c, 7, in, flags());
        if (Build.VERSION.SDK_INT >= 23) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.getTimeInMillis(), pi);
        } else {
            am.set(AlarmManager.RTC_WAKEUP, cal.getTimeInMillis(), pi);
        }
    }

    static void runNow(Context c) {
        Constraints cons = new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build();
        OneTimeWorkRequest req = new OneTimeWorkRequest.Builder(SmpcWorker.class).setConstraints(cons).build();
        WorkManager.getInstance(c).enqueueUniqueWork("smpc-check", ExistingWorkPolicy.KEEP, req);
    }

    static final String UA = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36";

    // Downloads a photo: follows redirects (even http to https), sends a referer, shrinks big images.
    static String lastErr = "";

    static Bitmap loadBitmap(String u, String referer) {
        if (u.startsWith("//")) {
            u = "https:" + u;
        }
        if (u.startsWith("http://")) {
            u = "https://" + u.substring(7);
        }
        lastErr = "";
        Bitmap b = tryLoad(u, referer);
        if (b == null) {
            b = tryLoad(u, "");
        }
        if (b == null && lastErr.contains("Unknown")) {
            // the phone's own name lookup failed: ask a public one over HTTPS instead
            byte[] d = DohHttp.bytes(u, referer);
            if (d != null) {
                b = decodeBytes(d);
            }
        }
        if (b == null && lastErr.contains("Unknown")) {
            // the phone's connection blipped: wait and try once more
            try {
                Thread.sleep(2500);
            } catch (InterruptedException ie) {
                // ignore
            }
            b = tryLoad(u, referer);
        }
        return b;
    }

    static Bitmap decodeBytes(byte[] data) {
        BitmapFactory.Options op = new BitmapFactory.Options();
        op.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, op);
        int sample = 1;
        while (op.outWidth / sample > 800) {
            sample *= 2;
        }
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = sample;
        return BitmapFactory.decodeByteArray(data, 0, data.length, o2);
    }

    static Bitmap tryLoad(String u, String referer) {
        String cur = u;
        for (int hop = 0; hop < 5; hop++) {
            try {
                HttpURLConnection h = (HttpURLConnection) new URL(cur).openConnection();
                h.setInstanceFollowRedirects(false);
                h.setConnectTimeout(10000);
                h.setReadTimeout(15000);
                h.setRequestProperty("User-Agent", UA);
                h.setRequestProperty("Accept", "image/webp,image/*,*/*;q=0.8");
                if (referer != null && referer.length() > 0) {
                    h.setRequestProperty("Referer", referer);
                }
                int code = h.getResponseCode();
                if (code >= 300 && code < 400) {
                    String loc = h.getHeaderField("Location");
                    if (loc == null) {
                        return null;
                    }
                    cur = new URL(new URL(cur), loc).toString();
                    if (cur.startsWith("http://")) {
                        cur = "https://" + cur.substring(7);
                    }
                    continue;
                }
                if (code != 200) {
                    lastErr = "HTTP " + code;
                    return null;
                }
                InputStream in = h.getInputStream();
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                byte[] b = new byte[8192];
                int n;
                while ((n = in.read(b)) > 0) {
                    o.write(b, 0, n);
                    if (o.size() > 6000000) {
                        break;
                    }
                }
                in.close();
                byte[] data = o.toByteArray();
                BitmapFactory.Options op = new BitmapFactory.Options();
                op.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(data, 0, data.length, op);
                int sample = 1;
                while (op.outWidth / sample > 800) {
                    sample *= 2;
                }
                BitmapFactory.Options o2 = new BitmapFactory.Options();
                o2.inSampleSize = sample;
                Bitmap out = BitmapFactory.decodeByteArray(data, 0, data.length, o2);
                if (out == null) {
                    lastErr = "unreadable image";
                }
                return out;
            } catch (Exception e) {
                lastErr = e.getClass().getSimpleName();
                return null;
            }
        }
        return null;
    }

    static void save(Context c, String cat, String json) {
        try {
            JSONObject o = new JSONObject(json);
            SharedPreferences p = sp(c, cat);
            SharedPreferences.Editor e = p.edit();
            boolean healthy = o.optInt("sites") > 0 && o.optInt("failed") * 4 <= o.optInt("sites") && o.optInt("scanned") > 0;
            if (o.optInt("ok") != 1 && p.getInt("ok", -1) == 1 && !healthy) {
                // a bad run must never wipe a good result
                e.putLong("t", System.currentTimeMillis());
                e.apply();
                return;
            }
            e.putLong("t", System.currentTimeMillis());
            if (o.optInt("ok") == 1) {
                String url = o.optString("u");
                e.putInt("ok", 1);
                e.putLong("p", o.optLong("p"));
                e.putString("title", o.optString("t"));
                e.putString("url", url);
                e.putString("shop", o.optString("s"));
                e.putInt("n", o.optInt("n"));
                e.putString("err", "");
                ArrayList<String> cands = new ArrayList<String>();
                JSONArray arr = o.optJSONArray("imgs");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        cands.add(arr.optString(i));
                    }
                } else if (o.optString("img").length() > 0) {
                    cands.add(o.optString("img"));
                }
                File f = new File(c.getFilesDir(), "smpc_" + cat + ".png");
                String note = cands.isEmpty() ? o.optString("idbg", "no photo link") : "";
                boolean has = false;
                String photo = o.optString("photo", "");
                if (photo.length() > 0) {
                    try {
                        byte[] data = Base64.decode(photo, Base64.DEFAULT);
                        BitmapFactory.Options op = new BitmapFactory.Options();
                        op.inJustDecodeBounds = true;
                        BitmapFactory.decodeByteArray(data, 0, data.length, op);
                        int sample = 1;
                        while (op.outWidth / sample > 800) {
                            sample *= 2;
                        }
                        BitmapFactory.Options o2 = new BitmapFactory.Options();
                        o2.inSampleSize = sample;
                        Bitmap pb = BitmapFactory.decodeByteArray(data, 0, data.length, o2);
                        if (pb != null) {
                            float pr = Math.min(1f, 360f / Math.max(pb.getWidth(), pb.getHeight()));
                            Bitmap ps = Bitmap.createScaledBitmap(pb, Math.max(1, (int) (pb.getWidth() * pr)), Math.max(1, (int) (pb.getHeight() * pr)), true);
                            FileOutputStream pfo = new FileOutputStream(f);
                            ps.compress(Bitmap.CompressFormat.PNG, 90, pfo);
                            pfo.close();
                            has = true;
                        }
                    } catch (Exception ex) {
                        note = "bad photo data";
                    }
                }
                for (String u : cands) {
                    if (has) {
                        break;
                    }
                    if (u == null || u.length() == 0) {
                        continue;
                    }
                    Bitmap b = loadBitmap(u, url);
                    if (b == null) {
                        note = lastErr;
                        continue;
                    }
                    try {
                        float r = Math.min(1f, 360f / Math.max(b.getWidth(), b.getHeight()));
                        Bitmap s = Bitmap.createScaledBitmap(b, Math.max(1, (int) (b.getWidth() * r)), Math.max(1, (int) (b.getHeight() * r)), true);
                        FileOutputStream fo = new FileOutputStream(f);
                        s.compress(Bitmap.CompressFormat.PNG, 90, fo);
                        fo.close();
                        has = true;
                        break;
                    } catch (Exception ex) {
                        has = false;
                    }
                }
                if (!has && !cands.isEmpty()) {
                    note = o.optString("idbg", "") + " " + lastErr;
                }
                // Keep the photo we already have if this is still the same listing.
                if (!has && f.exists() && url.equals(p.getString("imgFor", ""))) {
                    has = true;
                }
                if (has) {
                    e.putString("imgFor", url);
                } else {
                    if (f.exists()) {
                        f.delete();
                    }
                    e.putString("imgFor", "");
                }
                e.putBoolean("img", has);
                e.putString("imgNote", has ? "" : note);
            } else {
                e.putInt("ok", 0);
                e.putString("err", o.optString("err"));
            }
            e.putInt("scanned", o.optInt("scanned"));
            e.putInt("sites", o.optInt("sites"));
            e.putInt("failed", o.optInt("failed"));
            e.putString("why", o.optString("why"));
            e.apply();
        } catch (Exception ex) {
            // keep the last good result
        }
    }

    static String clip(String t, int n) {
        return t.length() > n ? t.substring(0, n - 1) + "\u2026" : t;
    }

    // One rounded 2x2 card in the same style as the app: photo, price pill, shop badge.
    static Bitmap card(Bitmap photo, String price, String shop, String l1, String l2) {
        int S = 360;
        Bitmap out = Bitmap.createBitmap(S, S, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Path rr = new Path();
        rr.addRoundRect(new RectF(0, 0, S, S), 40, 40, Path.Direction.CW);
        cv.clipPath(rr);
        p.setShader(new LinearGradient(0, 0, S, S, 0xFF071F36, 0xFF1DB0C6, Shader.TileMode.CLAMP));
        cv.drawRect(0, 0, S, S, p);
        p.setShader(null);
        Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        if (photo != null) {
            float sc = Math.max((float) S / photo.getWidth(), (float) S / photo.getHeight());
            Matrix m = new Matrix();
            m.postScale(sc, sc);
            m.postTranslate((S - photo.getWidth() * sc) / 2f, (S - photo.getHeight() * sc) / 2f);
            cv.drawBitmap(photo, m, p);
            p.setShader(new LinearGradient(0, S * 0.55f, 0, S, 0x00000000, 0xB0000000, Shader.TileMode.CLAMP));
            cv.drawRect(0, S * 0.55f, S, S, p);
            p.setShader(null);
            String sh = clip(shop, 18);
            t.setTextSize(27);
            t.setColor(Color.WHITE);
            t.setShadowLayer(5, 0, 2, 0xCC000000);
            cv.drawText(sh, S - 22 - t.measureText(sh), S - 92, t);
            t.setShadowLayer(0, 0, 0, 0);
            t.setTextSize(42);
            t.setColor(Color.WHITE);
            float w = t.measureText(price) + 38;
            RectF pr = new RectF(S - w - 14, S - 78, S - 14, S - 18);
            p.setShader(new LinearGradient(0, pr.top, 0, pr.bottom, 0xFF2A8AC0, 0xFF0B3F64, Shader.TileMode.CLAMP));
            cv.drawRoundRect(pr, 30, 30, p);
            p.setShader(null);
            cv.drawText(price, pr.left + 19, pr.top + 43, t);
        } else {
            if (price != null) {
                t.setTextSize(50);
                t.setColor(Color.WHITE);
                cv.drawText(price, 24, 190, t);
                t.setTextSize(24);
                t.setColor(0xFFBFE3F2);
                cv.drawText(clip(shop, 22), 24, 230, t);
                if (l2 != null && l2.length() > 0) {
                    t.setTextSize(18);
                    String nt = "no photo: " + l2;
                    cv.drawText(clip(nt, 32), 24, 262, t);
                    if (nt.length() > 32) {
                        cv.drawText(clip(nt.substring(32), 32), 24, 286, t);
                    }
                }
            } else {
                t.setTextSize(32);
                t.setColor(Color.WHITE);
                cv.drawText(l1, 24, 150, t);
                t.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
                t.setTextSize(21);
                t.setColor(0xFFBFE3F2);
                cv.drawText(clip(l2, 30), 24, 196, t);
            }
        }
        return out;
    }

    static String sig(Context c, String cat) {
        SharedPreferences sp = sp(c, cat);
        File f = new File(c.getFilesDir(), "smpc_" + cat + ".png");
        return cat + "|" + sp.getInt("ok", -1) + "|" + sp.getLong("p", 0) + "|" + sp.getString("url", "") + "|" + sp.getBoolean("img", false) + "|" + (f.exists() ? f.lastModified() : 0) + "|" + sp.getString("err", "") + "|" + sp.getInt("scanned", 0) + "|" + sp.getString("imgNote", "");
    }

    static Bitmap cardFor(Context c, String cat) {
        SharedPreferences sp = sp(c, cat);
        if (sp.getInt("ok", -1) == 1) {
            Bitmap photo = null;
            File f = new File(c.getFilesDir(), "smpc_" + cat + ".png");
            if (sp.getBoolean("img", false) && f.exists()) {
                photo = BitmapFactory.decodeFile(f.getAbsolutePath());
            }
            String price = "\u00a5" + NumberFormat.getInstance(Locale.US).format(sp.getLong("p", 0));
            return card(photo, price, sp.getString("shop", ""), "", photo == null ? sp.getString("imgNote", "") : "");
        }
        if (sp.getInt("ok", -1) == 0) {
            String err = sp.getString("err", "");
            String l2 = err.length() > 0 ? err : sp.getInt("scanned", 0) + " listings, " + (sp.getInt("sites", 0) - sp.getInt("failed", 0)) + "/" + sp.getInt("sites", 0) + " sites";
            return card(null, null, "", "None found", l2);
        }
        return card(null, null, "", LABELS[idx(cat)], "Checking\u2026 tap \u21bb to retry");
    }

    static Intent openFor(Context c, String cat) {
        SharedPreferences sp = sp(c, cat);
        Intent open;
        if (sp.getInt("ok", -1) == 1) {
            open = new Intent(Intent.ACTION_VIEW, Uri.parse(sp.getString("url", "https://www.google.com")));
        } else {
            open = c.getPackageManager().getLaunchIntentForPackage(c.getPackageName());
        }
        if (open != null) {
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        return open;
    }

    // force = true when the phone asks for a fresh draw; false = only if something changed.
    static void draw(Context c) {
        draw(c, true);
    }

    static void draw(Context c, boolean force) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        int[] ids = m.getAppWidgetIds(new ComponentName(c, SmpcWidgetProvider.class));
        for (int id : ids) {
            drawOne(c, m, id, force);
        }
        int[] wids = m.getAppWidgetIds(new ComponentName(c, WideWidgetProvider.class));
        for (int id : wids) {
            drawWide(c, m, id, force);
        }
    }

    static void drawOne(Context c, AppWidgetManager m, int id, boolean force) {
        try {
            String cat = cat(c, id);
            String sg = sig(c, cat);
            SharedPreferences gp = c.getSharedPreferences("smpc", 0);
            if (!force && sg.equals(gp.getString("sig_" + id, ""))) {
                return;
            }
            RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.smpc_widget);
            v.setImageViewBitmap(R.id.w_card, cardFor(c, cat));
            v.setTextViewText(R.id.w_mode, LABELS[idx(cat)] + " \u25be");
            Intent md = new Intent(c, SmpcWidgetProvider.class);
            md.setAction(MODE);
            md.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id);
            v.setOnClickPendingIntent(R.id.w_mode, PendingIntent.getBroadcast(c, id * 10 + 3, md, flags()));
            Intent open = openFor(c, cat);
            if (open != null) {
                v.setOnClickPendingIntent(R.id.w_root, PendingIntent.getActivity(c, id * 10 + 1, open, flags()));
            }
            Intent rf = new Intent(c, SmpcWidgetProvider.class);
            rf.setAction(REFRESH);
            v.setOnClickPendingIntent(R.id.w_refresh, PendingIntent.getBroadcast(c, id * 10 + 2, rf, flags()));
            m.updateAppWidget(id, v);
            gp.edit().putString("sig_" + id, sg).apply();
        } catch (Exception e) {
            // never let a drawing problem break the widget
        }
    }

    // ---- the wide 4x2 widget: two choices side by side ----
    static String catW(Context c, int id, int half) {
        SharedPreferences p = c.getSharedPreferences("smpc", 0);
        String x = p.getString("wcat_" + id + "_" + half, "");
        if (idx(x) >= 0) {
            return x;
        }
        String d = half == 1 ? "pre" : "post";
        p.edit().putString("wcat_" + id + "_" + half, d).apply();
        return d;
    }

    static void cycleW(Context c, int id, int half) {
        String next = CATS[(idx(catW(c, id, half)) + 1) % CATS.length];
        c.getSharedPreferences("smpc", 0).edit().putString("wcat_" + id + "_" + half, next).apply();
        draw(c, true);
        runNow(c);
    }

    static void wideClicks(Context c, RemoteViews v, int id, int half, String cat) {
        int modeId = half == 1 ? R.id.ww_mode1 : R.id.ww_mode2;
        int cardId = half == 1 ? R.id.ww_card1 : R.id.ww_card2;
        int refId = half == 1 ? R.id.ww_ref1 : R.id.ww_ref2;
        int off = half == 1 ? 4 : 5;
        Intent md = new Intent(c, WideWidgetProvider.class);
        md.setAction(MODEW);
        md.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id);
        md.putExtra("half", half);
        v.setOnClickPendingIntent(modeId, PendingIntent.getBroadcast(c, id * 10 + off, md, flags()));
        Intent open = openFor(c, cat);
        if (open != null) {
            v.setOnClickPendingIntent(cardId, PendingIntent.getActivity(c, id * 10 + off + 2, open, flags()));
        }
        Intent rf = new Intent(c, WideWidgetProvider.class);
        rf.setAction(REFRESH);
        v.setOnClickPendingIntent(refId, PendingIntent.getBroadcast(c, id * 10 + off + 4, rf, flags()));
    }

    static void drawWide(Context c, AppWidgetManager m, int id, boolean force) {
        try {
            String c1 = catW(c, id, 1);
            String c2 = catW(c, id, 2);
            String sg = sig(c, c1) + "##" + sig(c, c2);
            SharedPreferences gp = c.getSharedPreferences("smpc", 0);
            if (!force && sg.equals(gp.getString("sig_" + id, ""))) {
                return;
            }
            RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.smpc_wide);
            v.setImageViewBitmap(R.id.ww_card1, cardFor(c, c1));
            v.setImageViewBitmap(R.id.ww_card2, cardFor(c, c2));
            v.setTextViewText(R.id.ww_mode1, LABELS[idx(c1)] + " \u25be");
            v.setTextViewText(R.id.ww_mode2, LABELS[idx(c2)] + " \u25be");
            wideClicks(c, v, id, 1, c1);
            wideClicks(c, v, id, 2, c2);
            m.updateAppWidget(id, v);
            gp.edit().putString("sig_" + id, sg).apply();
        } catch (Exception e) {
            // never let a drawing problem break the widget
        }
    }
}
