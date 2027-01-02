package com.nabd.study;

import android.app.*;
import android.app.job.*;
import android.content.*;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.webkit.*;
import android.widget.*;
import androidx.core.content.FileProvider;
import org.json.JSONObject;
import org.json.JSONArray;
import java.io.*;
import java.net.URL;
import java.net.URLConnection;

public class MainActivity extends Activity {
    private WebView web;
    private ValueCallback<Uri[]> picker;
    private static final String RAW = "https://raw.githubusercontent.com/" + BuildConfig.REPO + "/main/";

    // المحاضرات من jsDelivr أولاً (يعمل بدون VPN)، والفهرس من GitHub أولاً ليبقى حديثاً
    private static void save(String name, File dest) throws IOException {
        String cdn = "https://cdn.jsdelivr.net/gh/" + BuildConfig.REPO + "@main/";
        String[] bases = name.equals("content.json") ? new String[]{RAW, cdn} : new String[]{cdn, RAW};
        IOException last = null;
        for (String base : bases) {
            try {
                URLConnection c = new URL(base + name).openConnection();
                c.setConnectTimeout(8000);
                c.setReadTimeout(base.equals(RAW) ? 8000 : 30000);
                try (InputStream in = c.getInputStream(); OutputStream o = new FileOutputStream(dest)) { copy(in, o); }
                return;
            } catch (IOException e) {
                if (last != null) e.addSuppressed(last);
                last = e;
            }
        }
        throw last;
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.addJavascriptInterface(this, "Android");
        // يفتح اختيار الصور عند الضغط على زر الإرفاق
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (picker != null) picker.onReceiveValue(null);
                picker = cb;
                try { startActivityForResult(p.createIntent(), 2); }
                catch (ActivityNotFoundException e) { picker = null; return false; }
                return true;
            }
        });
        web.loadUrl("file:///android_asset/index.html");
        setContentView(web);
        new Thread(this::checkUpdate).start();
        new Thread(() -> { try { refresh(this); redraw(); } catch (Exception ignored) { } }).start();
        if (android.os.Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
        getSystemService(JobScheduler.class).schedule(new JobInfo.Builder(1, new ComponentName(this, Check.class))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(60 * 60 * 1000).build());
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == 2 && picker != null) {
            picker.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data));
            picker = null;
        }
    }

    @Override public void onBackPressed() {
        web.evaluateJavascript("(function(){if(window.nabdBack&&window.nabdBack())return true;var v=document.getElementById('view');if(v.hidden)return false;document.getElementById('back').click();return true})()",
            r -> { if (!"true".equals(r)) finish(); });
    }

    @JavascriptInterface public String content() {
        return prefs(this).getString("content", "{\"lectures\":[]}");
    }

    @JavascriptInterface public int state(String id, int v) {
        if (!new File(getFilesDir(), id + ".html").exists()) return 0;
        return prefs(this).getInt("v_" + id, 0) == v ? 1 : 2;
    }

    @JavascriptInterface public String read(String id) {
        try (InputStream in = new FileInputStream(new File(getFilesDir(), id + ".html"))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            copy(in, out);
            return out.toString("UTF-8");
        } catch (IOException e) { return "تعذر فتح المحاضرة"; }
    }

    @JavascriptInterface public void download(String id, int v) {
        new Thread(() -> {
            try {
                for (String ext : new String[]{".pdf", ".html"}) {
                    File tmp = new File(getFilesDir(), id + ".tmp");
                    save(id + ext, tmp);
                    if (!tmp.renameTo(new File(getFilesDir(), id + ext))) throw new IOException();
                }
                prefs(this).edit().putInt("v_" + id, v).apply();
            } catch (IOException e) { toast("فشل: " + e + (e.getSuppressed().length > 0 ? " | " + e.getSuppressed()[0] : "")); }
            redraw();
        }).start();
    }

    @JavascriptInterface public void remove(String id) {
        new File(getFilesDir(), id + ".html").delete();
        new File(getFilesDir(), id + ".pdf").delete();
    }

    @JavascriptInterface public void sharePdf(String id) {
        File f = new File(getCacheDir(), id + ".pdf");
        try (InputStream in = new FileInputStream(new File(getFilesDir(), id + ".pdf")); OutputStream o = new FileOutputStream(f)) {
            copy(in, o);
        } catch (IOException e) { toast("تعذرت المشاركة"); return; }
        Intent i = new Intent(Intent.ACTION_SEND).setType("application/pdf")
            .putExtra(Intent.EXTRA_STREAM, uri(f)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(i, "مشاركة المحاضرة"));
    }

    private void redraw() { runOnUiThread(() -> web.evaluateJavascript("onContent()", null)); }

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("nabd", MODE_PRIVATE); }

    // يجلب الفهرس، ويعيد عناوين المحاضرات الجديدة
    private static String refresh(Context c) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        File tmp = File.createTempFile("content", ".json", c.getCacheDir());
        try {
            save("content.json", tmp);
            try (InputStream in = new FileInputStream(tmp)) { copy(in, out); }
        } finally { tmp.delete(); }
        String text = out.toString("UTF-8");
        String old = prefs(c).getString("content", null);
        JSONArray list = new JSONObject(text).getJSONArray("lectures");
        StringBuilder news = new StringBuilder();
        for (int i = 0; old != null && i < list.length(); i++) {
            JSONObject l = list.getJSONObject(i);
            if (!old.contains("\"" + l.getString("id") + "\"")) news.append(l.getString("title")).append("\n");
        }
        prefs(c).edit().putString("content", text).apply();
        return news.toString().trim();
    }

    public static class Check extends JobService {
        @Override public boolean onStartJob(JobParameters p) {
            new Thread(() -> {
                try {
                    String news = refresh(this);
                    if (!news.isEmpty()) {
                        NotificationManager nm = getSystemService(NotificationManager.class);
                        nm.createNotificationChannel(new NotificationChannel("new", "محاضرات جديدة", NotificationManager.IMPORTANCE_DEFAULT));
                        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
                        nm.notify(1, new Notification.Builder(this, "new").setSmallIcon(android.R.drawable.ic_dialog_info)
                            .setContentTitle("محاضرة جديدة").setContentText(news).setContentIntent(open).setAutoCancel(true).build());
                    }
                } catch (Exception ignored) { }
                jobFinished(p, false);
            }).start();
            return true;
        }
        @Override public boolean onStopJob(JobParameters p) { return false; }
    }

    private Uri uri(File f) { return FileProvider.getUriForFile(this, "com.nabd.study.files", f); }

    private void toast(String s) { runOnUiThread(() -> Toast.makeText(this, s, Toast.LENGTH_LONG).show()); }

    private static final String STORE = "https://vlhiihxalzqyimnfyjxs.supabase.co/storage/v1/object/public/app/";

    private static String fetch(String url) throws IOException {
        URLConnection c = new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(15000);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            copy(in, out);
            return out.toString("UTF-8");
        }
    }

    // Supabase أولاً (بدون VPN)، ثم GitHub
    private void checkUpdate() {
        String github = "https://github.com/" + BuildConfig.REPO + "/releases/latest/download/app-release.apk";
        try {
            int v = new JSONObject(fetch(STORE + "version.json?t=" + System.currentTimeMillis())).getInt("version");
            if (v > BuildConfig.VERSION_CODE) {
                runOnUiThread(() -> showUpdate(STORE + "app.apk?v=" + v, github));
                return;
            }
        } catch (Exception ignored) { }
        try {
            JSONObject j = new JSONObject(fetch("https://api.github.com/repos/" + BuildConfig.REPO + "/releases/latest"));
            int latest = Integer.parseInt(j.getString("tag_name").replace("v", ""));
            if (latest <= BuildConfig.VERSION_CODE) return;
            String url = j.getJSONArray("assets").getJSONObject(0).getString("browser_download_url");
            runOnUiThread(() -> showUpdate(url, url));
        } catch (Exception ignored) { }
    }

    // ---------- بطاقة التحديث ----------

    private void showUpdate(String url, String backup) {
        if (isFinishing()) return;
        Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.setCanceledOnTouchOutside(false);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(dp(22), dp(24), dp(22), dp(20));
        GradientDrawable bg = gradient(22, GradientDrawable.Orientation.TL_BR, "#2A1B5E", "#121B31", "#0B3B45");
        bg.setStroke(dp(1), Color.parseColor("#6366F1"));
        card.setBackground(bg);

        View icon = new View(this) {
            @Override protected void onDraw(android.graphics.Canvas c) {
                android.graphics.Paint p = new android.graphics.Paint(1);
                p.setColor(Color.WHITE);
                p.setStyle(android.graphics.Paint.Style.STROKE);
                p.setStrokeCap(android.graphics.Paint.Cap.ROUND);
                p.setStrokeJoin(android.graphics.Paint.Join.ROUND);
                float u = getWidth() / 24f;
                p.setStrokeWidth(1.7f * u);
                android.graphics.Path a = new android.graphics.Path();
                a.moveTo(12*u, 6*u); a.lineTo(12*u, 14*u);
                a.moveTo(8.5f*u, 10.5f*u); a.lineTo(12*u, 14*u); a.lineTo(15.5f*u, 10.5f*u);
                a.moveTo(6.5f*u, 15*u); a.lineTo(6.5f*u, 18*u); a.lineTo(17.5f*u, 18*u); a.lineTo(17.5f*u, 15*u);
                c.drawPath(a, p);
            }
        };
        GradientDrawable circle = gradient(40, GradientDrawable.Orientation.TL_BR, "#9333EA", "#06B6D4");
        icon.setBackground(circle);
        card.addView(icon, new LinearLayout.LayoutParams(dp(68), dp(68)));

        card.addView(label("تحديث جديد ✨", 21, Color.WHITE, true), row(14));
        TextView msg = label("تتوفر نسخة أحدث من التطبيق.", 15, Color.parseColor("#B6C2D9"), false);
        card.addView(msg, row(6));

        ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        GradientDrawable track = gradient(8, GradientDrawable.Orientation.LEFT_RIGHT, "#26324B", "#26324B");
        GradientDrawable fill = gradient(8, GradientDrawable.Orientation.RIGHT_LEFT, "#9333EA", "#06B6D4", "#2DD4BF");
        LayerDrawable layers = new LayerDrawable(new Drawable[]{track, new ClipDrawable(fill, Gravity.START, ClipDrawable.HORIZONTAL)});
        layers.setId(0, android.R.id.background);
        layers.setId(1, android.R.id.progress);
        bar.setProgressDrawable(layers);
        bar.setVisibility(View.GONE);
        LinearLayout.LayoutParams barSize = row(18);
        barSize.height = dp(14);
        card.addView(bar, barSize);

        TextView percent = label("0%", 16, Color.parseColor("#2DD4BF"), true);
        percent.setVisibility(View.GONE);
        card.addView(percent, row(8));

        TextView update = label("تحديث الآن", 16, Color.WHITE, true);
        update.setPadding(0, dp(12), 0, dp(12));
        update.setBackground(gradient(14, GradientDrawable.Orientation.RIGHT_LEFT, "#9333EA", "#06B6D4"));
        card.addView(update, row(20));

        TextView later = label("لاحقاً", 15, Color.parseColor("#98A6BD"), true);
        later.setPadding(0, dp(12), 0, dp(4));
        card.addView(later, row(4));

        boolean[] cancelled = {false};
        later.setOnClickListener(v -> d.dismiss());
        d.setOnDismissListener(x -> cancelled[0] = true);
        update.setOnClickListener(v -> {
            update.setVisibility(View.GONE);
            later.setText("إلغاء");
            msg.setText("جاري التحميل...");
            bar.setVisibility(View.VISIBLE);
            percent.setVisibility(View.VISIBLE);
            new Thread(() -> {
                if (downloadUpdate(url, d, bar, percent, cancelled) || cancelled[0]) return;
                if (!backup.equals(url) && downloadUpdate(backup, d, bar, percent, cancelled)) return;
                if (cancelled[0]) return;
                runOnUiThread(() -> {
                    msg.setText("تعذّر التحديث. شغّل VPN ثم أعد التحميل.");
                    bar.setVisibility(View.GONE);
                    percent.setVisibility(View.GONE);
                    later.setText("لاحقاً");
                    update.setText("إعادة التحميل");
                    update.setVisibility(View.VISIBLE);
                });
            }).start();
        });

        d.setContentView(card);
        d.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        d.show();
        d.getWindow().setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.86f), -2);
    }

    private boolean downloadUpdate(String url, Dialog d, ProgressBar bar, TextView percent, boolean[] cancelled) {
        File f = new File(getCacheDir(), "update.apk");
        try {
            URLConnection c = new URL(url).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(20000);
            int total = c.getContentLength();
            try (InputStream in = c.getInputStream(); OutputStream o = new FileOutputStream(f)) {
                byte[] buf = new byte[8192];
                long done = 0;
                int shown = -1;
                for (int n; (n = in.read(buf)) != -1; ) {
                    if (cancelled[0]) return false;
                    o.write(buf, 0, n);
                    done += n;
                    // إن لم يُعرف حجم الملف نعرض ما تم تحميله بالميغابايت
                    int step = total > 0 ? (int) (done * 100 / total) : (int) (done / 102400);
                    if (step == shown) continue;
                    shown = step;
                    long soFar = done;
                    runOnUiThread(() -> {
                        if (total > 0) {
                            bar.setProgress(step);
                            percent.setText(step + "%");
                        } else {
                            bar.setIndeterminate(true);
                            percent.setText(String.format("%.1f م.ب", soFar / 1048576f));
                        }
                    });
                }
                if (total > 0 && done < total) throw new IOException();
            }
        } catch (Exception e) {
            return false;
        }
        runOnUiThread(() -> {
            if (cancelled[0]) return;
            d.dismiss();
            startActivity(new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri(f), "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        });
        return true;
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private GradientDrawable gradient(int radius, GradientDrawable.Orientation direction, String... hex) {
        int[] colors = new int[hex.length];
        for (int i = 0; i < hex.length; i++) colors[i] = Color.parseColor(hex[i]);
        GradientDrawable g = new GradientDrawable(direction, colors);
        g.setCornerRadius(dp(radius));
        return g;
    }

    private TextView label(String text, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private LinearLayout.LayoutParams row(int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(top);
        return p;
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[8192];
        for (int n; (n = in.read(buf)) != -1; ) out.write(buf, 0, n);
    }
}
