package com.cumiland;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Search69-API (69search.com/api/v1): Meta-Suchindex ueber 300+ Tube-
 * Sites. Endpunkte brauchen KEIN Login; Antworten sind langsam
 * (15-45s Server-Denkzeit) -> eigene Verbindung mit langen Timeouts
 * statt ProxyManager.fetchText (20s Read-Timeout waere zu knapp).
 * Videos zeigen auf hornyhill.st-Mirrors; deren Streams loest
 * /videos/stream serverseitig auf (signierte CDN-URLs, IP-gebunden
 * -> muss vom Geraet selbst geholt werden).
 */
public class Search69Api {

    private static final String API = "https://69search.com/api/v1";
    private static final int MAX_VIDEOS = 48;

    public static boolean isSearch69Site(String url) {
        if (url == null) return false;
        try {
            String h = new URL(url).getHost().toLowerCase();
            return h.equals("69search.com") || h.endsWith(".69search.com");
        } catch (Exception e) { return false; }
    }

    /** Query-Param eines URLs holen. */
    public static String param(String url, String key) {
        try {
            String q = new URL(url).getQuery();
            if (q == null) return null;
            for (String kv : q.split("&")) {
                int eq = kv.indexOf('=');
                if (eq > 0 && kv.substring(0, eq).equals(key))
                    return java.net.URLDecoder.decode(kv.substring(eq + 1), "UTF-8");
            }
        } catch (Exception ignored) {}
        return null;
    }

    // ---------- Index: alle Quellen als Kategorien ----------

