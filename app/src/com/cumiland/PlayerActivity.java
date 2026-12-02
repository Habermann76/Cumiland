package com.cumiland;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaSource;

/**
 * Interner Player (ExoPlayer/Media3): loest die direkte Stream-URL
 * (StreamResolver) und spielt sie ohne WebView/Werbung ab.
 * Fernbedienung: OK = Play/Pause, OK halten = Steuerung, D-Pad = spulen,
 * hoch/runter = Lautstaerke. Fallback: externer Player -> WebActivity.
 */
@UnstableApi
public class PlayerActivity extends Activity implements Player.Listener {

    private TextView status;
    private ProgressBar pb;
    private LinearLayout loading;
    private ProxyManager pm;
    private String pageUrl, title, streamUrl;
    private boolean fellBack, controllerVisible;

    private ExoPlayer player;
    private android.view.SurfaceView surface;
    private FrameLayout root;
    private LinearLayout controller;
    private TextView playBtn, timeTxt;
    private SeekBar seek;
    private TextView extBtn;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Runnable hideCtl;
    private int depth; // Embed-Rekursion (Player-in-Player) begrenzen

    private static final String[] PREF_PLAYERS = {
            "org.videolan.vlc",
            "com.papax.papax",
            "com.mxtech.videoplayer.ad",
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
        buildUi();
        resolveAndPlay();
    }

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        surface = new android.view.SurfaceView(this);
        root.addView(surface, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Lade-Status
        loading = new LinearLayout(this);
        loading.setOrientation(LinearLayout.VERTICAL);
        loading.setGravity(Gravity.CENTER);
        status = new TextView(this);
        status.setTextColor(Color.LTGRAY);
        status.setTextSize(16);
        status.setGravity(Gravity.CENTER);
        status.setText("Video wird vorbereitet ...");
        loading.addView(status);
        pb = new ProgressBar(this);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        plp.topMargin = 30;
        loading.addView(pb, plp);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        root.addView(loading, clp);

        // Controller (unten)
        controller = new LinearLayout(this);
        controller.setOrientation(LinearLayout.HORIZONTAL);
        controller.setGravity(Gravity.CENTER_VERTICAL);
        controller.setBackgroundColor(0xCC000000);
        controller.setPadding(20, 10, 20, 10);
        controller.setVisibility(View.GONE);

        playBtn = new TextView(this);
        playBtn.setTextColor(Color.WHITE);
        playBtn.setTextSize(22);
        playBtn.setText("\u23F8"); // play/pause icon
        playBtn.setPadding(20, 0, 20, 0);
        controller.addView(playBtn);

        seek = new SeekBar(this);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        seek.setLayoutParams(slp);
        controller.addView(seek);

        timeTxt = new TextView(this);
        timeTxt.setTextColor(Color.WHITE);
        timeTxt.setTextSize(13);
        timeTxt.setPadding(20, 0, 0, 0);
        controller.addView(timeTxt);

        FrameLayout.LayoutParams cup = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        root.addView(controller, cup);

        // Externer Player Button (oben rechts)
        extBtn = new TextView(this);
        extBtn.setText("EXT");
        extBtn.setTextColor(Color.WHITE);
        extBtn.setTextSize(14);
        extBtn.setBackgroundColor(0x88000000);
        extBtn.setPadding(24, 12, 24, 12);
        extBtn.setVisibility(View.GONE);
        FrameLayout.LayoutParams elp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        elp.topMargin = 30; elp.rightMargin = 30;
        root.addView(extBtn, elp);

        setContentView(root);
    }

    private void resolveAndPlay() {
        status.setText("Video wird vorbereitet ...");
        new Thread(() -> {
            StreamResolver.Result r = StreamResolver.resolveAll(pageUrl, pm);
            runOnUiThread(() -> onResolved(r));
        }, "stream-resolve").start();
    }

    private void onResolved(StreamResolver.Result r) {
        // Genau ein direkter Stream -> sofort abspielen
        if (r.streams.size() == 1 && r.embeds.isEmpty()) {
            play(r.streams.get(0));
            return;
        }
        // Einziger Embed und keine direkten Streams -> still weiterloesen
        if (r.streams.isEmpty() && r.embeds.size() == 1 && depth < 2) {
            depth++;
            pageUrl = r.embeds.get(0);
            status.setText("Oeffne Player: " + hostOf(pageUrl));
            resolveAndPlay();
            return;
        }
        if (!r.streams.isEmpty() || !r.embeds.isEmpty()) {
            showChooser(r);
            return;
        }
        fallback("Stream nicht gefunden");
    }

