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
}
