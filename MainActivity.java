package com.nabd.study;

import android.app.*;
import android.app.job.*;
import android.content.*;
import android.net.Uri;
import android.os.Bundle;
import android.util.Base64;
import android.webkit.*;
import android.widget.*;
import androidx.core.content.FileProvider;
import org.json.JSONObject;
import org.json.JSONArray;
import java.io.*;
import java.net.URL;

public class MainActivity extends Activity {
    private WebView web;
    private static final String RAW = "https://raw.githubusercontent.com/" + BuildConfig.REPO + "/main/";

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.addJavascriptInterface(this, "Android");
        web.loadUrl("file:///android_asset/index.html");
        setContentView(web);
        new Thread(this::checkUpdate).start();
        new Thread(() -> { try { refresh(this); redraw(); } catch (Exception ignored) { } }).start();
        if (android.os.Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
        getSystemService(JobScheduler.class).schedule(new JobInfo.Builder(1, new ComponentName(this, Check.class))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(60 * 60 * 1000).build());
    }

    @Override public void onBackPressed() {
        web.evaluateJavascript("(function(){var v=document.getElementById('view');if(v.hidden)return false;document.getElementById('back').click();return true})()",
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
                    try (InputStream in = new URL(RAW + id + ext).openStream(); OutputStream o = new FileOutputStream(tmp)) { copy(in, o); }
                    if (!tmp.renameTo(new File(getFilesDir(), id + ext))) throw new IOException();
                }
                prefs(this).edit().putInt("v_" + id, v).apply();
            } catch (IOException e) { toast("فشل التحميل، تحقق من الإنترنت"); }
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
        try (InputStream in = new URL(RAW + "content.json").openStream()) { copy(in, out); }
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

    private void checkUpdate() {
        try (InputStream in = new URL("https://api.github.com/repos/" + BuildConfig.REPO + "/releases/latest").openStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            copy(in, out);
            JSONObject j = new JSONObject(out.toString("UTF-8"));
            int latest = Integer.parseInt(j.getString("tag_name").replace("v", ""));
            if (latest <= BuildConfig.VERSION_CODE) return;
            String url = j.getJSONArray("assets").getJSONObject(0).getString("browser_download_url");
            runOnUiThread(() -> {
                AlertDialog d = new AlertDialog.Builder(this).setTitle("تحديث جديد")
                    .setMessage("تتوفر نسخة أحدث من التطبيق.")
                    .setPositiveButton("تحديث الآن", null).setNegativeButton("لاحقاً", null).show();
                d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                    v.setEnabled(false);
                    d.setMessage("جاري التحميل...");
                    new Thread(() -> download(url, d)).start();
                });
            });
        } catch (Exception ignored) { }
    }

    private void download(String url, AlertDialog d) {
        File f = new File(getCacheDir(), "update.apk");
        try (InputStream in = new URL(url).openStream(); OutputStream o = new FileOutputStream(f)) {
            copy(in, o);
        } catch (Exception e) {
            toast("فشل التحميل، تحقق من الإنترنت");
            runOnUiThread(d::dismiss);
            return;
        }
        runOnUiThread(() -> {
            d.dismiss();
            startActivity(new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri(f), "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        });
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[8192];
        for (int n; (n = in.read(buf)) != -1; ) out.write(buf, 0, n);
    }
}
