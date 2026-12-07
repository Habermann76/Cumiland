package com.cumiland;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Globale User-Daten (SharedPreferences "cumiland"):
 * - Suchbegriffe (einmal eingeben, auf jeder Site als Kategorie)
 * - Favorisierte Sites
 * - Favorisierte Videos
 */
public class UserStore {

    public static class FavSite {
        public String id, title, url, region;
        public FavSite(String id, String title, String url, String region) {
            this.id = id; this.title = title; this.url = url; this.region = region;
        }
    }

    public static class FavVideo {
        public String title, url, thumb;
        public FavVideo(String title, String url, String thumb) {
            this.title = title; this.url = url; this.thumb = thumb;
        }
    }

    private static final String PREFS = "cumiland";
    private static final String K_SEARCH = "search_terms";
    private static final String K_FAVSITES = "fav_sites";
    private static final String K_FAVVIDEOS = "fav_videos";

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ---------- Suchbegriffe ----------

    public static synchronized List<String> getSearchTerms(Context c) {
        List<String> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(sp(c).getString(K_SEARCH, "[]"));
            for (int i = 0; i < a.length(); i++) out.add(a.getString(i));
        } catch (Exception ignored) {}
        return out;
    }

    public static synchronized void setSearchTerms(Context c, List<String> terms) {
        try {
            JSONArray a = new JSONArray();
            for (String t : terms) if (t != null && !t.trim().isEmpty()) a.put(t.trim());
            sp(c).edit().putString(K_SEARCH, a.toString()).apply();
        } catch (Exception ignored) {}
    }

    public static synchronized void addSearchTerm(Context c, String term) {
        if (term == null || term.trim().isEmpty()) return;
        List<String> l = getSearchTerms(c);
        String t = term.trim();
        for (String x : l) if (x.equalsIgnoreCase(t)) return;
        l.add(0, t);
        setSearchTerms(c, l);
    }

    /** Begriff entfernen (Long-Press auf SUCHE-Kachel/Vorschlag). */
    public static synchronized void removeSearchTerm(Context c, String term) {
        if (term == null) return;
        List<String> l = getSearchTerms(c);
        boolean ch = false;
        for (int i = l.size() - 1; i >= 0; i--)
            if (l.get(i).equalsIgnoreCase(term.trim())) { l.remove(i); ch = true; }
        if (ch) setSearchTerms(c, l);
    }

    // ---------- Site-Favoriten ----------

    public static synchronized List<FavSite> getFavSites(Context c) {
        List<FavSite> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(sp(c).getString(K_FAVSITES, "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                out.add(new FavSite(o.optString("id"), o.optString("title"),
                        o.optString("url"), o.optString("region", "")));
            }
        } catch (Exception ignored) {}
        return out;
    }

    public static synchronized boolean isFavSite(Context c, String url) {
        for (FavSite f : getFavSites(c)) if (f.url.equals(url)) return true;
        return false;
    }

    public static synchronized void toggleFavSite(Context c, FavSite s) {
        List<FavSite> l = getFavSites(c);
        for (int i = 0; i < l.size(); i++) {
            if (l.get(i).url.equals(s.url)) { l.remove(i); saveFavSites(c, l); return; }
        }
        l.add(0, s);
        saveFavSites(c, l);
    }

    private static void saveFavSites(Context c, List<FavSite> l) {
        try {
            JSONArray a = new JSONArray();
            for (FavSite f : l) {
                JSONObject o = new JSONObject();
                o.put("id", f.id); o.put("title", f.title);
                o.put("url", f.url); o.put("region", f.region);
                a.put(o);
            }
            sp(c).edit().putString(K_FAVSITES, a.toString()).apply();
        } catch (Exception ignored) {}
    }

    // ---------- Video-Favoriten ----------

    public static synchronized List<FavVideo> getFavVideos(Context c) {
        List<FavVideo> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(sp(c).getString(K_FAVVIDEOS, "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                out.add(new FavVideo(o.optString("title"), o.optString("url"),
                        o.optString("thumb", "")));
            }
        } catch (Exception ignored) {}
        return out;
    }

    public static synchronized boolean isFavVideo(Context c, String url) {
        for (FavVideo f : getFavVideos(c)) if (f.url.equals(url)) return true;
        return false;
    }

    public static synchronized void toggleFavVideo(Context c, FavVideo v) {
        List<FavVideo> l = getFavVideos(c);
        for (int i = 0; i < l.size(); i++) {
            if (l.get(i).url.equals(v.url)) { l.remove(i); saveFavVideos(c, l); return; }
        }
        l.add(0, v);
        saveFavVideos(c, l);
    }

    private static void saveFavVideos(Context c, List<FavVideo> l) {
        try {
            JSONArray a = new JSONArray();
            for (FavVideo f : l) {
                JSONObject o = new JSONObject();
                o.put("title", f.title); o.put("url", f.url); o.put("thumb", f.thumb);
                a.put(o);
            }
            sp(c).edit().putString(K_FAVVIDEOS, a.toString()).apply();
        } catch (Exception ignored) {}
    }

    // ---------- Video-Player-Modus ----------

    /** exo = ExoPlayer direkt | web = WebView-Browser | ask = pro Video fragen. */
    public static final String VP_EXO = "exo";
    public static final String VP_WEB = "web";
    public static final String VP_ASK = "ask";

    public static String getVideoPlayerMode(Context c) {
        return sp(c).getString("video_player_mode", VP_EXO);
    }

    public static void setVideoPlayerMode(Context c, String mode) {
        sp(c).edit().putString("video_player_mode", mode).apply();
    }

    // ---------- Site-Status (Geo/Login/Defekt - "was funktioniert") ----------

    /** Status-Werte: ok | geo | login | broken | empty | noscript | ws */
    public static final String ST_OK = "ok";
    public static final String ST_GEO = "geo";
    public static final String ST_LOGIN = "login";
    public static final String ST_BROKEN = "broken";
    public static final String ST_EMPTY = "empty";
    public static final String ST_WS = "ws"; // nur per Auto Web-Scrape nutzbar

    private static final String K_SITESTATUS = "site_status";
    private static final String K_SITEMETHOD = "site_method";
    private static volatile boolean assetLoaded;

    /** Kurzes Markierungspraefix fuer die Site-Liste. */
    public static String marker(Context c, String siteId) {
        String s = getSiteStatus(c, siteId);
        switch (s == null ? "" : s) {
            case ST_GEO: return "[GEO] ";
            case ST_LOGIN: return "[LOGIN] ";
            case ST_BROKEN: return "[DOWN] ";
            case ST_EMPTY: return "[LEER] ";
            case ST_WS: return "[WS] ";
            default: return "";
        }
    }

    public static synchronized String getSiteStatus(Context c, String siteId) {
        if (siteId == null) return null;
        ensureAssetNotes(c);
        try {
            JSONObject o = new JSONObject(sp(c).getString(K_SITESTATUS, "{}"));
            String v = o.optString(siteId, null);
            return v == null || v.isEmpty() ? null : v;
        } catch (Exception e) { return null; }
    }

    public static synchronized void setSiteStatus(Context c, String siteId, String status) {
        if (siteId == null || status == null) return;
        ensureAssetNotes(c);
        try {
            JSONObject o = new JSONObject(sp(c).getString(K_SITESTATUS, "{}"));
            if (ST_OK.equals(status)) o.remove(siteId); else o.put(siteId, status);
            sp(c).edit().putString(K_SITESTATUS, o.toString()).apply();
        } catch (Exception ignored) {}
    }

    /** Gemessene Site-Qualitaet aus dem letzen Scrape ableiten + merken. */
    public static synchronized void noteScrapeResult(Context c, String siteId,
                                                     int videos, int cats, String error) {
        if (siteId == null || siteId.startsWith("fav")) return;
        if ("webscrape".equals(error)) {
            // Auto Web-Scrape hat geliefert -> eigener Status-Marker
            if (videos > 0 || cats > 0) setSiteStatus(c, siteId, ST_WS);
            return;
        }
        if (error != null) {
            String e = error.toLowerCase();
            if (e.contains("403") || e.contains("451") || e.contains("forbidden")
                    || e.contains("denied") || e.contains("captcha") || e.contains("cloudflare")) {
                setSiteStatus(c, siteId, ST_GEO); return;
            }
            if (e.contains("login") || e.contains("anmelden") || e.contains("password")) {
                setSiteStatus(c, siteId, ST_LOGIN); return;
            }
            if (e.contains("resolve host") || e.contains("unknownhost")
                    || e.contains("leere") || e.contains("keine eintraege")
                    || e.contains("nicht unterstuetzt")) {
                setSiteStatus(c, siteId, ST_BROKEN); return;
            }
            return; // unklarer Fehler -> alten Status behalten
        }
        if (videos <= 0 && cats <= 0) setSiteStatus(c, siteId, ST_EMPTY);
        else setSiteStatus(c, siteId, ST_OK);
    }

    // ---------- Site-Methode (Welcher Ladeweg funktioniert) ----------

    /** methods: "scrape" (HTML) | "ws" (Auto Web-Scrape) | "geo" (Auto-Modus) */
    public static synchronized String getSiteMethod(Context c, String siteId) {
        if (siteId == null) return null;
        try {
            JSONObject o = new JSONObject(sp(c).getString(K_SITEMETHOD, "{}"));
            String v = o.optString(siteId, null);
            return v == null || v.isEmpty() ? null : v;
        } catch (Exception e) { return null; }
    }

    public static synchronized void setSiteMethod(Context c, String siteId, String method) {
        if (siteId == null || method == null) return;
        try {
            JSONObject o = new JSONObject(sp(c).getString(K_SITEMETHOD, "{}"));
            o.put(siteId, method);
            sp(c).edit().putString(K_SITEMETHOD, o.toString()).apply();
        } catch (Exception ignored) {}
    }

    /** Einmalig die mitgelieferte site-status.json (Sweep-Ergebnisse) einspielen. */
    private static void ensureAssetNotes(Context c) {
        if (assetLoaded) return;
        assetLoaded = true;
        try {
            java.io.InputStream in = c.getAssets().open("site-status.json");
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            JSONObject asset = new JSONObject(bos.toString("UTF-8"));
            JSONObject cur = new JSONObject(sp(c).getString(K_SITESTATUS, "{}"));
            java.util.Iterator<String> it = asset.keys();
            boolean changed = false;
            while (it.hasNext()) {
                String k = it.next();
                if (!cur.has(k)) { cur.put(k, asset.getString(k)); changed = true; }
            }
            if (changed) sp(c).edit().putString(K_SITESTATUS, cur.toString()).apply();
        } catch (Exception ignored) {}
    }
}
