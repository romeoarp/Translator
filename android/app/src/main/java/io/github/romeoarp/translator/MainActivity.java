package io.github.romeoarp.translator;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;

/**
 * Menampilkan index.html dan memberinya mikrofon serta suara Android,
 * karena WebView tidak punya Web Speech API.
 */
public class MainActivity extends Activity {
    private static final String BASE = "https://romeoarp.github.io/Translator/";
    private static final String SOURCE = "https://raw.githubusercontent.com/romeoarp/Translator/main/index.html";
    private static final int MAX_BYTES = 2 * 1024 * 1024;

    private WebView web;
    private volatile String html;
    private volatile boolean checking;

    private Mic mic;
    private Translate translate;
    private int waitId;                  // sesi yang menunggu izin mikrofon
    private String waitLang;

    private TextToSpeech tts;
    private boolean ttsReady, ttsFailed;
    private String[] ttsWaiting;         // {id, teks, bahasa} selama TTS disiapkan

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        mic = new Mic(this);
        translate = new Translate(this);
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG);
        web = new WebView(this);
        web.setBackgroundColor(getResources().getColor(R.color.bg, getTheme()));
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        web.addJavascriptInterface(new Bridge(), "AndroidNative");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                // Halaman lain dibuka di browser, supaya tidak mendapat akses ke Bridge.
                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
                catch (ActivityNotFoundException ignored) { }
                return true;
            }
        });
        setContentView(web);
        loadPage();
    }

    /* ---------- Halaman dan pembaruan ---------- */

    private File saved() { return new File(getFilesDir(), "index.html"); }

    private void loadPage() {
        String page = null;
        try {
            // Salinan unduhan yang lebih tua dari APK diabaikan.
            long installed = getPackageManager().getPackageInfo(getPackageName(), 0).lastUpdateTime;
            if (saved().exists() && saved().lastModified() > installed) page = read(new FileInputStream(saved()));
        } catch (IOException | PackageManager.NameNotFoundException ignored) { }
        try {
            if (!valid(page)) page = read(getAssets().open("index.html"));
        } catch (IOException e) { throw new IllegalStateException(e); }
        html = page;
        web.loadDataWithBaseURL(BASE, page, "text/html", "utf-8", BASE);
    }

    private static boolean valid(String s) {
        return s != null && s.contains("AndroidNative") && s.trim().endsWith("</html>");
    }

    private static String read(InputStream in) throws IOException {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > MAX_BYTES) throw new IOException("too large");
            }
            return out.toString("UTF-8");
        } finally { in.close(); }
    }

    private void download() {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(SOURCE).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            if (c.getResponseCode() != 200) return;
            String page = read(c.getInputStream());
            if (!valid(page) || page.equals(html)) return;
            File tmp = new File(getFilesDir(), "index.tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            try { out.write(page.getBytes("UTF-8")); } finally { out.close(); }
            if (tmp.renameTo(saved())) emit("update", 0, null);
        } catch (IOException ignored) {
        } finally {
            if (c != null) c.disconnect();
            checking = false;
        }
    }

    void emit(final String type, final int id, final String text) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (web == null) return;
                JSONObject o = new JSONObject();
                try { o.put("type", type).put("id", id).put("text", text == null ? "" : text); }
                catch (JSONException ignored) { }
                web.evaluateJavascript("window.onNative&&onNative(" + o + ")", null);
            }
        });
    }

    /* ---------- Mikrofon ---------- */

    private void listen(int id, String lang) {
        mic.abort();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            waitId = id;
            waitLang = lang;
            requestPermissions(new String[] { Manifest.permission.RECORD_AUDIO }, 1);
        } else mic.start(id, lang);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        if (waitId == 0) return;
        int id = waitId;
        waitId = 0;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) mic.start(id, waitLang);
        else { emit("error", id, "not-allowed"); emit("end", id, null); }
    }

    /* ---------- Pembaca teks ---------- */

    private void speak(int id, String text, String lang) {
        if (tts == null) {
            ttsWaiting = new String[] { String.valueOf(id), text, lang };
            ttsFailed = false;
            tts = new TextToSpeech(this, new TextToSpeech.OnInitListener() {
                @Override public void onInit(final int result) {
                    // Ditunda, karena onInit bisa dipanggil sebelum konstruktor selesai.
                    getWindow().getDecorView().post(new Runnable() { @Override public void run() { ttsInit(result); } });
                }
            });
            return;
        }
        if (!ttsReady && !ttsFailed) { ttsWaiting = new String[] { String.valueOf(id), text, lang }; return; }
        if (ttsFailed || tts.setLanguage(Locale.forLanguageTag(lang)) < TextToSpeech.LANG_AVAILABLE
                || tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, String.valueOf(id)) != TextToSpeech.SUCCESS)
            emit("ttsError", id, null);
    }

    private void ttsInit(int result) {
        if (tts == null) return;
        ttsReady = result == TextToSpeech.SUCCESS;
        ttsFailed = !ttsReady;
        if (ttsReady) tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) { }
            @Override public void onDone(String id) { emit("ttsEnd", Integer.parseInt(id), null); }
            @Override public void onStop(String id, boolean interrupted) { emit("ttsEnd", Integer.parseInt(id), null); }
            @Override public void onError(String id) { emit("ttsError", Integer.parseInt(id), null); }
        });
        String[] w = ttsWaiting;
        ttsWaiting = null;
        if (w != null) speak(Integer.parseInt(w[0]), w[1], w[2]);
        if (ttsFailed) { tts.shutdown(); tts = null; }
    }

    /* ---------- Dipanggil dari index.html ---------- */

    private class Bridge {
        @JavascriptInterface public void setGain(final int max) {
            runOnUiThread(new Runnable() { @Override public void run() { mic.setGain(max); } });
        }
        @JavascriptInterface public int version() { return BuildConfig.VERSION_CODE; }
        @JavascriptInterface public void prepare(final String pair, final boolean download) {
            runOnUiThread(new Runnable() { @Override public void run() { translate.prepare(pair, download); } });
        }
        @JavascriptInterface public void translate(final int id, final String pair, final String text) {
            runOnUiThread(new Runnable() { @Override public void run() { translate.run(id, pair, text); } });
        }
        @JavascriptInterface public void start(final int id, final String lang) {
            runOnUiThread(new Runnable() { @Override public void run() { listen(id, lang); } });
        }
        @JavascriptInterface public void stop() {
            runOnUiThread(new Runnable() { @Override public void run() {
                mic.stop();
            } });
        }
        @JavascriptInterface public void abort() {
            runOnUiThread(new Runnable() { @Override public void run() { mic.abort(); } });
        }
        @JavascriptInterface public void speak(final int id, final String text, final String lang) {
            runOnUiThread(new Runnable() { @Override public void run() { MainActivity.this.speak(id, text, lang); } });
        }
        @JavascriptInterface public void stopSpeaking() {
            runOnUiThread(new Runnable() { @Override public void run() {
                ttsWaiting = null;
                if (tts != null) tts.stop();
            } });
        }
        @JavascriptInterface public void keepAwake(final boolean on) {
            runOnUiThread(new Runnable() { @Override public void run() { if (web != null) web.setKeepScreenOn(on); } });
        }
        @JavascriptInterface public void checkUpdate() {
            if (checking || BuildConfig.DEBUG) return;
            checking = true;
            new Thread(new Runnable() { @Override public void run() { download(); } }).start();
        }
        @JavascriptInterface public void reload() {
            runOnUiThread(new Runnable() { @Override public void run() { mic.abort(); if (web != null) loadPage(); } });
        }
    }

    /* ---------- Siklus hidup ---------- */

    @Override
    protected void onStop() {
        super.onStop();
        mic.finish();
        if (tts != null) tts.stop();
    }

    @Override
    public void onBackPressed() { moveTaskToBack(true); } // percakapan tidak hilang

    @Override
    protected void onDestroy() {
        mic.abort();
        translate.close();
        if (tts != null) tts.shutdown();
        WebView w = web;
        web = null;
        setContentView(new android.view.View(this));
        w.destroy();
        super.onDestroy();
    }
}
