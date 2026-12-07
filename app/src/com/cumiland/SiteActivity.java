package com.cumiland;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.net.VpnService;
import android.os.Build;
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

import org.json.JSONArray;
import org.json.JSONObject;

import de.blinkt.openvpn.api.APIVpnProfile;

/**
 * Kodi-artige Site-Ansicht: Kategorien + Video-Raster mit Thumbnails.
 * Daten kommen aus SiteScraper (HTML, kein WebView noetig) - der
 * WebView bleibt nur zum Abspielen einzelner Videos.
 */
public class SiteActivity extends Activity {

    private static final int C_BG = Color.rgb(15, 15, 20);
    private static final int C_PANEL = Color.rgb(30, 30, 40);
    private static final int C_BTN = Color.rgb(45, 45, 58);
    private static final int C_BTN_FOCUS = Color.argb(130, 80, 80, 110);
    private static final int C_FOCUS_LINE = Color.argb(180, 200, 200, 220);
    private static final int C_TEXT = Color.rgb(235, 235, 240);
    private static final int C_DIM = Color.rgb(150, 150, 160);
    private static final int C_ACCENT = Color.rgb(255, 105, 180);

    private static final ExecutorService IMG_POOL = Executors.newFixedThreadPool(6);
    private static final LruCache<String, Bitmap> MEM_CACHE = new LruCache<String, Bitmap>(32 * 1024 * 1024) {
        @Override protected int sizeOf(String k, Bitmap v) { return v.getByteCount(); }
    };

    private String siteTitle, siteUrl, siteRegion, siteId;
    private ProxyManager pm;

    private TextView statusView;
    private TextView cursorView;
    private GridView grid;
    private GridAdapter adapter;
    private Button btnCats, btnVids, btnOpen, btnReload, btnFav, btnSearch;

    private boolean showCategories = true;
    private boolean loading;

    private final List<SiteScraper.Category> cats = new ArrayList<>();
    private final List<SiteScraper.Video> videos = new ArrayList<>();
    private final List<HistEntry> backStack = new ArrayList<>(); // besuchte Seiten + Modus
    private Boolean pendingMode; // Modus fuer naechsten Load (BACK-Restore)
    private final List<String> searchTerms = new ArrayList<>(); // globale Suchbegriffe
    private String nextUrl;
    // Prefetch: naechste Seite laeuft im Hintergrund mit, damit
    // "Weiter laden" sofort kommt (Search69-API braucht 15-45s!)
    private SiteScraper.Result prefetched;
    private String prefetchedUrl;
    private String prefetchingUrl;
    private boolean appendMode; // naechstes applyResult = anhängen
    private int silentAppends;  // Auto-Anhänge (max. 3 pro Kontext)
    private String currentLabel = "";
    private String lastTemplate; // Such-Template der aktuellen Site
    private boolean forceVideos; // "Alle Videos"-Kachel: Modus explizit setzen

    // ---------- Auto-Modus (Geo-Block -> Proxy/VPN) ----------
    private static final int REQ_VPN = 44;
    private static final int REQ_OVPN = 45;
    private static final int REQ_WEBSCRAPE = 46;
    private OvpnManager ovpn;
    private int autoAttempts;
    private boolean autoTriedDirect;
    private boolean autoRunning;
    private ScrapeJob lastJob;
    private String lastLabel, lastHistUrl;
    private boolean lastPush;
    private Runnable pendingAutoAfterVpn;
    private String ovpnPendingUuid;
    private List<APIVpnProfile> autoVpnCands;
    private int autoVpnIndex;
    private volatile boolean autoVpnAwaitProfiles;

    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        siteTitle = getIntent().getStringExtra("title");
        siteUrl = getIntent().getStringExtra("url");
        siteRegion = getIntent().getStringExtra("region");
        siteId = getIntent().getStringExtra("id");
        if (siteUrl == null) { finish(); return; }
        pm = ProxyManager.get(this);
        searchTerms.addAll(UserStore.getSearchTerms(this));
        buildUi();
        // Gelernt: Site braucht Auto Web-Scrape -> direkt starten,
        // den zum Scheitern verurteilten HTML-Scrape ueberspringen
        if ("ws".equals(UserStore.getSiteMethod(this, siteId))) {
            wsTried.add(siteUrl);
            startWebScrape(siteUrl, siteTitle == null ? siteUrl : siteTitle, false, siteUrl);
        } else {
            load(siteUrl, siteTitle == null ? siteUrl : siteTitle, false);
        }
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
        statusView.setPadding(0, 2, 0, 2);
        root.addView(statusView);

        cursorView = new TextView(this);
        cursorView.setTextColor(Color.rgb(200, 200, 210));
        cursorView.setTextSize(14);
        cursorView.setGravity(Gravity.CENTER);
        cursorView.setSingleLine(true);
        cursorView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        cursorView.setPadding(0, 0, 0, 4);
        root.addView(cursorView);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnCats = mkBtn("Kategorien");
        btnCats.setOnClickListener(v -> showCategories());
        btnVids = mkBtn("Videos");
        btnVids.setOnClickListener(v -> setMode(false));
        btnOpen = mkBtn("Seite öffnen");
        btnOpen.setOnClickListener(v -> openWeb(currentUrl(), currentLabel.isEmpty() ? siteTitle : currentLabel));
        btnReload = mkBtn("Neu");
        btnReload.setOnClickListener(v -> load(currentUrl(), currentLabel.isEmpty() ? siteTitle : currentLabel, false));
        btnRow.addView(btnCats, w(0));
        btnRow.addView(btnVids, w(8));
        btnRow.addView(btnOpen, w(8));
        btnRow.addView(btnReload, w(8));
        btnFav = mkBtn("Fav");
        btnFav.setOnClickListener(v -> toggleSiteFav());
        btnRow.addView(btnFav, w(8));
        btnSearch = mkBtn("Suche");
        btnSearch.setOnClickListener(v -> promptSearch(""));
        btnRow.addView(btnSearch, w(8));
        updateFavLabel();
        root.addView(btnRow);

        grid = new GridView(this);
        grid.setNumColumns(3);
        grid.setVerticalSpacing(14);
        grid.setHorizontalSpacing(14);
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setSelector(new android.graphics.drawable.ColorDrawable(C_BTN_FOCUS));
        grid.setDrawSelectorOnTop(true); // Kacheln haben eigene bg-Farbe - Fokus sonst unsichtbar
        adapter = new GridAdapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((p, v, pos, id) -> onItem(pos));
        grid.setOnItemLongClickListener((p, v, pos, id) -> {
            // Long-Press auf SUCHE-Kachel = globalen Begriff loeschen
            if (showCategories && pos < searchTerms.size()) {
                String t = searchTerms.remove(pos);
                UserStore.removeSearchTerm(this, t);
                ((BaseAdapter) grid.getAdapter()).notifyDataSetChanged();
                Toast.makeText(this, "Suchbegriff \"" + t + "\" geloescht",
                        Toast.LENGTH_SHORT).show();
                return true;
            }
            if (!showCategories && pos < videos.size()) {
                SiteScraper.Video vd = videos.get(pos);
                UserStore.FavVideo fv = new UserStore.FavVideo(vd.title, vd.pageUrl, vd.thumbUrl);
                boolean wasFav = UserStore.isFavVideo(this, vd.pageUrl);
                UserStore.toggleFavVideo(this, fv);
                Toast.makeText(this, wasFav ? "aus Favoriten entfernt" : "zu Favoriten hinzugefuegt",
                        Toast.LENGTH_SHORT).show();
                return true;
            }
            return false;
        });
        root.addView(grid, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        ui.post(() -> grid.requestFocus());
    }

