package com.cumiland;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.MediaController;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

/**
 * Direkter Video-Player: loest die Stream-URL auf (StreamResolver)
 * und spielt sie im VideoView - ohne Website-Werbung.
 * Fallback bei unloesbarer URL: WebActivity (normale Seite).
 */
public class PlayerActivity extends Activity {

    private VideoView vv;
    private ProgressBar pb;
    private TextView status;
    private ProxyManager pm;
    private String pageUrl, title;
    private boolean fellBack;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        pageUrl = getIntent().getStringExtra("url");
        title = getIntent().getStringExtra("title");
        if (pageUrl == null) { finish(); return; }
        pm = ProxyManager.get(this);
        if (title != null) setTitle(title);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        vv = new VideoView(this);
        vv.setBackgroundColor(Color.BLACK);
        root.addView(vv, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        pb = new ProgressBar(this);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        plp.gravity = android.view.Gravity.CENTER;
        root.addView(pb, plp);

        status = new TextView(this);
        status.setTextColor(Color.LTGRAY);
        status.setTextSize(14);
        status.setGravity(android.view.Gravity.CENTER);
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        slp.gravity = android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL;
        slp.bottomMargin = 60;
        status.setText("Video wird vorbereitet ...");
        root.addView(status, slp);

        MediaController mc = new MediaController(this);
        vv.setMediaController(mc);

        vv.setOnPreparedListener(mp -> {
            pb.setVisibility(View.GONE);
            status.setVisibility(View.GONE);
            vv.start();
        });
        vv.setOnErrorListener((mp, what, extra) -> {
            fallback("Player-Fehler (" + what + ")");
            return true;
        });
        vv.setOnCompletionListener(mp -> finish());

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
                try {
                    vv.setVideoURI(Uri.parse(stream));
                } catch (Exception e) {
                    fallback("Ungültige Stream-URL");
                }
            });
        }, "stream-resolve").start();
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
    public boolean onKeyDown(int keyCode, android.view.KeyEvent event) {
        // OK toggelt Play/Pause wenn Controller verborgen
        if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER
                || keyCode == android.view.KeyEvent.KEYCODE_ENTER) {
            if (vv.isPlaying()) vv.pause(); else vv.start();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (vv != null) vv.pause();
    }

    @Override
    protected void onDestroy() {
        if (vv != null) { vv.stopPlayback(); }
        super.onDestroy();
    }
}
