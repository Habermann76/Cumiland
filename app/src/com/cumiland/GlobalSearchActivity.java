package com.cumiland;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Globale Suche: ein Begriff -> parallele Suche auf allen Sites.
 * Ergebnisse gruppiert pro Anbieter: "Name - N Treffer" + wenige
 * Thumbnail-Vorschauen. Die Site-Suche selbst deckt Titel UND
 * Beschreibung ab (je nach Site-Index).
 */
public class GlobalSearchActivity extends Activity {

    private static final int C_BG = Color.rgb(18, 18, 24);
    private static final int C_PANEL = Color.rgb(30, 30, 40);
    private static final int C_TEXT = Color.rgb(220, 220, 230);
    private static final int C_ACCENT = Color.rgb(255, 105, 180);

    /** Beliebte Begriffe als Vorschlaege (ergänzt um UserStore-Terms). */
    private static final String[] POPULAR = {
            "milf", "teen", "anal", "asian", "latina", "big tits", "blowjob",
            "massage", "asmr", "lesbian", "pov", "creampie", "bbc", "squirt",
            "hentai", "cartoon", "massage", "compilation", "interracial"
    };

    private static final LruCache<String, Bitmap> MEM_CACHE = new LruCache<String, Bitmap>(24 * 1024 * 1024) {
        @Override protected int sizeOf(String k, Bitmap v) { return v.getByteCount(); }
    };
    private static final ExecutorService IMG_POOL = Executors.newFixedThreadPool(8);

    private EditText query;
    private TextView status;
    private LinearLayout suggRow;
    private LinearLayout results;
    private ScrollView scroll;
    private ProxyManager pm;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean running;

    private static class SiteHit {
        Site site;
        int count;                 // Videos auf erster Trefferseite
        boolean more;              // nextUrl vorhanden -> mehr Seiten
        String nextUrl;
        List<SiteScraper.Video> vids = new ArrayList<>();    // Seite 1 (alle)
        List<SiteScraper.Video> pending = new ArrayList<>(); // geholt, noch nicht gezeigt
        volatile SiteScraper.Result next;  // im Hintergrund vorgegelaedene naechste Seite
        volatile boolean fetching;
        LinearLayout rowView;      // Vorschau-Row fuer "mehr laden"
        TextView moreBtn;
        TextView headView;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        pm = ProxyManager.get(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(24, 16, 24, 16);
        root.setBackgroundColor(C_BG);

        TextView title = new TextView(this);
        title.setText("GLOBALE SUCHE");
        title.setTextColor(C_ACCENT);
        title.setTextSize(24);
        title.setGravity(Gravity.CENTER);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        root.addView(title);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        query = new EditText(this);
        query.setHint("Suchbegriff (Titel + Beschreibung) ...");
        query.setTextColor(Color.WHITE);
        query.setHintTextColor(Color.GRAY);
        query.setSingleLine(true);
        row.addView(query, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button go = new Button(this);
        go.setText("Suchen");
        go.setOnClickListener(v -> startSearch());
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        gp.leftMargin = 12;
        row.addView(go, gp);
        styleBtn(go);
        root.addView(row);

        // Vorschlags-Leiste (HorizontalScroll)
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        suggRow = new LinearLayout(this);
        suggRow.setOrientation(LinearLayout.HORIZONTAL);
        hsv.addView(suggRow);
        root.addView(hsv);

        status = new TextView(this);
        status.setTextColor(Color.LTGRAY);
        status.setTextSize(13);
        status.setGravity(Gravity.CENTER);
        status.setPadding(0, 8, 0, 8);
        root.addView(status);

        scroll = new ScrollView(this);
        results = new LinearLayout(this);
        results.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(results);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);

        query.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { updateSuggestions(s.toString()); }
            @Override public void afterTextChanged(android.text.Editable s) {}
        });
        query.setOnEditorActionListener((v, actionId, event) -> { startSearch(); return true; });
        updateSuggestions("");

