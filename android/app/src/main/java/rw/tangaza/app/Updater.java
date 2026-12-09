package rw.tangaza.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.webkit.WebResourceRequest;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;
import androidx.webkit.WebViewAssetLoader;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Updates inside the app.
 *  - Small update ("pack"): the pages and program (index.html, app.js, openings, lessons) are downloaded
 *    as one small zip with a progress bar and used straight away. No reinstall.
 *  - Big update (new app version): the APK is downloaded with a progress bar, then Android's own
 *    Install screen opens (Android always asks the person to tap Install for apps outside the Play Store).
 * Everything the app needs is inside it; the website is only asked "is there something newer?".
 */
final class Updater {
    static final String SITE = MainActivity.SITE;

    final Activity act;
    final WebView web;
    final SharedPreferences prefs;
    boolean busy = false;
    long lastCheck = 0;
    File pendingApk;

    Updater(Activity a, WebView w) {
        act = a; web = w;
        prefs = a.getSharedPreferences("tangaza-update", Context.MODE_PRIVATE);
        forgetOldPack();
        applyReadyPack();
    }

    /** A small update downloaded quietly last time is switched on now, before the page opens: nobody waits. */
    boolean justUpdated = false;
    void applyReadyPack() {
        try {
            String id = prefs.getString("packReady", null);
            File ready = new File(act.getFilesDir(), "pack-ready");
            if (id == null || !new File(ready, "index.html").isFile()) return;
            File old = packDir(), trash = new File(act.getFilesDir(), "pack-old");
            deleteAll(trash); if (old.exists()) old.renameTo(trash);
            if (ready.renameTo(old)){ prefs.edit().putString("pack", id).remove("packReady").apply(); justUpdated = true; }
            deleteAll(trash);
        } catch (Exception e) { }
    }

    /** After a new app version is installed, its own files are newer than any update downloaded before: forget those. */
    void forgetOldPack() {
        try {
            int mine = act.getPackageManager().getPackageInfo(act.getPackageName(), 0).versionCode;
            if (prefs.getInt("apkCode", -1) != mine) {
                deleteAll(packDir()); deleteAll(new File(act.getFilesDir(), "pack-ready"));
                prefs.edit().remove("pack").remove("packReady").putInt("apkCode", mine).apply();
            }
        } catch (Exception e) { }
    }

    /** Switch the update on right now when the person is not in the middle of something (home page, not typing, not editing). */
    void applyIfIdle() {
        if (prefs.getString("packReady", null) == null || act.isFinishing()) return;
        act.runOnUiThread(() -> web.evaluateJavascript("(function(){try{return !!(window.tzIdle&&window.tzIdle())}catch(e){return false}})()", v -> {
            if (!"true".equals(v)) return;
            applyReadyPack();
            if (justUpdated) { justUpdated = false; web.reload(); Toast.makeText(act, "Tangaza was updated ✓ / Tangaza yavuguruwe ✓", Toast.LENGTH_SHORT).show(); }
        }));
    }

    boolean onWifi() {
        try { ConnectivityManager cm = (ConnectivityManager) act.getSystemService(Context.CONNECTIVITY_SERVICE); return cm != null && !cm.isActiveNetworkMetered(); }
        catch (Exception e) { return false; }
    }

