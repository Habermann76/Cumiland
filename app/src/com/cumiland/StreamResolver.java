package com.cumiland;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.json.JSONObject;

/**
 * Loest die direkte Video-URL auf:
 * 1) Video-Seite -> direkte Medien-URLs (mp4/m3u8) im HTML
 * 2) otherwise iframe-Embeds (Player-Domains) -> dort medya-URL suchen
 * Funktioniert bei den meisten Tube-Sites, die externe Player einbinden.
 */
public class StreamResolver {

    // direkte Medien-URLs (query erlaubt, Thumbnail-.mp4/-Verzeichnis ausgenommen)
    private static final Pattern MEDIA_URL = Pattern.compile(
            "https?://[^\"'\\s<>()]+?\\.(?:mp4|m3u8|webm)/?(?:\\?[^\"'\\s<>()]*)?",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern IFRAME_SRC = Pattern.compile(
            "<iframe\\b[^>]*?\\bsrc\\s*=\\s*[\"']([^\"']+)[\"']",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SOURCE_SRC = Pattern.compile(
            "<(?:source|video|embed)\\b[^>]*?\\bsrc\\s*=\\s*[\"']([^\"']+)[\"']",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern FILE_PROP = Pattern.compile(
            "(?:file|video_url|videoUrl|src|source|hls|mp4)\\s*[:=]\\s*[\"']([^\"']+\\.(?:mp4|m3u8|webm)[^\"']*)[\"']",
            Pattern.CASE_INSENSITIVE);

    private static final int MAX_EMBEDS = 3;
    private static final int MAX_CHOICES = 6;

    // Eporner: Player holt signierte CDN-Quellen ueber /xhr/video/<vid>;
    // der hash im HTML (32 Hex) wird in 4x8er-Stuecke base16->base36
    // gewandelt (Algorithmus aus vjs858.js)
    private static final Pattern EP_VID_URL = Pattern.compile("/video-([A-Za-z0-9]{6,})/");
    private static final Pattern EP_VID_CFG = Pattern.compile("EP\\.video\\.player\\.vid\\s*=\\s*'([^']+)'");
    private static final Pattern EP_HASH_CFG = Pattern.compile("EP\\.video\\.player\\.hash\\s*=\\s*'([0-9a-fA-F]{32})'");
    private static final Pattern RES_P = Pattern.compile("(\\d{3,4})p");

    /** Alle gefundenen Kandidaten: direkte Medien-URLs + Player-iFrames. */
    public static class Result {
        public final List<String> streams = new ArrayList<>(); // sortiert, beste zuerst
        public final List<String> embeds = new ArrayList<>();  // absolutisierte iFrame-URLs
    }

    /** Gibt die direkt spielbare URL zurueck oder null. */
    public static String resolve(String pageUrl, ProxyManager pm) {
        // Direkte Medien-URL (z.B. M3U-Playlist-Eintrag) -> sofort
        if (isMedia(pageUrl) && looksPlayable(pageUrl)) return pageUrl;
        String html;
        try { html = pm.fetchText(pageUrl); }
        catch (Exception e) {
            android.util.Log.w("Cumiland", "stream-resolve fetch fail: " + e.getMessage());
            return null;
        }
        if (html == null) {
            android.util.Log.w("Cumiland", "stream-resolve: leere Antwort");
            return null;
        }

        // 1) Direkt im Seiten-HTML
        if (isEporner(pageUrl)) {
            List<String> ep = epornerStreams(pageUrl, html, pm);
            if (!ep.isEmpty()) return ep.get(0);
        }
        String direct = bestOf(collectMedia(html));
        if (direct != null) return direct;

        // Search69-Mirror (hornyhill.st): jwplayer-Seite ohne eigene
        // Quellen -> Stream-API serverseitig aufloesen lassen
        if (isSearch69Mirror(pageUrl)) {
            List<String> s69 = Search69Api.streams(pageUrl, pm);
            if (!s69.isEmpty()) return s69.get(0);
        }

        // XMedia-API (eporner/xhamster): aufgeloeste Quality-Quellen,
        // bei xhamster die primaere Quelle (HLS bis 4K)
        if (XMediaApi.isStreamHost(pageUrl)) {
            List<String> xs = XMediaApi.streams(pageUrl, pm);
            if (!xs.isEmpty()) return xs.get(0);
        }

        // 2) Player-iFrames (External Hosts bevorzugt)
        Result r = collect(pageUrl, html);
        int tried = 0;
        for (String emb : r.embeds) {
            if (tried++ >= MAX_EMBEDS) break;
            String eh;
            try { eh = pm.fetchText(emb); } catch (Exception e) { continue; }
            if (eh == null) continue;
            String m = bestOf(collectMedia(eh));
            if (m != null) return absolutize(m, emb);
        }
        android.util.Log.i("Cumiland", "stream-resolve: kein Stream (embeds=" + r.embeds.size()
                + ", html=" + html.length() + "b)");
        return null;
    }

    /**
     * Variant mit Auswahl: alle direkten Medien-Kandidaten (sortiert) plus
     * iFrame-Player-URLs. PlayerActivity zeigt daraus einen Fernbedienungs-
     * Waehler; ohne Treffer ist die Liste leer (-> WebView-Fallback).
     */
    public static Result resolveAll(String pageUrl, ProxyManager pm) {
        Result r = new Result();
        if (isMedia(pageUrl) && looksPlayable(pageUrl)) {
            r.streams.add(pageUrl);
            return r;
        }
        String html;
        try { html = pm.fetchText(pageUrl); }
        catch (Exception e) {
            android.util.Log.w("Cumiland", "stream-resolve fetch fail: " + e.getMessage());
            return r;
        }
        if (html == null) {
            android.util.Log.w("Cumiland", "stream-resolve: leere Antwort");
            return r;
        }
        r = collect(pageUrl, html);
        // Player-Embeds vorab aufloesen: statt nackter "Player · host"-
        // Links im Wyhler echte Streams mit Aufloesung zeigen. Nur was
        // nicht aufloest, bleibt als Player-Link (max 3).
        if (!r.embeds.isEmpty()) {
            List<String> kept = new ArrayList<>();
            int tried = 0;
            for (String emb : r.embeds) {
                if (tried++ >= MAX_EMBEDS) { kept.add(emb); continue; }
                String eh = null;
                try { eh = pm.fetchText(emb); } catch (Exception ignored) {}
                String m = eh == null ? null : bestOf(collectMedia(eh));
                if (m != null) {
                    m = absolutize(m, emb);
                    if (m != null && !r.streams.contains(m)) r.streams.add(m);
                } else {
                    kept.add(emb);
                }
            }
            r.embeds.clear();
            for (int i = 0; i < kept.size() && i < MAX_EMBEDS; i++) r.embeds.add(kept.get(i));
        }
        // Streams global nach Score sortieren (Merge aus Seite + Embeds)
        r.streams.sort((a, b) -> Integer.compare(score(b), score(a)));
        // Eporner: die /xhr/video/-Quellen sind autoritativ (signierte
        // CDN-URLs je Aufloesung) - voran stellen, toten gvideo-Altlink
        // (403) entfernen
        if (isEporner(pageUrl)) {
            List<String> ep = epornerStreams(pageUrl, html, pm);
            if (!ep.isEmpty()) {
                List<String> merged = new ArrayList<>(ep);
                for (String u : r.streams)
                    if (!u.contains("gvideo.eporner.com") && !merged.contains(u)) merged.add(u);
                r.streams.clear();
                r.streams.addAll(merged);
            }
        }
        // Search69: hornyhill.st-Mirrors immer, andere /video/<id>-
        // Seiten nur wenn sonst nichts gefunden (spare API-Aufruf)
        boolean s69 = isSearch69Mirror(pageUrl)
                || (r.streams.isEmpty() && r.embeds.isEmpty()
                    && pageUrl.matches("(?i)https?://[^/]+/video/\\d+.*"));
        if (s69) {
            List<String> sv = Search69Api.streams(pageUrl, pm);
            if (!sv.isEmpty()) {
                List<String> merged = new ArrayList<>(sv);
                for (String u : r.streams) if (!merged.contains(u)) merged.add(u);
                r.streams.clear();
                r.streams.addAll(merged);
            }
        }
        // XMedia-API: serverseitig aufgeloeste Quellen fuer eporner/
        // xhamster (eporner MP4, xhamster HLS bis 2160p, Quality-
        // sortiert). Bei xhamster primaer, bei eporner ergaenzend
        // zum eigenen XHR-Pfad (Dedupe via contains).
        if (XMediaApi.isStreamHost(pageUrl)) {
            List<String> xs = XMediaApi.streams(pageUrl, pm);
            if (!xs.isEmpty()) {
                List<String> merged = new ArrayList<>(xs);
                for (String u : r.streams) if (!merged.contains(u)) merged.add(u);
                r.streams.clear();
                r.streams.addAll(merged);
            }
        }
        return r;
    }

    private static Result collect(String pageUrl, String html) {
        Result r = new Result();
        List<String> cands = collectMedia(html);
        // Dedupe + Top-N
        java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<>();
        for (String u : cands) {
            if (seen.add(u)) r.streams.add(u);
            if (r.streams.size() >= MAX_CHOICES) break;
        }
        for (String emb : iframeSrcs(html)) {
            if (emb.startsWith("//")) emb = "https:" + emb;
            if (!emb.toLowerCase().startsWith("http")) continue;
            emb = absolutize(emb, pageUrl);
            if (emb != null && seen.add(emb)) r.embeds.add(emb);
            if (r.embeds.size() >= MAX_CHOICES) break;
        }
        return r;
    }

    /** Alle Medien-Kandidaten, sortiert nach Score (beste zuerst). */
    private static List<String> collectMedia(String html) {
        List<String> cands = new ArrayList<>();
        Matcher sm = SOURCE_SRC.matcher(html);
        while (sm.find()) {
            String u = clean(sm.group(1));
            if (isMedia(u) && looksPlayable(u)) cands.add(u);
        }
        Matcher fm = FILE_PROP.matcher(html);
        while (fm.find()) {
            String u = clean(fm.group(1));
            if (isMedia(u) && looksPlayable(u)) cands.add(u);
        }
        Matcher mm = MEDIA_URL.matcher(html);
        while (mm.find()) {
            String u = clean(mm.group());
            if (isMedia(u) && looksPlayable(u)) cands.add(u);
        }
        // Score absteigend (stabil: gleiche Scores behalten Fundreihenfolge)
        cands.sort((a, b) -> Integer.compare(score(b), score(a)));
        return cands;
    }

    private static String bestOf(List<String> sorted) {
        return sorted.isEmpty() ? null : sorted.get(0);
    }

    private static int score(String u) {
        int s = 0;
        String l = u.toLowerCase();
        // Signatur-/Token-Parameter = protected CDN-URL (3movs: v-acctoken, trendyporn: md5+expires)
        if (l.matches(".*[?&](v-acctoken|token|auth|sig|signature|expires|md5|e|h|policy|key)=[^&]*.*")) s += 4;
        // HQ bevorzugen: _lq/_sd/_preview/preview/screen/low sind Ableger
        if (l.matches(".*(_lq|_sd|_ld|preview|thumb|screen|mobile|low|sprite|teaser|trailer).*")) s -= 3;
        // Host-Bildserver (images./thumbs./static.) sind fast immer Previews
        String host = "";
        try { host = new java.net.URL(u).getHost().toLowerCase(); } catch (Exception ignored) {}
        if (host.matches(".*(image|images|img|thumb|static|poster|sprite|banner|logo|ads?).*")) s -= 4;
        if (host.matches(".*(video|cdn|stream|media|vdo|play).*")) s += 1;
        // m3u8/HLS ist stream-faehiger als progressives mp4
        if (l.contains(".m3u8")) s += 1;
        return s;
    }

    private static boolean isMedia(String u) {
        return u != null && u.matches("(?i)https?://.*\\.(mp4|m3u8|webm)/?(\\?.*)?$");
    }

    /** Thumbnail-Trick: /xyz.mp4/..mp4-3b.jpg, .jpg-Endung,
     *  /thumbs//preview/-Pfade und .mp4/-als-Verzeichnis rausfiltern. */
    private static boolean looksPlayable(String u) {
        String l = u.toLowerCase();
        if (l.contains("{") || l.contains("}")) return false;  // Template-Platzhalter
        String path = l.split("\\?", 2)[0];   // Query weg fuer Pfad-Checks
        if (path.contains("/favicon")) return false;
        if (path.matches(".*\\.mp4/.+")) return false;          // Thumb-Pfad-Muster (.mp4/<mehr>)
        if (path.matches(".*\\.(mp4|webm|m3u8)/$")) return false; // .mp4/ als "Verzeichnis" = Preview-Clip
        if (path.matches(".*\\.(jpg|jpeg|png|gif|webp)$")) return false;
        // Preview/Teaser-Dateinamen (xvideos: preview.mp4, 3movs: preview.mp4)
        if (path.matches("(?i).*/[^/]*(preview|teaser|trailer|sample|highlight|thumb)[^/]*\\.(mp4|webm|m3u8)$")) return false;
        // trailer NUR als Dateiname filtern - /trailer/ als Encode-Ordner
        // (flixcdn/AWM-Netz) ist das Hauptvideo, nicht der Trailer
        if (path.matches("(?i).*/(thumbs?|preview|sprite|poster|teaser|sample|highlight|gif)s?/.*")) return false;
        // Fehler-/Platzhalter-Videos (z.B. beemtube error-video.mp4,
        // das videoplayback als einzige "source" liefert)
        if (path.matches("(?i).*/[^/]*(error[-_ ]?(video|file|media|stream)|404|missing|placeholder|not[-_ ]?available|blank)[^/]*\\.(mp4|webm|m3u8)$")) return false;
        return true;
    }

    private static boolean isSearch69Mirror(String u) {
        try {
            return new java.net.URL(u).getHost().toLowerCase().endsWith("hornyhill.st");
        } catch (Exception e) { return false; }
    }

    private static boolean isEporner(String u) {
        try {
            return new java.net.URL(u).getHost().toLowerCase().endsWith("eporner.com");
        } catch (Exception e) { return false; }
    }

    /** Eporner-Video-Quellen aus der /xhr/video/-API (Signaturen sind
     *  IP-gebunden -> muss vom Geraet selbst geholt werden). */
    private static List<String> epornerStreams(String pageUrl, String html, ProxyManager pm) {
        List<String> out = new ArrayList<>();
        String vid = null;
        Matcher vm = EP_VID_URL.matcher(pageUrl);
        if (vm.find()) vid = vm.group(1);
        if (vid == null) {
            Matcher cm = EP_VID_CFG.matcher(html);
            if (cm.find()) vid = cm.group(1);
        }
        Matcher hm = EP_HASH_CFG.matcher(html);
        if (vid == null || !hm.find()) return out;
        String hash = epHashToBase36(hm.group(1));
        String xhr = "https://www.eporner.com/xhr/video/" + vid
                + "?hash=" + hash + "&domain=www.eporner.com&pixelRatio=1"
                + "&playerWidth=0&playerHeight=0&fallback=false&embed=false"
                + "&supportedFormats=hls,dash,h265,vp9,av1,mp4&_=" + System.currentTimeMillis();
        String body;
        try { body = pm.fetchText(xhr); }
        catch (Exception e) { return out; }
        if (body == null) return out;
        try {
            JSONObject j = new JSONObject(body);
            JSONObject sources = j.optJSONObject("sources");
            if (sources == null) return out;
            JSONObject mp4 = sources.optJSONObject("mp4");
            if (mp4 != null) {
                java.util.Iterator<String> it = mp4.keys();
                while (it.hasNext()) {
                    JSONObject q = mp4.optJSONObject(it.next());
                    if (q == null) continue;
                    String u = q.optString("src", null);
                    if (u != null && u.startsWith("http")) out.add(u);
                }
                // Aufloesung absteigend (JSON-Key-Reihenfolge ist nicht
                // garantiert): -1080p.mp4 / 720p im Pfad/Label
                out.sort((a, b) -> Integer.compare(resP(b), resP(a)));
            }
            JSONObject hls = sources.optJSONObject("hls");
            JSONObject auto = hls == null ? null : hls.optJSONObject("auto");
            if (auto != null) {
                String u = auto.optString("src", null);
                if (u != null) out.add(u);
                String f = auto.optString("srcFallback", null);
                if (f != null) out.add(f);
            }
        } catch (Exception ignored) {}
        return out;
    }

    private static int resP(String u) {
        Matcher m = RES_P.matcher(u == null ? "" : u);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    /** 32-stelliger Hex-Hash -> 4 Bloecke a 8 Hex -> je base36
     *  (Javascript: parseInt(substring,16).toString(36)). */
    private static String epHashToBase36(String hex) {
        StringBuilder sb = new StringBuilder(40);
        for (int i = 0; i + 8 <= hex.length(); i += 8) {
            try {
                sb.append(Long.toString(Long.parseLong(hex.substring(i, i + 8), 16), 36));
            } catch (Exception e) { return ""; }
        }
        return sb.toString();
    }

    private static String clean(String u) {
        return u == null ? null : u.trim().replaceAll("[),.;]+$", "");
    }

    private static List<String> iframeSrcs(String html) {
        List<String> out = new ArrayList<>();
        Matcher m = IFRAME_SRC.matcher(html);
        while (m.find() && out.size() < 8) out.add(m.group(1));
        return out;
    }

    private static String absolutize(String u, String base) {
        if (u == null) return null;
        if (u.startsWith("//")) return "https:" + u;
        if (u.startsWith("/")) {
            try {
                java.net.URL b = new java.net.URL(base);
                return b.getProtocol() + "://" + b.getHost() + u;
            } catch (Exception e) { return null; }
        }
        return u;
    }
}
