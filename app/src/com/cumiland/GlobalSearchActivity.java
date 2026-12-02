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
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Globale Suche: ein Begriff -> parallele Suche auf (fast) allen Sites,
 * Ergebnis gruppiert pro Anbieter mit kurzer Vorschau (Thumb + Titel).
 * Tippen = direkt in den Player (StreamResolver), lang = Fav.
 */
public class GlobalSearchActivity extends Activity {

    private static final int C_BG = Color.rgb(18, 18, 24);
    private static final int C_PANEL = Color.rgb(30, 30, 40);
    private static final int C_TEXT = Color.rgb(220, 220, 230);
    private static final int C_ACCENT = Color.rgb(255, 105, 180);

    private static final LruCache<String, Bitmap> MEM_CACHE = new LruCache<String, Bitmap>(24 * 1024 * 1024) {
        @Override protected int sizeOf(String k, Bitmap v) { return v.getByteCount(); }
    };
    private static final ExecutorService IMG_POOL = Executors.newFixedThreadPool(8);

    private EditText query;
    private TextView status;
    private LinearLayout results;
    private ScrollView scroll;
    private ProxyManager pm;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean running;

    private static class SiteHit {
        Site site;
        List<SiteScraper.Video> vids = new ArrayList<>();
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
        query.setHint("Suchbegriff ...");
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

        // Query aus Intent?
        String q = getIntent().getStringExtra("q");
        if (q != null && !q.isEmpty()) { query.setText(q); startSearch(); }
    }

    private void styleBtn(Button b) {
        b.setTextColor(Color.WHITE);
        b.setOnFocusChangeListener((v, has) ->
                v.setBackgroundColor(has ? Color.argb(130, 80, 80, 110) : Color.rgb(45, 45, 58)));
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
        status.setText("suche ...");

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
                        h.vids.addAll(r.videos.subList(0, Math.min(6, r.videos.size())));
                        hits.add(h);
                    }
                } catch (Exception ignored) {}
                int d = done.incrementAndGet();
                if (d % 10 == 0 || d == total) {
                    final int dd = d;
                    ui.post(() -> status.setText("durchsuche Sites ... " + dd + "/" + total
                            + " (" + hits.size() + " Treffer)"));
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
        int totalVids = 0;
        for (SiteHit h : hits) totalVids += h.vids.size();
        status.setText(hits.isEmpty()
                ? "Keine Treffer fuer \"" + term + "\""
                : totalVids + " Videos auf " + hits.size() + " Seiten - tippen = abspielen, halten = Fav");

        int dens = (int) getResources().getDisplayMetrics().density;
        for (SiteHit h : hits) {
            // Site-Header
            TextView hd = new TextView(this);
            hd.setText(h.site.title + " (" + h.vids.size() + ")");
            hd.setTextColor(C_ACCENT);
            hd.setTextSize(16);
            hd.setTypeface(null, android.graphics.Typeface.BOLD);
            hd.setPadding(0, 18 * dens, 0, 6 * dens);
            results.addView(hd);

            // Horizontale Vorschau-Reihe
            HorizontalScrollView hsv = new HorizontalScrollView(this);
            hsv.setHorizontalScrollBarEnabled(false);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);

            for (SiteScraper.Video v : h.vids) {
                LinearLayout cell = new LinearLayout(this);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setPadding(6 * dens, 0, 6 * dens, 0);

                ImageView iv = new ImageView(this);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setBackgroundColor(C_PANEL);
                int w = 200 * dens, hh = 112 * dens;
                cell.addView(iv, new LinearLayout.LayoutParams(w, hh));

                TextView tt = new TextView(this);
                tt.setText(v.title);
                tt.setTextColor(C_TEXT);
                tt.setTextSize(12);
                tt.setMaxLines(2);
                tt.setEllipsize(android.text.TextUtils.TruncateAt.END);
                tt.setPadding(2, 4, 2, 0);
                cell.addView(tt, new LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT));

                iv.setTag(v.thumbUrl);
                loadThumb(iv, v.thumbUrl);

                final SiteScraper.Video fv = v;
                final Site fs = h.site;
                cell.setOnClickListener(x -> {
                    Intent i = new Intent(this, PlayerActivity.class);
                    i.putExtra("url", fv.pageUrl);
                    i.putExtra("title", fv.title + " @ " + fs.title);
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
            hsv.addView(row);
            results.addView(hsv);
        }
    }

    // ---------- Thumbnails ----------

    private void loadThumb(final ImageView iv, final String url) {
        if (url == null || url.isEmpty()) return;
        final String key = url;
        IMG_POOL.execute(() -> {
            Bitmap bmp = MEM_CACHE.get(key);
            if (bmp == null) bmp = diskGet(key);
            if (bmp == null) {
                try {
                    URL u = new URL(key);
                    java.net.HttpURLConnection c = (java.net.HttpURLConnection) u.openConnection();
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(10000);
                    c.setInstanceFollowRedirects(true);
                    InputStream in = c.getInputStream();
                    bmp = BitmapFactory.decodeStream(in);
                    in.close();
                    c.disconnect();
                    if (bmp != null) { MEM_CACHE.put(key, bmp); diskPut(key, bmp); }
                } catch (Exception ignored) {}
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

}
