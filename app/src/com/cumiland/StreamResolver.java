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
            "https?://[^\"'\\s<>()]+?\\.(?:mp4|m3u8|webm)(?:\\?[^\"'\\s<>()]*)?",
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

    /** Gibt die direkt spielbare URL zurueck oder null. */
    public static String resolve(String pageUrl, ProxyManager pm) {
        String html;
        try { html = pm.fetchText(pageUrl); }
        catch (Exception e) { return null; }
        if (html == null) return null;

        // 1) Direkt im Seiten-HTML
        String direct = findMedia(html);
        if (direct != null) return direct;

        // 2) Player-iFrames (External Hosts bevorzugt)
        List<String> embeds = iframeSrcs(html);
        int tried = 0;
        for (String emb : embeds) {
            if (tried++ >= MAX_EMBEDS) break;
            if (emb.startsWith("//")) emb = "https:" + emb;
            if (!emb.toLowerCase().startsWith("http")) continue;
            // gleiche Domain+iFrames wie /embed/ zaehlen mit
            String eh;
            try { eh = pm.fetchText(emb); } catch (Exception e) { continue; }
            if (eh == null) continue;
            String m = findMedia(eh);
            if (m != null) return absolutize(m, emb);
        }
        return null;
    }

    private static String findMedia(String html) {
        // source/video/embed src zuerst (hoechste Qualitaet vom Player)
        Matcher sm = SOURCE_SRC.matcher(html);
        while (sm.find()) {
            String u = clean(sm.group(1));
            if (isMedia(u)) return u;
        }
        Matcher fm = FILE_PROP.matcher(html);
        while (fm.find()) {
            String u = clean(fm.group(1));
            if (isMedia(u)) return u;
        }
        Matcher mm = MEDIA_URL.matcher(html);
        while (mm.find()) {
            String u = clean(mm.group());
            if (isMedia(u) && looksPlayable(u)) return u;
        }
        return null;
    }

    private static boolean isMedia(String u) {
        return u != null && u.matches("(?i)https?://.*\\.(mp4|m3u8|webm)(\\?.*)?$");
    }

    /** Thumbnail-Trick: /xyz.mp4/..mp4-3b.jpg oder .jpg-Endung rausfiltern. */
    private static boolean looksPlayable(String u) {
        String l = u.toLowerCase();
        if (l.contains(".mp4/")) return false;         // Thumb-Pfad-Muster
        if (l.matches(".*\\.(jpg|jpeg|png|gif|webp)(\\?.*)?$")) return false;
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