        String q = getIntent().getStringExtra("q");
        if (q != null && !q.isEmpty()) { query.setText(q); startSearch(); }
    }

    private void styleBtn(Button b) {
        b.setTextColor(Color.WHITE);
        b.setTextSize(14);
        b.setOnFocusChangeListener((v, has) ->
                v.setBackgroundColor(has ? Color.argb(130, 80, 80, 110) : Color.rgb(45, 45, 58)));
    }

    /** Vorschlaege: User-Suchbegriffe + Popular-Liste, gefiltert nach Prefix. */
    private void updateSuggestions(String typed) {
        suggRow.removeAllViews();
        String p = typed.trim().toLowerCase();
        Set<String> terms = new LinkedHashSet<>();
        Set<String> userTerms = new LinkedHashSet<>();
        for (String t : UserStore.getSearchTerms(this))
            if (!t.isEmpty()) { terms.add(t.toLowerCase()); userTerms.add(t.toLowerCase()); }
        for (String t : POPULAR) terms.add(t);
        int shown = 0;
        int dens = (int) getResources().getDisplayMetrics().density;
        for (String t : terms) {
            if (shown >= 14) break;
            if (!p.isEmpty() && !t.contains(p)) continue;
            Button chip = new Button(this);
            chip.setText(t);
            chip.setTextSize(13);
            chip.setPadding(14 * dens, 4 * dens, 14 * dens, 4 * dens);
            chip.setOnClickListener(v -> { query.setText(t); startSearch(); });
            // Long-Press = gespeicherten User-Begriff loeschen
            // (nur UserStore-Terms, nicht die feste Popular-Liste)
            if (userTerms.contains(t)) {
                chip.setOnLongClickListener(v -> {
                    UserStore.removeSearchTerm(this, t);
                    updateSuggestions(query.getText().toString());
                    Toast.makeText(this, "Suchbegriff \"" + t + "\" geloescht",
                            Toast.LENGTH_SHORT).show();
                    return true;
                });
            }
            styleBtn(chip);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = 8 * dens;
            suggRow.addView(chip, lp);
            shown++;
        }
        if (shown == 0) {
            TextView none = new TextView(this);
            none.setText("(keine Vorschlaege)");
            none.setTextColor(Color.GRAY);
            none.setTextSize(12);
            suggRow.addView(none);
        }
    }

    // ---------- Suche ----------

    private List<Site> loadSites() {
        List<Site> out = new ArrayList<>();
        try {
            InputStream in = getAssets().open("sites.json");
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(in, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            r.close();
            org.json.JSONArray arr = new org.json.JSONArray(sb.toString());
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.getJSONObject(i);
                String u = o.optString("url", "");
                // s69site-Wrapper sind dieselbe Search69-API wie der
                // normale Search69-Eintrag - 275 zusaetzliche API-
                // Suchaufrufe wuerden den Index fluten, also ueberspringen
                if (u.contains("s69site=")) continue;
                if (u.startsWith("http")) out.add(new Site(o.optString("id"), o.optString("title", u), u, o.optString("region", "")));
            }
        } catch (Exception ignored) {}
        return out;
    }

    private void startSearch() {
        final String term = query.getText().toString().trim();
        if (term.isEmpty()) { Toast.makeText(this, "Suchbegriff eingeben", Toast.LENGTH_SHORT).show(); return; }
        if (running) return;
        running = true;
        results.removeAllViews();
        status.setText("suche \"" + term + "\" auf allen Sites ...");

        final List<Site> sites = loadSites();
        final List<SiteHit> hits = java.util.Collections.synchronizedList(new ArrayList<SiteHit>());
        final AtomicInteger done = new AtomicInteger();
        final int total = sites.size();
        ExecutorService pool = Executors.newFixedThreadPool(16);

        for (Site s : sites) {
            pool.execute(() -> {
                try {
                    String tpl = getSharedPreferences("cumiland", MODE_PRIVATE)
                            .getString("stpl_" + s.url, null);
                    SiteScraper.Result r = SiteScraper.quickSearch(s.url, term, tpl, pm);
                    if (r.ok && !r.videos.isEmpty()) {
                        SiteHit h = new SiteHit();
                        h.site = s;
                        h.count = r.videos.size();
                        h.more = r.nextUrl != null;
                        h.nextUrl = r.nextUrl;
                        h.vids.addAll(r.videos);
                        h.pending.addAll(r.videos.subList(
                                Math.min(4, r.videos.size()), r.videos.size()));
                        hits.add(h);
                    }
                } catch (Exception ignored) {}
                int d = done.incrementAndGet();
                if (d % 10 == 0 || d == total) {
                    final int dd = d;
                    ui.post(() -> status.setText("durchsuche ... " + dd + "/" + total
                            + " (" + hits.size() + " Seiten mit Treffern)"));
                }
            });
        }
        pool.shutdown();
        new Thread(() -> {
            try { pool.awaitTermination(10, java.util.concurrent.TimeUnit.MINUTES); }
            catch (InterruptedException ignored) {}
            ui.post(() -> { running = false; renderResults(term, hits); });
        }, "gs-wait").start();
    }

    // ---------- Ergebnis-UI ----------

    private void renderResults(String term, List<SiteHit> hits) {
        results.removeAllViews();
        // Sortieren: die Seiten mit den meisten Treffern zuerst
        hits.sort((a, b) -> Integer.compare(b.count, a.count));
        int totalVids = 0;
        for (SiteHit h : hits) totalVids += h.count;
        status.setText(hits.isEmpty()
                ? "Keine Treffer fuer \"" + term + "\""
                : "\"" + term + "\": " + totalVids + "+ Treffer auf " + hits.size()
                        + " Seiten - tippen = abspielen, halten = Fav");

        int dens = (int) getResources().getDisplayMetrics().density;
        for (SiteHit h : hits) {
            // Header: Anbietername - Anzahl
            TextView hd = new TextView(this);
            hd.setText(h.site.title + "  -  " + h.count + (h.more ? "+" : "") + " Treffer");
            h.headView = hd;
            hd.setTextColor(C_ACCENT);
            hd.setTextSize(16);
            hd.setTypeface(null, android.graphics.Typeface.BOLD);
            hd.setPadding(0, 16 * dens, 0, 6 * dens);
            results.addView(hd);

            // Vorschau-Reihe (max. 4 Daumen, Rest per "mehr laden")
            HorizontalScrollView hsv = new HorizontalScrollView(this);
            hsv.setHorizontalScrollBarEnabled(false);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            h.rowView = row;

            for (int i = 0; i < Math.min(4, h.vids.size()); i++) {
                addVidCell(row, h.vids.get(i), h, dens);
            }
            hsv.addView(row);
            results.addView(hsv);

            if (h.more || !h.pending.isEmpty()) {
                TextView mb = new TextView(this);
                mb.setText("mehr laden  >>");
                mb.setTextColor(C_ACCENT);
                mb.setTextSize(13);
                mb.setPadding(0, 4 * dens, 0, 10 * dens);
                mb.setFocusable(true);
                mb.setOnFocusChangeListener((vw, has) ->
                        vw.setBackgroundColor(has ? Color.argb(130, 80, 80, 110) : Color.TRANSPARENT));
                mb.setOnClickListener(v -> expandHit(h));
                h.moreBtn = mb;
                results.addView(mb);
                updateMoreBtn(h);
            }
        }
        prefetchHits(hits);
    }

    private void updateMoreBtn(SiteHit h) {
        if (h.moreBtn == null) return;
        boolean hasMore = !h.pending.isEmpty() || h.next != null
                || h.nextUrl != null || h.fetching;
        h.moreBtn.setVisibility(hasMore ? View.VISIBLE : View.GONE);
        h.moreBtn.setText(h.fetching ? "laedt ..."
                : (!h.pending.isEmpty() ? "mehr laden  >>" : "Seite nachladen  >>"));
    }

    /** Holt die naechste Trefferseite jeder Site mit "mehr" im Hintergrund. */
    private void prefetchHits(List<SiteHit> hits) {
        ExecutorService pp = Executors.newFixedThreadPool(6);
        for (final SiteHit h : hits) {
            if (h.nextUrl == null) continue;
            pp.execute(() -> {
                h.fetching = true;
                try {
                    SiteScraper.Result r = SiteScraper.scrape(h.nextUrl, pm);
                    if (r != null && r.ok && !r.videos.isEmpty()) h.next = r;
                } catch (Exception ignored) {}
                h.fetching = false;
            });
        }
        pp.shutdown();
    }

    /** "mehr laden": erst Rest der Seite 1, dann die vorgegelaedene Seite. */
    private void expandHit(SiteHit h) {
        if (!h.pending.isEmpty()) {
            int n = Math.min(12, h.pending.size());
            for (int i = 0; i < n; i++) {
                addVidCell(h.rowView, h.pending.remove(0), h,
                        (int) getResources().getDisplayMetrics().density);
            }
        } else if (h.next != null) {
            SiteScraper.Result r = h.next;
            h.next = null;
            h.vids.addAll(r.videos);
            h.pending.addAll(r.videos);
            h.nextUrl = r.nextUrl;
            h.more = r.nextUrl != null;
            h.count += r.videos.size();
            prefetchHit(h);
            expandHit(h);
            return;
        } else if (h.nextUrl != null && !h.fetching) {
            h.fetching = true;
            updateMoreBtn(h);
            final String url = h.nextUrl;
            new Thread(() -> {
                SiteScraper.Result r = null;
                try { r = SiteScraper.scrape(url, pm); } catch (Exception ignored) {}
                final SiteScraper.Result fr = r;
                ui.post(() -> {
                    h.fetching = false;
                    if (fr != null && fr.ok && !fr.videos.isEmpty()) {
                        h.vids.addAll(fr.videos);
                        h.pending.addAll(fr.videos);
                        h.nextUrl = fr.nextUrl;
                        h.more = fr.nextUrl != null;
                        h.count += fr.videos.size();
                        prefetchHit(h);
                    } else {
                        h.nextUrl = null;
                        h.more = false;
                    }
                    updateMoreBtn(h);
                    expandHit(h);
                });
            }, "gs-more").start();
            return;
        }
        if (h.headView != null)
            h.headView.setText(h.site.title + "  -  " + h.count + (h.more ? "+" : "") + " Treffer");
        updateMoreBtn(h);
    }

    /** Lookahead=1: naechste Seite nachladen, waehrend der User schaut. */
    private void prefetchHit(SiteHit h) {
        if (h.nextUrl == null || h.next != null || h.fetching) return;
        h.fetching = true;
        final String url = h.nextUrl;
        new Thread(() -> {
            SiteScraper.Result r = null;
            try { r = SiteScraper.scrape(url, pm); } catch (Exception ignored) {}
            if (r != null && r.ok && !r.videos.isEmpty()) h.next = r;
            h.fetching = false;
            ui.post(() -> updateMoreBtn(h));
        }, "gs-pf").start();
    }

    private void addVidCell(LinearLayout row, SiteScraper.Video v, SiteHit h, int dens) {
        LinearLayout cell = new LinearLayout(this);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setPadding(6 * dens, 0, 6 * dens, 0);

                int w = 220 * dens, hh = 124 * dens;
                if (AvifThumbs.isAvifHost(v.thumbUrl)) {
                    // AVIF-CDN: Mini-WebView rendert das Bild direkt
                    android.webkit.WebView wv = thumbWebView();
                    wv.setTag(v.thumbUrl);
                    AvifThumbs.loadThumb(wv, v.thumbUrl);
                    cell.addView(wv, new LinearLayout.LayoutParams(w, hh));
                } else {
                    ImageView iv = new ImageView(this);
                    iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    iv.setBackgroundColor(C_PANEL);
                    iv.setTag(v.thumbUrl);
                    loadThumb(iv, v.thumbUrl);
                    cell.addView(iv, new LinearLayout.LayoutParams(w, hh));
                }

                TextView tt = new TextView(this);
                tt.setText(v.title);
                tt.setTextColor(C_TEXT);
                tt.setTextSize(12);
                tt.setMaxLines(2);
                tt.setEllipsize(android.text.TextUtils.TruncateAt.END);
                tt.setPadding(2, 4, 2, 0);
                cell.addView(tt, new LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT));

                final SiteScraper.Video fv = v;
                cell.setOnClickListener(x -> {
                    Intent i = new Intent(this, PlayerActivity.class);
                    i.putExtra("url", fv.pageUrl);
                    i.putExtra("title", fv.title + " @ " + h.site.title);
                    startActivity(i);
                });
                cell.setOnLongClickListener(x -> {
                    UserStore.FavVideo fvv = new UserStore.FavVideo(fv.title, fv.pageUrl, fv.thumbUrl);
                    boolean wasFav = UserStore.isFavVideo(this, fv.pageUrl);
                    UserStore.toggleFavVideo(this, fvv);
                    Toast.makeText(this, wasFav ? "aus Favoriten entfernt" : "zu Favoriten hinzugefuegt", Toast.LENGTH_SHORT).show();
                    return true;
                });
                cell.setFocusable(true);
                cell.setOnFocusChangeListener((vw, has) ->
                        vw.setBackgroundColor(has ? Color.argb(130, 80, 80, 110) : Color.TRANSPARENT));
                row.addView(cell);
    }

    // ---------- Thumbnails ----------

    private AvifThumbs.PassWebView thumbWebView() {
        return new AvifThumbs.PassWebView(this);
    }

    /** ImageView-Zelle nachtraeglich in WebView-Zelle umbauen (AVIF-Fund). */
    private void swapToWebView(final ImageView iv, final String url) {
        if (!(iv.getParent() instanceof LinearLayout)) return;
        LinearLayout cell = (LinearLayout) iv.getParent();
        if (cell.getChildCount() < 2 || cell.getChildAt(0) != iv) return;
        int w = iv.getWidth() > 0 ? iv.getWidth() : (int) (220 * getResources().getDisplayMetrics().density);
        int hh = iv.getHeight() > 0 ? iv.getHeight() : (int) (124 * getResources().getDisplayMetrics().density);
        cell.removeView(iv);
        android.webkit.WebView wv = thumbWebView();
        wv.setTag(url);
        AvifThumbs.loadThumb(wv, url);
        cell.addView(wv, 0, new LinearLayout.LayoutParams(w, hh));
    }

    private void loadThumb(final ImageView iv, final String url) {
        if (url == null || url.isEmpty()) return;
        final String key = url;
        IMG_POOL.execute(() -> {
            Bitmap bmp = MEM_CACHE.get(key);
            if (bmp == null) bmp = diskGet(key);
            if (bmp == null) {
                java.net.HttpURLConnection c = null;
                try {
                    URL u = new URL(key);
                    c = (java.net.HttpURLConnection) u.openConnection();
                    // Wie in SiteActivity: hohe Latenz -> grosse Timeouts
                    c.setConnectTimeout(15000);
                    c.setReadTimeout(30000);
                    c.setInstanceFollowRedirects(true);
                    c.setRequestProperty("User-Agent",
                            "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36");
                    c.setRequestProperty("Accept", "image/avif,image/webp,image/*,*/*;q=0.8");
                    InputStream in = c.getInputStream();
                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[16384]; int n;
                    while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                    in.close();
                    byte[] data = bos.toByteArray();
                    // AVIF unter .jpg-Endung (Search69-CDNs): Host merken,
                    // Decode sinnlos -> ueberspringen
                    if (!AvifThumbs.markIfAvif(key, data)) {
                        bmp = BitmapFactory.decodeStream(new java.io.ByteArrayInputStream(data));
                        // AVIF unter .jpg-Endung -> ImageDecoder
                        if (bmp == null && android.os.Build.VERSION.SDK_INT >= 28) {
                            try {
                                bmp = android.graphics.ImageDecoder.decodeBitmap(
                                        android.graphics.ImageDecoder.createSource(data),
                                        (dec, info, src) -> dec.setAllocator(
                                                android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE));
                            } catch (Exception ignored) {}
                        }
                    }
                    if (bmp != null) { MEM_CACHE.put(key, bmp); diskPut(key, bmp); }
                    else if (AvifThumbs.isAvifHost(key)) {
                        // Host gerade als AVIF erkannt -> Zelle umbauen
                        final ImageView fiv = iv;
                        ui.post(() -> swapToWebView(fiv, key));
                    } else {
                        android.util.Log.w("Cumiland", "gthumb decode-null: " + key);
                    }
                } catch (Exception e) {
                    android.util.Log.w("Cumiland", "gthumb ex (" + e.getClass().getSimpleName()
                            + " " + e.getMessage() + "): " + key);
                } finally { if (c != null) c.disconnect(); }
            }
            if (bmp != null) {
                final Bitmap fb = bmp;
                ui.post(() -> { if (key.equals(iv.getTag())) iv.setImageBitmap(fb); });
            }
        });
    }

    private File cacheFile(String key) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] d = md.digest(key.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            File dir = new File(getFilesDir(), "imgcache");
            dir.mkdirs();
            return new File(dir, sb.toString() + ".jpg");
        } catch (Exception e) { return null; }
    }
    private Bitmap diskGet(String key) {
        File f = cacheFile(key);
        if (f == null || !f.exists()) return null;
        try (FileInputStream fis = new FileInputStream(f)) { return BitmapFactory.decodeStream(fis); }
        catch (Exception e) { return null; }
    }
    private void diskPut(String key, Bitmap bmp) {
        File f = cacheFile(key);
        if (f == null) return;
        try (FileOutputStream fos = new FileOutputStream(f)) { bmp.compress(Bitmap.CompressFormat.JPEG, 80, fos); }
        catch (Exception ignored) {}
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent ev) {
        if (TvCursor.handleKey(this, ev)) return true;
        return super.dispatchKeyEvent(ev);
    }
}