    /** /sites -> Kategorien (eine pro Quell-Site, URL mit ?s69site=). */
    public static SiteScraper.Result index(ProxyManager pm) {
        SiteScraper.Result r = new SiteScraper.Result();
        String body = get(API + "/sites", pm);
        if (body == null) { r.error = "Search69-API nicht erreichbar"; return r; }
        try {
            JSONObject j = new JSONObject(body);
            JSONObject groups = j.optJSONObject("groups");
            if (groups == null) { r.error = "keine Gruppen in Antwort"; return r; }
            // TreeMap = alphabetisch sortiert (Domain als Name)
            Map<String, String> cats = new TreeMap<>();
            java.util.Iterator<String> git = groups.keys();
            while (git.hasNext()) {
                String g = git.next();
                JSONArray arr = groups.optJSONArray(g);
                if (arr == null) continue;
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject s = arr.optJSONObject(i);
                    if (s == null) continue;
                    String web = s.optString("website", "").trim();
                    if (web.isEmpty() || cats.containsKey(web)) continue;
                    cats.put(web, "https://69search.com/?s69site=" + enc(web));
                }
            }
            for (Map.Entry<String, String> e : cats.entrySet()) {
                SiteScraper.Category c = new SiteScraper.Category();
                c.name = e.getKey();
                c.url = e.getValue();
                r.categories.add(c);
            }
            r.ok = !r.categories.isEmpty();
            if (!r.ok) r.error = "keine Quellen gefunden";
        } catch (Exception e) { r.error = "API-JSON Fehler: " + e.getMessage(); }
        return r;
    }

    // ---------- Suche / Site-Index ----------

    /** /search?q= -> Videos (url = hornyhill.st-Mirror). */
    public static SiteScraper.Result search(String term, ProxyManager pm, String pageUrl) {
        return videos(API + "/search?q=" + enc(term), pm, pageUrl);
    }

    /** /sites/videos?website=<domain> -> Videos einer Quell-Site. */
    public static SiteScraper.Result siteVideos(String website, ProxyManager pm, String pageUrl) {
        return videos(API + "/sites/videos?website=" + enc(website), pm, pageUrl);
    }

    private static SiteScraper.Result videos(String apiUrl, ProxyManager pm, String pageUrl) {
        SiteScraper.Result r = new SiteScraper.Result();
        // Pagination: API liefert 48/Seite, ?page=N blaettert
        // (next_page im JSON). pageUrl = die 69search.com-URL mit
        // ?sq=/?s69site= - nextUrl zeigt auf die naechste Seite.
        int curPage = 1;
        try {
            String p = param(pageUrl, "page");
            if (p != null) curPage = Integer.parseInt(p);
        } catch (Exception ignored) {}
        if (curPage > 1) apiUrl += "&page=" + curPage;
        String body = get(apiUrl, pm);
        if (body == null) { r.error = "Search69-API nicht erreichbar"; return r; }
        try {
            JSONObject j = new JSONObject(body);
            JSONArray arr = j.optJSONArray("results");
            if (arr == null) { r.error = "keine Ergebnisse"; return r; }
            for (int i = 0; i < arr.length() && r.videos.size() < MAX_VIDEOS; i++) {
                JSONObject v = arr.optJSONObject(i);
                if (v == null) continue;
                String page = v.optString("url", "");
                String title = v.optString("title", "").trim();
                if (page.isEmpty() || title.isEmpty()) continue;
                SiteScraper.Video sv = new SiteScraper.Video();
                sv.title = title.length() > 140 ? title.substring(0, 140) : title;
                sv.pageUrl = page;
                sv.thumbUrl = v.optString("poster", v.optString("thumb", ""));
                r.videos.add(sv);
            }
            r.ok = !r.videos.isEmpty();
            if (!r.ok) r.error = "keine Videos in Antwort";
            // naechste API-Seite als "Weiter laden"-URL (page-Param hoch)
            int next = j.optInt("next_page", 0);
            if (next > 0 && r.ok && pageUrl != null) {
                String sep = pageUrl.contains("?") ? "&" : "?";
                String np = param(pageUrl, "page");
                if (np != null) {
                    // page-Param schon vorhanden -> ersetzen
                    r.nextUrl = pageUrl.replaceAll("([?&])page=\\d+", "$1page=" + next);
                } else {
                    r.nextUrl = pageUrl + sep + "page=" + next;
                }
            }
        } catch (Exception e) { r.error = "API-JSON Fehler: " + e.getMessage(); }
        return r;
    }

    // ---------- Stream-Aufloesung ----------

    /**
     * /videos/stream?url=<hornyhill.st/video/...> -> sortierte Liste
     * direkter CDN-URLs (signiert, IP-gebunden). Labels ("720P HD",
     * "SD") werden in eine Sortierzahl uebersetzt.
     */
    public static List<String> streams(String pageUrl, ProxyManager pm) {
        List<String> out = new ArrayList<>();
        Map<String, Integer> score = new java.util.HashMap<>();
        String body = get(API + "/videos/stream?url=" + enc(pageUrl), pm);
        if (body == null) return out;
        try {
            JSONObject j = new JSONObject(body);
            JSONArray arr = j.optJSONArray("streams");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject s = arr.optJSONObject(i);
                    if (s == null) continue;
                    String u = s.optString("url", "");
                    if (!u.startsWith("http")) continue;
                    out.add(u);
                    score.put(u, labelScore(s.optString("label", "")));
                }
            }
            // playable-Variante sicherheitshalber dazu (oft identisch)
            JSONObject p = j.optJSONObject("playable");
            if (p != null) {
                String u = p.optString("url", "");
                if (u.startsWith("http") && !out.contains(u)) {
                    out.add(u);
                    score.put(u, labelScore(p.optString("label", "")));
                }
            }
        } catch (Exception ignored) {}
        // Aufloesung absteigend, Gleichstand = API-Reihenfolge
        final Map<String, Integer> sc = score;
        java.util.Collections.sort(out, (a, b) -> Integer.compare(sc.getOrDefault(b, 0), sc.getOrDefault(a, 0)));
        return out;
    }

    /** "720P HD" -> 720, "HD" -> 720, "SD" -> 360, "4K" -> 2160. */
    private static int labelScore(String label) {
        if (label == null) return 0;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(\\d{3,4})\\s*[pP]").matcher(label);
        if (m.find()) return Integer.parseInt(m.group(1));
        String l = label.toLowerCase();
        if (l.contains("4k") || l.contains("uhd")) return 2160;
        if (l.contains("hd") || l.contains("fhd")) return 720;
        if (l.contains("sd")) return 360;
        return 0;
    }

    // ---------- HTTP ----------

    static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); }
        catch (Exception e) { return s; }
    }

    /** Eigener Fetch mit langen Timeouts - API braucht 15-45s. */
    private static String get(String urlStr, ProxyManager pm) {
        HttpURLConnection c = null;
        try {
            URL u = new URL(urlStr);
            c = (HttpURLConnection) u.openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(120000);
            c.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                            + "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36");
            c.setRequestProperty("Accept", "application/json,*/*;q=0.8");
            c.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in == null) return null;
            String body = readAll(in);
            return code >= 400 ? null : body;
        } catch (Exception e) {
            android.util.Log.w("Cumiland", "search69 fetch fail: " + urlStr + " -> " + e.getMessage());
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        in.close();
        return bos.toString("UTF-8");
    }
}
