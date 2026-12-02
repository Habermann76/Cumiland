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
    private boolean descended;       // Kategorie-Seite nachgeladen?
    private JSONArray firstCats;     // Kategorien der Startseite
    private String fallbackInner;    // Startseiten-Ergebnis (Fallback)

    private static final int MAX_ATTEMPTS = 14;   // ~28s Gesamtbudget
    private static final long POLL_MS = 2000;

    /** Generischer DOM-Extraktor: img-Anker = Videos, Text-Anker = Kategorien. */
    private static final String EXTRACT_JS =
        "(function(){"
        + "var vids=[],cats=[],seen={};"
        + "var CAT=/(categor|tags?($|\\/|_)|genre|model|pornstar|channel|collection|playlist|search|login|signup|dmca|about|contact|privacy|terms|sitemap|rss|feed|\\/page\\/|\\/\\d+\\/?$)/i;"
        + "var VID=/(video|watch|view|tube|porn|sex|xxx|clip|movie|film|media|stream|play|\\/out\\/|\\/v\\/|\\/watch)/i;"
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
        + "  if(CAT.test(p)){"
        + "    if(!seen['c'+h]&&t.length>=2&&t.length<=90){seen['c'+h]=1;cats.push({u:h,t:t});}"
        + "    return;"
        + "  }"
        + "  if(img&&src&&(VID.test(p)||h.includes('/out/'))){"
        + "    if(!seen['v'+h]&&t.length>=3){seen['v'+h]=1;vids.push({u:h,t:t,s:src});}"
        + "  }"
        + "});"
        + "return JSON.stringify({v:vids.slice(0,100),c:cats.slice(0,80)});"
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
                status.setText("Web-Scrape: Ladefehler " + code + " - " + desc);
            }
            @Override public void onPageFinished(WebView view, String url) {
                attempts = 0;
                extracting = false;
                status.setText("Web-Scrape: extrahiere ...");
                ui.postDelayed(poll, 1500);
            }
        });
        root.addView(web, new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        String url = getIntent().getStringExtra(EXTRA_URL);
        if (url == null) { setResult(RESULT_CANCELED); finish(); return; }

        // Ein aktiver Proxy-Tunnel lenkt den GANZEN WebView-Traffic durch
        // evtl. tote Proxies (SSL-Fehler) - fuer den Scrape kurz stoppen,
        // die direkte Verbindung ist fuer JS/CF-Sites meist die richtige.
        if (ProxyVpnService.tunnelActive) {
            tunnelStopped = true;
            android.util.Log.i("Cumiland", "webscrape: stoppe Tunnel fuer " + url);
            status.setText("Web-Scrape: stoppe Proxy-Tunnel ...");
            Intent i = new Intent(this, ProxyVpnService.class);
            i.setAction(ProxyVpnService.ACTION_STOP);
            startService(i);
            // Warten bis der Tunnel wirklich unten ist (VPN-Abbau ist async)
            ui.postDelayed(() -> loadWhenReady(url), 2500);
        } else {
            web.loadUrl(url);
        }
        ui.postDelayed(this::timeout, 55000);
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
                    "(document.readyState==='complete'?'1':'0')",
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
                // Kategorie-only Landing (AWM-Startseiten): einmal in die
                // erste Kategorie absteigen und dort die Videos holen
                if (!descended && nv == 0 && nc >= 3) {
                    descended = true;
                    firstCats = j.optJSONArray("c");
                    fallbackInner = inner; // Startseite bleibt nutzbar
                    JSONObject c0 = firstCats.optJSONObject(0);
                    String cu = c0 != null ? c0.optString("u") : "";
                    if (cu.startsWith("http")) {
                        status.setText("Web-Scrape: lade Kategorie-Seite ...");
                        extracting = false;
                        attempts = 0;
                        web.loadUrl(cu);
                        return;
                    }
                }
                if (nv + nc > 0) {
                    if (descended && firstCats != null) {
                        if (nv > 0) {
                            // Startseiten-Kategorien behalten, Videos der
                            // Kategorie-Seite liefern
                            j.put("c", firstCats);
                            inner = j.toString();
                        } else {
                            // Kategorie-Seite ohne Videos -> Startseite
                            inner = fallbackInner;
                        }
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

    private void timeout() {
        if (isFinishing()) return;
        // Kategorie-Abstieg lief ins Timeout -> Startseiten-Ergebnis
        // (Kategorien) trotzdem zurueckgeben statt alles zu verwerfen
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
