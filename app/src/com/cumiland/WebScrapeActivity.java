package com.cumiland;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Build;
import android.view.View;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * WebView-Scraper: laedt eine Seite normal (JS + CF-Challenges loesen
 * sich von selbst), extrahiert danach per JS die Video-/Kategorie-Links
 * aus dem fertigen DOM und liefert sie als JSON an SiteActivity.
 *
 * Generisch: funktioniert auf jeder Tube-Site, deren Karten <a><img>
 * nutzen - auch auf Layouts, die der Regex-Scraper nicht versteht
 * (AWM-Netz, JS-gerenderte Seiten). Category-Links werden an
 * /category/-artiger Pfad erkannt; /out/-Redirects zaehlen als Video.
 */
public class WebScrapeActivity extends Activity {

    public static final String EXTRA_URL = "url";
    public static final String EXTRA_TITLE = "title";
    public static final String RESULT_ITEMS = "items";

    private WebView web;
    private TextView status;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private int attempts;
    private boolean extracting;
    private boolean tunnelStopped;   // eigener Proxy-Tunnel war aktiv
    private String scrapeFallback;   // http-Original falls https scheitert
    private String triedUrl;         // aktuell geladene Haupt-URL
    private JSONArray firstCats;     // Kategorien der Startseite
    private String fallbackInner;    // Startseiten-Ergebnis (Fallback)
    private final java.util.HashSet<String> triedCats = new java.util.HashSet<>();
    private final java.util.LinkedHashMap<String, JSONObject> accVids =
            new java.util.LinkedHashMap<>();
    private int descendTries;        // wie oft in eine Kategorie abgestiegen
    private int vidPages;            // geladene Video-Seiten (Pagination)
    private int emptyPolls;          // Extraktionen ohne Videos auf derselben Seite
    private static final int MAX_DESCEND = 3;
    private static final int MAX_PAGES = 3;      // ~360 Videos pro Kategorie
    private static final int EMPTY_POLLS_NEEDED = 2;

    private static final int MAX_ATTEMPTS = 14;   // ~28s Gesamtbudget
    private static final long POLL_MS = 2000;
    private final Runnable timeoutTask = new Runnable() {
        @Override public void run() { timeout(); }
    };

    /** Leaf-Kategorie: /category/<slug>, /tag/<slug>, /pornstar/<slug> ...
     *  Index-Seiten (/category, /a-z, /pornstar) haben keinen Slug -> keine Videos. */
    private static final java.util.regex.Pattern LEAF_CAT = java.util.regex.Pattern.compile(
            "/(categor\\w*|tags?|pornstars?|genres?|models?|collections?|channels?)/[^/?#]+",
            java.util.regex.Pattern.CASE_INSENSITIVE);