    private String currentUrl() {
        return backStack.isEmpty() ? siteUrl : backStack.get(backStack.size() - 1).url;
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

    /** Oranger Auswahlrahmen fuer fokussierte Kacheln. */
    private android.graphics.drawable.GradientDrawable frameDrawable() {
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setColor(C_PANEL);
        d.setStroke((int) (3 * getResources().getDisplayMetrics().density), C_FOCUS_LINE);
        return d;
    }

    private android.graphics.drawable.ColorDrawable flatDrawable(int color) {
        return new android.graphics.drawable.ColorDrawable(color);
    }

    /** Kategorien-Button: vorhandene Kacheln zeigen, sonst Site-Index laden. */
    private void showCategories() {
        if (!cats.isEmpty() || !searchTerms.isEmpty()) {
            setMode(true);
            return;
        }
        // Aktuelle Seite hat keine Kategorien -> dedizierten Index versuchen
        setMode(true); // Index-Ergebnis muss als Kategorien erscheinen
        startScrape(() -> SiteScraper.categoryIndex(siteUrl, pm),
                "Kategorien-Index", false, null);
    }

    private static class HistEntry {
        final String url, label;
        final boolean catsMode;
        HistEntry(String url, String label, boolean catsMode) {
            this.url = url; this.label = label; this.catsMode = catsMode;
        }
    }

    // ---------- Laden ----------

    private interface ScrapeJob { SiteScraper.Result run(); }

    private void load(final String url, final String label, final boolean pushHistory) {
        startScrape(() -> SiteScraper.scrape(url, pm), label, pushHistory, url);
    }

    private void startScrape(final ScrapeJob job, final String label,
                             final boolean pushHistory, final String historyUrl) {
        if (loading) return;
        loading = true;
        lastJob = job; lastLabel = label; lastPush = pushHistory; lastHistUrl = historyUrl;
        statusView.setText("lade: " + label + " ...");
        new Thread(() -> {
            SiteScraper.Result r = job.run();
            ui.post(() -> {
                loading = false;
                if (r.error != null && r.videos.isEmpty() && r.categories.isEmpty()) {
                    pendingMode = null;
                    wsError = r.error;
                    // historyUrl = Ziel-URL des Jobs (Kategorie/Suche/Seite)
                    final String target = historyUrl != null ? historyUrl : currentUrl();
                    // Erst pruefen, ob ueberhaupt Internet da ist -
                    // sonst sind Web-Scrape/Auto-Versuche sinnlos
                    statusView.setText("pruefe Internet ...");
                    new Thread(() -> {
                        boolean net = internetUp();
                        ui.post(() -> {
                            if (!net) {
                                String msg = ProxyVpnService.tunnelActive
                                        ? "kein Internet - Proxy-Tunnel evtl. das Problem?"
                                        : "kein Internet erreichbar";
                                statusView.setText("Fehler: " + r.error + " - " + msg);
                                Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                                return;
                            }
                            continueAfterFail(r, target, label, pushHistory, historyUrl);
                        });
                    }, "netcheck").start();
                    return;
                }
                applyResult(r, label, pushHistory, historyUrl);
            });
        }, "scrape").start();
    }

    /** Internet-Check: zwei unabhaengige Endpunkte, direkt (kein Proxy). */
    private boolean internetUp() {
        String[] probes = {
                "https://api.ipify.org",
                "http://ip-api.com/json/?fields=status"
        };
        for (String u : probes) {
            java.net.HttpURLConnection c = null;
            try {
                c = (java.net.HttpURLConnection) new java.net.URL(u).openConnection();
                c.setConnectTimeout(5000);
                c.setReadTimeout(5000);
                c.setRequestProperty("User-Agent", "Cumiland/1.0");
                if (c.getResponseCode() < 500) { c.disconnect(); return true; }
            } catch (Exception ignored) {
            } finally { if (c != null) c.disconnect(); }
        }
        return false;
    }

    /** Nach Internet-Check: Web-Scrape -> Auto-Modus -> WebView-Angebot. */
    private void continueAfterFail(SiteScraper.Result r, String target, String label,
                                   boolean pushHistory, String historyUrl) {
        // 1) Auto Web-Scrape (schnell, loest JS/CF) - einmal pro URL
        if (wsTried.add(target)) {
            statusView.setText("Fehler: " + r.error
                    + " - Auto Web-Scrape laeuft (oeffnet Seite im Hintergrund) ...");
            Toast.makeText(this, "Auto Web-Scrape: Seite wird im Hintergrund"
                    + " geladen und ausgelesen ...", Toast.LENGTH_LONG).show();
            startWebScrape(target, label, pushHistory, historyUrl);
            return;
        }
        // 2) Auto-Modus (Geo-Block -> Proxy/VPN)
        if (maybeAuto(r.error)) return;
        // 3) Search69-API-Fallback (Meta-Index, direkte Streams)
        if (trySearch69Fallback(label, pushHistory, historyUrl)) return;
        UserStore.noteScrapeResult(this, siteId, 0, 0, r.error);
        statusView.setText("Fehler: " + r.error);
        ui.postDelayed(() -> offerWebView(r.error), 600);
    }

    /** Domain der aktuellen Site ohne www. - Schluessel fuer die
     *  Search69-API (/sites/videos?website=<domain>). */
    private String siteKey() {
        try {
            String h = new java.net.URL(siteUrl).getHost().toLowerCase();
            return h.startsWith("www.") ? h.substring(4) : h;
        } catch (Exception e) { return siteUrl; }
    }

    /**
     * Search69-API-Fallback: wenn Scraper UND Web-Scrape scheitern,
     * liefert der Meta-Index (324 Quellen) Videos als hornyhill.st-
     * Mirrors - die StreamResolver-Seite loest sie zu direkten
     * CDN-URLs auf. Ein Versuch pro Site (API ist langsam);
     * bei "Suche:"-Labels global suchen statt nur die Site.
     */
    private boolean trySearch69Fallback(String label, boolean pushHistory, String historyUrl) {
        if (Search69Api.isSearch69Site(siteUrl) || !s69Tried.add(siteKey()))
            return false;
        final String term = label != null && label.startsWith("Suche: ")
                ? label.substring(7).trim() : null;
        statusView.setText("versuche Search69-API ...");
        // Pagination-Kontext: nextUrl muss eine 69search-URL sein
        final String s69page = term != null && !term.isEmpty()
                ? "https://69search.com/?sq=" + Search69Api.enc(term)
                : "https://69search.com/?s69site=" + Search69Api.enc(siteKey());
        new Thread(() -> {
            SiteScraper.Result r2 = term != null && !term.isEmpty()
                    ? Search69Api.search(term, pm, s69page)
                    : Search69Api.siteVideos(siteKey(), pm, s69page);
            ui.post(() -> {
                if (r2 != null && r2.ok && !r2.videos.isEmpty()) {
                    r2.finalUrl = historyUrl;
                    applyResult(r2, label + " [S69]", pushHistory, historyUrl);
                } else {
                    UserStore.noteScrapeResult(this, siteId, 0, 0, "search69 leer");
                    statusView.setText("Fehler: Search69 lieferte nichts");
                    ui.postDelayed(() -> offerWebView("Search69 ohne Ergebnis"), 600);
                }
            });
        }, "search69").start();
        return true;
    }

    /** Scrape-Ergebnis (HTML- oder WebView-Scrape) in die Ansicht uebernehmen. */
    private void applyResult(SiteScraper.Result r, String label,
                             boolean pushHistory, String historyUrl) {
        // Lernt die funktionierende Methode pro Site (scrape/ws/geo)
        boolean viaAuto = autoAttempts > 0;
        autoAttempts = 0;
        autoTriedDirect = false;
        if (appendMode) {
            // "Weiter laden"/Prefetch: Videos ANHAENGEN statt ersetzen
            // (Dedupe per pageUrl), Kategorien/Modus bleiben
            java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<>();
            for (SiteScraper.Video v : videos) seen.add(v.pageUrl);
            for (SiteScraper.Video v : r.videos)
                if (seen.add(v.pageUrl)) videos.add(v);
        } else {
            cats.clear(); cats.addAll(r.categories);
            videos.clear(); videos.addAll(r.videos);
        }
        nextUrl = r.nextUrl;
        if (appendMode) silentAppends++; else silentAppends = 0;
        appendMode = false;
        prefetchNext();
        currentLabel = label;
        if (r.searchTemplate != null) {
            lastTemplate = r.searchTemplate;
            // Template global cachen - die Global-Suche nutzt es ohne
            // erst die Homepage erneut scrapen zu muessen
            getSharedPreferences("cumiland", MODE_PRIVATE).edit()
                    .putString("stpl_" + siteUrl, r.searchTemplate).apply();
        }
        // Beim Reinzoomen (Kategorie/Suche/Weiter) direkt Videos zeigen,
        // wenn vorhanden - nur der erste Seitenaufruf startet in Kategorien
        if (forceVideos || (pushHistory && !videos.isEmpty())) showCategories = false;
        else if (showCategories && cats.isEmpty() && searchTerms.isEmpty()) showCategories = false;
        forceVideos = false;
        // BACK-Restore: Modus der Zielseite uebernehmen
        if (pendingMode != null) { showCategories = pendingMode; pendingMode = null; }
        if (pushHistory) backStack.add(new HistEntry(
                historyUrl != null ? historyUrl
                        : (r.finalUrl != null ? r.finalUrl : siteUrl),
                label, showCategories));
        String shown = historyUrl != null ? historyUrl
                : (r.finalUrl != null ? r.finalUrl : siteUrl);
        UserStore.noteScrapeResult(this, siteId, videos.size(), cats.size(),
                "webscrape".equals(r.error) ? r.error : null);
        if (siteId != null) {
            UserStore.setSiteMethod(this, siteId,
                    "webscrape".equals(r.error) ? "ws" : (viaAuto ? "geo" : "scrape"));
        }
        statusView.setText(label + " | "
                + (videos.isEmpty() && !cats.isEmpty()
                    ? cats.size() + " Kategorien"
                    : videos.size() + (nextUrl != null ? "+" : "")
                        + " Videos, " + cats.size() + " Kategorien")
                + (ProxyVpnService.tunnelActive ? " | VPN" : "")
                + (r.error == null ? "" : " | Auto Web-Scrape")
                + "\n" + shown);
        adapter.notifyDataSetChanged();
        // Globale App-Sprache: Titel uebersetzen (async, mutiert Felder)
        Translator.translateResult(this, r, () -> ui.post(adapter::notifyDataSetChanged));
    }

    // ---------- Auto-Modus (Geo-Block -> Proxy/VPN) ----------

    /** Bei block-artigem Fehler: Auto-Modus starten statt nur Fehler zeigen. */
    private boolean maybeAuto(String error) {
        String mode = AutoGeo.getMode(this);
        if (AutoGeo.MODE_OFF.equals(mode) || autoRunning || autoAttempts >= 3
                || !AutoGeo.looksLikeBlock(error)) return false;
        autoRunning = true;
        autoAttempts++;
        statusView.setText("Auto-" + AutoGeo.modeLabel(mode) + ": Teste Ausweg "
                + autoAttempts + " fuer " + AutoGeo.countryLabel(AutoGeo.getCountry(this)) + " ...");
        // Erster Ausweg immer: direkt ohne Proxy/Tunnel - die private
        // IP passiert Cloudflare & Co., Datacenter-Exits oft nicht.
        if (ProxyVpnService.tunnelActive && !autoTriedDirect) {
            autoTriedDirect = true;
            statusView.setText("Auto: direkter Versuch ohne Proxy ...");
            Intent i = new Intent(this, ProxyVpnService.class);
            i.setAction(ProxyVpnService.ACTION_STOP);
            startService(i);
            ui.postDelayed(this::retryLast, 1500);
            return true;
        }
        if (AutoGeo.MODE_PROXY.equals(mode)) runAutoProxy();
        else if (AutoGeo.MODE_OPAL.equals(mode)) runAutoOpal();
        else runAutoVpn();
        return true;
    }

    private void retryLast() {
        autoRunning = false;
        if (lastJob != null) startScrape(lastJob, lastLabel, lastPush, lastHistUrl);
    }

    private void autoFailed(String msg) {
        autoRunning = false;
        statusView.setText("Auto: " + msg);
        Toast.makeText(this, "Auto-Modus: " + msg, Toast.LENGTH_LONG).show();
    }

    // --- Auto-Proxy ---

    private void runAutoProxy() {
        // Tunnel noetig - fetchText routet nur bei aktivem VPN ueber den Relay
        if (!ProxyVpnService.tunnelActive) {
            Intent prep = VpnService.prepare(this);
            if (prep != null) {
                pendingAutoAfterVpn = this::afterProxyTunnel;
                Toast.makeText(this, "Android fragt gleich die VPN-Freigabe - bitte OK", Toast.LENGTH_LONG).show();
                try { startActivityForResult(prep, REQ_VPN); }
                catch (Exception e) { autoFailed("VPN-Freigabe fehlgeschlagen"); }
                return;
            }
            startProxyTunnelService();
        }
        afterProxyTunnel();
    }

    private void afterProxyTunnel() {
        new Thread(() -> {
            try {
                // Relay-Start abwarten (Tunnel + SOCKS-Relay hochfahren)
                for (int i = 0; i < 40 && ProxyVpnService.relayPort <= 0; i++) Thread.sleep(500);
                String cc = AutoGeo.getCountry(this);
                // rotateForRegion(null) = beliebig; Pool ist bereits getestet
                pm.rotateForRegion("any".equals(cc) ? null : cc.toUpperCase());
                ui.post(this::retryLast);
            } catch (Exception e) {
                ui.post(() -> autoFailed("Proxy-Test fehlgeschlagen"));
            }
        }, "auto-proxy").start();
    }

    private void startProxyTunnelService() {
        Intent i = new Intent(this, ProxyVpnService.class);
        i.setAction(ProxyVpnService.ACTION_START);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
        else startService(i);
    }

    // --- Auto-VPN ---

    private void runAutoVpn() {
        // Android erlaubt nur EIN VPN - eigenen Proxy-Tunnel stoppen
        if (ProxyVpnService.tunnelActive) {
            Intent i = new Intent(this, ProxyVpnService.class);
            i.setAction(ProxyVpnService.ACTION_STOP);
            startService(i);
        }
        if (ovpn == null) {
            ovpn = new OvpnManager(this, new OvpnManager.Listener() {
                @Override public void onState(String state, String message) { }
                @Override public void onProfiles(List<APIVpnProfile> profiles) {
                    if (autoVpnAwaitProfiles) {
                        autoVpnAwaitProfiles = false;
                        ui.post(() -> autoVpnPick());
                    }
                }
                @Override public void onError(String msg) {
                    ui.post(() -> autoFailed(msg));
                }
            });
        }
        autoVpnAwaitProfiles = true;
        ovpn.bind();
        // Falls schon permitted + Profile da: direkt weiter
        if (ovpn.isPermitted() && !ovpn.getProfiles().isEmpty()) {
            autoVpnAwaitProfiles = false;
            ui.post(this::autoVpnPick);
            return;
        }
        // ConfirmDialog-Freigabe o.ae. laeuft - onProfiles/onResume fangen ab
        new Thread(() -> {
            for (int i = 0; i < 80 && autoVpnAwaitProfiles; i++) {
                if (ovpn.isPermitted() && !ovpn.getProfiles().isEmpty()) {
                    autoVpnAwaitProfiles = false;
                    ui.post(() -> autoVpnPick());
                    return;
                }
                try { Thread.sleep(500); } catch (InterruptedException ignored) {}
            }
            if (autoVpnAwaitProfiles) {
                autoVpnAwaitProfiles = false;
                ui.post(() -> autoFailed("OpenVPN-Verbindung nicht bereit"));
            }
        }, "auto-vpn-wait").start();
    }

    private void autoVpnPick() {
        autoVpnCands = AutoGeo.matchProfiles(ovpn.getProfiles(), AutoGeo.getCountry(this));
        if (autoVpnCands.size() > 5) // hoechstens 5 Versuche - Dailoge/Timeouts duerfen nicht endlos laufen
            autoVpnCands = new ArrayList<>(autoVpnCands.subList(0, 5));
        if (autoVpnCands.isEmpty()) {
            autoFailed("kein OVPN-Profil fuer " + AutoGeo.countryLabel(AutoGeo.getCountry(this)));
            return;
        }
        autoVpnIndex = 0;
        autoVpnNext();
    }

    private void autoVpnNext() {
        if (autoVpnCands == null || autoVpnIndex >= autoVpnCands.size()) {
            if (ovpn != null) ovpn.disconnect();
            autoFailed("kein OVPN-Profil verbunden");
            return;
        }
        APIVpnProfile p = autoVpnCands.get(autoVpnIndex++);
        statusView.setText("Auto-VPN: versuche " + p.mName + " ...");
        Intent prep = ovpn.vpnPermissionIntent();
        if (prep != null) {
            ovpnPendingUuid = p.mUUID;
            Toast.makeText(this, "Android fragt gleich die VPN-Freigabe - bitte OK", Toast.LENGTH_LONG).show();
            try { startActivityForResult(prep, REQ_OVPN); }
            catch (Exception e) { autoVpnNext(); }
        } else {
            ovpn.startProfile(p.mUUID);
            watchVpnConnect(p);
        }
    }

    // --- Auto-Opal (GL.iNet Router-VPN, networkweit) ---

    private void runAutoOpal() {
        if (!OpalManager.isConfigured(this)) {
            autoFailed("Opal-Passwort nicht gesetzt (Einstellungen > Opal Router)");
            return;
        }
        // Router-VPN ist netzwerkweit - eigenen Proxy-Tunnel stoppen
        if (ProxyVpnService.tunnelActive) {
            Intent i = new Intent(this, ProxyVpnService.class);
            i.setAction(ProxyVpnService.ACTION_STOP);
            startService(i);
        }
        statusView.setText("Auto-Opal: verbinde mit Router ...");
        new Thread(() -> {
            OpalManager op = new OpalManager(this);
            OpalManager.ExitCandidate orig = null;
            List<OpalManager.ExitCandidate> cands;
            try {
                // Tunnel waehlen: erster enabled, sonst erster
                JSONArray tunnels = op.tunnels();
                JSONObject tun = null;
                for (int i = 0; i < tunnels.length(); i++) {
                    JSONObject t = tunnels.optJSONObject(i);
                    if (t == null) continue;
                    if (tun == null || t.optBoolean("enabled")) tun = t;
                    if (t.optBoolean("enabled")) break;
                }
                if (tun == null) throw new Exception("kein VPN-Tunnel auf dem Router");
                int tid = tun.optInt("tunnel_id", -1);
                JSONObject via = tun.optJSONObject("via");
                orig = new OpalManager.ExitCandidate();
                orig.tunnelId = tid;
                orig.origEnabled = tun.optBoolean("enabled", true);
                if (via != null) {
                    orig.origType = via.optString("type", "");
                    orig.origGroupId = via.optInt("group_id", -1);
                    orig.origClientId = via.optInt("client_id", -1);
                }
                cands = op.collectCandidates(AutoGeo.getCountry(this), tid);
            } catch (Exception e) {
                ui.post(() -> autoFailed("Opal: " + (e.getMessage() != null ? e.getMessage() : "Verbindung fehlgeschlagen")));
                return;
            }
            if (cands.isEmpty()) {
                ui.post(() -> autoFailed("Opal: keine OVPN-Exits gefunden"));
                return;
            }
            // Max 4 Kandidaten - jeder Versuch kann ~35s dauern
            int tried = 0;
            for (OpalManager.ExitCandidate c : cands) {
                if (tried >= 4) break;
                tried++;
                ui.post(() -> statusView.setText("Auto-Opal: versuche " + c.name
                        + (c.isTcp() ? " [TCP]" : "") + " ..."));
                try {
                    op.setTunnelViaOpenVpn(c.tunnelId, c.groupId, c.clientId);
                    // Toggle off/on fuer Reconnect
                    op.setTunnelEnabled(c.tunnelId, false);
                    Thread.sleep(2500);
                    op.setTunnelEnabled(c.tunnelId, true);
                    // Warten bis status==1 (max ~35s)
                    long deadline = System.currentTimeMillis() + 35000;
                    boolean up = false;
                    while (System.currentTimeMillis() < deadline) {
                        JSONArray st = op.vpnStatus();
                        for (int i = 0; i < st.length(); i++) {
                            JSONObject t = st.optJSONObject(i);
                            if (t != null && t.optInt("tunnel_id", -1) == c.tunnelId
                                    && t.optInt("status", 0) == 1) { up = true; break; }
                        }
                        if (up) break;
                        Thread.sleep(1500);
                    }
                    if (!up) continue;
                    Thread.sleep(2000); // Routing braucht einen Moment
                    String want = AutoGeo.getCountry(this);
                    String got = AutoGeo.checkExitCountry();
                    boolean ok = "any".equals(want) || got == null
                            || want.equalsIgnoreCase(got);
                    if (!ok) continue;
                    final String fn = c.name;
                    ui.post(() -> {
                        autoRunning = false;
                        Toast.makeText(this, "Opal verbunden: " + fn
                                + (got != null ? " (" + got + ")" : ""), Toast.LENGTH_LONG).show();
                        retryLast();
                    });
                    return;
                } catch (Exception e) { /* naechster Kandidat */ }
            }
            // Alles fehlgeschlagen - Original-Tunnel wiederherstellen
            try {
                if (orig.origGroupId > 0 && "openvpn".equals(orig.origType))
                    op.setTunnelViaOpenVpn(orig.tunnelId, orig.origGroupId, orig.origClientId);
                op.setTunnelEnabled(orig.tunnelId, orig.origEnabled);
            } catch (Exception ignored) { }
            ui.post(() -> autoFailed("kein Opal-Exit verbunden"));
        }, "auto-opal").start();
    }

    /** Wartet auf CONNECTED, prueft Exit-Land, sonst naechstes Profil. */
    private void watchVpnConnect(final APIVpnProfile p) {
        new Thread(() -> {
            long deadline = System.currentTimeMillis() + 45000;
            boolean sawProgress = false;
            while (System.currentTimeMillis() < deadline) {
                String st = ovpn.getState();
                if ("CONNECTED".equals(st)) {
                    String want = AutoGeo.getCountry(this);
                    String got = AutoGeo.checkExitCountry();
                    boolean ok = "any".equals(want) || got == null
                            || want.equalsIgnoreCase(got);
                    if (ok) {
                        ui.post(() -> {
                            autoRunning = false;
                            Toast.makeText(this, "OVPN verbunden: " + p.mName
                                    + (got != null ? " (" + got + ")" : ""), Toast.LENGTH_LONG).show();
                            retryLast();
                        });
                        return;
                    }
                    // Falsches Land - naechstes Profil
                    ui.post(() -> {
                        if (ovpn != null) ovpn.disconnect();
                        autoVpnNext();
                    });
                    return;
                }
                if ("CONNECTING".equals(st) || "AUTH".equals(st) || "WAIT".equals(st)
                        || "RECONNECTING".equals(st)) sawProgress = true;
                if (sawProgress && ("DISCONNECTED".equals(st) || "EXPIRED".equals(st))) break;
                try { Thread.sleep(500); } catch (InterruptedException ignored) {}
            }
            ui.post(() -> {
                if (ovpn != null) ovpn.disconnect();
                autoVpnNext();
            });
        }, "auto-vpn-watch").start();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_VPN) {
            if (resultCode == RESULT_OK && pendingAutoAfterVpn != null) {
                Runnable r = pendingAutoAfterVpn;
                pendingAutoAfterVpn = null;
                startProxyTunnelService();
                r.run();
            } else if (resultCode != RESULT_OK) {
                pendingAutoAfterVpn = null;
                autoFailed("VPN-Freigabe abgelehnt");
            }
        } else if (requestCode == REQ_WEBSCRAPE) {
            if (resultCode == RESULT_OK && data != null) {
                String json = data.getStringExtra(WebScrapeActivity.RESULT_ITEMS);
                SiteScraper.Result r = parseWebScrape(json);
                if (r != null && (!r.videos.isEmpty() || !r.categories.isEmpty())) {
                    wsTried.remove(wsUrl); // URL darf beim naechsten Mal wieder
                    applyResult(r, wsLabel, wsPush, wsHistUrl);
                    return;
                }
            }
            // Web-Scrape hat nichts geliefert -> Auto-Modus (Geo),
            // Search69-Fallback, danach das WebView-Angebot
            if (wsError != null && maybeAuto(wsError)) return;
            if (trySearch69Fallback(wsLabel, wsPush, wsHistUrl)) return;
            offerWebView("Web-Scrape ohne Ergebnis");
        } else if (requestCode == REQ_OVPN && ovpn != null) {
            ovpn.onPermissionResult();
            if (resultCode == RESULT_OK && ovpnPendingUuid != null) {
                APIVpnProfile p = null;
                if (autoVpnCands != null) {
                    for (APIVpnProfile c : autoVpnCands)
                        if (c.mUUID.equals(ovpnPendingUuid)) { p = c; break; }
                }
                String uuid = ovpnPendingUuid;
                ovpnPendingUuid = null;
                ovpn.startProfile(uuid);
                if (p != null) watchVpnConnect(p);
            } else if (resultCode != RESULT_OK) {
                ovpnPendingUuid = null;
                autoVpnNext();
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (ovpn != null) ovpn.onPermissionResult();
    }

    @Override
    protected void onDestroy() {
        if (ovpn != null) ovpn.unbind();
        super.onDestroy();
    }

    /** Suche auf dieser Site: Template wenn erkannt, sonst Fallbacks. */
    private void loadSearch(final String term) {
        UserStore.addSearchTerm(this, term); // global merken
        searchTerms.clear();
        searchTerms.addAll(UserStore.getSearchTerms(this));
        startScrape(() -> SiteScraper.search(siteUrl, term, lastTemplate, pm),
                "Suche: " + term, true, SiteScraper.searchUrl(siteUrl, term, lastTemplate));
    }

    /** Such-Dialog: Eingabefeld + Vorschlags-Liste (Site-Kategorien,
     *  eigene Suchbegriffe, Popular-Tags). Klick = ins Feld uebernehmen,
     *  lang = gespeicherten Begriff loeschen. */
    private void promptSearch(final String preset) {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setText(preset);
        et.setHint("Suchbegriff (wird global gespeichert)");
        et.setSingleLine(true);
        et.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 20);
        // Explizite Farben: das Dialog-Theme liefert auf dem Bravia
        // dunkle Schrift auf dunklem Grund (unsichtbar!)
        et.setTextColor(C_TEXT);
        et.setHintTextColor(C_DIM);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        et.setPadding(pad, pad, pad, pad);

        // Begriffe: Site-Kategorien zuerst (relevant), dann User- und
        // Popular-Tags - dedupliziert, max. 60 Eintraege
        final List<String> allTerms = new ArrayList<>();
        final java.util.Set<String> seen = new java.util.HashSet<>();
        final java.util.Set<String> userTerms = new java.util.HashSet<>();
        for (SiteScraper.Category c : cats) addTerm(allTerms, seen, userTerms, c.name, false);
        for (String t : UserStore.getSearchTerms(this)) addTerm(allTerms, seen, userTerms, t, true);
        for (String t : GlobalSearchActivity.POPULAR) addTerm(allTerms, seen, userTerms, t, false);

        // Sichtbare Liste = gefilterte Sicht auf allTerms (Live-Filter)
        final List<String> terms = new ArrayList<>(allTerms);
        final android.widget.ListView lv = new android.widget.ListView(this);
        final TermAdapter ad = new TermAdapter(this, terms);
        lv.setAdapter(ad);
        int lh = (int) (300 * getResources().getDisplayMetrics().density);
        lv.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, lh));
        // Klick = SOFORT suchen (kein Umweg ueber den Button),
        // halten = eigenen gespeicherten Begriff loeschen
        // Dialog-Referenz, damit ein Listen-Klick ihn schliessen kann
        final android.app.AlertDialog[] dlg = new android.app.AlertDialog[1];
        lv.setOnItemClickListener((p, v, pos, id) -> {
            if (dlg[0] != null) dlg[0].dismiss();
            loadSearch(terms.get(pos));
        });
        lv.setOnItemLongClickListener((p, v, pos, id) -> {
            String t = terms.get(pos);
            if (!userTerms.contains(t.toLowerCase())) return false;
            UserStore.removeSearchTerm(this, t);
            searchTerms.clear();
            searchTerms.addAll(UserStore.getSearchTerms(this));
            allTerms.remove(t);
            terms.remove(pos);
            userTerms.remove(t.toLowerCase());
            refilter(et, allTerms, terms, ad);
            Toast.makeText(this, "Suchbegriff \"" + t + "\" geloescht",
                    Toast.LENGTH_SHORT).show();
            return true;
        });

