package com.cumiland;

/**
 * AVIF-Thumbnails: Diverse Search69-CDNs liefern AVIF-Bilder
 * (ftypavif-Magic) unter .jpg-Endung - BitmapFactory UND
 * ImageDecoder auf dem Bravia (kein AV1-Codec) koennen das nicht.
 * Betroffene Hosts werden nach erstem Fund gemerkt; die UI
 * zeigt fuer diese Thumbs eine Mini-WebView (Chromium kann AVIF).
 */
public class AvifThumbs {

    /**
     * WebView fuer AVIF-Thumbnails, die ALLE Touch-Events an den
     * Eltern-View durchreicht - sonst frisst die WebView Klicks
     * und D-Pad-Fokus, die Zelle ist dann nicht mehr antippbar.
     */
    public static class PassWebView extends android.webkit.WebView {
        public PassWebView(android.content.Context c) {
            super(c);
            setBackgroundColor(0xFF1A1A24);
            setClickable(false);
            setFocusable(false);
            android.webkit.WebSettings ws = getSettings();
            ws.setJavaScriptEnabled(false);
            ws.setMediaPlaybackRequiresUserGesture(true);
            setScrollContainer(false);
        }
        @Override public boolean dispatchTouchEvent(android.view.MotionEvent e) { return false; }
        @Override public boolean onInterceptTouchEvent(android.view.MotionEvent e) { return false; }
        @Override public boolean onTouchEvent(android.view.MotionEvent e) { return false; }
    }

    private static final java.util.Set<String> HOSTS =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    /**
     * Laedt die Bild-URL in die WebView so, dass sie die Zelle
     * vollstaendig fuellt (object-fit:cover wie CENTER_CROP),
     * statt als kleines zentriertes Dokument zu erscheinen.
     */
    public static void loadThumb(android.webkit.WebView w, String url) {
        String esc = url.replace("&", "&amp;").replace("\"", "&quot;")
                .replace("<", "&lt;").replace(">", "&gt;");
        String html = "<html><head><style>"
                + "html,body{margin:0;padding:0;background:#1a1a24;overflow:hidden}"
                + "img{width:100vw;height:100vh;object-fit:cover;display:block}"
                + "</style></head><body><img src=\"" + esc + "\"></body></html>";
        w.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null);
    }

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
