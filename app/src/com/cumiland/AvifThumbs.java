package com.cumiland;

/**
 * AVIF-Thumbnails: Diverse Search69-CDNs liefern AVIF-Bilder
 * (ftypavif-Magic) unter .jpg-Endung - BitmapFactory UND
 * ImageDecoder auf dem Bravia (kein AV1-Codec) koennen das nicht.
 * Betroffene Hosts werden nach erstem Fund gemerkt; die UI
 * zeigt fuer diese Thumbs eine Mini-WebView (Chromium kann AVIF).
 */
public class AvifThumbs {

    private static final java.util.Set<String> HOSTS =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    /** Ist der Host als AVIF-Lieferant bekannt? */
    public static boolean isAvifHost(String url) {
        try {
            String h = new java.net.URL(url).getHost();
            return h != null && HOSTS.contains(h.toLowerCase(java.util.Locale.US));
        } catch (Exception e) { return false; }
    }

    /**
     * Magic-Bytes pruefen: ISO-BMFF-Box "ftyp" + Brand "avif".
     * Bei Treffer Host merken und true liefern.
     */
    public static boolean markIfAvif(String url, byte[] data) {
        if (data == null || data.length < 12) return false;
        boolean avif = data[4] == 'f' && data[5] == 't' && data[6] == 'y' && data[7] == 'p'
                && data[8] == 'a' && data[9] == 'v' && data[10] == 'i' && data[11] == 'f';
        if (!avif) return false;
        try {
            String h = new java.net.URL(url).getHost();
            if (h != null) HOSTS.add(h.toLowerCase(java.util.Locale.US));
        } catch (Exception ignored) {}
        return true;
    }
}