    /** Fernbedienungs-Waehler: direkte Streams + Player-Embeds + WebView. */
    private void showChooser(StreamResolver.Result r) {
        List<String> labels = new ArrayList<>();
        List<String> urls = new ArrayList<>();
        List<Boolean> isEmbed = new ArrayList<>();
        for (String u : r.streams) {
            String kind = u.toLowerCase().contains(".m3u8") ? "HLS" : "MP4";
            String q = qualityOf(u);
            labels.add(kind + (q.isEmpty() ? "" : " " + q) + "  ·  " + hostOf(u));
            urls.add(u); isEmbed.add(false);
        }
        for (String u : r.embeds) {
            labels.add("Player  ·  " + hostOf(u));
            urls.add(u); isEmbed.add(true);
        }
        labels.add("Seite im Browser oeffnen");
        CharSequence[] items = labels.toArray(new CharSequence[0]);
        new AlertDialog.Builder(this)
                .setTitle("Videoquelle waehlen")
                .setItems(items, (d, which) -> {
                    if (which == urls.size()) { fallback(null); return; }
                    String u = urls.get(which);
                    if (isEmbed.get(which)) {
                        if (depth >= 2) { fallback(null); return; }
                        depth++;
                        pageUrl = u;
                        resolveAndPlay();
                    } else {
                        play(u);
                    }
                })
                .setCancelable(false)
                .show();
    }

    private static String hostOf(String u) {
        try { return new java.net.URL(u).getHost(); }
        catch (Exception e) { return u; }
    }

