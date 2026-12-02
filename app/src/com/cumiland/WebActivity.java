package com.cumiland;

import android.annotation.SuppressLint;
import android.app.Activity;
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

public class WebActivity extends Activity {

    private WebView web;
    private String siteRegion = "";
    private boolean geoRetried;
    private String pageHost = "";
    private ProxyManager pm;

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
                            android.util.Log.i("Cumiland", "block ad-redirect -> " + u);
                            return true;
                        }
                    }
                }
                return false;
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
                if (request.isForMainFrame()) geoBlock("Netzwerkfehler");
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
            }
        });

        String url = getIntent().getStringExtra("url");
        String title = getIntent().getStringExtra("title");
        siteRegion = getIntent().getStringExtra("region");
        if (siteRegion == null) siteRegion = "";
        try { pageHost = Uri.parse(url).getHost(); } catch (Exception ignored) {}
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
        setContentView(root);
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
