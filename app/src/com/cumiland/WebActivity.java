package com.cumiland;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

public class WebActivity extends Activity {

    private WebView web;
    private String siteRegion = "";
    private boolean geoRetried;
    private String pageHost = "";
    private int outJumpsLeft;   // /out/-Redirect-Kette (AWM -> Faphouse & Co.)
    private String fallbackUrl; // http-Original falls https-Upgarde scheitert
    private ProxyManager pm;
    private TextView playerBtn;
    private long pageFinishedAt;
    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable mediaPoll = new Runnable() {
        @Override public void run() {
            if (web == null) return;
            // Cookie-/Age-Wall in den ersten ~60s automatisch
            // akzeptieren (Maus-Klick scheitert oft an
            // pointer-events:none-Bannern); Adblock-Wall laeuft
            // durchgaengig (PopMagic & Co. zeigen sie verzoegert)
            if (System.currentTimeMillis() - pageFinishedAt < 60000) {
                web.evaluateJavascript(
                        "(window.__cumilandCookies?window.__cumilandCookies():null)", null);
            }
            web.evaluateJavascript(
                    "(window.__cumilandAdblock?window.__cumilandAdblock():null)", null);
            web.evaluateJavascript(
                    "(window.__cumilandMedia?window.__cumilandMedia():'[]')",
                    val -> {
                        boolean found = val != null && val.length() > 4;
                        if (playerBtn != null)
                            playerBtn.setVisibility(found ? View.VISIBLE : View.GONE);
                    });
            ui.postDelayed(this, 3000);
        }
    };

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        ProgressBar pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        pb.setMax(100);
        pb.setVisibility(View.GONE);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, 12);
        root.addView(pb, plp);

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setUserAgentString(s.getUserAgentString()
                .replace("Mobile", "X11; Linux x86_64")
                .replace("Android", "X11; Linux x86_64"));

        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onProgressChanged(WebView view, int newProgress) {
                pb.setVisibility(newProgress >= 100 ? View.GONE : View.VISIBLE);
                pb.setProgress(newProgress);
            }
        });
        pm = ProxyManager.get(this);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                String scheme = u.getScheme();
                if (scheme != null && !scheme.startsWith("http")) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, u));
                    } catch (Exception ignored) {}
                    return true;
                }
                // Hauptframe-Sprung auf fremde Domain = Ad-/Malvertising-Redirect
                // (z.B. hello.-Seiten) -> blocken, Video-Seite bleibt stehen.
                // Embed-Player sind iframes und werden hier nicht beruehrt.
                if (request.isForMainFrame() && pageHost != null && !pageHost.isEmpty()) {
                    String h = u.getHost();
                    if (h != null) {
                        String hl = h.toLowerCase(), pl = pageHost.toLowerCase();
                        boolean same = hl.equals(pl) || hl.endsWith("." + pl) || pl.endsWith("." + hl);
                        if (!same) {
                            // /out/-Redirectoren (AWM-Netz): die Kette
                            // out -> Tube-Host -> Videoseite ist der
                            // GEWollte Weg - begrenzt erlauben,
                            // danach gilt wieder Ad-Block auf dem Ziel.
                            if (outJumpsLeft > 0) {
                                outJumpsLeft--;
                                pageHost = hl;
                                android.util.Log.i("Cumiland", "allow out-redirect -> " + u);
                                return false;
                            }
                            android.util.Log.i("Cumiland", "block ad-redirect -> " + u);
                            return true;
                        }
                    }
                }
                return false;
            }

            @Override
            public android.webkit.WebResourceResponse shouldInterceptRequest(
                    WebView view, android.webkit.WebResourceRequest request) {
                String u = request.getUrl().toString();
                if (NetFilter.isAdUrl(u)) {
                    // Typgerechte Stub-Antwort statt leerem Body -
                    // Anti-Adblock-Bait (canRunAds, Bild-Dimensionen,
                    // Script-Fehler) soll nicht anschlagen
                    return NetFilter.blockedResponse(u);
                }
                return super.shouldInterceptRequest(view, request);
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request, android.webkit.WebResourceResponse response) {
                if (request.isForMainFrame() && response != null) {
                    int code = response.getStatusCode();
                    // 401/403/451 = typische Geo-/Access-Blocker
                    if (code == 401 || code == 403 || code == 451) geoBlock("HTTP " + code);
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, android.webkit.WebResourceError error) {
                if (request.isForMainFrame()) {
                    // https-Upgarde fehlgeschlagen (http-only-Site)?
                    // Einmal auf das http-Original zurueckfallen
                    if (fallbackUrl != null) {
                        String fb = fallbackUrl;
                        fallbackUrl = null;
                        android.util.Log.i("Cumiland", "https fehlgeschlagen, retry http: " + fb);
                        view.loadUrl(fb);
                        return;
                    }
                    geoBlock("Netzwerkfehler");
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                // Lernt: welche Proxy-Region hat diese Seite funktioniert?
                try {
                    String h = Uri.parse(url).getHost();
                    ProxyManager.Proxy ap = pm.getActive();
                    if (h != null && ap != null && ap.country != null && !ap.country.isEmpty()) {
                        pm.noteHostCountry(h, ap.country);
                    }
                } catch (Exception ignored) {}
                injectMediaBridge(view);
                pageFinishedAt = System.currentTimeMillis();
            }
        });

        String url = getIntent().getStringExtra("url");
        String title = getIntent().getStringExtra("title");
        siteRegion = getIntent().getStringExtra("region");
        if (siteRegion == null) siteRegion = "";
        // http -> https: Seitenplayer verlangen Secure Context
        // ("player needs https"); http bleibt als Fallback
        if (url != null) {
            String up = SiteScraper.preferHttps(url);
            if (!up.equals(url)) fallbackUrl = url;
            url = up;
        }
        try { pageHost = Uri.parse(url).getHost(); } catch (Exception ignored) {}
        // AWM-/out/-Links: Redirect-Kette zum Video-Host zulassen
        outJumpsLeft = (url != null && url.contains("/out/")) ? 3 : 0;
        if (title != null) setTitle(title);
        if (url != null) web.loadUrl(url);

        // Maus-Modus: Cursor am Fensterrand = Seite scrollen
        TvCursor.setEdgeScroller(this, code -> {
            String js;
            switch (code) {
                case KeyEvent.KEYCODE_DPAD_UP:
                    js = "window.scrollBy(0,-window.innerHeight*0.85)"; break;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    js = "window.scrollBy(0,window.innerHeight*0.85)"; break;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    js = "window.scrollBy(-window.innerWidth*0.85,0)"; break;
                default:
                    js = "window.scrollBy(window.innerWidth*0.85,0)";
            }
            web.evaluateJavascript(js, null);
        });

        root.addView(web, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // Schwebender "PLAYER"-Button: erscheint, wenn die Seite
        // Video-Quellen exponiert (video-Tag, jwplayer, videojs)
        playerBtn = new TextView(this);
        playerBtn.setText("\u25B6 PLAYER");
        playerBtn.setTextColor(Color.WHITE);
        playerBtn.setTextSize(16);
        playerBtn.setGravity(android.view.Gravity.CENTER);
        playerBtn.setPadding(28, 14, 28, 14);
        playerBtn.setBackgroundColor(0xCCFF8800);
        playerBtn.setFocusable(true);
        playerBtn.setVisibility(View.GONE);
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        bp.gravity = android.view.Gravity.BOTTOM | android.view.Gravity.RIGHT;
        bp.setMargins(0, 0, 40, 40);
        playerBtn.setOnClickListener(v -> offerPlayer());
        playerBtn.setOnFocusChangeListener((v, has) ->
                v.setBackgroundColor(has ? 0xFFFFAA00 : 0xCCFF8800));
        root.addView(playerBtn, bp);

        setContentView(root);
        ui.postDelayed(mediaPoll, 2500);
    }

    /** JS-Bridge: Cookie-Banner akzeptieren + Video-Quellen sammeln. */
    private void injectMediaBridge(WebView view) {
        String js = "window.__cumilandCookies=function(){"
                + "var acc=/accept all|alle cookies akzeptieren|accept cookies|i agree|zustimmen|akzeptieren|allow all|got it|verstanden|einverstanden/i;"
                + "var rej=/ablehnen|reject|decline|manage|einstellungen|optionen/i;"
                + "var scope=document.querySelectorAll('#cookie-wall,#CybotCookiebotDialog,#cookiebot,[id*=cookie-wall],[class*=cookie-wall],[class*=cookiebot],[id*=cookiebot],[class*=Cookiebot],[id*=Cybot],[class*=consent],[id*=consent],[class*=gdpr],[id*=gdpr],[class*=cookie-dialog],[id*=cookie-dialog],[class*=CookieDialog],[id*=CookieDialog],[class*=cookie-banner],[id*=cookie-banner],[class*=CookieBanner],[id*=CookieBanner]');"
                + "var els=[];"
                + "for(var i=0;i<scope.length;i++){var b=scope[i].querySelectorAll('button,a,[role=button],input[type=button],input[type=submit]');for(var j=0;j<b.length;j++)els.push(b[j]);}"
                + "var ids=document.querySelectorAll('[id$=-accept],[data-testid$=-accept],[id*=AcceptAll],[id*=accept-all],[id*=AllowAll],[id*=allow-all]');"
                + "for(var m=0;m<ids.length;m++){var t2=((ids[m].textContent||'')+'').replace(/\\s+/g,' ').trim();"
                + "if(t2.length>=3&&t2.length<=70&&acc.test(t2)&&!rej.test(t2)){try{ids[m].click();return 'id:'+t2.slice(0,40)}catch(e){}}}"
                + "var hasCookie=/cookie/i.test(document.body?(document.body.innerText||''):'');"
                + "if(!els.length&&hasCookie)els=document.querySelectorAll('button,a,[role=button],input[type=button],input[type=submit]');"
                + "for(var k=0;k<els.length;k++){var e=els[k];"
                + "var t=((e.textContent||e.value||e.getAttribute('aria-label')||'')+'').replace(/\\s+/g,' ').trim();"
                + "if(t.length<3||t.length>70)continue;"
                + "if(rej.test(t))continue;"
                + "if(acc.test(t)){try{e.click();return 'clicked:'+t.slice(0,40)}catch(err){}}}"
                + "return ''};"
                // Anti-Adblock-Wall ("Ad Blocker Detected" von PopMagic &
                // Co.): Klickt den "I have Disabled"-Button weg - die Seite
                // kann nicht pruefen ob Ads wirklich laufen, da wir sie
                // eh blocken; der Button ist reine PsyOp.
                + "window.__cumilandAdblock=function(){"
                + "var els=document.querySelectorAll('button,a,[role=button],input[type=button],input[type=submit]');"
                + "for(var i=0;i<els.length;i++){var e=els[i];"
                + "var t=((e.textContent||e.value||e.getAttribute('aria-label')||'')+'').replace(/\\s+/g,' ').trim();"
                + "if(t.length<3||t.length>90)continue;"
                + "if(!/ad ?block/i.test(t))continue;"
                + "if(/register|sign ?up|subscribe|upgrade|buy|premium|create/i.test(t))continue;"
                + "if(!/disabled|continue|close|dismiss|off|proceed|ok|yes|done/i.test(t))continue;"
                + "try{e.click();return 'adb:'+t.slice(0,40)}catch(err){}}"
                + "return ''};"
                + "window.__cumilandMedia=function(){"
                + "var out=[];"
                + "try{document.querySelectorAll('video').forEach(function(v){"
                + "var s=v.currentSrc||v.src;"
                + "if(s&&s.indexOf('blob:')!==0&&s.indexOf('data:')!==0)out.push(s)});}catch(e){}"
                + "try{if(window.jwplayer){var ps=window.jwplayer.getPlayers?jwplayer.getPlayers():[jwplayer()];"
                + "ps.forEach(function(p){try{var pl=p.getPlaylist&&p.getPlaylist()||[];"
                + "pl.forEach(function(it){var f=it.file||(it.sources&&it.sources[0]&&it.sources[0].file);"
                + "if(f)out.push(f)})}catch(e){}})}}catch(e){}"
                + "try{if(window.videojs&&videojs.getPlayers){videojs.getPlayers().forEach(function(p){"
                + "try{var s=p.currentSource&&p.currentSource();if(s&&s.src)out.push(s.src)}catch(e){}})}}catch(e){}"
                + "var seen={},res=[];out.forEach(function(u){if(u&&!seen[u]){seen[u]=1;res.push(u)}});"
                + "return JSON.stringify(res)};";
        view.evaluateJavascript(js, null);
    }

    /** Aktuelle Medienliste holen und als Auswahl anbieten. */
    private void offerPlayer() {
        if (web == null) return;
        web.evaluateJavascript("(window.__cumilandMedia?window.__cumilandMedia():'[]')",
                val -> {
                    List<String> urls = new ArrayList<>();
                    try {
                        // evaluateJavascript liefert ein JSON-String-Literal
                        String inner = new org.json.JSONTokener(val).nextValue().toString();
                        JSONArray arr = new JSONArray(inner);
                        LinkedHashSet<String> seen = new LinkedHashSet<>();
                        for (int i = 0; i < arr.length(); i++) {
                            String u = arr.getString(i);
                            u = absolutizeMedia(u);
                            if (u != null && seen.add(u)) urls.add(u);
                        }
                    } catch (Exception e) {
                        android.util.Log.w("Cumiland", "media parse fail: " + e);
                    }
                    if (urls.isEmpty()) {
                        Toast.makeText(this, "Keine Video-Quelle gefunden", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    String[] items = urls.toArray(new String[0]);
                    new AlertDialog.Builder(this)
                            .setTitle("Videoquelle waehlen")
                            .setItems(items, (d, w) -> {
                                Intent i = new Intent(this, PlayerActivity.class);
                                i.putExtra("url", urls.get(w));
                                i.putExtra("title", getTitle());
                                startActivity(i);
                            })
                            .setNegativeButton("Abbrechen", null)
                            .show();
                });
    }

    private String absolutizeMedia(String u) {
        if (u == null) return null;
        if (u.startsWith("//")) return "https:" + u;
        if (u.startsWith("/")) {
            try {
                Uri b = Uri.parse(web.getUrl() != null ? web.getUrl() : "https://x/");
                return b.getScheme() + "://" + b.getAuthority() + u;
            } catch (Exception e) { return null; }
        }
        return u.startsWith("http") ? u : null;
    }

    /** Verdacht auf Geo-Block: Proxy rotieren (passende Region) + einmal neu laden. */
    private void geoBlock(String reason) {
        if (geoRetried) return;
        geoRetried = true;
        if (!ProxyVpnService.tunnelActive) {
            android.widget.Toast.makeText(this,
                    "Blockiert? (" + reason + ") - App-VPN ist aus, Geo-Fix nur mit Proxy AN",
                    android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        String cc = !siteRegion.isEmpty() ? siteRegion : pm.getHostCountry(pageHost);
        pm.rotateForRegion(cc);
        ProxyManager.Proxy ap = pm.getActive();
        android.widget.Toast.makeText(this,
                "Blockiert (" + reason + ") - rotiere Proxy" + (cc != null ? " [" + cc + "]" : "") +
                        ": " + (ap != null ? ap.label() : "?"),
                android.widget.Toast.LENGTH_LONG).show();
        web.postDelayed(() -> { if (web != null) web.reload(); }, 800);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && web != null && web.canGoBack()) {
            web.goBack();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(mediaPoll);
        TvCursor.setEdgeScroller(this, null);
        if (web != null) {
            web.stopLoading();
            web.destroy();
        }
        super.onDestroy();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent ev) {
        if (TvCursor.handleKey(this, ev)) return true;
        return super.dispatchKeyEvent(ev);
    }
}