    /** Example photos (Pixabay, Pexels, AI pictures): downloaded once, then kept inside the app for ever — the next time there is no waiting, even offline. */
    static boolean isPhotoHost(String h) { return h != null && (h.equals("cdn.pixabay.com") || h.equals("images.pexels.com") || h.equals("image.pollinations.ai")); }
    WebResourceResponse photo(WebResourceRequest r) {
        try {
            if (!"GET".equalsIgnoreCase(r.getMethod())) return null;
            String url = r.getUrl().toString();
            MessageDigest md = MessageDigest.getInstance("MD5"); StringBuilder hx = new StringBuilder();
            for (byte b : md.digest(url.getBytes("UTF-8"))) hx.append(String.format("%02x", b));
            File dir = new File(act.getFilesDir(), "photos"); dir.mkdirs();
            File f = new File(dir, hx + ".img"), m = new File(dir, hx + ".mime");
            if (!f.isFile()) {
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(10000); c.setReadTimeout(30000); c.setInstanceFollowRedirects(true);
                if (c.getResponseCode() != 200) return null;
                String mime = c.getContentType(); if (mime == null) mime = "image/jpeg"; if (mime.contains(";")) mime = mime.substring(0, mime.indexOf(';'));
                File tmp = new File(dir, hx + ".part");
                try (InputStream in = c.getInputStream(); OutputStream o = new FileOutputStream(tmp)) { copy(in, o, null, 0); }
                if (tmp.length() < 200) { tmp.delete(); return null; }
                tmp.renameTo(f);
                try (OutputStream o = new FileOutputStream(m)) { o.write(mime.getBytes("UTF-8")); }
            }
            String mime = m.isFile() ? readAll(new FileInputStream(m)).trim() : "image/jpeg";
            Map<String, String> h = new HashMap<>();
            h.put("Access-Control-Allow-Origin", "*");
            h.put("Cache-Control", "max-age=31536000");
            return new WebResourceResponse(mime, null, 200, "OK", h, new FileInputStream(f));
        } catch (Exception e) { return null; }
    }

    // ---------------- where the app's pages come from ----------------
    File packDir() { return new File(act.getFilesDir(), "pack"); }

    /** The pack the app uses now: a downloaded one, or the one inside the APK. */
    String currentPack() {
        String p = prefs.getString("pack", null);
        if (p != null && new File(packDir(), "index.html").exists()) return p;
        try (InputStream in = act.getAssets().open("www/pack.txt")) { return readAll(in).trim(); }
        catch (IOException e) { return ""; }
    }

    /** Serves /assets/www/… : downloaded pack first, then the files inside the APK, then (for new cut-out pictures) the website once. */
    WebViewAssetLoader.PathHandler handler() {
        return path -> {
            try {
                if (path.contains("..")) return null;
                File f = new File(packDir(), path);
                if (prefs.getString("pack", null) != null && f.isFile()) return resp(path, new FileInputStream(f));
                try { return resp(path, act.getAssets().open("www/" + path)); } catch (IOException ignore) { }
                if (path.startsWith("cut/") || path.startsWith("splash/") || path.startsWith("lessons/")) {
                    File cache = new File(new File(act.getFilesDir(), "extra"), path);
                    if (!cache.isFile()) {
                        HttpURLConnection c = (HttpURLConnection) new URL(SITE + path).openConnection();
                        c.setConnectTimeout(8000); c.setReadTimeout(15000);
                        if (c.getResponseCode() != 200) return null;
                        cache.getParentFile().mkdirs();
                        File tmp = new File(cache.getPath() + ".part");
                        try (InputStream in = c.getInputStream(); OutputStream o = new FileOutputStream(tmp)) { copy(in, o, null, 0); }
                        tmp.renameTo(cache);
                    }
                    return resp(path, new FileInputStream(cache));
                }
            } catch (Exception e) { }
            return null;
        };
    }

    static WebResourceResponse resp(String path, InputStream in) {
        String p = path.toLowerCase();
        String mime = p.endsWith(".html") ? "text/html" : p.endsWith(".js") ? "application/javascript" : p.endsWith(".css") ? "text/css"
                : p.endsWith(".json") || p.endsWith(".webmanifest") ? "application/json" : p.endsWith(".webp") ? "image/webp"
                : p.endsWith(".png") ? "image/png" : p.endsWith(".jpg") || p.endsWith(".jpeg") ? "image/jpeg" : p.endsWith(".svg") ? "image/svg+xml"
                : p.endsWith(".mp4") ? "video/mp4" : p.endsWith(".txt") ? "text/plain" : "application/octet-stream";
        return new WebResourceResponse(mime, mime.startsWith("text") || mime.contains("javascript") || mime.contains("json") ? "utf-8" : null, in);
    }

