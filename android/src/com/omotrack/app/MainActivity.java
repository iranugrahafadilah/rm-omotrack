package com.omotrack.app;

import android.Manifest;
import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.ValueCallback;
import android.widget.FrameLayout;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.Locale;

import org.json.JSONObject;

/**
 * OmoTrack APK: aplikasi dibungkus WebView, aset dilayani dari assets/www
 * lewat origin https://omotrack.local supaya localStorage + IndexedDB tetap jalan.
 * Kamera dan galeri memakai intent Android asli.
 */
public class MainActivity extends Activity {

    private static final String HOST = "omotrack.local";
    private static final String BASE = "https://" + HOST + "/";
    private static final int REQ_PICK = 1001;
    private static final int REQ_CAPTURE = 1002;
    private static final int REQ_PERM = 1003;
    private static final int REQ_GEO = 1004;

    private WebView web;
    private ValueCallback<Uri[]> fileCallback;
    private Uri cameraUri;
    private boolean pendingVideo;
    private GeolocationPermissions.Callback geoCallback;
    private String geoOrigin;

    /* Versi aplikasi + sumber info update (ubah ke URL host-mu sendiri). */
    private static final int VERSION_CODE = 5;
    private static final String VERSION_NAME = "1.4";
    private static final String UPDATE_URL =
            "https://raw.githubusercontent.com/iranugrahafadilah/rm-omotrack/main/update/version.json";

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);

        Window window = getWindow();
        window.setStatusBarColor(0xFFF1F4F1);
        window.setNavigationBarColor(0xFFF1F4F1);
        int ui = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if (Build.VERSION.SDK_INT >= 26) {
            ui |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        window.getDecorView().setSystemUiVisibility(ui);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFFF1F4F1);
        web = new WebView(this);
        web.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(web);
        setContentView(root);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setLoadWithOverviewMode(false);
        s.setTextZoom(100);
        s.setGeolocationEnabled(true);

        web.setBackgroundColor(0xFFF1F4F1);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
                Uri url = req.getUrl();
                if (url != null && HOST.equals(url.getHost())) {
                    return assetResponse(url.getPath());
                }
                return null;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri url = req.getUrl();
                if (url != null && HOST.equals(url.getHost())) {
                    return false;
                }
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, url));
                } catch (Exception ignored) {
                }
                return true;
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> cb,
                                             FileChooserParams params) {
                return handleChooser(cb, params);
            }

            /* Waypoint GPS: WebView tidak bisa minta izin sendiri. */
            @Override
            public void onGeolocationPermissionsShowPrompt(String origin,
                                                           GeolocationPermissions.Callback callback) {
                if (Build.VERSION.SDK_INT >= 23
                        && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                        != PackageManager.PERMISSION_GRANTED) {
                    geoCallback = callback;
                    geoOrigin = origin;
                    requestPermissions(new String[]{
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_GEO);
                    return;
                }
                callback.invoke(origin, true, false);
            }
        });

        web.addJavascriptInterface(new UpdateBridge(), "OmoApp");
        web.loadUrl(BASE + "index.html");
    }

    /* ---------- update aplikasi ---------- */

    private void pushUpdate(String json) {
        final String script = "window.__omoUpdate && window.__omoUpdate(" + json + ");";
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (web != null) {
                    web.evaluateJavascript(script, null);
                }
            }
        });
    }

    private void pushUpdateState(String state, String message) {
        try {
            JSONObject out = new JSONObject();
            out.put("state", state);
            if (message != null) out.put("message", message);
            pushUpdate(out.toString());
        } catch (Exception ignored) {
        }
    }

    public class UpdateBridge {

        @JavascriptInterface
        public int appVersionCode() {
            return VERSION_CODE;
        }

        @JavascriptInterface
        public String appVersionName() {
            return VERSION_NAME;
        }

        /* Dipanggil halaman kalau tombol Back tidak lagi punya lapisan untuk ditutup. */
        @JavascriptInterface
        public void closeApp() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    moveTaskToBack(true);
                }
            });
        }

        @JavascriptInterface
        public void checkUpdate() {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        JSONObject info = fetchJson(UPDATE_URL);
                        int code = info.optInt("versionCode", 0);
                        JSONObject out = new JSONObject();
                        out.put("state", code > VERSION_CODE ? "available" : "latest");
                        out.put("versionCode", code);
                        out.put("versionName", info.optString("versionName", ""));
                        out.put("notes", info.optString("notes", ""));
                        out.put("apkUrl", info.optString("apkUrl", ""));
                        out.put("current", VERSION_NAME);
                        pushUpdate(out.toString());
                    } catch (Exception e) {
                        pushUpdateState("error", e.getMessage() == null
                                ? "Tidak bisa menghubungi server update"
                                : e.getMessage());
                    }
                }
            }).start();
        }

        @JavascriptInterface
        public void installUpdate(final String url) {
            if (url == null || url.length() == 0) return;
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        downloadAndInstall(url);
                    } catch (Exception e) {
                        pushUpdateState("error", "Unduhan gagal: "
                                + (e.getMessage() == null ? "tidak diketahui" : e.getMessage()));
                    }
                }
            }).start();
        }
    }

    private JSONObject fetchJson(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(20000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("User-Agent", "OmoTrack-Android");
        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) {
            conn.disconnect();
            throw new IOException("server update menjawab " + code);
        }
        InputStream in = conn.getInputStream();
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int n;
        while ((n = in.read(chunk)) > 0) {
            buf.write(chunk, 0, n);
        }
        in.close();
        conn.disconnect();
        return new JSONObject(new String(buf.toByteArray(), "UTF-8"));
    }

    private void downloadAndInstall(String urlStr) throws Exception {
        File dir = ApkProvider.updateDir(this);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("tidak bisa membuat folder unduhan");
        }
        File apk = new File(dir, "OmoTrack-update.apk");
        if (apk.exists() && !apk.delete()) {
            throw new IOException("file unduhan lama tidak bisa dihapus");
        }

        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(30000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "OmoTrack-Android");
        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) {
            conn.disconnect();
            throw new IOException("server unduhan menjawab " + code);
        }

        long total = conn.getContentLength();
        InputStream in = conn.getInputStream();
        FileOutputStream out = new FileOutputStream(apk);
        byte[] chunk = new byte[16384];
        long done = 0;
        long lastPush = 0;
        int n;
        while ((n = in.read(chunk)) > 0) {
            out.write(chunk, 0, n);
            done += n;
            long now = System.currentTimeMillis();
            if (total > 0 && now - lastPush > 250) {
                lastPush = now;
                try {
                    JSONObject p = new JSONObject();
                    p.put("state", "progress");
                    p.put("pct", (int) (done * 100 / total));
                    pushUpdate(p.toString());
                } catch (Exception ignored) {
                }
            }
        }
        out.close();
        in.close();
        conn.disconnect();

        if (apk.length() < 1024) {
            throw new IOException("file unduhan tidak valid");
        }

        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            pushUpdateState("permission",
                    "Izinkan OmoTrack memasang aplikasi, lalu tekan Pasang sekarang.");
            Intent settings = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName()));
            settings.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                startActivity(settings);
            } catch (Exception ignored) {
            }
            return;
        }

        installApk(apk);
        pushUpdateState("installing", null);
    }

    private void installApk(File apk) {
        Uri uri = ApkProvider.uriFor(this, apk);
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(uri, "application/vnd.android.package-archive");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(intent);
    }

    /* ---------- aset dari APK ---------- */

    private WebResourceResponse assetResponse(String path) {
        String clean = (path == null || path.equals("/")) ? "index.html" : path;
        if (clean.startsWith("/")) {
            clean = clean.substring(1);
        }
        int q = clean.indexOf('?');
        if (q >= 0) {
            clean = clean.substring(0, q);
        }
        try {
            InputStream in = getAssets().open("www/" + clean);
            HashMap<String, String> headers = new HashMap<String, String>();
            headers.put("Cache-Control", "no-cache");
            return new WebResourceResponse(mimeOf(clean), charsetOf(clean), 200, "OK", headers, in);
        } catch (IOException e) {
            return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found",
                    new HashMap<String, String>(),
                    new ByteArrayInputStream("Tidak ditemukan".getBytes()));
        }
    }

    private String mimeOf(String name) {
        String n = name.toLowerCase(Locale.US);
        if (n.endsWith(".html")) return "text/html";
        if (n.endsWith(".js")) return "application/javascript";
        if (n.endsWith(".css")) return "text/css";
        if (n.endsWith(".json") || n.endsWith(".webmanifest")) return "application/json";
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".svg")) return "image/svg+xml";
        if (n.endsWith(".woff2")) return "font/woff2";
        if (n.endsWith(".woff")) return "font/woff";
        return "application/octet-stream";
    }

    private String charsetOf(String name) {
        String n = name.toLowerCase(Locale.US);
        if (n.endsWith(".html") || n.endsWith(".js") || n.endsWith(".css")
                || n.endsWith(".json") || n.endsWith(".webmanifest")) {
            return "utf-8";
        }
        return null;
    }

    /* ---------- pemilih file: kamera atau galeri ---------- */

    private boolean handleChooser(ValueCallback<Uri[]> cb, WebChromeClient.FileChooserParams params) {
        if (fileCallback != null) {
            fileCallback.onReceiveValue(null);
        }
        fileCallback = cb;

        boolean image = false;
        boolean video = false;
        String[] accept = params == null ? null : params.getAcceptTypes();
        if (accept != null) {
            for (String a : accept) {
                String t = a == null ? "" : a.toLowerCase(Locale.US);
                if (t.contains("image")) image = true;
                if (t.contains("video")) video = true;
            }
        }
        if (!image && !video) {
            image = true;
            video = true;
        }

        boolean capture = params != null && params.isCaptureEnabled();
        if (capture && image && !video) {
            return startCapture(false);
        }
        if (capture && video && !image) {
            return startCapture(true);
        }

        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        if (image && video) {
            intent.setType("*/*");
            intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "video/*"});
        } else {
            intent.setType(image ? "image/*" : "video/*");
        }
        try {
            startActivityForResult(Intent.createChooser(intent, "Pilih foto atau video"), REQ_PICK);
            return true;
        } catch (Exception e) {
            fileCallback = null;
            return false;
        }
    }

    private boolean startCapture(boolean video) {
        if (Build.VERSION.SDK_INT >= 23 && Build.VERSION.SDK_INT <= 28
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            pendingVideo = video;
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_PERM);
            return true;
        }

        try {
            ContentValues values = new ContentValues();
            String name = "OmoTrack_" + System.currentTimeMillis();
            Uri uri;
            if (video) {
                values.put(MediaStore.Video.Media.DISPLAY_NAME, name + ".mp4");
                values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
                uri = getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
            } else {
                values.put(MediaStore.Images.Media.DISPLAY_NAME, name + ".jpg");
                values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
            }
            if (uri == null) {
                finishWith(null);
                return false;
            }
            cameraUri = uri;
            Intent intent = new Intent(video
                    ? MediaStore.ACTION_VIDEO_CAPTURE
                    : MediaStore.ACTION_IMAGE_CAPTURE);
            intent.putExtra(MediaStore.EXTRA_OUTPUT, uri);
            if (video) {
                intent.putExtra(MediaStore.EXTRA_VIDEO_QUALITY, 1);
            }
            startActivityForResult(intent, REQ_CAPTURE);
            return true;
        } catch (Exception e) {
            if (cameraUri != null) {
                try {
                    getContentResolver().delete(cameraUri, null, null);
                } catch (Exception ignored) {
                }
                cameraUri = null;
            }
            finishWith(null);
            return false;
        }
    }

    private void finishWith(Uri[] uris) {
        ValueCallback<Uri[]> cb = fileCallback;
        fileCallback = null;
        if (cb != null) {
            cb.onReceiveValue(uris);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        if (requestCode == REQ_GEO) {
            boolean granted = results.length > 0
                    && results[0] == PackageManager.PERMISSION_GRANTED;
            if (geoCallback != null) {
                geoCallback.invoke(geoOrigin, granted, false);
                geoCallback = null;
                geoOrigin = null;
            }
            return;
        }
        if (requestCode == REQ_PERM) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
                startCapture(pendingVideo);
            } else {
                finishWith(null);
            }
            return;
        }
        super.onRequestPermissionsResult(requestCode, permissions, results);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_CAPTURE) {
            Uri out = cameraUri;
            cameraUri = null;
            if (resultCode == RESULT_OK && out != null) {
                finishWith(new Uri[]{out});
            } else {
                if (out != null) {
                    try {
                        getContentResolver().delete(out, null, null);
                    } catch (Exception ignored) {
                    }
                }
                finishWith(null);
            }
            return;
        }
        if (requestCode == REQ_PICK) {
            Uri uri = (resultCode == RESULT_OK && data != null) ? data.getData() : null;
            finishWith(uri == null ? null : new Uri[]{uri});
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    /* Tombol Back: biarkan halaman menutup lapisan yang terbuka lebih dulu. */
    @Override
    public void onBackPressed() {
        if (web == null) {
            super.onBackPressed();
            return;
        }
        String script = "(function(){try{return (typeof window.__omoBack === 'function' "
                + "&& window.__omoBack()) ? '1' : '0';}catch(e){return '0';}})()";
        web.evaluateJavascript(script, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String value) {
                if (value == null || value.indexOf('1') < 0) {
                    moveTaskToBack(true);
                }
            }
        });
    }
}
