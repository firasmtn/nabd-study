package com.nabd.study;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.Bundle;
import android.util.Base64;
import android.webkit.*;
import android.widget.*;
import androidx.core.content.FileProvider;
import org.json.JSONObject;
import java.io.*;
import java.net.URL;

public class MainActivity extends Activity {
    private WebView web;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.addJavascriptInterface(this, "Android");
        web.loadUrl("file:///android_asset/index.html");
        setContentView(web);
        new Thread(this::checkUpdate).start();
    }

    @Override public void onBackPressed() {
        web.evaluateJavascript("(function(){var v=document.getElementById('view');if(v.hidden)return false;document.getElementById('back').click();return true})()",
            r -> { if (!"true".equals(r)) finish(); });
    }

    @JavascriptInterface public void sharePdf(String data) {
        try {
            File f = new File(getCacheDir(), "math3-lecture1.pdf");
            try (OutputStream o = new FileOutputStream(f)) { o.write(Base64.decode(data, Base64.DEFAULT)); }
            Intent i = new Intent(Intent.ACTION_SEND).setType("application/pdf")
                .putExtra(Intent.EXTRA_STREAM, uri(f)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(i, "مشاركة المحاضرة"));
        } catch (Exception e) { toast("تعذرت المشاركة"); }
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
