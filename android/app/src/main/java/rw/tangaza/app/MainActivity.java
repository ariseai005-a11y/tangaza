package rw.tangaza.app;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.print.PrintAttributes;
import android.print.PrintManager;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.browser.customtabs.CustomTabsIntent;
import androidx.webkit.WebViewAssetLoader;
import android.app.AlertDialog;
import android.webkit.WebResourceResponse;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import androidx.core.content.FileProvider;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.ArrayList;

/**
 * Tangaza as its own app: the poster maker runs inside the app (no Chrome),
 * and the app itself saves posters to the gallery, shares them, prints them,
 * opens WhatsApp / phone / MoMo links and brings Google sign-in back into the app.
 */
public class MainActivity extends Activity {

    /* The whole app (pages, cut-out pictures, lessons, openings) is inside the APK: nothing is downloaded from the website.
       It is served at this private address so the page works like a normal https page. */
    static final String LOCAL = "appassets.androidplatform.net";
    static final String HOME = "https://" + LOCAL + "/assets/www/index.html";
    static final String SITE = "https://ariseai005-a11y.github.io/tangaza/";
    static final String SUPABASE = "mjncniodslawenxgkbrh.supabase.co";
    static final int PICK = 41;

    WebView web;
    WebViewAssetLoader assets;
    Updater updater;
    ValueCallback<Uri[]> pickCallback;
    Uri cameraUri;
    boolean showingOffline = false;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        web = new WebView(this);
        updater = new Updater(this, web);
        assets = new WebViewAssetLoader.Builder().setDomain(LOCAL).addPathHandler("/assets/www/", updater.handler()).build();
        web.setBackgroundColor(Color.parseColor("#14101F"));
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(false);
        s.setTextZoom(100);
        s.setSupportMultipleWindows(false);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setUserAgentString(s.getUserAgentString().replace("; wv)", ")") + " TangazaApp/" + BuildConfigHolder.version(this));
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);

        web.addJavascriptInterface(new Bridge(), "TangazaAndroid");
        web.setWebViewClient(new Client());
        web.setWebChromeClient(new Chrome());
        web.setDownloadListener((url, ua, disposition, mime, length) -> {
            if (url.startsWith("http")) {
                try {
                    DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url));
                    String name = URLUtil.guessFileName(url, disposition, mime);
                    r.setMimeType(mime);
                    r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                    r.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "Tangaza/" + name);
                    ((DownloadManager) getSystemService(DOWNLOAD_SERVICE)).enqueue(r);
                    toast("Downloading " + name);
                } catch (Exception e) { openOutside(url); }
            }
        });

        if (saved != null) web.restoreState(saved);
        else web.loadUrl(startUrl(getIntent()));
        web.postDelayed(() -> updater.check(true), 2500);   // looks for updates soon after opening (in the background: nobody waits)
    }

    String startUrl(Intent i) {
        Uri d = i == null ? null : i.getData();
        if (d != null && "tangaza".equals(d.getScheme())) {
            // Google sign-in came back: give the tokens to the page
            String q = d.getEncodedQuery(), f = d.getEncodedFragment();
            return HOME + (q != null ? "?" + q : "") + (f != null ? "#" + f : "");
        }
        return HOME + "?source=android";
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (i.getData() != null) web.loadUrl(startUrl(i));
    }

    @Override
    protected void onSaveInstanceState(Bundle out) { super.onSaveInstanceState(out); web.saveState(out); }

    // Back: the page decides (close what is open, go to the top, or ask "Leave Tangaza?"). The app never closes by surprise.
    @Override
    public void onBackPressed() {
        if (showingOffline) { finish(); return; }
        web.evaluateJavascript("(function(){try{return window.tzBackNative?window.tzBackNative():'none'}catch(e){return 'none'}})()", r -> {
            if (r != null && !r.contains("none")) return;          // the page handled it
            if (web.canGoBack()) { web.goBack(); return; }
            askLeave();
        });
    }

    void askLeave() {
        new android.app.AlertDialog.Builder(this)
            .setTitle("Leave Tangaza?")
            .setMessage("Your designs stay saved on this device.")
            .setPositiveButton("Stay", null)
            .setNegativeButton("Leave", (d, w) -> finish())
            .show();
    }

    @Override
    protected void onResume() { super.onResume(); web.onResume(); if (updater != null) updater.resume(); }

    @Override
    protected void onPause() { web.onPause(); CookieManager.getInstance().flush(); super.onPause(); }

    // ---------- links ----------
    boolean handle(Uri u) {
        String scheme = u.getScheme() == null ? "" : u.getScheme();
        String host = u.getHost() == null ? "" : u.getHost();
        if (scheme.equals("http") || scheme.equals("https")) {
            if (host.equals(LOCAL)) return false;   // the app's own pages stay inside
            if (host.equals(SUPABASE) && u.getPath() != null && u.getPath().startsWith("/auth/v1/authorize")) {
                // Google does not allow signing in inside apps' web views: open the sign-in page, it comes back with tangaza://auth
                try { new CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(this, u); }
                catch (Exception e) { openOutside(u.toString()); }
                return true;
            }
            if (host.equals(SUPABASE)) return false;
            openOutside(u.toString());   // wa.me opens WhatsApp, other sites open outside
            return true;
        }
        if (scheme.equals("tel")) { start(new Intent(Intent.ACTION_DIAL, u)); return true; }
        if (scheme.equals("intent")) {
            try { start(Intent.parseUri(u.toString(), Intent.URI_INTENT_SCHEME)); } catch (Exception e) { }
            return true;
        }
        if (scheme.equals("blob") || scheme.equals("data") || scheme.equals("about") || scheme.equals("javascript")) return false;
        start(new Intent(Intent.ACTION_VIEW, u));   // mailto:, sms:, whatsapp:, geo: …
        return true;
    }

    void openOutside(String url) { start(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }

    void start(Intent i) {
        try { i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(i); }
        catch (ActivityNotFoundException e) { toast("No app on this phone can open this."); }
    }

    void toast(String t) { runOnUiThread(() -> Toast.makeText(this, t, Toast.LENGTH_LONG).show()); }

    class Client extends WebViewClient {
        @Override
        public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
            if (Updater.isPhotoHost(r.getUrl().getHost())) return updater.photo(r);   // example photos: kept in the app after the first time
            return assets.shouldInterceptRequest(r.getUrl());
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) { return handle(r.getUrl()); }

        // If the page's drawing part stops (low memory on a phone), Tangaza starts it again instead of closing the app.
        @Override
        public boolean onRenderProcessGone(WebView v, android.webkit.RenderProcessGoneDetail d) {
            if (Build.VERSION.SDK_INT < 26) return false;
            try { android.view.ViewGroup parent = (android.view.ViewGroup) v.getParent(); if (parent != null) parent.removeView(v); v.destroy(); } catch (Exception e) { }
            recreate();
            return true;
        }

        @Override
        public void onPageFinished(WebView v, String url) {
            if (url.startsWith("https://")) showingOffline = false;
        }

        @Override
        public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
            if (r.isForMainFrame() && !LOCAL.equals(r.getUrl().getHost())) {
                showingOffline = true;
                v.loadUrl("file:///android_asset/offline.html");
            }
        }
    }

    // ---------- choosing photos (gallery or camera) ----------
    class Chrome extends WebChromeClient {
        @Override
        public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
            if (pickCallback != null) pickCallback.onReceiveValue(null);
            pickCallback = cb;
            Intent pick = p.createIntent();
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            if (p.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            ArrayList<Intent> extra = new ArrayList<>();
            String[] types = p.getAcceptTypes();
            boolean images = types == null || types.length == 0;
            if (types != null) for (String t : types) if (t == null || t.isEmpty() || t.startsWith("image") || t.equals("*/*")) images = true;
            if (images) {
                try {
                    File dir = new File(getCacheDir(), "camera"); dir.mkdirs();
                    File f = new File(dir, "photo-" + System.currentTimeMillis() + ".jpg");
                    cameraUri = FileProvider.getUriForFile(MainActivity.this, "rw.tangaza.app.files", f);
                    Intent cam = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
                    cam.putExtra(MediaStore.EXTRA_OUTPUT, cameraUri);
                    cam.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    extra.add(cam);
                } catch (Exception e) { cameraUri = null; }
            }
            Intent chooser = Intent.createChooser(pick, "Choose a photo");
            if (!extra.isEmpty()) chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, extra.toArray(new Intent[0]));
            try { startActivityForResult(chooser, PICK); }
            catch (ActivityNotFoundException e) { pickCallback = null; cb.onReceiveValue(null); return false; }
            return true;
        }
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code != PICK || pickCallback == null) return;
        Uri[] out = null;
        if (result == RESULT_OK) {
            if (data != null && data.getClipData() != null) {
                int n = data.getClipData().getItemCount(); out = new Uri[n];
                for (int i = 0; i < n; i++) out[i] = data.getClipData().getItemAt(i).getUri();
            } else if (data != null && data.getData() != null) {
                out = new Uri[]{data.getData()};
            } else if (cameraUri != null) {
                out = new Uri[]{cameraUri};
            }
        }
        pickCallback.onReceiveValue(out);
        pickCallback = null;
    }

    // ---------- what the page can ask the app to do ----------
    class Bridge {
        @JavascriptInterface
        public String version() { return BuildConfigHolder.version(MainActivity.this); }

        @JavascriptInterface
        public void exitApp() { runOnUiThread(() -> finish()); }

        @JavascriptInterface
        public boolean online() {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo n = cm == null ? null : cm.getActiveNetworkInfo();
            return n != null && n.isConnected();
        }

        /** Save a poster (or any file) to the phone: pictures go to the Gallery, other files to Downloads. */
        @JavascriptInterface
        public boolean saveFile(String b64, String name, String mime) {
            try {
                byte[] bytes = Base64.decode(b64, Base64.DEFAULT);
                if (mime == null || mime.isEmpty()) mime = "application/octet-stream";
                boolean pic = mime.startsWith("image/"), vid = mime.startsWith("video/");
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.MediaColumns.DISPLAY_NAME, unique(name));
                    cv.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                    Uri col;
                    if (pic) { cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Tangaza"); col = MediaStore.Images.Media.EXTERNAL_CONTENT_URI; }
                    else if (vid) { cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Tangaza"); col = MediaStore.Video.Media.EXTERNAL_CONTENT_URI; }
                    else { cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Tangaza"); col = MediaStore.Downloads.EXTERNAL_CONTENT_URI; }
                    Uri u = getContentResolver().insert(col, cv);
                    try (OutputStream o = getContentResolver().openOutputStream(u)) { o.write(bytes); }
                } else {
                    File dir = new File(Environment.getExternalStoragePublicDirectory(pic ? Environment.DIRECTORY_PICTURES : vid ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_DOWNLOADS), "Tangaza");
                    dir.mkdirs();
                    File f = new File(dir, unique(name));
                    try (FileOutputStream o = new FileOutputStream(f)) { o.write(bytes); }
                    sendBroadcast(new Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE, Uri.fromFile(f)));
                }
                toast(pic ? "Saved to your Gallery (Tangaza album)" : vid ? "Video saved (Movies › Tangaza)" : "Saved in Downloads › Tangaza");
                return true;
            } catch (Exception e) {
                toast("Could not save. Please try again.");
                return false;
            }
        }

        /** Share a poster straight to WhatsApp, Instagram, Facebook… */
        @JavascriptInterface
        public boolean shareFile(String b64, String name, String mime, String text) {
            try {
                File dir = new File(getCacheDir(), "share"); dir.mkdirs();
                File f = new File(dir, name == null || name.isEmpty() ? "tangaza-poster.png" : name);
                try (FileOutputStream o = new FileOutputStream(f)) { o.write(Base64.decode(b64, Base64.DEFAULT)); }
                Uri u = FileProvider.getUriForFile(MainActivity.this, "rw.tangaza.app.files", f);
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType(mime == null || mime.isEmpty() ? "image/png" : mime);
                i.putExtra(Intent.EXTRA_STREAM, u);
                if (text != null && !text.isEmpty()) i.putExtra(Intent.EXTRA_TEXT, text);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                Intent c = Intent.createChooser(i, "Share your poster");
                c.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(c);
                return true;
            } catch (Exception e) { toast("Could not share. Please try again."); return false; }
        }

        @JavascriptInterface
        public void shareText(String text) {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_TEXT, text);
            Intent c = Intent.createChooser(i, "Share");
            c.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(c);
        }

        /** Print the page (the poster, sized A5 / A4 / A3 by the page itself). */
        @JavascriptInterface
        public void print(String size) {
            runOnUiThread(() -> {
                try {
                    PrintManager pm = (PrintManager) getSystemService(Context.PRINT_SERVICE);
                    PrintAttributes.MediaSize ms = "a3".equalsIgnoreCase(size) ? PrintAttributes.MediaSize.ISO_A3
                            : "a5".equalsIgnoreCase(size) ? PrintAttributes.MediaSize.ISO_A5 : PrintAttributes.MediaSize.ISO_A4;
                    PrintAttributes a = new PrintAttributes.Builder().setMediaSize(ms).setMinMargins(PrintAttributes.Margins.NO_MARGINS).build();
                    pm.print("Tangaza poster", web.createPrintDocumentAdapter("Tangaza poster"), a);
                } catch (Exception e) { toast("Printing is not available on this phone."); }
            });
        }

        @JavascriptInterface
        public void open(String url) { openOutside(url); }

        @JavascriptInterface
        public void reload() { runOnUiThread(() -> { showingOffline = false; web.loadUrl(HOME + "?source=android"); }); }
    }

    static String unique(String name) {
        if (name == null || name.isEmpty()) name = "tangaza.png";
        int dot = name.lastIndexOf('.');
        String stamp = "-" + (System.currentTimeMillis() / 1000);
        return dot > 0 ? name.substring(0, dot) + stamp + name.substring(dot) : name + stamp;
    }
}
