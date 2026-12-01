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
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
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

/**
 * Kodi-artige Site-Ansicht: Kategorien + Video-Raster mit Thumbnails.
 * Daten kommen aus SiteScraper (HTML, kein WebView noetig) - der
 * WebView bleibt nur zum Abspielen einzelner Videos.
 */
public class SiteActivity extends Activity {

    private static final int C_BG = Color.rgb(15, 15, 20);
    private static final int C_PANEL = Color.rgb(30, 30, 40);
    private static final int C_BTN = Color.rgb(45, 45, 58);
    private static final int C_BTN_FOCUS = Color.rgb(255, 140, 0);
    private static final int C_TEXT = Color.rgb(235, 235, 240);
    private static final int C_DIM = Color.rgb(150, 150, 160);

    private static final ExecutorService IMG_POOL = Executors.newFixedThreadPool(6);
    private static final LruCache<String, Bitmap> MEM_CACHE = new LruCache<String, Bitmap>(32 * 1024 * 1024) {
        @Override protected int sizeOf(String k, Bitmap v) { return v.getByteCount(); }
    };

    private String siteTitle, siteUrl, siteRegion;
    private ProxyManager pm;

    private TextView statusView;
    private GridView grid;
    private GridAdapter adapter;
    private Button btnCats, btnVids, btnOpen, btnReload;

    private boolean showCategories = true;
    private boolean loading;

