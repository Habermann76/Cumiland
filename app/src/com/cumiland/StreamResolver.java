package com.cumiland;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
        String direct = bestOf(collectMedia(html));
        if (direct != null) return direct;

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