    // ---------------- checking ----------------
    void check(boolean force) {
        long now = System.currentTimeMillis();
        if (justUpdated){ justUpdated = false; act.runOnUiThread(() -> Toast.makeText(act, "Tangaza was updated ✓ / Tangaza yavuguruwe ✓", Toast.LENGTH_SHORT).show()); }
        if (busy || (!force && now - lastCheck < 3 * 60 * 1000)) return;
        lastCheck = now;
        new Thread(() -> {
            try {
                JSONObject v = new JSONObject(get(SITE + "app/version.json?t=" + now));
                int code = v.optInt("code", 0);
                int mine = act.getPackageManager().getPackageInfo(act.getPackageName(), 0).versionCode;
                if (code > mine) {
                    File apk = new File(new File(act.getCacheDir(), "updates"), "Tangaza-" + code + ".apk");
                    if (apk.isFile()) { readyToInstall(apk); return; }
                    String url = SITE + v.optString("apk", "app/Tangaza.apk");
                    if (onWifi()) { quietApk(url, apk); return; }   // Wi-Fi: download by itself, nobody waits
                    if (prefs.getInt("askedData", 0) == code) return;   // on mobile data ask only once per version
                    prefs.edit().putInt("askedData", code).apply();
                    double mb = v.optDouble("apkMB", 33);
                    act.runOnUiThread(() -> { if (act.isFinishing()) return; new AlertDialog.Builder(act).setTitle("New Tangaza version")
                            .setMessage("A new version is ready (" + Math.round(mb) + " MB). It will download by itself on Wi-Fi. Download it now on mobile data?\n\nVersion nshya irahari. Izimanura ubwayo kuri Wi-Fi. Uyimanure ubu ukoresheje data?")
                            .setPositiveButton("Download now", (d, w) -> quietApk(url, apk)).setNegativeButton("Wait for Wi-Fi", null).show(); });
                    return;
                }
                String pack = v.optString("pack", "");
                if (!pack.isEmpty() && !pack.equals(currentPack()) && !pack.equals(prefs.getString("packReady", "")) && mine >= v.optInt("packMinCode", 0))
                    quietPack(SITE + v.optString("packUrl", "app/pack.zip"), pack);
            } catch (Exception e) { }
        }).start();
    }

    /** Small update: downloaded quietly while the person works; it is switched on the next time Tangaza opens. */
    void quietPack(String url, String packId) {
        if (busy) return; busy = true;
        new Thread(() -> {
            File zip = new File(act.getCacheDir(), "pack.zip");
            try {
                download(url, zip, null, "");
                File ready = new File(act.getFilesDir(), "pack-ready"); deleteAll(ready); ready.mkdirs();
                try (ZipInputStream z = new ZipInputStream(new FileInputStream(zip))) {
                    ZipEntry e;
                    while ((e = z.getNextEntry()) != null) {
                        if (e.isDirectory() || e.getName().contains("..")) continue;
                        File out = new File(ready, e.getName()); out.getParentFile().mkdirs();
                        try (OutputStream o = new FileOutputStream(out)) { copy(z, o, null, 0); }
                    }
                }
                if (new File(ready, "index.html").isFile()) prefs.edit().putString("packReady", packId).apply();
                zip.delete();
                busy = false; applyIfIdle();
            } catch (Exception e) { }
            busy = false;
        }).start();
    }

    /** New app version: downloaded quietly, then one "Install" button. */
    void quietApk(String url, File apk) {
        if (busy) return; busy = true;
        new Thread(() -> {
            try { apk.getParentFile().mkdirs(); download(url, apk, null, ""); busy = false; readyToInstall(apk); }
            catch (Exception e) { busy = false; }
        }).start();
    }

    void readyToInstall(File apk) {
        act.runOnUiThread(() -> { if (act.isFinishing()) return;
            new AlertDialog.Builder(act).setTitle("New Tangaza is ready")
                .setMessage("The new version is downloaded. Tap Install — your designs stay.\n\nVersion nshya yamaze kuza. Kanda Install — ibishushanyo byawe biguma.")
                .setPositiveButton("Install", (d, w) -> { pendingApk = apk; install(); }).setNegativeButton("Later", null).show(); });
    }