    private final List<SiteScraper.Category> cats = new ArrayList<>();
    private final List<SiteScraper.Video> videos = new ArrayList<>();
    private final List<String> backStack = new ArrayList<>(); // besuchte Kategorie-URLs
    private String nextUrl;
    private String currentLabel = "";

    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        siteTitle = getIntent().getStringExtra("title");
        siteUrl = getIntent().getStringExtra("url");
        siteRegion = getIntent().getStringExtra("region");
        if (siteUrl == null) { finish(); return; }
        pm = ProxyManager.get(this);
        buildUi();
        load(siteUrl, siteTitle == null ? siteUrl : siteTitle, false);
    }

    // ---------- UI ----------

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(C_BG);
        root.setPadding(20, 12, 20, 12);

        TextView title = new TextView(this);
        title.setText(siteTitle == null ? siteUrl : siteTitle);
        title.setTextColor(Color.rgb(255, 105, 180));
        title.setTextSize(22);
        title.setGravity(Gravity.CENTER);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setSingleLine(true);
        root.addView(title);

        statusView = new TextView(this);
        statusView.setTextColor(C_DIM);
        statusView.setTextSize(12);
        statusView.setGravity(Gravity.CENTER);
        statusView.setPadding(0, 2, 0, 6);
        root.addView(statusView);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnCats = mkBtn("Kategorien");
        btnCats.setOnClickListener(v -> setMode(true));
        btnVids = mkBtn("Videos");
        btnVids.setOnClickListener(v -> setMode(false));
        btnOpen = mkBtn("Seite öffnen");
        btnOpen.setOnClickListener(v -> openWeb(siteUrl, siteTitle));
        btnReload = mkBtn("Neu");
        btnReload.setOnClickListener(v -> load(currentUrl(), currentLabel.isEmpty() ? siteTitle : currentLabel, false));
        btnRow.addView(btnCats, w(0));
        btnRow.addView(btnVids, w(8));
        btnRow.addView(btnOpen, w(8));
        btnRow.addView(btnReload, w(8));
        root.addView(btnRow);

        grid = new GridView(this);
        grid.setNumColumns(3);
        grid.setVerticalSpacing(14);
        grid.setHorizontalSpacing(14);
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setSelector(new android.graphics.drawable.ColorDrawable(Color.rgb(255, 140, 0)));
        adapter = new GridAdapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((p, v, pos, id) -> onItem(pos));
        root.addView(grid, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        ui.post(() -> grid.requestFocus());
    }

    private String currentUrl() {
        return backStack.isEmpty() ? siteUrl : backStack.get(backStack.size() - 1);
    }

    private LinearLayout.LayoutParams w(int leftMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        int m = (int) (leftMarginDp * getResources().getDisplayMetrics().density);
        lp.setMargins(m, 0, m > 0 ? m : 0, 0);
        return lp;
    }

    private Button mkBtn(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(C_TEXT);
        b.setTextSize(13);
        b.setOnFocusChangeListener((v, has) -> {
            v.setBackgroundColor(has ? C_BTN_FOCUS : C_BTN);
            b.setTextColor(has ? Color.BLACK : C_TEXT);
        });
        return b;
    }

    private void setMode(boolean cats) {
        showCategories = cats;
        adapter.notifyDataSetChanged();
        grid.setNumColumns(3);
    }

    // ---------- Laden ----------

    private void load(final String url, final String label, final boolean pushHistory) {
        if (loading) return;
        loading = true;
        statusView.setText("lade: " + label + " ...");
        new Thread(() -> {
            SiteScraper.Result r = SiteScraper.scrape(url, pm);
            ui.post(() -> {
                loading = false;
                if (r.error != null && r.videos.isEmpty() && r.categories.isEmpty()) {
                    statusView.setText("Fehler: " + r.error);
                    Toast.makeText(this, "Scrape fehlgeschlagen: " + r.error, Toast.LENGTH_LONG).show();
                    return;
                }
                cats.clear(); cats.addAll(r.categories);
                videos.clear(); videos.addAll(r.videos);
                nextUrl = r.nextUrl;
                currentLabel = label;
                if (pushHistory) backStack.add(url);
                statusView.setText(label + " | " + videos.size() + " Videos, " + cats.size() + " Kategorien"
                        + (ProxyVpnService.tunnelActive ? " | VPN" : ""));
                // Modus automatisch: Kategorien wenn vorhanden und Videos-Modus leer
                if (showCategories && cats.isEmpty()) showCategories = false;
                adapter.notifyDataSetChanged();
            });
        }, "scrape").start();
    }

    private void loadMore() {
        if (nextUrl == null || loading) return;
        load(nextUrl, currentLabel + " (weiter)", true);
    }

    private void openWeb(String url, String title) {
        Intent i = new Intent(this, WebActivity.class);
        i.putExtra("url", url);
        i.putExtra("title", title == null ? "" : title);
        i.putExtra("region", siteRegion == null ? "" : siteRegion);
        startActivity(i);
    }

    private void onItem(int pos) {
        if (showCategories) {
            if (pos == cats.size()) { // "Alle Videos" am Ende
                backStack.clear();
                load(siteUrl, siteTitle == null ? siteUrl : siteTitle, false);
                return;
            }
            SiteScraper.Category c = cats.get(pos);
            load(c.url, c.name, true);
        } else {
            if (pos < videos.size()) {
                SiteScraper.Video v = videos.get(pos);
                openWeb(v.pageUrl, v.title);
            } else if (nextUrl != null && pos == videos.size()) {
                loadMore();
            }
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (!backStack.isEmpty()) {
                // aktuellen Seiten-Eintrag entfernen, eine Ebene hoch
                backStack.remove(backStack.size() - 1);
                String target = backStack.isEmpty() ? siteUrl
                        : backStack.get(backStack.size() - 1);
                load(target, "zurueck", false);
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    // ---------- Adapter ----------

    private class GridAdapter extends BaseAdapter {
        @Override public int getCount() {
            if (showCategories) return cats.size() + 1; // + "Alle Videos"
            return videos.size() + (nextUrl != null ? 1 : 0);
        }
        @Override public Object getItem(int pos) { return pos; }
        @Override public long getItemId(int pos) { return pos; }

        @Override public View getView(int pos, View convert, ViewGroup parent) {
            if (showCategories) return catView(pos, convert);
            return videoView(pos, convert);
        }

        private View catView(int pos, View convert) {
            TextView t;
            if (convert instanceof TextView) {
                t = (TextView) convert;
            } else {
                t = new TextView(SiteActivity.this);
                t.setGravity(Gravity.CENTER);
                t.setTextColor(C_TEXT);
                t.setTextSize(18);
                t.setTypeface(null, android.graphics.Typeface.BOLD);
                t.setPadding(16, 60, 16, 60);
                t.setBackgroundColor(C_PANEL);
            }
            if (pos == cats.size()) {
                t.setText(" Alle Videos ");
                t.setTextColor(Color.rgb(255, 105, 180));
            } else {
                SiteScraper.Category c = cats.get(pos);
                t.setText(" " + c.name + " ");
                t.setTextColor(C_TEXT);
            }
            return t;
        }

        private View videoView(int pos, View convert) {
            LinearLayout cell;
            ImageView iv;
            TextView tt;
            if (convert != null && convert.getTag() == null) {
                cell = (LinearLayout) convert;
                iv = (ImageView) cell.getChildAt(0);
                tt = (TextView) cell.getChildAt(1);
            } else {
                cell = new LinearLayout(SiteActivity.this);
                cell.setOrientation(LinearLayout.VERTICAL);
                iv = new ImageView(SiteActivity.this);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setBackgroundColor(C_PANEL);
                int h = (int) (150 * getResources().getDisplayMetrics().density);
                cell.addView(iv, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, h));
                tt = new TextView(SiteActivity.this);
                tt.setTextColor(C_TEXT);
                tt.setTextSize(13);
                tt.setMaxLines(2);
                tt.setEllipsize(android.text.TextUtils.TruncateAt.END);
                tt.setPadding(4, 6, 4, 4);
                cell.addView(tt, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                cell.setTag(iv); // Merker: iv-Referenz fuer async-Check
            }
            if (pos == videos.size() && nextUrl != null) {
                iv.setImageDrawable(null);
                iv.setBackgroundColor(C_BTN);
                tt.setText("  Weiter laden ...  ");
                tt.setTextColor(Color.rgb(255, 140, 0));
                return cell;
            }
            SiteScraper.Video v = videos.get(pos);
            tt.setText(v.title);
            tt.setTextColor(C_TEXT);
            iv.setTag(v.thumbUrl);
            Bitmap cached = v.thumbUrl == null ? null : MEM_CACHE.get(v.thumbUrl);
            if (cached != null) {
                iv.setImageBitmap(cached);
            } else {
                iv.setImageDrawable(null);
                loadThumb(iv, v.thumbUrl);
            }
            return cell;
        }

        private void loadThumb(final ImageView iv, final String url) {
            if (url == null || url.isEmpty()) return;
            final String key = url;
            IMG_POOL.execute(() -> {
                Bitmap bmp = MEM_CACHE.get(key);
                if (bmp == null) bmp = diskGet(key);
                if (bmp == null) {
                    try {
                        // Thumbnails direkt holen (kein Proxy noetig - ueblicher CDN-Traffic)
                        URL u = new URL(key);
                        java.net.HttpURLConnection c = (java.net.HttpURLConnection) u.openConnection();
                        c.setConnectTimeout(8000);
                        c.setReadTimeout(10000);
                        c.setInstanceFollowRedirects(true);
                        InputStream in = c.getInputStream();
                        bmp = BitmapFactory.decodeStream(in);
                        in.close();
                        c.disconnect();
                        if (bmp != null) {
                            MEM_CACHE.put(key, bmp);
                            diskPut(key, bmp);
                        }
                    } catch (Exception ignored) {}
                }
                if (bmp != null) {
                    final Bitmap fb = bmp;
                    ui.post(() -> {
                        if (key.equals(iv.getTag())) iv.setImageBitmap(fb);
                    });
                }
            });
        }

        // Disk-Cache: filesDir/imgcache/<md5>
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
            try (FileInputStream fis = new FileInputStream(f)) {
                return BitmapFactory.decodeStream(fis);
            } catch (Exception e) { return null; }
        }

        private void diskPut(String key, Bitmap bmp) {
            File f = cacheFile(key);
            if (f == null) return;
            try (FileOutputStream fos = new FileOutputStream(f)) {
                bmp.compress(Bitmap.CompressFormat.JPEG, 80, fos);
            } catch (Exception ignored) {}
        }
    }
}
