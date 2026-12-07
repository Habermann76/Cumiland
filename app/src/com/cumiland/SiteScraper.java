package com.cumiland;

import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Generischer HTML-Scraper: holt eine Tube-Site und extrahiert
 * Kategorien + Video-Eintraege (Titel, Seiten-URL, Thumbnail).
 * Regex-basiert, heuristisch - funktioniert bei den meisten
 * WP-/Custom-Tube-Sites, kann bei exotischen Layouts leer bleiben.
 */
public class SiteScraper {

    public static class Video {
        public String title;
        public String pageUrl;
        public String thumbUrl;
    }

    public static class Category {
        public String name;
        public String url;
    }

    public static class Result {
        public final List<Category> categories = new ArrayList<>();
        public final List<Video> videos = new ArrayList<>();
        public String nextUrl;
        public String searchTemplate; // URL mit {q}-Platzhalter, null = nicht gefunden
        public String finalUrl;       // URL die tatsächlich geliefert hat
        public String error;
        public boolean ok;
    }

    private static final Pattern A_TAG = Pattern.compile(
            "<a\\b[^>]*?href\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>(.*?)</a>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern IMG_TAG = Pattern.compile(
            "<img\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern IMG_SRC = Pattern.compile(
            "(data-srcset|data-src|data-original|data-lazy-src|data-thumb|data-image|data-webp|src)\\s*=\\s*[\"']([^\"']+)[\"']",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SRCSET = Pattern.compile(
            "srcset\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern TITLE_ATTR = Pattern.compile(
            "title\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern IMG_ALT = Pattern.compile(
            "alt\\s*=\\s*[\"']([^\"']*)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern BASE_TAG = Pattern.compile(
            "<base\\b[^>]*?href\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SCRIPT_STYLE = Pattern.compile(
            "<(script|style)\\b[^>]*>.*?</\\1>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern CAT_HINT = Pattern.compile(
            "(?i)(categor|tags?|genre|pornstar|model|channel|collection|playlist|album|/star|/pornstar|/model|/category|/tag|/genre|/channel)");
    // Streng: Kategorie nur bei eigenem Pfad-Segment (slug "hot-model-video" zaehlt nicht)
    private static final Pattern CAT_URL = Pattern.compile(
            "(?i)/(channels?|categor\\w*|tags?|genres?|pornstars?|models?|stars?|collections?|playlists?|albums?|performers?|actresses?|studios?)/?");
    private static final Pattern NEXT_HINT = Pattern.compile(
            "(?i)(rel\\s*=\\s*[\"']next|>\\s*(next|weiter|›|»|››|>|&rsaquo;)\\s*<)");
    private static final Pattern FILE_EXT = Pattern.compile(
            "(?i)\\.(mp4|webm|m3u8|jpg|jpeg|png|gif|webp)(\\?|#|$)");
    private static final Pattern STRIP_TAGS = Pattern.compile("<[^>]+>");
    private static final Pattern WS = Pattern.compile("\\s+");
    // UI-Muell-Titel: reine Qualitaets-Chips ("1080p", "1440p CC") -
    // tauchen als Filter-Leiste mit Bild auf (xvideos u.a.)
    private static final Pattern JUNK_TITLE = Pattern.compile(
            "(?i)^\\s*(\\d{3,4}\\s?p|4\\s?k|8\\s?k|uhd|fhd|hd|sd)\\s*"
                    + "(cc|sub|dub|hdr|60fps)?\\s*$");

    private static final int MAX_CATEGORIES = 40;
    private static final int MAX_VIDEOS = 80;

    public static Result scrape(String pageUrl, ProxyManager pm) {
        // Search69-API-Site: kein HTML-Scraping, sondern JSON-API.
        // ?sq=<begriff> = Suche, ?s69site=<domain> = Quell-Site-Index,
        // sonst der /sites-Ueberblick (alle Quellen als Kategorien).
        if (Search69Api.isSearch69Site(pageUrl)) {
            String sq = Search69Api.param(pageUrl, "sq");
            String s69site = Search69Api.param(pageUrl, "s69site");
            Result r;
            if (sq != null && !sq.isEmpty()) r = Search69Api.search(sq, pm, pageUrl);
            else if (s69site != null && !s69site.isEmpty()) r = Search69Api.siteVideos(s69site, pm, pageUrl);
            else r = Search69Api.index(pm);
            r.finalUrl = pageUrl;
            return r;
        }
        // XMedia-API-Pseudo-Site (?xm=eporner|xhamster): kein HTML,
        // sondern JSON-API. ?cat=<tag> = Kategorie-Video such,
        // ?q=<begriff> = Freitextsuche, sonst /api/categories.
        if (XMediaApi.isXMediaSite(pageUrl)) {
            String prov = XMediaApi.provider(pageUrl);
            Result r;
            if (prov == null) {
                r = new Result();
                r.error = "unbekannter Provider (?xm=)";
            } else {
                String cat = Search69Api.param(pageUrl, "cat");
                String q = Search69Api.param(pageUrl, "q");
                if (cat != null && !cat.isEmpty()) {
                    r = XMediaApi.videos(prov, cat, pm, pageUrl);
                } else if (q != null && !q.isEmpty()) {
                    r = XMediaApi.videos(prov, q, pm, pageUrl);
                } else {
                    r = XMediaApi.categories(prov, pm, pageUrl);
                }
            }
            r.finalUrl = pageUrl;
            return r;
        }
        Result r = new Result();
        r.finalUrl = pageUrl;
        String html;
        try {
            html = pm.fetchText(pageUrl);
        } catch (Exception e) {
            r.error = e.getMessage();
            return r;
        }
        if (html == null || html.length() < 200) {
            r.error = "leere/zu kleine Antwort";
            return r;
        }
        android.util.Log.i("Cumiland", "scrape " + pageUrl + " -> " + html.length() + "B"
                + " via=" + (pm.isTunnelUsed() ? "relay" : "direct")
                + " title=" + pageTitle(html));
        parse(html, pageUrl, r);
        r.ok = !r.videos.isEmpty() || !r.categories.isEmpty();
        if (!r.ok) r.error = "keine Eintraege gefunden (Site-Layout evtl. nicht unterstuetzt)";
        return r;
    }

    private static String pageTitle(String html) {
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("<title[^>]*>(.*?)</title>", java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.DOTALL)
                    .matcher(html);
            return m.find() ? m.group(1).replaceAll("\\s+", " ").trim() : "?";
        } catch (Exception e) { return "?"; }
    }