    void ask(String title, String msg, Runnable yes) {
        if (act.isFinishing()) return;
        new AlertDialog.Builder(act).setTitle(title).setMessage(msg)
                .setPositiveButton("Update", (d, w) -> yes.run())
                .setNegativeButton("Later", null).show();
    }

    // ---------------- progress window ----------------
    static final class Progress {
        AlertDialog dialog; ProgressBar bar; TextView text;
    }

    Progress progress(String title) {
        Progress p = new Progress();
        int pad = dp(22);
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, dp(10), pad, dp(6));
        p.bar = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
        p.bar.setMax(1000);
        p.bar.setIndeterminate(true);
        p.text = new TextView(act);
        p.text.setGravity(Gravity.CENTER);
        p.text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        p.text.setPadding(0, dp(10), 0, 0);
        p.text.setText("Starting… / Biratangiye…");
        box.addView(p.bar, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(14)));
        box.addView(p.text);
        p.dialog = new AlertDialog.Builder(act).setTitle(title).setView(box).setCancelable(false).create();
        p.dialog.show();
        return p;
    }

    int dp(int v) { return Math.round(v * act.getResources().getDisplayMetrics().density); }

    void show(Progress p, long done, long total, String word) {
        act.runOnUiThread(() -> {
            if (total > 0) {
                p.bar.setIndeterminate(false);
                p.bar.setProgress((int) (done * 1000 / total));
                p.text.setText(word + "  " + (done * 100 / total) + "%   ·   " + mb(done) + " / " + mb(total) + " MB");
            } else {
                p.text.setText(word + "  " + mb(done) + " MB");
            }
        });
    }

    static String mb(long b) { return String.format(java.util.Locale.US, "%.1f", b / 1048576.0); }

    void fail(Progress p, String why) {
        busy = false;
        act.runOnUiThread(() -> {
            try { p.dialog.dismiss(); } catch (Exception e) { }
            Toast.makeText(act, why + " Please try again later. / Ongera ugerageze nyuma.", Toast.LENGTH_LONG).show();
        });
    }

    // ---------------- small update: the pack ----------------
    void downloadPack(String url, String packId) {
        busy = true;
        Progress p = progress("Updating Tangaza");
        new Thread(() -> {
            File zip = new File(act.getCacheDir(), "pack.zip");
            try {
                download(url, zip, p, "Downloading / Birimo kuza");
                act.runOnUiThread(() -> { p.bar.setIndeterminate(true); p.text.setText("Installing… / Birimo kujyamo…"); });
                File fresh = new File(act.getFilesDir(), "pack-new");
                deleteAll(fresh); fresh.mkdirs();
                try (ZipInputStream z = new ZipInputStream(new FileInputStream(zip))) {
                    ZipEntry e;
                    while ((e = z.getNextEntry()) != null) {
                        if (e.isDirectory() || e.getName().contains("..")) continue;
                        File out = new File(fresh, e.getName());
                        out.getParentFile().mkdirs();
                        try (OutputStream o = new FileOutputStream(out)) { copy(z, o, null, 0); }
                    }
                }
                if (!new File(fresh, "index.html").isFile()) throw new IOException("bad pack");
                File old = packDir();
                File trash = new File(act.getFilesDir(), "pack-old");
                deleteAll(trash);
                if (old.exists()) old.renameTo(trash);
                if (!fresh.renameTo(old)) throw new IOException("could not apply");
                deleteAll(trash);
                zip.delete();
                prefs.edit().putString("pack", packId).apply();
                busy = false;
                act.runOnUiThread(() -> {
                    p.bar.setIndeterminate(false); p.bar.setProgress(1000);
                    p.text.setText("Done! / Byarangiye!");
                    web.postDelayed(() -> {
                        try { p.dialog.dismiss(); } catch (Exception e) { }
                        web.clearCache(false);
                        web.reload();
                        Toast.makeText(act, "Tangaza is up to date. / Tangaza ivuguruye.", Toast.LENGTH_LONG).show();
                    }, 700);
                });
            } catch (Exception e) {
                fail(p, "The update did not finish.");
            }
        }).start();
    }

    // ---------------- big update: a new app version ----------------
    void downloadApk(String url) {
        busy = true;
        Progress p = progress("Downloading the new Tangaza");
        new Thread(() -> {
            File dir = new File(act.getCacheDir(), "updates"); dir.mkdirs();
            File apk = new File(dir, "Tangaza.apk");
            try {
                download(url, apk, p, "Downloading / Birimo kuza");
                busy = false;
                act.runOnUiThread(() -> {
                    try { p.dialog.dismiss(); } catch (Exception e) { }
                    pendingApk = apk;
                    install();
                });
            } catch (Exception e) {
                fail(p, "The download did not finish.");
            }
        }).start();
    }

    /** Opens Android's Install screen. The first time, Android asks to allow Tangaza to install updates. */
    void install() {
        if (pendingApk == null || !pendingApk.isFile()) return;
        if (Build.VERSION.SDK_INT >= 26 && !act.getPackageManager().canRequestPackageInstalls()) {
            new AlertDialog.Builder(act).setTitle("One-time permission")
                    .setMessage("To install the update, allow Tangaza to install apps (only the first time). Then come back.\n\nEmerera Tangaza gushyiraho porogaramu (rimwe gusa), hanyuma ugaruke.")
                    .setPositiveButton("Open settings", (d, w) -> {
                        try { act.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + act.getPackageName()))); }
                        catch (Exception e) { act.startActivity(new Intent(Settings.ACTION_SECURITY_SETTINGS)); }
                    })
                    .setNegativeButton("Later", null).show();
            return;
        }
        Uri u = FileProvider.getUriForFile(act, "rw.tangaza.app.files", pendingApk);
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(u, "application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try { act.startActivity(i); pendingApk = null; }
        catch (Exception e) { Toast.makeText(act, "Could not open the installer.", Toast.LENGTH_LONG).show(); }
    }

    /** Called when the person comes back to Tangaza (for example from the permission screen). */
    void resume() {
        if (pendingApk != null) install();
        else { applyIfIdle(); check(false); }
    }

    // ---------------- helpers ----------------
    void download(String url, File to, Progress p, String word) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url + (url.contains("?") ? "&" : "?") + "t=" + System.currentTimeMillis()).openConnection();
        c.setConnectTimeout(10000); c.setReadTimeout(30000);
        if (c.getResponseCode() != 200) throw new IOException("http " + c.getResponseCode());
        long total = c.getContentLengthLong();
        File tmp = new File(to.getPath() + ".part");
        try (InputStream in = c.getInputStream(); OutputStream o = new FileOutputStream(tmp)) {
            copy(in, o, p == null ? null : (d) -> show(p, d, total, word), total);
        }
        if (to.exists()) to.delete();
        if (!tmp.renameTo(to)) throw new IOException("rename");
    }

    interface Tick { void at(long done); }

    static void copy(InputStream in, OutputStream o, Tick t, long total) throws IOException {
        byte[] b = new byte[64 * 1024]; int n; long done = 0, last = 0;
        while ((n = in.read(b)) > 0) {
            o.write(b, 0, n); done += n;
            if (t != null && (done - last > 128 * 1024 || done == total)) { last = done; t.at(done); }
        }
        if (t != null) t.at(done);
    }

    static String get(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(6000); c.setReadTimeout(8000);
        try (InputStream in = c.getInputStream()) { return readAll(in); }
    }

    static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream(); copy(in, o, null, 0); return o.toString("UTF-8");
    }

    static void deleteAll(File f) {
        if (f == null || !f.exists()) return;
        File[] k = f.listFiles();
        if (k != null) for (File x : k) deleteAll(x);
        f.delete();
    }
}