    /** Aufloesung/Qualitaet aus der URL erraten (1080p, HD, ...). */
    private static String qualityOf(String u) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?i)(2160p|1440p|1080p|720p|576p|480p|360p|240p|4k|8k|uhd|fhd)")
                .matcher(u);
        if (m.find()) return m.group(1).toUpperCase();
        if (u.toLowerCase().matches(".*[-_.](hd|hq|high|full)[-_.].*")) return "HD";
        return "";
    }

    private void play(String url) {
        streamUrl = url;
        android.util.Log.i("Cumiland", "player stream=" + url);
        initPlayer(url);
    }

    private String mimeHint;
    private void initPlayer(String url) {
        DefaultHttpDataSource.Factory dsf = new DefaultHttpDataSource.Factory()
                .setUserAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36");
        DefaultMediaSourceFactory msf = new DefaultMediaSourceFactory(dsf);
        MediaItem.Builder mb = new MediaItem.Builder().setUri(url);
        String lower = url.toLowerCase();
        if (lower.contains(".m3u8")) mb.setMimeType(MimeTypes.APPLICATION_M3U8);
        mimeHint = lower.contains(".m3u8") ? MimeTypes.APPLICATION_M3U8 : null;
        MediaSource ms = msf.createMediaSource(mb.build());

        player = newPlayer();
        player.addListener(this);
        player.setMediaSource(ms);
        player.setVideoSurfaceView(surface);
        player.prepare();
        player.play();

        surface.getHolder().addCallback(new android.view.SurfaceHolder.Callback() {
            public void surfaceCreated(android.view.SurfaceHolder h) { player.setVideoSurface(h.getSurface()); }
            public void surfaceChanged(android.view.SurfaceHolder h, int f, int w, int hh) {}
            public void surfaceDestroyed(android.view.SurfaceHolder h) { player.setVideoSurface(null); }
        });

        // Controller-Logik
        playBtn.setOnClickListener(v -> togglePlay());
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean u) {
                if (u && player != null) player.seekTo(p);
            }
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) {}
        });
        extBtn.setOnClickListener(v -> handOffExternal());
        extBtn.setVisibility(View.VISIBLE);
        tick();
    }

    /** ExoPlayer mit grossem, zeitbasiertem Puffer gegen Stream-Hänger. */
    private ExoPlayer newPlayer() {
        DefaultLoadControl lc = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(30_000, 120_000, 5_000, 10_000)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build();
        return new ExoPlayer.Builder(this).setLoadControl(lc).build();
    }

    private void tick() {
        ui.postDelayed(() -> {
            if (player == null) return;
            long dur = player.getDuration();
            long pos = player.getCurrentPosition();
            if (dur > 0) {
                seek.setMax((int) Math.min(dur, Integer.MAX_VALUE));
                if (!seek.isPressed()) seek.setProgress((int) Math.min(pos, Integer.MAX_VALUE));
                timeTxt.setText(fmt(pos) + " / " + fmt(dur));
            }
            playBtn.setText(player.isPlaying() ? "\u23F8" : "\u25B6");
            tick();
        }, 500);
    }

    private static String fmt(long ms) {
        if (ms < 0) return "--:--";
        long s = ms / 1000;
        return String.format("%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60);
    }

    private void togglePlay() {
        if (player == null) return;
        if (player.isPlaying()) player.pause(); else player.play();
        showController();
    }

    private void showController() {
        controller.setVisibility(View.VISIBLE);
        controllerVisible = true;
        scheduleHide();
    }

    private void scheduleHide() {
        if (hideCtl != null) ui.removeCallbacks(hideCtl);
        hideCtl = () -> { controller.setVisibility(View.GONE); controllerVisible = false; };
        ui.postDelayed(hideCtl, 4000);
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent ev) {
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
            if (ev.isLongPress()) { handOffExternal(); return true; }
            togglePlay();
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_LEFT) { seekBy(-10000); return true; }
        if (code == KeyEvent.KEYCODE_DPAD_RIGHT) { seekBy(10000); return true; }
        if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_VOLUME_UP) { volume(1); return true; }
        if (code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_VOLUME_DOWN) { volume(-1); return true; }
        if (code == KeyEvent.KEYCODE_BACK && controllerVisible) {
            controller.setVisibility(View.GONE); controllerVisible = false; return true;
        }
        return super.onKeyDown(code, ev);
    }

    private void seekBy(long ms) {
        if (player == null) return;
        long p = player.getCurrentPosition() + ms;
        long d = player.getDuration();
        if (d > 0) p = Math.max(0, Math.min(p, d));
        player.seekTo(p);
        showController();
    }

    private void volume(int dir) {
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir > 0 ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER, 0);
    }

    private void handOffExternal() {
        if (streamUrl == null) return;
        // Vom User in den Einstellungen gewaehlter Player hat Vorrang
        String pref = getSharedPreferences("cumiland", MODE_PRIVATE).getString("pref_player", "");
        if (pref != null && !pref.isEmpty()) {
            try {
                Intent i = new Intent(Intent.ACTION_VIEW);
                i.setDataAndType(Uri.parse(streamUrl), "video/*");
                i.setPackage(pref);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                return;
            } catch (Exception ignored) {}
        }
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(Uri.parse(streamUrl), "video/*");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            for (String pkg : PREF_PLAYERS) {
                try {
                    getPackageManager().getPackageInfo(pkg, 0);
                    i.setPackage(pkg);
                    break;
                } catch (PackageManager.NameNotFoundException ignored) {}
            }
            startActivity(i);
        } catch (Exception e) {
            try {
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(streamUrl));
                i.setType("video/*");
                startActivity(Intent.createChooser(i, "Video abspielen mit"));
            } catch (Exception e2) {
                Toast.makeText(this, "Kein externer Player", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void fallback(String why) {
        if (fellBack) return;
        fellBack = true;
        if (why != null) Toast.makeText(this, why + " - oeffne Seite statt Player", Toast.LENGTH_LONG).show();
        Intent i = new Intent(this, WebActivity.class);
        i.putExtra("url", pageUrl);
        i.putExtra("title", title == null ? "" : title);
        startActivity(i);
        finish();
    }

    // ---- Player.Listener ----
    @Override public void onPlaybackStateChanged(int state) {
        if (state == Player.STATE_ENDED) { finish(); return; }
        if (state == Player.STATE_READY) loading.setVisibility(View.GONE);
    }
    @Override public void onIsPlayingChanged(boolean isPlaying) {
        playBtn.setText(isPlaying ? "\u23F8" : "\u25B6");
    }
    private boolean retriedHls;
    @Override public void onPlayerError(PlaybackException e) {
        // UnrecognizedInputFormat -> evtl. HLS-Stream ohne .m3u8-Endung: einmal mit HLS-Mime retry
        if (!retriedHls && e.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED) {
            retriedHls = true;
            if (player != null) { player.release(); player = null; }
            loading.setVisibility(View.VISIBLE);
            status.setText("Versuche HLS ...");
            final String u = streamUrl;
            ui.postDelayed(() -> initPlayerHls(u), 300);
            return;
        }
        loading.setVisibility(View.VISIBLE);
        status.setText("Player-Fehler - externer Player wird geoeffnet");
        handOffExternal(); // externer Player als Fallback
    }

    private void initPlayerHls(String url) {
        DefaultHttpDataSource.Factory dsf = new DefaultHttpDataSource.Factory()
                .setUserAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36");
        DefaultMediaSourceFactory msf = new DefaultMediaSourceFactory(dsf);
        MediaItem mb = new MediaItem.Builder().setUri(url).setMimeType(MimeTypes.APPLICATION_M3U8).build();
        player = newPlayer();
        player.addListener(this);
        player.setMediaSource(msf.createMediaSource(mb));
        player.setVideoSurfaceView(surface);
        player.prepare();
        player.play();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (player != null) player.pause();
    }
    @Override
    protected void onResume() {
        super.onResume();
        if (player != null && !fellBack) player.play();
    }
    @Override
    protected void onDestroy() {
        super.onDestroy();
        ui.removeCallbacksAndMessages(null);
        if (player != null) { player.release(); player = null; }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent ev) {
        if (TvCursor.handleKey(this, ev)) return true;
        return super.dispatchKeyEvent(ev);
    }
}