        // Live-Filter: Tippen filtert die Liste sofort
        et.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(android.text.Editable s) {
                refilter(et, allTerms, terms, ad);
            }
        });

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad, pad, 0);
        box.addView(et);
        box.addView(lv);

        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this)
                .setTitle("Auf " + (siteTitle == null ? "Site" : siteTitle) + " suchen")
                .setMessage("Begriff antippen = sofort suchen. Halten = eigenen Begriff loeschen.")
                .setView(box)
                .setPositiveButton("Suchen", (d, w) -> {
                    String t = et.getText().toString().trim();
                    if (!t.isEmpty()) loadSearch(t);
                })
                .setNegativeButton("Abbrechen", null);
        dlg[0] = b.create();
        dlg[0].show();
        // Titel/Message/Buttons ebenfalls einfärben (Theme ist auf
        // dem TV dunkel-auf-dunkel)
        android.widget.TextView dt = dlg[0].findViewById(android.R.id.title);
        if (dt != null) dt.setTextColor(C_ACCENT);
        android.widget.TextView dm = dlg[0].findViewById(android.R.id.message);
        if (dm != null) dm.setTextColor(C_DIM);
        android.widget.Button bp = dlg[0].getButton(android.app.AlertDialog.BUTTON_POSITIVE);
        android.widget.Button bn = dlg[0].getButton(android.app.AlertDialog.BUTTON_NEGATIVE);
        if (bp != null) bp.setTextColor(C_ACCENT);
        if (bn != null) bn.setTextColor(C_DIM);
    }

    /** Liste auf den aktuellen Eingabetext filtern (live). */
    private static void refilter(android.widget.EditText et,
                                 List<String> all, List<String> vis,
                                 TermAdapter ad) {
        String q = et.getText().toString().trim().toLowerCase();
        vis.clear();
        if (q.isEmpty()) vis.addAll(all);
        else for (String t : all)
            if (t.toLowerCase().contains(q)) vis.add(t);
        ad.notifyDataSetChanged();
    }

    /** Groessere, TV-lesbare Listenzeilen fuer den Suchdialog. */
    private static class TermAdapter
            extends android.widget.ArrayAdapter<String> {
        TermAdapter(android.content.Context ctx, List<String> items) {
            super(ctx, android.R.layout.simple_list_item_1, items);
        }
        @Override
        public android.view.View getView(int pos, android.view.View cv,
                                         android.view.ViewGroup parent) {
            android.view.View v = super.getView(pos, cv, parent);
            if (v instanceof android.widget.TextView) {
                android.widget.TextView tv = (android.widget.TextView) v;
                tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 19);
                tv.setTextColor(C_TEXT);
                int p = (int) (14 * getContext().getResources()
                        .getDisplayMetrics().density);
                tv.setPadding(p, p / 2, p, p / 2);
                tv.setMinHeight((int) (46 * getContext().getResources()
                        .getDisplayMetrics().density));
            }
            return v;
        }
    }

    private static void addTerm(List<String> terms, java.util.Set<String> seen,
                                java.util.Set<String> userTerms,
                                String t, boolean isUser) {
        if (t == null) return;
        t = t.trim();
        if (t.isEmpty() || !seen.add(t.toLowerCase())) return;
        terms.add(t);
        if (isUser) userTerms.add(t.toLowerCase());
        if (terms.size() >= 60) return;
    }

    private void toggleSiteFav() {
        if (siteId == null || siteUrl == null) {
            Toast.makeText(this, "kein Site-Kontext", Toast.LENGTH_SHORT).show();
            return;
        }
        UserStore.FavSite fs = new UserStore.FavSite(siteId,
                siteTitle == null ? siteUrl : siteTitle, siteUrl, siteRegion);
        boolean wasFav = UserStore.isFavSite(this, siteUrl);
        UserStore.toggleFavSite(this, fs);
        updateFavLabel();
        Toast.makeText(this, wasFav ? "Site aus Favoriten entfernt" : "Site zu Favoriten hinzugefuegt",
                Toast.LENGTH_SHORT).show();
    }

    private void updateFavLabel() {
        if (btnFav == null) return;
        boolean fav = siteUrl != null && UserStore.isFavSite(this, siteUrl);
        btnFav.setText(fav ? "Fav*" : "Fav");
    }

    /** Naechste Seite im Hintergrund vorladen (einmal pro URL). */
    private void prefetchNext() {
        final String u = nextUrl;
        if (u == null || u.equals(prefetchedUrl) || u.equals(prefetchingUrl)) return;
        prefetchingUrl = u;
        new Thread(() -> {
            SiteScraper.Result r = SiteScraper.scrape(u, pm);
            ui.post(() -> {
                prefetchingUrl = null;
                if (r != null && r.ok && u.equals(nextUrl)) {
                    prefetched = r; prefetchedUrl = u;
                    // Still anhängen: die Videos sind schon da - keine
                    // Wartezeit, keine Klicks. Status-Zahl wächst mit.
                    // Max. 3 Auto-Anhänge pro Seitenkontext (API-Last!),
                    // danach nur noch manuell per "Weiter laden".
                    if (silentAppends < 3) {
                        appendMode = true;
                        applyResult(r, currentLabel, false, null);
                    }
                }
            });
        }, "prefetch").start();
    }

    private void loadMore() {
        if (nextUrl == null || loading) return;
        // Prefetch Treffer? -> sofort anwenden, naechste Seite wieder vorladen
        if (prefetched != null && nextUrl.equals(prefetchedUrl)) {
            SiteScraper.Result r = prefetched;
            String u = nextUrl;
            prefetched = null; prefetchedUrl = null;
            appendMode = true;
            applyResult(r, currentLabel + " (weiter)", true, u);
            return;
        }
        appendMode = true;
        load(nextUrl, currentLabel + " (weiter)", true);
    }

    // ---------- Web-Scrape (WebView-basierter Fallback-Scraper) ----------

    private String wsLabel;
    private boolean wsPush;
    private String wsHistUrl;
    private String wsUrl;
    private String wsError;
    private final java.util.Set<String> wsTried = new java.util.HashSet<>();
    private final java.util.Set<String> s69Tried = new java.util.HashSet<>(); // Search69-Fallback: 1x pro Site

    private void startWebScrape(String url, String label, boolean pushHistory, String historyUrl) {
        wsLabel = label; wsPush = pushHistory; wsHistUrl = historyUrl; wsUrl = url;
        Intent i = new Intent(this, WebScrapeActivity.class);
        i.putExtra(WebScrapeActivity.EXTRA_URL, url);
        i.putExtra(WebScrapeActivity.EXTRA_TITLE,
                label == null || label.isEmpty() ? siteTitle : label);
        try { startActivityForResult(i, REQ_WEBSCRAPE); }
        catch (Exception e) {
            statusView.setText("Fehler: Web-Scrape nicht startbar");
            ui.postDelayed(() -> offerWebView("Web-Scrape nicht startbar"), 300);
        }
    }

    /** WebScrapeActivity liefert {"v":[{u,t,s}],"c":[{u,t}]} als JSON. */
    private SiteScraper.Result parseWebScrape(String json) {
        if (json == null) return null;
        try {
            org.json.JSONObject j = new org.json.JSONObject(json);
            SiteScraper.Result r = new SiteScraper.Result();
            r.error = "webscrape"; // Statuszeile markiert die Quelle
            org.json.JSONArray vs = j.optJSONArray("v");
            if (vs != null) for (int i = 0; i < vs.length(); i++) {
                org.json.JSONObject o = vs.getJSONObject(i);
                SiteScraper.Video v = new SiteScraper.Video();
                v.pageUrl = o.optString("u");
                v.title = o.optString("t");
                v.thumbUrl = o.optString("s");
                if (v.pageUrl.startsWith("http") && !v.title.isEmpty()) r.videos.add(v);
            }
            org.json.JSONArray cs = j.optJSONArray("c");
            if (cs != null) for (int i = 0; i < cs.length(); i++) {
                org.json.JSONObject o = cs.getJSONObject(i);
                SiteScraper.Category c = new SiteScraper.Category();
                c.url = o.optString("u");
                c.name = o.optString("t");
                if (c.url.startsWith("http") && !c.name.isEmpty()) r.categories.add(c);
            }
            return r;
        } catch (Exception e) {
            android.util.Log.w("Cumiland", "webscrape parse: " + e);
            return null;
        }
    }

    /** Scrape-Fehler: Nutzer fragen, ob die Seite im WebView geöffnet wird. */
    private void offerWebView(String error) {
        new AlertDialog.Builder(this)
                .setTitle("Seite laden fehlgeschlagen")
                .setMessage("Scraper: " + error
                        + "\n\nDie Seite im Browser (WebView) oeffnen?\n"
                        + "JS-/Alters-Pruefungen loesen sich dort von selbst.")
                .setPositiveButton("Oeffnen", (d, w) ->
                        openWeb(currentUrl(), currentLabel.isEmpty() ? siteTitle : currentLabel))
                .setNegativeButton("Hier bleiben", null)
                .show();
    }

    private void openWeb(String url, String title) {
        Intent i = new Intent(this, WebActivity.class);
        i.putExtra("url", url);
        i.putExtra("title", title == null ? "" : title);
        i.putExtra("region", siteRegion == null ? "" : siteRegion);
        startActivity(i);
    }

    /** Video antippen: Player-Modus beachten (Einstellungen).
     *  exo = ExoPlayer direkt, web = WebView-Browser, ask = Dialog. */
    private void openVideo(String url, String title) {
        String mode = UserStore.getVideoPlayerMode(this);
        if (UserStore.VP_WEB.equals(mode)) { openWeb(url, title); return; }
        if (UserStore.VP_ASK.equals(mode)) {
            new AlertDialog.Builder(this)
                    .setTitle("Player waehlen")
                    .setItems(new String[]{
                            "ExoPlayer (direkt, werbefrei)",
                            "WebView-Browser (Seite + Player)",
                            "Immer WebView-Browser"}, (d, w) -> {
                        if (w == 0) startPlayer(url, title);
                        else {
                            if (w == 2) UserStore.setVideoPlayerMode(this, UserStore.VP_WEB);
                            openWeb(url, title);
                        }
                    })
                    .show();
            return;
        }
        startPlayer(url, title);
    }

    private void startPlayer(String url, String title) {
        Intent i = new Intent(this, PlayerActivity.class);
        i.putExtra("url", url);
        i.putExtra("title", title == null ? "" : title);
        // Playlist: Geschwister-Videos mitgeben (max. 100) - Player
        // kann dann per Playlist-Button/Auto-Next weiterschalten
        if (!videos.isEmpty()) {
            int n = Math.min(videos.size(), 100);
            String[] pu = new String[n], pt = new String[n];
            for (int k = 0; k < n; k++) {
                pu[k] = videos.get(k).pageUrl;
                pt[k] = videos.get(k).title;
            }
            i.putExtra("pl_urls", pu);
            i.putExtra("pl_titles", pt);
        }
        startActivity(i);
    }

    private void onItem(int pos) {
        if (showCategories) {
            int termCount = searchTerms.size();
            int catOffset = pos - termCount;
            if (pos < termCount) {
                loadSearch(searchTerms.get(pos));
                return;
            }
            if (catOffset == cats.size()) { // "Alle Videos" am Ende
                backStack.clear();
                forceVideos = true;
                load(siteUrl, siteTitle == null ? siteUrl : siteTitle, false);
                return;
            }
            if (catOffset >= 0 && catOffset < cats.size()) {
                SiteScraper.Category c = cats.get(catOffset);
                load(c.url, c.name, true);
            }
        } else {
            if (pos < videos.size()) {
                SiteScraper.Video v = videos.get(pos);
                openVideo(v.pageUrl, v.title);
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
                HistEntry target = backStack.isEmpty() ? null
                        : backStack.get(backStack.size() - 1);
                pendingMode = target != null ? target.catsMode : Boolean.TRUE;
                load(target != null ? target.url : siteUrl,
                        target != null ? target.label : (siteTitle == null ? siteUrl : siteTitle), false);
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    // ---------- Adapter ----------

    private class GridAdapter extends BaseAdapter {
        @Override public int getCount() {
            if (showCategories) return searchTerms.size() + cats.size() + 1; // + "Alle Videos"
            return videos.size() + (nextUrl != null ? 1 : 0);
        }
        @Override public Object getItem(int pos) { return pos; }
        @Override public long getItemId(int pos) { return pos; }
        // View-Recycling trennt Kategorien (TextView) von Videos (LinearLayout)
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int pos) { return showCategories ? 0 : 1; }

        @Override public View getView(int pos, View convert, ViewGroup parent) {
            if (showCategories) return catView(pos, convert);
            return videoView(pos, convert instanceof LinearLayout ? convert : null);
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
            int termCount = searchTerms.size();
            int catOffset = pos - termCount;
            if (pos < termCount) {
                t.setText(" SUCHE: " + searchTerms.get(pos) + " ");
                t.setTextColor(Color.rgb(255, 200, 80));
            } else if (catOffset == cats.size()) {
                t.setText(" Alle Videos ");
                t.setTextColor(Color.rgb(255, 105, 180));
            } else {
                SiteScraper.Category c = cats.get(catOffset);
                t.setText(" " + c.name + " ");
                t.setTextColor(C_TEXT);
            }
            // Auswahlrahmen (orangener Rahmen) + Titel in der Cursor-Zeile
            final String label = t.getText().toString().trim();
            t.setOnFocusChangeListener((v, has) -> {
                v.setBackground(has ? frameDrawable() : flatDrawable(C_PANEL));
                ((TextView) v).setTextColor(defaultCatColor(pos));
                if (has) cursorView.setText("\u25B6 " + label);
            });
            return t;
        }

        private int defaultCatColor(int pos) {
            int termCount = searchTerms.size();
            int catOffset = pos - termCount;
            if (pos < termCount) return Color.rgb(255, 200, 80);
            if (catOffset == cats.size()) return Color.rgb(255, 105, 180);
            return C_TEXT;
        }

        private View videoView(int pos, View convert) {
            LinearLayout cell;
            ImageView iv = null;
            TextView tt;
            if (convert != null && convert.getTag() != null) {
                cell = (LinearLayout) convert;
                View h0 = cell.getChildAt(0);
                if (h0 instanceof ImageView) iv = (ImageView) h0;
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
                iv = ensureThumbImage(cell);
                iv.setImageDrawable(null);
                iv.setBackgroundColor(C_BTN);
                tt.setText("  Weiter laden ...  ");
                tt.setTextColor(Color.rgb(200, 200, 210));
                cell.setOnFocusChangeListener((vw, has) -> {
                    vw.setBackground(has ? frameDrawable() : flatDrawable(C_PANEL));
                    if (has) cursorView.setText("\u25B6 Weiter laden ...");
                });
                return cell;
            }
            SiteScraper.Video v = videos.get(pos);
            tt.setText(v.title);
            tt.setTextColor(C_TEXT);
            cell.setContentDescription("VIDEO: " + (v.title == null ? "" : v.title));
            if (AvifThumbs.isAvifHost(v.thumbUrl)) {
                // AVIF-CDN (z.B. cdn1.44sex.com): kein Decoder auf dem
                // Geraet -> Mini-WebView rendert das Bild direkt
                android.webkit.WebView w = ensureThumbWebView(cell);
                if (!v.thumbUrl.equals(w.getTag())) {
                    w.setTag(v.thumbUrl);
                    AvifThumbs.loadThumb(w, v.thumbUrl);
                }
            } else {
                iv = ensureThumbImage(cell);
                iv.setTag(v.thumbUrl);
                Bitmap cached = v.thumbUrl == null ? null : MEM_CACHE.get(v.thumbUrl);
                if (cached != null) {
                    iv.setImageBitmap(cached);
                } else {
                    iv.setImageDrawable(null);
                    if (v.thumbUrl == null || v.thumbUrl.isEmpty())
                        android.util.Log.w("Cumiland", "thumb leer: " + v.title);
                    loadThumb(cell, iv, v.thumbUrl, siteUrl);
                }
            }
            final String vtitle = v.title;
            cell.setOnFocusChangeListener((vw, has) -> {
                vw.setBackground(has ? frameDrawable() : flatDrawable(C_PANEL));
                if (has) cursorView.setText("\u25B6 " + vtitle);
            });
            return cell;
        }

        private int thumbH() {
            return (int) (150 * getResources().getDisplayMetrics().density);
        }

        /** Zelle hat garantiert einen ImageView als Kind 0 (baut ggf. um). */
        private ImageView ensureThumbImage(LinearLayout cell) {
            View h0 = cell.getChildAt(0);
            if (h0 instanceof ImageView) return (ImageView) h0;
            android.webkit.WebView w = (android.webkit.WebView) h0;
            w.stopLoading();
            w.loadUrl("about:blank");
            cell.removeViewAt(0);
            ImageView iv = new ImageView(SiteActivity.this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setBackgroundColor(C_PANEL);
            cell.addView(iv, 0, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, thumbH()));
            return iv;
        }

        /** Zelle hat garantiert eine Mini-WebView als Kind 0 (AVIF-Thumbnails). */
        private android.webkit.WebView ensureThumbWebView(LinearLayout cell) {
            View h0 = cell.getChildAt(0);
            if (h0 instanceof android.webkit.WebView) return (android.webkit.WebView) h0;
            cell.removeViewAt(0);
            AvifThumbs.PassWebView w = new AvifThumbs.PassWebView(SiteActivity.this);
            cell.addView(w, 0, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, thumbH()));
            return w;
        }

        private void loadThumb(final LinearLayout cell, final ImageView iv,
                               final String url, final String referer) {
            if (url == null || url.isEmpty()) return;
            final String key = url;
            IMG_POOL.execute(() -> {
                Bitmap bmp = MEM_CACHE.get(key);
                if (bmp == null) bmp = diskGet(key);
                if (bmp == null) {
                    // Manche CDNs (z.B. theyarehuge.com hinter Search69)
                    // liefern 403 wenn ueberhaupt ein Referer kommt -
                    // erst mit Referer, bei Fehler ohne nochmal probieren
                    bmp = fetchThumb(key, referer);
                    if (bmp == null && referer != null) bmp = fetchThumb(key, null);
                    if (bmp != null) {
                        MEM_CACHE.put(key, bmp);
                        diskPut(key, bmp);
                    } else if (AvifThumbs.isAvifHost(key)) {
                        // Host erst jetzt als AVIF erkannt -> Zelle auf
                        // Mini-WebView umstellen (nur wenn nicht recycelt)
                        ui.post(() -> {
                            if (cell.getChildAt(0) == iv) {
                                android.webkit.WebView w = ensureThumbWebView(cell);
                                w.setTag(key);
                                AvifThumbs.loadThumb(w, key);
                            }
                        });
                        return;
                    } else {
                        android.util.Log.w("Cumiland", "thumb fail: " + key);
                    }
                }
                if (bmp != null) {
                    final Bitmap fb = bmp;
                    ui.post(() -> {
                        if (key.equals(iv.getTag())) iv.setImageBitmap(fb);
                    });
                }
            });
        }

        /** Ein Thumbnail-Download (null Referer = kein Header). */
        private Bitmap fetchThumb(String url, String referer) {
            java.net.HttpURLConnection c = null;
            try {
                URL u = new URL(url);
                c = (java.net.HttpURLConnection) u.openConnection();
                // Hohe Latenz im Freifunk (~400ms RTT) -> grosszuegige
                // Timeouts, sonst stirbt TLS/Transfer vor dem ersten Byte
                c.setConnectTimeout(15000);
                c.setReadTimeout(30000);
                c.setInstanceFollowRedirects(true);
                c.setRequestProperty("User-Agent",
                        "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36");
                c.setRequestProperty("Accept", "image/avif,image/webp,image/*,*/*;q=0.8");
                if (referer != null) c.setRequestProperty("Referer", referer);
                InputStream in = c.getInputStream();
                byte[] data = readAllBytes(in);
                in.close();
                // AVIF unter .jpg-Endung: Host merken,_decode sinnlos
                if (AvifThumbs.markIfAvif(url, data)) return null;
                Bitmap bmp = BitmapFactory.decodeStream(new java.io.ByteArrayInputStream(data));
                // CDN liefert teils AVIF (ftypavif) unter .jpg-Endung -
                // BitmapFactory kann das nicht, ImageDecoder schon
                if (bmp == null && android.os.Build.VERSION.SDK_INT >= 28) {
                    try {
                        bmp = android.graphics.ImageDecoder.decodeBitmap(
                                android.graphics.ImageDecoder.createSource(data),
                                (dec, info, src) -> dec.setAllocator(
                                        android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE));
                    } catch (Exception ignored) {}
                }
                if (bmp == null)
                    android.util.Log.w("Cumiland", "thumb decode-null: " + url);
                return bmp;
            } catch (Exception e) {
                android.util.Log.w("Cumiland", "thumb ex (" + e.getClass().getSimpleName()
                        + " " + e.getMessage() + "): " + url);
                return null;
            } finally { if (c != null) c.disconnect(); }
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

        private byte[] readAllBytes(InputStream in) throws Exception {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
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

    @Override
    public boolean dispatchKeyEvent(KeyEvent ev) {
        if (TvCursor.handleKey(this, ev)) return true;
        return super.dispatchKeyEvent(ev);
    }
}
