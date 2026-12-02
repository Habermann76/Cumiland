package com.cumiland;

import android.content.Context;
import android.util.LruCache;

import org.json.JSONArray;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Google-Translate (inoffizieller gtx-Endpoint, kein Key) fuer
 * fremdsprachige Seiten-Titel (z.B. 85po -> Chinesisch).
 * Einstellung translate_to: "" = aus, "de" = Deutsch, "en" = Englisch.
 * Uebersetzt NUR Anzeige-Titel (Kategorie/Video), nie URLs.
 */
public class Translator {

    private static final String K_LANG = "translate_to";
    private static final String API =
            "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&dt=t&q=";
    private static final int MAX_ITEMS = 160;

    /** Uebersetzungsziele (Google-Code -> Anzeigename). */
    public static final String[][] LANGS = {
            {"", "aus"},
            {"de", "Deutsch"}, {"en", "English"}, {"es", "Español"},
            {"fr", "Français"}, {"it", "Italiano"}, {"pt", "Português"},
            {"el", "Ελληνικά"}, {"nl", "Nederlands"}, {"pl", "Polski"},
            {"tr", "Türkçe"}, {"ru", ""}, {"uk", ""},
            {"cs", "Čeština"}, {"sk", "Slovenčina"}, {"hu", "Magyar"},
            {"ro", "Română"}, {"bg", ""}, {"hr", "Hrvatski"},
            {"sr", "Srpski"}, {"sl", "Slovenščina"}, {"sv", "Svenska"},
            {"no", "Norsk"}, {"da", "Dansk"}, {"fi", "Suomi"},
            {"et", "Eesti"}, {"lv", "Latviešu"}, {"lt", "Lietuvių"},
            {"ca", "Català"}, {"eu", "Euskara"}, {"gl", "Galego"},
            {"ar", "العربية"}, {"he", "עברית"}, {"fa", "فارسی"},
            {"ur", "اردو"}, {"hi", "हिन्दी"}, {"bn", "বাংলা"},
            {"ta", "தமிழ்"}, {"te", "తెలుగు"}, {"th", "ไทย"},
            {"vi", "Tiếng Việt"}, {"id", "Bahasa Indonesia"},
            {"ms", "Bahasa Melayu"}, {"tl", "Filipino"},
            {"sw", "Kiswahili"}, {"ja", "日本語"}, {"ko", "한국어"},
            {"zh-CN", "中文(简体)"}, {"zh-TW", "中文(繁體)"}
    };

    private static final ExecutorService POOL = Executors.newFixedThreadPool(6);
    private static final LruCache<String, String> CACHE =
            new LruCache<String, String>(800);

    public static String getLang(Context c) {
        return c.getSharedPreferences("cumiland", Context.MODE_PRIVATE)
                .getString(K_LANG, "");
    }

    public static void setLang(Context c, String lang) {
        c.getSharedPreferences("cumiland", Context.MODE_PRIVATE).edit()
                .putString(K_LANG, lang == null ? "" : lang).apply();
    }

    public static String langLabel(Context c) {
        String l = getLang(c);
        for (String[] kv : LANGS) if (kv[0].equals(l)) return kv[1];
        return l.isEmpty() ? "aus" : l;
    }

    /** Alle Texte eines Ergebnis-Sets uebersetzen (Titel + Kategorien). */
    public static void translateResult(Context c, SiteScraper.Result r, Runnable done) {
        String tl = getLang(c);
        if (tl.isEmpty() || r == null) { if (done != null) done.run(); return; }
        List<SiteScraper.Video> vids = new ArrayList<>();
        List<SiteScraper.Category> cats = new ArrayList<>();
        Set<String> uniq = new LinkedHashSet<>();
        for (SiteScraper.Video v : r.videos)
            if (needsTranslation(v.title)) { vids.add(v); uniq.add(v.title); }
        for (SiteScraper.Category k : r.categories)
            if (needsTranslation(k.name)) { cats.add(k); uniq.add(k.name); }
        if (uniq.isEmpty()) { if (done != null) done.run(); return; }
        List<String> todo = new ArrayList<>(uniq);
        if (todo.size() > MAX_ITEMS) todo = todo.subList(0, MAX_ITEMS);
        AtomicInteger left = new AtomicInteger(todo.size());
        java.util.Map<String, String> map = new java.util.concurrent.ConcurrentHashMap<>();
        for (String t : todo) POOL.execute(() -> {
            String tr = translateOne(t, tl);
            if (tr != null) map.put(t, tr);
            if (left.decrementAndGet() == 0) {
                for (SiteScraper.Video v : vids) {
                    String tr2 = map.get(v.title);
                    if (tr2 != null) v.title = tr2;
                }
                for (SiteScraper.Category k : cats) {
                    String tr2 = map.get(k.name);
                    if (tr2 != null) k.name = tr2;
                }
                if (done != null) done.run();
            }
        });
    }

    /**
     * Nur Texte mit nicht-lateinischen Zeichen uebersetzen
     * (CJK, Kyrillisch, Arabisch, Griechisch, Hindi, Thai ...).
     * Reine ASCII/lateinische Begriffe (Marken, englische Tags,
     * Eigennamen) bleiben bewusst unangetastet.
     */
    private static boolean needsTranslation(String t) {
        if (t == null || t.trim().length() < 2) return false;
        for (int i = 0; i < t.length(); i++) {
            char ch = t.charAt(i);
            if (ch > 127) return true;
        }
        return false;
    }

    private static String translateOne(String text, String tl) {
        String key = tl + "|" + text;
        String hit = CACHE.get(key);
        if (hit != null) return hit;
        HttpURLConnection conn = null;
        try {
            String url = API + tl + "&q=" + URLEncoder.encode(text, "UTF-8");
            conn = (HttpURLConnection) new java.net.URL(url).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36");
            int code = conn.getResponseCode();
            if (code != 200) return null;
            BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            br.close();
            JSONArray top = new JSONArray(sb.toString());
            JSONArray segs = top.optJSONArray(0);
            if (segs == null) return null;
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < segs.length(); i++) {
                JSONArray seg = segs.optJSONArray(i);
                if (seg != null) out.append(seg.optString(0));
            }
            String res = out.toString().trim();
            if (res.isEmpty() || res.equals(text.trim())) {
                CACHE.put(key, text); // nichts zu uebersetzen -> merken
                return null;
            }
            CACHE.put(key, res);
            return res;
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
