package com.cumiland;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Update-Check gegen GitHub-Releases + Download + Install-Intent. */
public class UpdateChecker {

    public interface Result { void onResult(String latestVer, String apkUrl); }
    public interface Progress { void onProgress(long done, long total); }

    private static final String API =
            "https://api.github.com/repos/Habermann76/Cumiland/releases/latest";

    /** background-thread safe: ruft Result auf ANY thread auf. */
    public static void checkLatest(final Context ctx, final Result cb) {
        new Thread(new Runnable() { public void run() {
            String ver = null, url = null;
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(API).openConnection();
                c.setConnectTimeout(8000); c.setReadTimeout(10000);
                c.setRequestProperty("Accept", "application/vnd.github+json");
                c.setRequestProperty("User-Agent", "Cumiland/" + versionName(ctx));
                if (c.getResponseCode() == 200) {
                    InputStream in = c.getInputStream();
                    byte[] b = new byte[65536]; int n, len = 0;
                    byte[] all = new byte[262144];
                    while ((n = in.read(b)) > 0 && len < all.length) {
                        System.arraycopy(b, 0, all, len, n); len += n;
                    }
                    in.close();
                    JSONObject root = new JSONObject(new String(all, 0, len, "UTF-8"));
                    String tag = root.optString("tag_name", "");
                    JSONArray assets = root.optJSONArray("assets");
                    if (assets != null) {
                        for (int i = 0; i < assets.length(); i++) {
                            JSONObject a = assets.optJSONObject(i);
                            if (a != null && a.optString("name", "").toLowerCase().endsWith(".apk")) {
                                url = a.optString("browser_download_url", "");
                                break;
                            }
                        }
                    }
                    ver = tag.startsWith("v") ? tag.substring(1) : tag;
                }
            } catch (Exception ignored) {} finally { if (c != null) c.disconnect(); }
            final String fv = ver, fu = url;
            cb.onResult(fv, fu);
        }}).start();
    }

    public static String versionName(Context ctx) {
        try {
            return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Exception e) { return "0"; }
    }

    /** true wenn latest > aktuell (numerischer Vergleich). */
    public static boolean isNewer(String latest, String current) {
        if (latest == null || latest.isEmpty()) return false;
        String[] a = latest.split("\\."), b = current.split("\\.");
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int x = i < a.length ? parseInt(a[i]) : 0;
            int y = i < b.length ? parseInt(b[i]) : 0;
            if (x != y) return x > y;
        }
        return false;
    }

    private static int parseInt(String s) {
        try { return Integer.parseInt(s.replaceAll("[^0-9]", "")); }
        catch (Exception e) { return 0; }
    }

    /** Lädt APK nach cacheDir/update.apk. Progress auf ANY thread. */
    public static boolean download(final Context ctx, final String url, final Progress cb) {
        HttpURLConnection c = null;
        try {
            java.io.File out = new java.io.File(ctx.getCacheDir(), "update.apk");
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(10000); c.setReadTimeout(20000);
            c.setInstanceFollowRedirects(true);
            if (c.getResponseCode() != 200) return false;
            long total = c.getContentLengthLong();
            InputStream in = c.getInputStream();
            OutputStream os = new java.io.FileOutputStream(out);
            byte[] buf = new byte[65536]; int n; long done = 0;
            while ((n = in.read(buf)) > 0) {
                os.write(buf, 0, n); done += n;
                if (cb != null) cb.onProgress(done, total);
            }
            os.close(); in.close();
            return out.length() > 100000;
        } catch (Exception e) { return false; }
        finally { if (c != null) c.disconnect(); }
    }

    /** Install-Intent (UpdateProvider-Uri). false = unknown-sources nötig. */
    public static boolean install(Context ctx) {
        if (Build.VERSION.SDK_INT >= 26
                && !ctx.getPackageManager().canRequestPackageInstalls()) {
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + ctx.getPackageName()));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
            } catch (Exception ignored) {}
            return false;
        }
        try {
            java.io.File apk = new java.io.File(ctx.getCacheDir(), "update.apk");
            if (!apk.exists()) return false;
            Uri uri = Uri.parse("content://" + ctx.getPackageName() + ".updateprovider/update.apk");
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            ctx.startActivity(i);
            return true;
        } catch (Exception e) { return false; }
    }
}