    /** Generischer DOM-Extraktor: img-Anker = Videos, Text-Anker = Kategorien. */
    private static final String EXTRACT_JS =
        "(function(){"
        + "var vids=[],cats=[],seen={},nxt='';"
        + "var CAT=/(categor|tags?($|\\/|_)|genre|model|pornstar|channel|collection|playlist|search|login|signup|dmca|about|contact|privacy|terms|sitemap|rss|feed|\\/page\\/|\\/\\d+\\/?$)/i;"
        + "var VID=/(video|watch|view|tube|porn|sex|xxx|clip|movie|film|media|stream|play|\\/out\\/|\\/v\\/|\\/watch)/i;"
        + "var ln=document.querySelector('link[rel=\"next\"]');"
        + "if(ln&&ln.href)nxt=ln.href;"
        + "document.querySelectorAll('a[href]').forEach(function(a){"
        + "  var h=a.getAttribute('href'); if(!h)return;"
        + "  if(h.indexOf('javascript:')===0||h.indexOf('mailto:')===0||h.indexOf('#')===0)return;"
        + "  try{h=new URL(h,location.href).href}catch(e){return}"
        + "  if(h.indexOf(location.origin)!==0&&!h.includes('/out/'))return;"
        + "  var p='';try{p=new URL(h).pathname}catch(e){}"
        + "  var img=a.querySelector('img');"
        + "  var src='';"
        + "  if(img){src=img.currentSrc||img.src||img.getAttribute('data-src')||img.getAttribute('data-original')||'';}"
        + "  if(src&&src.indexOf('data:')===0)src='';"
        + "  var t=(a.getAttribute('title')||a.textContent||'').replace(/\\s+/g,' ').trim();"
        + "  if(t.length>140)t=t.slice(0,140);"
        + "  if(!nxt){var rel=(a.getAttribute('rel')||'');"
        + "    if(rel.indexOf('next')>=0||/next page/i.test(a.getAttribute('aria-label')||'')"
        + "      ||/^\\s*(next|weiter|›|»)\\s*$/i.test(a.textContent||'')){"
        + "      try{nxt=new URL(h,location.href).href}catch(e){}}}"
        + "  if(CAT.test(p)){"
        + "    if(!seen['c'+h]&&t.length>=2&&t.length<=90){seen['c'+h]=1;cats.push({u:h,t:t});}"
        + "    return;"
        + "  }"
        + "  if(img&&src&&(VID.test(p)||h.includes('/out/'))){"
        + "    if(!seen['v'+h]&&t.length>=3){seen['v'+h]=1;vids.push({u:h,t:t,s:src});}"
        + "  }"
        + "});"
        + "return JSON.stringify({v:vids.slice(0,400),c:cats.slice(0,200),n:nxt});"
        + "})()";

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        android.widget.LinearLayout root = new android.widget.LinearLayout(this);
        root.setOrientation(android.widget.LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);

        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setTextSize(16);
        status.setText("Web-Scrape: lade Seite ...");
        status.setPadding(30, 20, 30, 20);
        root.addView(status);

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setUserAgentString(s.getUserAgentString()
                .replace("Mobile", "X11; Linux x86_64")
                .replace("Android", "X11; Linux x86_64"));
        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageStarted(WebView view, String url, Bitmap favicon) {
                status.setText("Web-Scrape: lade " + hostOf(url) + " ...");
            }
            @Override public void onPageCommitVisible(WebView view, String url) {
                status.setText("Web-Scrape: Seite sichtbar, warte auf Inhalt ...");
            }
            @Override public void onReceivedError(WebView view, int code,
                    String desc, String url) {
                // https-Upgarde fehlgeschlagen (http-only-Site)?
                // Einmal auf das http-Original zurueckfallen
                if (scrapeFallback != null && url != null && url.equals(triedUrl)) {
                    String fb = scrapeFallback;
                    scrapeFallback = null;
                    triedUrl = fb;
                    android.util.Log.i("Cumiland", "webscrape https fehlgeschlagen, retry http: " + fb);
                    status.setText("Web-Scrape: https fehlgeschlagen, versuche http ...");
                    view.loadUrl(fb);
                    return;
                }
                status.setText("Web-Scrape: Ladefehler " + code + " - " + desc);
                android.util.Log.w("Cumiland", "webscrape err " + code + " " + url);
            }
            @Override public android.webkit.WebResourceResponse shouldInterceptRequest(
                    WebView view, android.webkit.WebResourceRequest request) {
                String u = request.getUrl().toString();
                if (NetFilter.isAdUrl(u)) {
                    return new android.webkit.WebResourceResponse("text/plain",
                            "utf-8", new java.io.ByteArrayInputStream(new byte[0]));
                }
                return super.shouldInterceptRequest(view, request);
            }
            @Override public void onPageFinished(WebView view, String url) {
                attempts = 0;
                extracting = false;
                emptyPolls = 0;
                status.setText("Web-Scrape: extrahiere ...");
                ui.postDelayed(poll, 1500);
            }
        });
        root.addView(web, new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        String url = getIntent().getStringExtra(EXTRA_URL);
        if (url == null) { setResult(RESULT_CANCELED); finish(); return; }
        // http -> https: einige Seiten verlangen Secure Context;
        // http bleibt als Einmal-Fallback (onReceivedError)
        String up = SiteScraper.preferHttps(url);
        if (!up.equals(url)) scrapeFallback = url;
        final String loadUrl = up;

        // Ein aktiver Proxy-Tunnel lenkt den GANZEN WebView-Traffic durch
        // evtl. tote Proxies (SSL-Fehler) - fuer den Scrape kurz stoppen,
        // die direkte Verbindung ist fuer JS/CF-Sites meist die richtige.
        if (ProxyVpnService.tunnelActive) {
            tunnelStopped = true;
            android.util.Log.i("Cumiland", "webscrape: stoppe Tunnel fuer " + loadUrl);
            status.setText("Web-Scrape: stoppe Proxy-Tunnel ...");
            Intent i = new Intent(this, ProxyVpnService.class);
            i.setAction(ProxyVpnService.ACTION_STOP);
            startService(i);
            // Warten bis der Tunnel wirklich unten ist (VPN-Abbau ist async)
            ui.postDelayed(() -> loadWhenReady(loadUrl), 2500);
        } else {
            triedUrl = loadUrl;
            web.loadUrl(loadUrl);
        }
        ui.postDelayed(timeoutTask, 55000);
    }

    private int tunnelWaits;

    private void loadWhenReady(String url) {
        if (web == null || isFinishing()) return;
        if (ProxyVpnService.tunnelActive && tunnelWaits++ < 8) {
            ui.postDelayed(() -> loadWhenReady(url), 1000); // noch nicht unten
            return;
        }
        // Nach ~8s trotzdem laden - ein haengender Flag darf den
        // Scrape nicht ewig blockieren
        android.util.Log.i("Cumiland", "webscrape loadUrl " + url
                + " tunnelActive=" + ProxyVpnService.tunnelActive
                + " waits=" + tunnelWaits);
        triedUrl = url;
        web.loadUrl(url);
    }

    private static String hostOf(String url) {
        try { return new java.net.URL(url).getHost(); }
        catch (Exception e) { return url; }
    }

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (web == null || isFinishing()) return;
            attempts++;
            if (attempts > MAX_ATTEMPTS) { timeout(); return; }
            web.evaluateJavascript(
                    // 'interactive' reicht - Videos/Kategorien sind
                    // server-gerendert; 'complete' wartet ewig auf Ads.
                    "(document.readyState==='loading'?'0':'1')",
                    rs -> {
                        boolean ready = "\"1\"".equals(rs);
                        if (ready && !extracting) {
                            extracting = true;
                            extract();
                        } else if (!ready) {
                            ui.postDelayed(poll, POLL_MS);
                        } else {
                            ui.postDelayed(poll, POLL_MS); // ready, aber leer -> nochmal
                        }
                    });
        }
    };

    private void extract() {
        web.evaluateJavascript(EXTRACT_JS, val -> {
            try {
                // Ergebnis ist ein JSON-String-Literal -> entpacken
                String inner = new org.json.JSONTokener(val).nextValue().toString();
                JSONObject j = new JSONObject(inner);
                int nv = j.optJSONArray("v") != null ? j.getJSONArray("v").length() : 0;
                int nc = j.optJSONArray("c") != null ? j.getJSONArray("c").length() : 0;
                android.util.Log.i("Cumiland", "webscrape x: v=" + nv
                        + " c=" + nc + " acc=" + accVids.size()
                        + " tries=" + descendTries + " pg=" + vidPages
                        + " n=" + j.optString("n", "").length());
                if (nv == 0) {
                    emptyPolls++;
                    // Kategorie-only Landing (AWM-Startseiten): in eine
                    // Leaf-Kategorie absteigen und dort die Videos holen.
                    // Erst nach EMPTY_POLLS_NEEDED leeren Extraktionen -
                    // JS-gerenderte Grids brauchen etwas laenger.
                    if (firstCats == null && nc >= 3) {
                        firstCats = j.optJSONArray("c");
                        fallbackInner = inner; // Startseite bleibt nutzbar
                    }
                    if (firstCats != null && emptyPolls >= EMPTY_POLLS_NEEDED
                            && descendTries < MAX_DESCEND) {
                        String cu = nextCatUrl();
                        if (cu != null) {
                            descendTries++;
                            status.setText("Web-Scrape: lade Kategorie-Seite "
                                    + descendTries + "/" + MAX_DESCEND + " ...");
                            extracting = false;
                            attempts = 0;
                            emptyPolls = 0;
                            ui.removeCallbacks(timeoutTask);
                            ui.postDelayed(timeoutTask, 55000);
                            web.loadUrl(cu);
                            return;
                        }
                    }
                    if (firstCats != null && fallbackInner != null
                            && descendTries >= MAX_DESCEND) {
                        // Alle Kategorie-Versuche ohne Videos -> was
                        // akkumuliert wurde (oder Startseite) liefern
                        if (!accVids.isEmpty()) {
                            status.setText("Web-Scrape: " + accVids.size() + " Videos");
                            ui.postDelayed(this::deliverAccumulated, 400);
                        } else {
                            Intent out = new Intent();
                            out.putExtra(RESULT_ITEMS, fallbackInner);
                            status.setText("Web-Scrape: nur Kategorien gefunden");
                            ui.postDelayed(() -> { setResult(RESULT_OK, out); finish(); }, 400);
                        }
                        return;
                    }
                } else {
                    emptyPolls = 0;
                    if (firstCats != null) {
                        // Descend-Modus: Videos ueber Folgeseiten
                        // akkumulieren (AWM: ~120/Seite, ?page=N)
                        mergeVids(j.optJSONArray("v"));
                        vidPages++;
                        String nxt = j.optString("n", "");
                        if (!nxt.isEmpty() && vidPages < MAX_PAGES) {
                            status.setText("Web-Scrape: Seite "
                                    + (vidPages + 1) + "/" + MAX_PAGES + " ...");
                            extracting = false;
                            attempts = 0;
                            emptyPolls = 0;
                            ui.removeCallbacks(timeoutTask);
                            ui.postDelayed(timeoutTask, 55000);
                            web.loadUrl(nxt);
                            return;
                        }
                        JSONObject out = new JSONObject();
                        out.put("v", new JSONArray(accVids.values()));
                        out.put("c", firstCats);
                        inner = out.toString();
                        nv = accVids.size();
                    }
                    Intent out = new Intent();
                    out.putExtra(RESULT_ITEMS, inner);
                    status.setText("Web-Scrape: " + nv + " Videos, " + nc + " Kategorien");
                    ui.postDelayed(() -> { setResult(RESULT_OK, out); finish(); }, 400);
                    return;
                }
            } catch (Exception e) {
                android.util.Log.w("Cumiland", "webscrape parse: " + e);
            }
            extracting = false;
            ui.postDelayed(poll, POLL_MS);
        });
    }

    /** Videos einer Seite dedupliziert in accVids sammeln. */
    private void mergeVids(JSONArray arr) {
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject v = arr.optJSONObject(i);
            if (v == null) continue;
            String u = v.optString("u", "");
            if (!u.isEmpty() && !accVids.containsKey(u)) accVids.put(u, v);
        }
    }

    /** Akkumulierte Videos + Startseiten-Kategorien als Ergebnis. */
    private void deliverAccumulated() {
        try {
            JSONObject out = new JSONObject();
            out.put("v", new JSONArray(accVids.values()));
            out.put("c", firstCats != null ? firstCats : new JSONArray());
            Intent i = new Intent();
            i.putExtra(RESULT_ITEMS, out.toString());
            setResult(RESULT_OK, i);
        } catch (Exception e) {
            setResult(RESULT_CANCELED);
        }
        finish();
    }

    /** Nächste noch nicht probierte Kategorie; Leaf-Links werden
     *  bevorzugt, Index-Links (/category, /a-z) nur als Fallback. */
    private String nextCatUrl() {
        if (firstCats == null) return null;
        String fallback = null;
        for (int i = 0; i < firstCats.length(); i++) {
            JSONObject c = firstCats.optJSONObject(i);
            if (c == null) continue;
            String u = c.optString("u", "");
            if (!u.startsWith("http") || triedCats.contains(u)) continue;
            triedCats.add(u);
            try {
                String path = new java.net.URL(u).getPath();
                if (LEAF_CAT.matcher(path).find()) return u;
            } catch (Exception ignored) { }
            if (fallback == null) fallback = u;
        }
        return fallback;
    }

    private void timeout() {
        if (isFinishing()) return;
        // Kategorie-Abstieg lief ins Timeout -> Akkumulation oder
        // Startseiten-Ergebnis trotzdem zurueckgeben
        if (!accVids.isEmpty()) { deliverAccumulated(); return; }
        if (fallbackInner != null) {
            Intent out = new Intent();
            out.putExtra(RESULT_ITEMS, fallbackInner);
            setResult(RESULT_OK, out);
        } else {
            setResult(RESULT_CANCELED);
        }
        finish();
    }

    /** Gestoppten eigenen Tunnel wieder starten (vor dem Schliessen). */
    private void restoreTunnel() {
        if (tunnelStopped && !ProxyVpnService.tunnelActive) {
            tunnelStopped = false;
            Intent i = new Intent(this, ProxyVpnService.class);
            i.setAction(ProxyVpnService.ACTION_START);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
            else startService(i);
        }
    }

    @Override protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        restoreTunnel();
        if (web != null) { web.stopLoading(); web.destroy(); }
        super.onDestroy();
    }
}
