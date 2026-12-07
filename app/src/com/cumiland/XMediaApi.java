package com.cumiland;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * XMedia-API (xmedia-api.ddns.me): inoffizielle Multi-Provider-API
 * von Inside4ndroid (XMEDIA-App). Nur 2 Provider - eporner + xhamster -
 * dafuer mit serverseitig aufgeloesten Streams: /details liefert
 * sources[] mit echten Qualitaets-Labels (eporner MP4, xhamster HLS
 * bis 2160p). Stream-URLs sind IP-gebunden bzw. zeitlich begrenzt
 * -> Aufloesung muss auf dem Geraet passieren (wie Search69).
 * Zusaetzlich: /api/categories = 68 kuratierte Tags, die als
 * Kategorie-Index der ?xm=-Pseudo-Sites dienen.
 * Endpunkte: /api/categories, /api/<prov>/search/<q>?page=N,
 * /api/<prov>/details/<id>.
 */
public class XMediaApi {

    private static final String API = "https://xmedia-api.ddns.me";
    private static final int MAX_VIDEOS = 60;

    /** ?xm=<provider> Pseudo-Site? */
    public static boolean isXMediaSite(String url) {
        if (url == null) return false;
        try {
            return new URL(url).getHost().toLowerCase().endsWith("xmedia-api.ddns.me");
        } catch (Exception e) { return false; }
    }

    /** Provider aus ?xm= ("eporner"|"xhamster") oder null. */
    public static String provider(String url) {
        String p = Search69Api.param(url, "xm");
        if (p == null) return null;
        p = p.toLowerCase();
        return (p.equals("eporner") || p.equals("xhamster")) ? p : null;
    }

    /** Stream-Host? eporner.com oder xhamster.com Video-Seiten. */
    public static boolean isStreamHost(String url) {
        if (url == null) return false;
        try {
            String h = new URL(url).getHost().toLowerCase();
            return h.endsWith("eporner.com") || h.endsWith("xhamster.com");
        } catch (Exception e) { return false; }
    }

    // ---------- Kategorien ----------

    /** /api/categories -> 68 Tags als Kategorien des ?xm=-Eintrags. */
    public static SiteScraper.Result categories(String prov, ProxyManager pm, String siteUrl) {
        SiteScraper.Result r = new SiteScraper.Result();
        String body = get(API + "/api/categories", pm);
        if (body == null) { r.error = "XMedia-API nicht erreichbar"; return r; }
        try {
            JSONObject j = new JSONObject(body);
            JSONArray arr = j.optJSONArray("data");
            if (arr == null) { r.error = "keine Kategorien"; return r; }
            for (int i = 0; i < arr.length(); i++) {
                String name = arr.optString(i, "").trim();
                if (name.isEmpty()) continue;
                SiteScraper.Category c = new SiteScraper.Category();
                c.name = name;
                c.url = siteUrl + (siteUrl.contains("?") ? "&" : "?") + "cat=" + Search69Api.enc(name);
                r.categories.add(c);
            }
            r.ok = !r.categories.isEmpty();
            if (!r.ok) r.error = "keine Kategorien in Antwort";
        } catch (Exception e) { r.error = "API-JSON Fehler: " + e.getMessage(); }
        return r;
    }

    // ---------- Suche / Kategorie-Videos ----------

    /**
     * /api/<prov>/search/<query>?page=N -> Videos. query ist equally
     * ein Kategorie-Tag als auch ein Freitext-Begriff (API nutzt
     * beides als Suchbegriff). Video.pageUrl = kanonische Seite
     * (eporner.com/video-... bzw. xhamster.com/videos/...), damit
     * StreamResolver + Fav/History normal funktionieren.
     */
    public static SiteScraper.Result videos(String prov, String query,
                                            ProxyManager pm, String pageUrl) {
        SiteScraper.Result r = new SiteScraper.Result();
        int curPage = 1;
        try {
            String p = Search69Api.param(pageUrl, "page");
            if (p != null) curPage = Integer.parseInt(p);
        } catch (Exception ignored) {}
        String apiUrl = API + "/api/" + prov + "/search/" + Search69Api.enc(query)
                + (curPage > 1 ? "?page=" + curPage : "");
        String body = get(apiUrl, pm);
        if (body == null) { r.error = "XMedia-API nicht erreichbar"; return r; }
        try {
            JSONObject j = new JSONObject(body);
            JSONArray arr = j.optJSONArray("data");
            if (arr == null || arr.length() == 0) { r.error = "keine Ergebnisse"; return r; }
            for (int i = 0; i < arr.length() && r.videos.size() < MAX_VIDEOS; i++) {
                JSONObject v = arr.optJSONObject(i);
                if (v == null) continue;
                String page = v.optString("link", "");
                String title = v.optString("title", "").trim();
                if (page.isEmpty() || title.isEmpty()) continue;
                SiteScraper.Video sv = new SiteScraper.Video();
                sv.title = title.length() > 140 ? title.substring(0, 140) : title;
                sv.pageUrl = page;
                sv.thumbUrl = v.optString("image", "");
                r.videos.add(sv);
            }
            r.ok = !r.videos.isEmpty();
            if (!r.ok) { r.error = "keine Videos in Antwort"; return r; }
            // API hat kein next_page-Feld: pagesize ~30, bei voller
            // Seite gibt es i.d.R. mehr -> page+1 als nextUrl
            // (leere Folgeseite endet die Kette von selbst)
            if (pageUrl != null) {
                String sep = pageUrl.contains("?") ? "&" : "?";
                r.nextUrl = pageUrl.replaceAll("([?&])page=\\d+", "$1page=" + (curPage + 1));
                if (!r.nextUrl.contains("page=")) r.nextUrl += sep + "page=" + (curPage + 1);
            }
        } catch (Exception e) { r.error = "API-JSON Fehler: " + e.getMessage(); }
        return r;
    }

