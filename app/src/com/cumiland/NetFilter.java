package com.cumiland;

/**
 * Generischer Ad-/Tracker-Filter fuer WebViews: blockiert Requests an
 * bekannte Werbe- und Tracking-Domaains (Display, Video-, Popup-Netzwerke
 * der Adult-Branche inklusive). Spart auf werbunglastigen Seiten (AWM-Netz)
 * enorm CPU/Speicher - der TV-WebView stirbt sonst am Werbe-Aufwand.
 * Reine Domain-Suffix-Pruefung: Content-Domains werden nie getroffen,
 * /out/-Redirects und Video-CDNs sind nicht in der Liste.
 */
public class NetFilter {

    private static final String[] AD_HOSTS = {
            // Google-Werbung/Analytics
            "doubleclick.net", "googlesyndication.com", "googletagmanager.com",
            "googletagservices.com", "google-analytics.com", "analytics.google.com",
            "adservice.google.com",
            // Programmatic / Ad-Exchanges
            "adnxs.com", "adsrvr.org", "criteo.com", "criteo.net",
            "outbrain.com", "taboola.com", "revcontent.com", "scorecardresearch.com",
            "quantserve.com", "quantcast.com", "pubmatic.com", "openx.net",
            "rubiconproject.com", "indexww.com", "smartadserver.com",
            "advertising.com", "contextweb.com", "spotxchange.com",
            "springserve.com", "teads.tv", "sharethrough.com", "sovrn.com",
            "casalemedia.com", "33across.com", "yieldmo.com", "sonobi.com",
            "media.net", "adform.net", "adtech.com",
            // Adult-Ad-Netzwerke (Popup/Malvertising-Quellen)
            "trafficjunky.com", "trafficjunky.net", "exoclick.com",
            "magsrv.com", "pemsrv.com",
            "trafficfactory.com", "adsterra.com", "juicyads.com",
            "hilltopads.net", "popads.net", "popcash.net", "propellerads.com",
            "twinred.com", "advertica.com", "adnium.com", "plugrush.com",
            "adblade.com", "clicksor.com", "tsyndicate.com", "adcash.com",
            "bitmedia.io", "ero-advertising.com", "exdynsrv.com",
            "adtrac.com", "trafficz.com", "adsupply.com",
            // Tracker/Analytics allgemein
            "hotjar.com", "fullstory.com", "mouseflow.com", "crazyegg.com",
            "facebook.net", "graph.facebook.com",
            "bat.bing.com", "px.ads.linkedin.com",
            "demdex.net", "omtrdc.net", "everesttech.net", "krxd.net",
            "agkn.com", "go-mpulse.net", "newrelic.com", "nr-data.net",
            "segment.io", "segment.com", "mixpanel.com", "amplitude.com",
            "branch.io", "appsflyer.com", "adjust.com", "singular.net",
            "chartbeat.com", "parsely.com", "comscore.com",
            "adobedtm.com", "2o7.net", "kargo.com", "lijit.com",
            "bidswitch.net", "mgid.com", "zergnet.com",
            "disqus.com", "disquscdn.com", "tealiumiq.com",
            "ensighten.com", "optimizely.com", "heap.io",
            "kissmetrics.com", "clicky.com", "statcounter.com", "histats.com"
    };

    public static boolean isAdUrl(String url) {
        if (url == null) return false;
        try {
            String h = new java.net.URL(url).getHost();
            if (h == null) return false;
            h = h.toLowerCase(java.util.Locale.US);
            for (String d : AD_HOSTS) {
                if (h.equals(d) || h.endsWith("." + d)) return true;
            }
        } catch (Exception ignored) { }
        return false;
    }

    /**
     * Block-Antwort: leeres text/plain ist fuer Anti-Adblock-Bait
     * erkenbar (leereres Skript/ Bild ohne Dimensions-Falle).
     * Stattdessen typgerechte Mini-Antworten: gueltiges JS, 1x1-GIF,
     * leeres CSS - Requests "funktionieren" also aus Sicht der
     * Seite, ohne dass echte Werbe-Inhalte laden.
     */
    public static android.webkit.WebResourceResponse blockedResponse(String url) {
        String u = url == null ? "" : url.toLowerCase(java.util.Locale.US);
        String path = u;
        try { path = new java.net.URL(u).getPath(); } catch (Exception ignored) {}
        if (path == null) path = "";
        try {
            if (path.endsWith(".js") || path.contains(".js?") || path.endsWith(".json")) {
                // Anti-Adblock setzt auf canRunAds-Flag (AdMirai u.a.)
                return new android.webkit.WebResourceResponse("text/javascript", "utf-8",
                        new java.io.ByteArrayInputStream(
                                "window.canRunAds=window.canRunAds||true;".getBytes("UTF-8")));
            }
            if (path.matches(".*\\.(png|jpe?g|gif|webp|svg|ico|avif)(\\?.*)?$")) {
                // 1x1 transparentes GIF - Bild-Bait prueft naturalWidth>0
                byte[] gif = android.util.Base64.decode(
                        "R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7", 0);
                return new android.webkit.WebResourceResponse("image/gif", "utf-8",
                        new java.io.ByteArrayInputStream(gif));
            }
            if (path.endsWith(".css")) {
                return new android.webkit.WebResourceResponse("text/css", "utf-8",
                        new java.io.ByteArrayInputStream(new byte[0]));
            }
        } catch (Exception ignored) {}
        return new android.webkit.WebResourceResponse("text/plain", "utf-8",
                new java.io.ByteArrayInputStream(new byte[0]));
    }
}