    private static void parse(String html, String pageUrl, Result r) {
        // Grobe Bereinigung
        html = SCRIPT_STYLE.matcher(html).replaceAll(" ");
        html = html.replaceAll("<!--[\\s\\S]*?-->", " ");

        // <base href> beruecksichtigen
        String base = pageUrl;
        Matcher bm = BASE_TAG.matcher(html);
        if (bm.find()) base = resolve(pageUrl, bm.group(1));

        Map<String, Video> videos = new LinkedHashMap<>();
        Map<String, Category> cats = new LinkedHashMap<>();

        Matcher m = A_TAG.matcher(html);
        while (m.find() && (videos.size() < MAX_VIDEOS || cats.size() < MAX_CATEGORIES)) {
            String href = m.group(1).trim();
            String inner = m.group(2);
            if (href.isEmpty() || href.startsWith("#") || href.toLowerCase().startsWith("javascript:")) continue;
            String abs;
            try { abs = resolve(base, href); } catch (Exception e) { continue; }
            if (abs == null || !abs.toLowerCase().startsWith("http")) continue;

            // Kategorie-URLs (channel/category/tag/...) sind NIE Videos,
            // auch wenn die Kachel ein Bild hat (z.B. Channel-Icons)
            boolean catUrl = CAT_URL.matcher(abs).find();
            boolean hasImg = IMG_TAG.matcher(inner).find();
            if (hasImg && !catUrl) {
                // Video-Kandidat - title-Attribut des <a>-Tags priorisieren
                String openTag = m.group(0);
                int gt = openTag.indexOf('>');
                if (gt > 0) openTag = openTag.substring(0, gt + 1);
                String aTitle = null;
                Matcher tm = TITLE_ATTR.matcher(openTag);
                if (tm.find()) aTitle = tm.group(1);
                Video v = extractVideo(inner, abs, pageUrl, aTitle);
                if (v != null && !videos.containsKey(v.pageUrl)) videos.put(v.pageUrl, v);
            } else {
                // Kategorie-Kandidat? (Tags aus inner entfernen - Karten
                // enthalten <img>/<div>, sonst >60 Zeichen -> alles verworfen)
                String text = cleanText(STRIP_TAGS.matcher(inner).replaceAll(" "));
                if (text.isEmpty() || text.length() > 60) continue;
                if (!CAT_HINT.matcher(abs).find() && !looksLikeCategory(text)) continue;
                if (FILE_EXT.matcher(abs).find()) continue;
                Category c = new Category();
                c.name = text;
                c.url = abs;
                cats.putIfAbsent(abs, c);
            }

            // Next-Link?
            if (r.nextUrl == null && NEXT_HINT.matcher(m.group(0)).find()) {
                if (!abs.equals(pageUrl)) r.nextUrl = abs;
            }
        }
        // rel="next" ohne Text-Match separat suchen
        if (r.nextUrl == null) {
            Matcher nm = Pattern.compile("<a\\b[^>]*?rel\\s*=\\s*[\"']next[\"'][^>]*?href\\s*=\\s*[\"']([^\"']+)", Pattern.CASE_INSENSITIVE).matcher(html);
            if (nm.find()) {
                try { r.nextUrl = resolve(base, nm.group(1)); } catch (Exception ignored) {}
            }
        }
        r.categories.addAll(cats.values());
        r.videos.addAll(videos.values());
        r.searchTemplate = detectSearchTemplate(html, base);
    }

