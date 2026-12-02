package com.cumiland;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Stream-Aufloeser + Player-Handoff:
 * loest die direkte Video-URL (StreamResolver) und oeffnet sie im
 * besten installierten Player (PatoPlayerX/mpv, VLC, sonst Auswahl).
 * Fallback: WebActivity (normale Seite).
 */
public class PlayerActivity extends Activity {

    private TextView status;
    private ProgressBar pb;
    private ProxyManager pm;
    private String pageUrl, title;
    private boolean fellBack;

    // bevorzugte Player (mpv-Basis, werbefrei) in Prioritaetsreihenfolge
    private static final String[] PREF_PLAYERS = {
            "com.papax.papax",        // PatoPlayerX (mpv)
            "org.videolan.vlc",       // VLC
            "com.mxtech.videoplayer.ad", // MX Player
            "com.mxtech.videoplayer.pro"
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        pageUrl = getIntent().getStringExtra("url");
        title = getIntent().getStringExtra("title");
        if (pageUrl == null) { finish(); return; }
        pm = ProxyManager.get(this);
        if (title != null) setTitle(title);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Color.BLACK);

        status = new TextView(this);
        status.setTextColor(Color.LTGRAY);
        status.setTextSize(16);
        status.setGravity(Gravity.CENTER);
        status.setText("Video wird vorbereitet ...");
        root.addView(status);

        pb = new ProgressBar(this);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        plp.topMargin = 30;
        root.addView(pb, plp);

        setContentView(root);
        resolveAndPlay();
    }

    private void resolveAndPlay() {
        new Thread(() -> {
            String stream = StreamResolver.resolve(pageUrl, pm);
            runOnUiThread(() -> {
                if (stream == null) {
                    fallback("Stream nicht gefunden");
                    return;
                }
                handOff(stream);
            });
        }, "stream-resolve").start();
    }

    private void handOff(String stream) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(Uri.parse(stream), "video/*");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            // bekannten guten Player bevorzugen, falls installiert
            for (String pkg : PREF_PLAYERS) {
                try {
                    getPackageManager().getPackageInfo(pkg, 0);
                    i.setPackage(pkg);
                    break;
                } catch (PackageManager.NameNotFoundException ignored) {}
            }
            startActivity(i);
            finish();
        } catch (Exception e) {
            // kein Player gefunden -> Standard-Auswahl
            try {
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(stream));
                i.setType("video/*");
                startActivity(Intent.createChooser(i, "Video abspielen mit"));
                finish();
            } catch (Exception e2) {
                fallback("Kein Player gefunden");
            }
        }
    }

    /** Zurueck in die normale WebView-Ansicht der Videoseite. */
    private void fallback(String why) {
        if (fellBack) return;
        fellBack = true;
        Toast.makeText(this, why + " - oeffne Seite statt Player", Toast.LENGTH_LONG).show();
        Intent i = new Intent(this, WebActivity.class);
        i.putExtra("url", pageUrl);
        i.putExtra("title", title == null ? "" : title);
        startActivity(i);
        finish();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
    }
}