    // ---------- Stream-Aufloesung ----------

    /**
     * pageUrl (eporner.com/xhamster.com) -> Video-ID extrahieren ->
     * /api/<prov>/details/<id> -> sources[] sortiert nach Aufloesung
     * absteigend. Liefert leere Liste bei Nicht-Treffern.
     */
    public static List<String> streams(String pageUrl, ProxyManager pm) {
        List<String> out = new ArrayList<>();
        String prov = null, id = null;
        try {
            String h = new URL(pageUrl).getHost().toLowerCase();
            if (h.endsWith("eporner.com")) {
                prov = "eporner";
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("/embed/([^/?#]+)").matcher(pageUrl);
                if (m.find()) id = m.group(1);
                if (id == null) {
                    m = java.util.regex.Pattern
                            .compile("/video-([A-Za-z0-9]+)/").matcher(pageUrl);
                    if (m.find()) id = m.group(1);
                }
            } else if (h.endsWith("xhamster.com")) {
                prov = "xhamster";
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("/embed/(xh[A-Za-z0-9]+)").matcher(pageUrl);
                if (m.find()) id = m.group(1);
                if (id == null) {
                    m = java.util.regex.Pattern
                            .compile("/videos/[^/?#]*?-(xh[A-Za-z0-9]+)").matcher(pageUrl);
                    if (m.find()) id = m.group(1);
                }
            }
        } catch (Exception ignored) {}
        if (prov == null || id == null) return out;
        String body = get(API + "/api/" + prov + "/details/" + Search69Api.enc(id), pm);
        if (body == null) return out;
        try {
            JSONObject j = new JSONObject(body);
            JSONObject data = j.optJSONObject("data");
            JSONArray arr = data == null ? null : data.optJSONArray("sources");
            if (arr == null) return out;
            List<String[]> tmp = new ArrayList<>(); // [url, quality]
            for (int i = 0; i < arr.length(); i++) {
                JSONObject s = arr.optJSONObject(i);
                if (s == null) continue;
                String u = s.optString("url", "");
                if (!u.startsWith("http")) continue;
                tmp.add(new String[]{u, s.optString("quality", "")});
            }
            tmp.sort((a, b) -> Integer.compare(resP(b[1]), resP(a[1])));
            for (String[] t : tmp) out.add(t[0]);
        } catch (Exception ignored) {}
        return out;
    }

    /** "2160p"->2160, "1080p"->1080, "720p"->720 ... */
    private static int resP(String q) {
        if (q == null) return 0;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(\\d{3,4})\\s*p").matcher(q.toLowerCase());
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    // ---------- HTTP ----------

    /** Alle API-Calls laufen hier ueber - direkter Fetch zuerst,
     *  bei Fehlschlag zusaetzlich pm.fetchText (Proxy/Relay-Pfad,
     *  falls der Direktweg z.B. am VPN-Tunnel oder einer Firewall
     *  haengt). */
    private static String get(String urlStr, ProxyManager pm) {
        String body = getDirect(urlStr);
        if (body != null) return body;
        try {
            body = pm == null ? null : pm.fetchText(urlStr);
            if (body != null) return body;
        } catch (Exception ignored) {}
        return null;
    }

    private static String getDirect(String urlStr) {
        HttpURLConnection c = null;
        try {
            URL u = new URL(urlStr);
            c = (HttpURLConnection) u.openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(90000);
            c.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                            + "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36");
            c.setRequestProperty("Accept", "application/json,*/*;q=0.8");
            c.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
            int code = c.getResponseCode();
            if (code >= 400) {
                android.util.Log.w("Cumiland", "xmedia http " + code + ": " + urlStr);
                return null;
            }
            InputStream in = c.getInputStream();
            if (in == null) return null;
            return readAll(in);
        } catch (Exception e) {
            android.util.Log.w("Cumiland", "xmedia fetch fail: " + urlStr + " -> " + e.getMessage());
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
