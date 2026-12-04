package com.cumiland;

import android.content.Context;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Live-Statuscheck aller Sites: pingt jede Site-URL direkt an und
 * schreibt das Ergebnis in UserStore.site_status - ersetzt also die
 * alte (ggf. veraltete) site-status.json-/Lern-Markierung durch einen
 * frischen Messwert. Erkennung: HTTP-Code + Body-Marker.
 */
public class SiteStatusCheck {

    public interface Callback {
        void onProgress(int done, int total);
        void onDone(int checked, int ok, int geo, int down, int login, int leer);
    }

    private static final int THREADS = 12;

    public static void run(final Context c, final List<Site> sites, final Callback cb) {
        final int total = sites.size();
        final AtomicInteger done = new AtomicInteger();
        final AtomicInteger nOk = new AtomicInteger(), nGeo = new AtomicInteger(),
                nDown = new AtomicInteger(), nLogin = new AtomicInteger(), nLeer = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        for (final Site s : sites) {
            pool.execute(new Runnable() {
                public void run() {
                    String st = check(c, s);
                    UserStore.setSiteStatus(c, s.id, st);
                    if (UserStore.ST_OK.equals(st)) nOk.incrementAndGet();
                    else if (UserStore.ST_GEO.equals(st)) nGeo.incrementAndGet();
                    else if (UserStore.ST_LOGIN.equals(st)) nLogin.incrementAndGet();
                    else if (UserStore.ST_EMPTY.equals(st)) nLeer.incrementAndGet();
                    else nDown.incrementAndGet();
                    int d = done.incrementAndGet();
                    if (cb != null) cb.onProgress(d, total);
                }
            });
        }
        pool.shutdown();
        new Thread(new Runnable() {
            public void run() {
                try { pool.awaitTermination(10, TimeUnit.MINUTES); }
                catch (InterruptedException ignored) {}
                if (cb != null) cb.onDone(total, nOk.get(), nGeo.get(),
                        nDown.get(), nLogin.get(), nLeer.get());
            }
        }, "site-status-wait").start();
    }

    /** Einzelcheck: HTTP-Code + erste ~24KB Body auf Block-Marker. */
    static String check(Context c, Site s) {
        HttpURLConnection conn = null;
        try {
            String u = s.url;
            if (u == null || u.isEmpty()) return UserStore.ST_BROKEN;
            if (!u.startsWith("http")) u = "https://" + u;
            conn = (HttpURLConnection) new URL(u).openConnection();
            conn.setConnectTimeout(7000);
            conn.setReadTimeout(9000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 "
                            + "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36");
            conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*;q=0.8");
            conn.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
            int code = conn.getResponseCode();
            if (code == 401) return UserStore.ST_LOGIN;
            if (code == 403 || code == 451) return UserStore.ST_GEO;
            if (code >= 400) return UserStore.ST_BROKEN;
            // 2xx/3xx: Body-Anfang auf Geo-/Login-Marker scannen
            InputStream in = conn.getInputStream();
            byte[] buf = new byte[24576];
            int n = in.read(buf);
            try { in.close(); } catch (Exception ignored) {}
            if (n <= 0) return UserStore.ST_EMPTY;
            String head = new String(buf, 0, n, "UTF-8").toLowerCase();
            if (contains(head, "not available in your country")
                    || contains(head, "geo-block") || contains(head, "geo block")
                    || contains(head, "access denied") && contains(head, "country")
                    || contains(head, "unavailable in your region")
                    || contains(head, "content is not available")) {
                return UserStore.ST_GEO;
            }
            if (contains(head, "please log in") || contains(head, "login required")
                    || contains(head, "you must be logged in")) {
                return UserStore.ST_LOGIN;
            }
            return UserStore.ST_OK;
        } catch (Exception e) {
            return UserStore.ST_BROKEN;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static boolean contains(String hay, String needle) {
        return hay != null && hay.contains(needle);
    }
}