    // ---------- Suche ----------

    private static final Pattern FORM_TAG = Pattern.compile(
            "<form\\b[^>]*>(.*?)</form>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern FORM_ACTION = Pattern.compile(
            "action\\s*=\\s*[\"']([^\"']*)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern INPUT_NAME = Pattern.compile(
            "<input\\b[^>]*?name\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern SEARCH_NAME = Pattern.compile(
            "(?i)^(q|s|query|search|keyword|term|keywords|text|word)$");

    private static final Pattern INPUT_TAG = Pattern.compile(
            "<input\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern FORM_METHOD = Pattern.compile(
            "method\\s*=\\s*[\"']?([^\"'\\s>]+)", Pattern.CASE_INSENSITIVE);

    private static String attr(String tag, String name) {
        Matcher m = Pattern.compile(name + "\\s*=\\s*[\"']([^\"']*)[\"']", Pattern.CASE_INSENSITIVE).matcher(tag);
        return m.find() ? m.group(1) : null;
    }

    /** Findet die Such-URL der Site aus einem <form>-Tag -> Template mit {q}.
     *  Beruecksichtigt hidden-Inputs (z.B. mode=search), sonst landen
     *  Suchanfragen auf einer generischen Landingpage. */
    private static String detectSearchTemplate(String html, String base) {
        Matcher fm = FORM_TAG.matcher(html);
        while (fm.find()) {
            String form = fm.group(0);
            String inner = fm.group(1);

            // Nur GET-Formulare (POST Such-Requests koennen wir nicht senden)
            Matcher mm = FORM_METHOD.matcher(form);
            String method = mm.find() ? mm.group(1) : "get";
            if (!method.equalsIgnoreCase("get")) continue;

            String action = "";
            Matcher am = FORM_ACTION.matcher(form);
            if (am.find()) action = am.group(1);
            if (action.isEmpty() || action.startsWith("#") || action.toLowerCase().startsWith("javascript")) {
                action = base;
            }
            String abs;
            try { abs = resolve(base, action); } catch (Exception e) { continue; }
            if (abs == null || !abs.toLowerCase().startsWith("http")) continue;

            // Inputs sammeln: Search-Feld -> {q}, hidden/andere mit Wert -> name=value
            String searchName = null;
            List<String> params = new ArrayList<>();
            Matcher im = INPUT_TAG.matcher(inner);
            while (im.find()) {
                String tag = im.group();
                String name = attr(tag, "name");
                if (name == null || name.isEmpty()) continue;
                String type = attr(tag, "type");
                if (type != null && (type.equalsIgnoreCase("submit") || type.equalsIgnoreCase("button")
                        || type.equalsIgnoreCase("image") || type.equalsIgnoreCase("reset"))) continue;
                String value = attr(tag, "value");
                if (searchName == null && SEARCH_NAME.matcher(name).matches()) {
                    searchName = name;
                } else if (value != null && !value.isEmpty()) {
                    params.add(name + "=" + value);
                }
            }
            if (searchName == null) continue;
            params.add(searchName + "={q}");

            String sep = abs.contains("?") ? "&" : "?";
            String templ = abs + sep + String.join("&", params);
            if (templ.toLowerCase().startsWith("http")) return templ;
        }
        return null;
    }

    /** Generic-Fallbacks falls kein Form gefunden wurde. */
    private static List<String> fallbackSearchUrls(String siteUrl, String term) {
        String t = enc(term);
        String b = siteUrl.endsWith("/") ? siteUrl.substring(0, siteUrl.length() - 1) : siteUrl;
        List<String> out = new ArrayList<>();
        out.add(b + "/?s=" + t);
        out.add(b + "/search/" + t + "/");
        out.add(b + "/search/" + t);
        out.add(b + "/?q=" + t);
        out.add(b + "/search?q=" + t);
        out.add(b + "/search/?q=" + t);
        out.add(b + "/tube/search/?q=" + t);
        return out;
    }

    private static String enc(String s) {
        try {
            return java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (Exception e) { return s; }
    }

    /**
     * Site-Suche: nutzt das erkannte Template, sonst Fallback-Patterns.
     * Gibt das erste Result mit Treffern zurueck.
     */
    public static Result search(String siteUrl, String term, String template, ProxyManager pm) {
        if (Search69Api.isSearch69Site(siteUrl)) {
            Result r = Search69Api.search(term, pm,
                    "https://69search.com/?sq=" + enc(term));
            r.finalUrl = siteUrl;
            return r;
        }
        if (XMediaApi.isXMediaSite(siteUrl)) {
            String prov = XMediaApi.provider(siteUrl);
            Result r = prov == null ? new Result() : XMediaApi.videos(prov, term, pm,
                    siteUrl + (siteUrl.contains("?") ? "&" : "?") + "q=" + enc(term));
            if (prov == null) r.error = "unbekannter Provider (?xm=)";
            r.finalUrl = siteUrl;
            return r;
        }
        List<String> candidates = new ArrayList<>();
        if (template != null && template.contains("{q}")) {
            candidates.add(template.replace("{q}", enc(term)));
        }
        candidates.addAll(fallbackSearchUrls(siteUrl, term));
        Result last = null;
        int tried = 0;
        for (String u : candidates) {
            if (tried++ >= 4) break; // nicht zu viele Requests pro Suche
            Result r = scrape(u, pm);
            if (r.ok) return r;
            last = r;
        }
        Result r = new Result();
        r.error = "keine Suchergebnisse (" + (last != null && last.error != null ? last.error : "?") + ")";
        return r;
    }

    /**
     * Schnelle Variante fuer die Global-Suche: Template (falls gecacht)
     * plus nur der erste Fallback - hoechstens 2 Requests pro Site.
     */
    public static Result quickSearch(String siteUrl, String term, String template, ProxyManager pm) {
        if (Search69Api.isSearch69Site(siteUrl)) {
            Result r = Search69Api.search(term, pm,
                    "https://69search.com/?sq=" + enc(term));
            r.finalUrl = siteUrl;
            return r;
        }
        if (XMediaApi.isXMediaSite(siteUrl)) {
            String prov = XMediaApi.provider(siteUrl);
            Result r = prov == null ? new Result() : XMediaApi.videos(prov, term, pm,
                    siteUrl + (siteUrl.contains("?") ? "&" : "?") + "q=" + enc(term));
            if (prov == null) r.error = "unbekannter Provider (?xm=)";
            r.finalUrl = siteUrl;
            return r;
        }
        List<String> candidates = new ArrayList<>();
        if (template != null && template.contains("{q}")) {
            candidates.add(template.replace("{q}", enc(term)));
        }
        List<String> f = fallbackSearchUrls(siteUrl, term);
        if (!f.isEmpty()) candidates.add(f.get(0));
        for (String u : candidates) {
            Result r = scrape(u, pm);
            if (r.ok) return r;
        }
        Result r = new Result();
        r.error = "keine Suchergebnisse";
        return r;
    }

    /** Nur die URL bauen (Template oder erster Fallback) - fuer History. */
    public static String searchUrl(String siteUrl, String term, String template) {
        if (Search69Api.isSearch69Site(siteUrl))
            return siteUrl + (siteUrl.contains("?") ? "&" : "?") + "sq=" + enc(term);
        if (XMediaApi.isXMediaSite(siteUrl))
            return siteUrl + (siteUrl.contains("?") ? "&" : "?") + "q=" + enc(term);
        if (template != null && template.contains("{q}"))
            return template.replace("{q}", enc(term));
        List<String> f = fallbackSearchUrls(siteUrl, term);
        return f.isEmpty() ? siteUrl : f.get(0);
    }

    /**
     * Kategorie-Uebersicht der Site: probiert uebliche Index-Pfade
     * (/categories, /cat, ...) bis eine Seite mit Kategorie-Links kommt.
     */
    public static Result categoryIndex(String siteUrl, ProxyManager pm) {
        if (Search69Api.isSearch69Site(siteUrl)) {
            // ?s69site=<domain>: API liefert keine Kategorien - stattdessen
            // den Kategorie-Index der ECHTEN Quell-Site scrapen
            // (https UND http, manche Quellen sind http-only).
            // Schlaegt alles fehl, gibt es schlicht keine Kategorien
            // (keine leeren Kategorie-Kacheln).
            String dom = Search69Api.param(siteUrl, "s69site");
            if (dom == null || dom.isEmpty()) return scrape(siteUrl, pm);
            Result r = probeCategoryPaths("https://" + dom, pm, 4);
            if (r == null || r.categories.isEmpty())
                r = probeCategoryPaths("http://" + dom, pm, 4);
            if (r != null && !r.categories.isEmpty()) return r;
            Result empty = new Result();
            empty.error = "kein Kategorie-Index gefunden";
            empty.finalUrl = siteUrl;
            return empty;
        }
        if (XMediaApi.isXMediaSite(siteUrl)) {
            String prov = XMediaApi.provider(siteUrl);
            Result r = prov == null ? new Result()
                    : XMediaApi.categories(prov, pm, siteUrl);
            if (prov == null) r.error = "unbekannter Provider (?xm=)";
            r.finalUrl = siteUrl;
            return r;
        }
        Result r = probeCategoryPaths(siteUrl, pm, 4);
        if (r != null && !r.categories.isEmpty()) return r;
        Result e = new Result();
        e.error = "kein Kategorie-Index gefunden";
        e.finalUrl = siteUrl;
        return e;
    }

    /** Übliche Kategorie-Pfade einer Site durchprobieren (null = alle leer). */
    private static Result probeCategoryPaths(String siteUrl, ProxyManager pm, int maxPaths) {
        String b = siteUrl.endsWith("/") ? siteUrl.substring(0, siteUrl.length() - 1) : siteUrl;
        String[] candidates = {
                b + "/categories/", b + "/categories", b + "/cat/", b + "/categories.html",
                b + "/porn/categories/", b + "/tube/categories/"
        };
        Result last = null;
        int tried = 0;
        for (String u : candidates) {
            if (tried++ >= maxPaths) break;
            Result r = scrape(u, pm);
            if (!r.categories.isEmpty()) return r;
            last = r;
        }
        return last;
    }

    private static Video extractVideo(String inner, String pageUrl, String basePage, String aTitle) {
        Matcher im = IMG_TAG.matcher(inner);
        if (!im.find()) return null;
        String tag = im.group();
        // Lazy-Loader: data-* Attribute haben Prioritaet vor src=
        // (xvideos: src=lightbox-blank.gif-Platzhalter steht TEXTUELL
        // vor data-src=echtes-Bild -> erste Fundstelle gewinnt falsch)
        String thumb = null;
        int bestPri = Integer.MAX_VALUE;
        Matcher sm = IMG_SRC.matcher(tag);
        while (sm.find()) {
            String cand = sm.group(2);
            if (cand == null || cand.startsWith("data:")) continue;
            if (isPlaceholderImg(cand)) continue;
            int pri = imgAttrPriority(sm.group(1));
            if (pri < bestPri) { bestPri = pri; thumb = cand; }
        }
        if (thumb == null) {
            Matcher ss = SRCSET.matcher(tag);
            if (ss.find()) thumb = ss.group(1).split("[,\\s]+")[0];
        }
        String alt = null;
        Matcher am = IMG_ALT.matcher(tag);
        if (am.find()) alt = am.group(1);

        String text = cleanText(STRIP_TAGS.matcher(inner).replaceAll(" "));
        String title = (aTitle != null && !aTitle.trim().isEmpty()) ? aTitle.trim()
                : (text.isEmpty() ? (alt == null ? "" : alt.trim()) : text);
        if (title.isEmpty()) return null;
        if (title.length() > 140) title = title.substring(0, 140);
        // Reine UI-Labels (Qualitaets-Chips, Site-Logo) sind keine Videos
        if (JUNK_TITLE.matcher(title).matches()) return null;
        String brand = brandOf(basePage);
        if (brand != null && title.equalsIgnoreCase(brand)) return null;

        Video v = new Video();
        v.title = title;
        v.pageUrl = pageUrl;
        if (thumb != null) {
            try { v.thumbUrl = resolve(basePage, thumb); } catch (Exception ignored) {}
        }
        return v;
    }

    /** Prioritaet der img-Attribute: data-* (echtes Lazy-Bild) > src. */
    private static int imgAttrPriority(String name) {
        switch (name.toLowerCase(java.util.Locale.US)) {
            case "data-src": return 0;
            case "data-original": return 1;
            case "data-lazy-src": return 2;
            case "data-thumb": return 3;
            case "data-image": return 4;
            case "data-webp": return 5;
            case "data-srcset": return 6;
            default: return 9; // src
        }
    }

    /** Bekannte Platzhalter-Bilder (Lazy-Loading-Skelette). */
    private static boolean isPlaceholderImg(String url) {
        String u = url.toLowerCase(java.util.Locale.US);
        return u.contains("lightbox-blank") || u.contains("placeholder")
                || u.contains("lazyload") || u.contains("lazy-load")
                || u.contains("spacer") || u.contains("1x1")
                || u.contains("pixel") || u.contains("blank.")
                || u.contains("grey.") || u.contains("gray.")
                || u.contains("loading.") || u.contains("loader.");
    }

    /** Erster Domain-Bestandteil als "Marke" (xvideos.com -> xvideos). */
    private static String brandOf(String pageUrl) {
        try {
            String h = new java.net.URL(pageUrl).getHost();
            if (h == null) return null;
            h = h.toLowerCase(java.util.Locale.US);
            if (h.startsWith("www.")) h = h.substring(4);
            if (h.startsWith("m.")) h = h.substring(2);
            int dot = h.indexOf('.');
            String brand = dot > 0 ? h.substring(0, dot) : h;
            return brand.length() >= 4 ? brand : null;
        } catch (Exception e) { return null; }
    }

    private static String cleanText(String s) {
        return WS.matcher(s.replaceAll("&nbsp;", " ").replaceAll("&amp;", "&")
                .replaceAll("&#39;|&apos;", "'").replaceAll("&quot;", "\"")
                .replaceAll("&lt;", "<").replaceAll("&gt;", ">")).replaceAll(" ").trim();
    }

    /** Text sieht nach Kategorie aus (kurz, keine Satzzeichen am Ende). */
    private static boolean looksLikeCategory(String t) {
        if (t.length() > 40) return false;
        if (t.matches(".*[.!?].*")) return false;
        // Verben/Werbung/Navigation filtern (Wortgrenzen, sonst "Homemade" etc.)
        if (t.matches("(?i).*\\b(login|log in|sign|signup|register|subscribe|advert|cookie|privacy|terms|contact|about|dmca|2257|report|upload|home|join|member|premium|faq|help|billing|earn|webmaster|rss|sitemap|logout|account|dashboard|message|notification|favorite|history|settings|search|such|language|translate|video|categories)\\b.*") ) return false;
        return t.length() >= 2;
    }

    /** http -> https-Variante eines URLs (null-sicher, idempotent).
     *  SeitenPLAYER verlangen teils Secure Context ("player needs
     *  https") - https zuerst, bei Fehlschlag darf http nachgereicht
     *  werden (siehe WebActivity/WebScrapeActivity-Fallback). */
    public static String preferHttps(String url) {
        if (url != null && url.startsWith("http://"))
            return "https://" + url.substring(7);
        return url;
    }

    private static String resolve(String base, String href) {
        try {
            // Protocol-relative
            if (href.startsWith("//")) href = "https:" + href;
            return new URL(new URL(base), href).toString();
        } catch (Exception e) {
            return null;
        }
    }
}
