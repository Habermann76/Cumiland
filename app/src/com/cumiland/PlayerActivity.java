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

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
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
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Runnable hideCtl;
    private int depth; // Embed-Rekursion (Player-in-Player) begrenzen
    private StreamResolver.Result lastResult; // fuer "Videoquelle"-Button
    private int streamTryIdx = -1; // Index der gerade laufenden Quelle
    private List<String> plUrls, plTitles;    // Playlist aus der Site-Liste
    private int plIdx = -1;
    private TextView likeBtn;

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
        // Playlist: Geschwister-Videos aus der Site-Liste (optional)
        String[] pu = getIntent().getStringArrayExtra("pl_urls");
        String[] pt = getIntent().getStringArrayExtra("pl_titles");
        if (pu != null && pu.length > 0) {
            plUrls = new ArrayList<>(); plTitles = new ArrayList<>();
            for (int i = 0; i < pu.length; i++) {
                plUrls.add(pu[i]);
                plTitles.add(pt != null && i < pt.length ? pt[i] : "");
            }
            plIdx = plUrls.indexOf(pageUrl);
        }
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

        // Controller: Fortschrittsbalken oben, Symbol-Buttons darunter,
        // alles am unteren Bildrand (volle Breite)
        controller = new LinearLayout(this);
        controller.setOrientation(LinearLayout.VERTICAL);
        controller.setBackgroundColor(0xDD101010);
        controller.setPadding(16, 8, 16, 8);
        controller.setVisibility(View.GONE);

        // Zeile 1: Play/Pause + Fortschrittsbalken + Zeit
        LinearLayout seekRow = new LinearLayout(this);
        seekRow.setOrientation(LinearLayout.HORIZONTAL);
        seekRow.setGravity(Gravity.CENTER_VERTICAL);

        playBtn = ctlBtn("\u25B6"); // ▶
        playBtn.setOnClickListener(v -> togglePlay());
        hnav(playBtn);
        seekRow.addView(playBtn);

        seek = new SeekBar(this);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        slp.leftMargin = 12;
        slp.rightMargin = 12;
        seek.setLayoutParams(slp);
        seekRow.addView(seek);

        timeTxt = new TextView(this);
        timeTxt.setTextColor(Color.WHITE);
        timeTxt.setTextSize(13);
        timeTxt.setPadding(0, 0, 8, 0);
        seekRow.addView(timeTxt);
        controller.addView(seekRow);

        // Zeile 2: Transport pur (Spulen/Stopp) - uebersichtlich gruppiert
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER);
        int bw = (int) (86 * getResources().getDisplayMetrics().density);
        btnRow.addView(symBtn("\u23EA", () -> seekBy(-30000)));  // ⏪ -30s
        btnRow.addView(symBtn("\u25C0\u25C0", () -> seekBy(-10000))); // ◀◀ -10s
        btnRow.addView(symBtn("\u25A0", this::stopPlayback));   // ■ Stopp
        btnRow.addView(symBtn("\u25B6\u25B6", () -> seekBy(10000)));  // ▶▶ +10s
        btnRow.addView(symBtn("\u23E9", () -> seekBy(30000)));  // ⏩ +30s
        for (int i = 0; i < btnRow.getChildCount(); i++) {
            View ch = btnRow.getChildAt(i);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(bw,
                    (int) (52 * getResources().getDisplayMetrics().density));
            lp.setMargins(6, 0, 6, 0);
            ch.setLayoutParams(lp);
        }
        controller.addView(btnRow);

        // Zeile 3: Aktionen - pers. (Like/Playlist), teilen/haben
        // (Share/Download), App (extern/Quelle), Schliessen
        LinearLayout actRow = new LinearLayout(this);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        actRow.setGravity(Gravity.CENTER);
        likeBtn = symBtn("\u2661", this::toggleLike);   // ♡ Like
        updateLikeBtn();
        actRow.addView(likeBtn);
        actRow.addView(symBtn("\u2637", this::showPlaylist));  // ☷ Playlist
        actRow.addView(symBtn("\u21EA", this::shareVideo));   // ⇪ Teilen
        actRow.addView(symBtn("\u2B07", this::downloadStream)); // ⬇ Download
        actRow.addView(symBtn("\u21D7", this::handOffExternal)); // ↗ externer Player
        actRow.addView(symBtn("\u2630", this::reopenChooser));   // ☰ Videoquelle
        actRow.addView(symBtn("\u2715", this::finish));          // ✕ Schliessen
        for (int i = 0; i < actRow.getChildCount(); i++) {
            View ch = actRow.getChildAt(i);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(bw,
                    (int) (52 * getResources().getDisplayMetrics().density));
            lp.setMargins(6, 0, 6, 0);
            ch.setLayoutParams(lp);
        }
        controller.addView(actRow);

        FrameLayout.LayoutParams cup = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        cup.bottomMargin = 8;
        root.addView(controller, cup);

        setContentView(root);
    }

    /** Symbol-Button: fokussierbar, oranger Rahmen, gleiche Breite. */
    private TextView symBtn(String symbol, Runnable action) {
        TextView b = ctlBtn(symbol, action);
        b.setTextSize(24);
        hnav(b);
        return b;
    }

    /** Links/rechts innerhalb der Button-Zeile fokussieren (statt spulen). */
    private void hnav(final TextView b) {
        b.setOnKeyListener((v, code, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (code != KeyEvent.KEYCODE_DPAD_LEFT && code != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
            ViewGroup row = (ViewGroup) v.getParent();
            int dir = code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1;
            for (int i = row.indexOfChild(v) + dir; i >= 0 && i < row.getChildCount(); i += dir) {
                View sib = row.getChildAt(i);
                if (sib.isFocusable() && sib.getVisibility() == View.VISIBLE) {
                    sib.requestFocus();
                    return true;
                }
            }
            return true; // Ende der Zeile: Taste konsumieren
        });
    }

    private void resolveAndPlay() {
        loading.setVisibility(View.VISIBLE);
        status.setText("Video wird vorbereitet ...");
        new Thread(() -> {
            StreamResolver.Result r = StreamResolver.resolveAll(pageUrl, pm);
            runOnUiThread(() -> onResolved(r));
        }, "stream-resolve").start();
    }

    private void onResolved(StreamResolver.Result r) {
        lastResult = r;
        streamTryIdx = -1;
        // Direkte Streams vorhanden -> beste Quelle SOFORT abspielen
        // (kein Chooser noetig; ☰ oeffnet die Liste jederzeit)
        if (!r.streams.isEmpty()) {
            playStream(0);
            return;
        }
        // Einziger Embed und keine direkten Streams -> still weiterloesen
        if (r.embeds.size() == 1 && depth < 2) {
            depth++;
            pageUrl = r.embeds.get(0);
            status.setText("Oeffne Player: " + hostOf(pageUrl));
            resolveAndPlay();
            return;
        }
        if (!r.embeds.isEmpty()) {
            showChooser(r);
            return;
        }
        fallback("Stream nicht gefunden");
    }

    /** Stream aus der Ergebnisliste abspielen (Index in r.streams). */
    private void playStream(int idx) {
        if (lastResult == null || idx < 0 || idx >= lastResult.streams.size()) return;
        streamTryIdx = idx;
        String u = lastResult.streams.get(idx);
        String q = qualityOf(u);
        Toast.makeText(this, "Quelle: " + (q.isEmpty() ? "MP4" : q)
                + " · " + hostOf(u), Toast.LENGTH_SHORT).show();
        play(u);
    }

    /** Nach IO-/Netzwerk-Fehler: naechste Quelle automatisch probieren. */
    private boolean tryNextStream() {
        if (lastResult == null) return false;
        int next = streamTryIdx + 1;
        while (next < lastResult.streams.size()) {
            streamTryIdx = next;
            String u = lastResult.streams.get(next);
            loading.setVisibility(View.VISIBLE);
            status.setText("naechste Quelle: " + hostOf(u) + " ...");
            play(u);
            return true;
        }
        return false;
    }

    /** Fernbedienungs-Waehler: direkte Streams + Player-Embeds + WebView. */
    private void showChooser(StreamResolver.Result r) {
        loading.setVisibility(View.GONE); // kein ewig drehender Loader dahinter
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
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("Videoquelle waehlen")
                .setItems(items, (d, which) -> {
                    if (which == urls.size()) { fallback(null); return; }
                    if (isEmbed.get(which)) {
                        if (depth >= 2) { fallback(null); return; }
                        depth++;
                        pageUrl = urls.get(which);
                        resolveAndPlay();
                    } else {
                        playStream(which); // which < r.streams.size()
                    }
                })
                .setCancelable(true)
                .create();
        // Abbrechen (BACK) -> WebView-Fallback, nicht im Dialog gefangen
        dlg.setOnCancelListener(d -> fallback(null));
        dlg.show();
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

    /** "Videoquelle"-Button: gespeicherte Kandidatenliste erneut zeigen. */
    private void reopenChooser() {
        if (lastResult == null
                || (lastResult.streams.isEmpty() && lastResult.embeds.isEmpty())) {
            Toast.makeText(this, "Keine Quellenliste vorhanden", Toast.LENGTH_SHORT).show();
            return;
        }
        showChooser(lastResult);
    }

    private void play(String url) {
        streamUrl = url;
        retriedHls = false; // HLS-Retry gilt pro URL
        android.util.Log.i("Cumiland", "player stream=" + url);
        initPlayer(url);
    }

    private String mimeHint;

    /** HTTP-Quelle mit Browser-UA + Referer der Video-Seite - viele
     *  CDN-Hoster blocken Requests ohne passendes Referer (Hotlink-
     *  Schutz) -> "Video laedt nicht", obwohl die URL stimmt. */
    private DefaultHttpDataSource.Factory httpDs() {
        java.util.Map<String, String> hdrs = new java.util.HashMap<>();
        try {
            if (pageUrl != null && pageUrl.startsWith("http")) {
                java.net.URL b = new java.net.URL(pageUrl);
                hdrs.put("Referer", b.getProtocol() + "://" + b.getHost() + "/");
            }
        } catch (Exception ignored) {}
        DefaultHttpDataSource.Factory f = new DefaultHttpDataSource.Factory()
                .setUserAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36");
        if (!hdrs.isEmpty()) f.setDefaultRequestProperties(hdrs);
        return f;
    }

    private void initPlayer(String url) {
        if (player != null) { player.release(); player = null; } // Auto-Next ohne Leak
        DefaultMediaSourceFactory msf = new DefaultMediaSourceFactory(httpDs());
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
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean u) {
                if (u && player != null) player.seekTo(p);
            }
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) {}
        });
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
            playBtn.setText(player.isPlaying() ? "⏸" : "▶");
            tick();
        }, 500);
    }

    private static String fmt(long ms) {
        if (ms < 0) return "--:--";
        long s = ms / 1000;
        return String.format("%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60);
    }

    /** Controller-Button: fokussierbar (D-Pad), oranger Fokus-Rahmen. */
    private TextView ctlBtn(String label) {
        return ctlBtn(label, null);
    }

    private TextView ctlBtn(String label, Runnable action) {
        TextView b = new TextView(this);
        b.setText(label);
        b.setTextColor(Color.WHITE);
        b.setTextSize(18);
        b.setGravity(Gravity.CENTER);
        int pad = (int) (10 * getResources().getDisplayMetrics().density);
        b.setPadding(pad, pad / 2, pad, pad / 2);
        styleCtl(b);
        b.setFocusable(true);
        b.setClickable(true);
        if (action != null) b.setOnClickListener(v -> action.run());
        return b;
    }

    /**
     * Fokus im Controller vertikal bewegen: Reihenfolge = Lesereihenfolge
     * (Play/Pause, Balken, dann die Symbol-Buttons). Wrap-around.
     */
    private void ctlNav(int dir) {
        List<View> items = new ArrayList<>();
        collectFocusable(controller, items);
        if (items.isEmpty()) return;
        View cur = controller.findFocus();
        int idx = items.indexOf(cur);
        int next = idx < 0 ? (dir > 0 ? 0 : items.size() - 1)
                : (idx + dir + items.size()) % items.size();
        items.get(next).requestFocus();
    }

    private void collectFocusable(View v, List<View> out) {
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collectFocusable(g.getChildAt(i), out);
        } else if (v.isFocusable() && v.getVisibility() == View.VISIBLE) {
            out.add(v);
        }
    }

    private void styleCtl(TextView b) {
        b.setBackgroundColor(0x00000000);
        b.setOnFocusChangeListener((v, has) -> {
            android.graphics.drawable.GradientDrawable d =
                    new android.graphics.drawable.GradientDrawable();
            d.setColor(has ? 0x66FF8800 : 0x00000000);
            if (has) d.setStroke(3, 0xFFFF8800);
            v.setBackground(d);
        });
    }

    private void stopPlayback() {
        if (player == null) return;
        player.pause();
        player.seekTo(0);
        showController();
    }

    private void togglePlay() {
        if (player == null) return;
        if (player.isPlaying()) player.pause(); else player.play();
        showController();
    }

    private void showController() {
        controller.setVisibility(View.VISIBLE);
        controllerVisible = true;
        // Initial Fokus auf den Fortschrittsbalken - hoch/runter wechselt
        // dann zwischen Balken und Steuertasten
        ui.post(() -> { if (controllerVisible && !controller.hasFocus()) seek.requestFocus(); });
        scheduleHide();
    }

    private void scheduleHide() {
        if (hideCtl != null) ui.removeCallbacks(hideCtl);
        hideCtl = () -> {
            controller.setVisibility(View.GONE); controllerVisible = false;
            // Fokus aus dem ausgeblendeten Controller loesen, damit kein
            // Button den naechsten OK-Schritt abfaengt
            View f = controller.findFocus();
            if (f != null) f.clearFocus();
        };
        ui.postDelayed(hideCtl, 4000);
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent ev) {
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
            // OK = immer nur Play/Pause - externer Player nur ueber den
            // sichtbaren Button (Long-Press oeffnete versehentlich VLC)
            togglePlay();
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_LEFT) { seekBy(-10000); return true; }
        if (code == KeyEvent.KEYCODE_DPAD_RIGHT) { seekBy(10000); return true; }
        // Hoch/runter im sichtbaren Controller = Fokus durch die
        // Steuerelemente (Balken + Tasten) bewegen - sonst Lautstaerke
        if (controllerVisible
                && (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN)) {
            ctlNav(code == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1);
            return true;
        }
        if (code == KeyEvent.KEYCODE_MEDIA_REWIND) { seekBy(-30000); return true; }
        if (code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) { seekBy(30000); return true; }
        if (code == KeyEvent.KEYCODE_MEDIA_STOP) { stopPlayback(); return true; }
        if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_VOLUME_UP) { volume(1); return true; }
        if (code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_VOLUME_DOWN) { volume(-1); return true; }
        if (code == KeyEvent.KEYCODE_BACK) {
            if (controllerVisible) {
                controller.setVisibility(View.GONE); controllerVisible = false; return true;
            }
            return super.onKeyDown(code, ev); // kein Controller -> Activity beendet sich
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

    // ---- Zeile 3: Like / Share / Playlist / Download ----

    private void toggleLike() {
        if (pageUrl == null) return;
        UserStore.toggleFavVideo(this, new UserStore.FavVideo(
                title == null || title.isEmpty() ? pageUrl : title, pageUrl, ""));
        updateLikeBtn();
        Toast.makeText(this, UserStore.isFavVideo(this, pageUrl)
                ? "Zu Favoriten hinzugefuegt" : "Favorit entfernt", Toast.LENGTH_SHORT).show();
    }

    private void updateLikeBtn() {
        if (likeBtn != null)
            likeBtn.setText(UserStore.isFavVideo(this, pageUrl) ? "♥" : "♡");
    }

    private void shareVideo() {
        try {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_SUBJECT, title == null ? "" : title);
            i.putExtra(Intent.EXTRA_TEXT,
                    (title == null || title.isEmpty() ? "" : title + "\n") + pageUrl);
            startActivity(Intent.createChooser(i, "Video teilen"));
        } catch (Exception e) {
            Toast.makeText(this, "Teilen nicht moeglich", Toast.LENGTH_SHORT).show();
        }
    }

    /** Playlist-Dialog: alle Videos der geöffneten Site-Liste. */
    private void showPlaylist() {
        if (plUrls == null || plUrls.isEmpty()) {
            Toast.makeText(this, "Keine Liste geoefnet - Playlist leer", Toast.LENGTH_SHORT).show();
            return;
        }
        final CharSequence[] items = new CharSequence[plUrls.size()];
        for (int i = 0; i < plUrls.size(); i++) {
            String t = plTitles.get(i);
            items[i] = (i == plIdx ? "▶ " : "   ") + (t.isEmpty() ? plUrls.get(i) : t);
        }
        new AlertDialog.Builder(this)
                .setTitle("Playlist (" + plUrls.size() + ")")
                .setItems(items, (d, w) -> playPlaylist(w))
                .show();
    }

    private void playPlaylist(int idx) {
        if (plUrls == null || idx < 0 || idx >= plUrls.size() || idx == plIdx) return;
        plIdx = idx;
        pageUrl = plUrls.get(idx);
        title = plTitles.get(idx);
        setTitle(title);
        streamUrl = null;
        retriedHls = false;
        lastResult = null;
        fellBack = false;
        if (player != null) { player.release(); player = null; }
        loading.setVisibility(View.VISIBLE);
        status.setText("Video wird vorbereitet ...");
        resolveAndPlay();
    }

    /** Direkten Stream herunterladen (gleiches Header-Set wie der Player). */
    private void downloadStream() {
        if (streamUrl == null) {
            Toast.makeText(this, "Kein Stream geladen", Toast.LENGTH_SHORT).show();
            return;
        }
        final String url = streamUrl;
        String low = url.toLowerCase();
        if (low.contains(".m3u8")) {
            Toast.makeText(this, "HLS-Streams koennen nicht direkt gespeichert werden",
                    Toast.LENGTH_LONG).show();
            return;
        }
        Toast.makeText(this, "Download laeuft ...", Toast.LENGTH_SHORT).show();
        final String base = (title == null || title.isEmpty()) ? "video" : title;
        new Thread(() -> {
            try {
                java.net.HttpURLConnection c =
                        (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
                c.setConnectTimeout(15000);
                c.setReadTimeout(60000);
                c.setRequestProperty("User-Agent",
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                                + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36");
                try {
                    java.net.URL b = new java.net.URL(pageUrl);
                    c.setRequestProperty("Referer", b.getProtocol() + "://" + b.getHost() + "/");
                } catch (Exception ignored) {}
                int code = c.getResponseCode();
                if (code >= 400) throw new Exception("HTTP " + code);
                String ext = low.contains(".webm") ? ".webm" : ".mp4";
                File dir = new File(getExternalFilesDir(android.os.Environment.DIRECTORY_MOVIES),
                        "Cumiland");
                dir.mkdirs();
                String name = base.replaceAll("[^\\w.-]", "_");
                if (name.length() > 80) name = name.substring(0, 80);
                File out = new File(dir, name + ext);
                for (int i = 1; out.exists(); i++) out = new File(dir, name + " (" + i + ")" + ext);
                InputStream in = c.getInputStream();
                FileOutputStream fos = new FileOutputStream(out);
                byte[] buf = new byte[65536];
                int n; long total = 0;
                while ((n = in.read(buf)) > 0) { fos.write(buf, 0, n); total += n; }
                fos.close(); in.close(); c.disconnect();
                final String msg = "Gespeichert: " + out.getName()
                        + " (" + (total / 1048576) + " MB) in Android/media/com.cumiland/Movies/Cumiland";
                ui.post(() -> Toast.makeText(this, msg, Toast.LENGTH_LONG).show());
            } catch (Exception e) {
                ui.post(() -> Toast.makeText(this, "Download fehlgeschlagen: " + e.getMessage(),
                        Toast.LENGTH_LONG).show());
            }
        }, "stream-dl").start();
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
        if (state == Player.STATE_ENDED) {
            // Playlist: automatisch weiter zum naechsten Video
            if (plUrls != null && plIdx >= 0 && plIdx + 1 < plUrls.size()) {
                playPlaylist(plIdx + 1);
                return;
            }
            finish(); return;
        }
        if (state == Player.STATE_READY) {
            loading.setVisibility(View.GONE);
            showController(); // Steuerung beim Start zeigen, dann Auto-Hide
        }
    }
    @Override public void onIsPlayingChanged(boolean isPlaying) {
        playBtn.setText(isPlaying ? "⏸" : "▶");
    }
    private boolean retriedHls;
    @Override public void onPlayerError(PlaybackException e) {
        // UnrecognizedInputFormat -> evtl. HLS-Stream ohne .m3u8-Endung: einmal mit HLS-Mime retry
        if (!retriedHls && e.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED) {
            retriedHls = true;
            if (player != null) { player.release(); player = null; }
            loading.setVisibility(View.VISIBLE);
            pb.setVisibility(View.VISIBLE);
            status.setText("Versuche HLS ...");
            final String u = streamUrl;
            ui.postDelayed(() -> initPlayerHls(u), 300);
            return;
        }
        // HTTP-Fehler (403/404/410) + Netzwerk-Fehler (DNS tot,
        // Timeout, falscher Content-Type): ExoPlayer kommt nicht
        // weiter - sofort in die WebView-Seite springen, dort spielt
        // der Browser-Player meist trotzdem ab (Cookies/JS/Referer)
        if (e.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
                || e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
                || e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
                || e.errorCode == PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE
                || e.errorCode == PlaybackException.ERROR_CODE_TIMEOUT) {
            // Erst naechste Quelle aus der Liste probieren (andere
            // Aufloesung/ CDN), WebView erst wenn alle durch sind
            if (tryNextStream()) return;
            fallback("Stream nicht erreichbar");
            return;
        }
        // Letzte Chance: naechste Quelle probieren, bevor Fehler UI
        if (tryNextStream()) return;
        // Kein automatisches Springen in externe Player - Fehler sichtbar
        // machen, User waehlt per EXT-Button oder OK-halten
        loading.setVisibility(View.VISIBLE);
        status.setText("Player-Fehler - EXT oeffnet externen Player");
        pb.setVisibility(View.GONE);
        showController();
    }

    private void initPlayerHls(String url) {
        if (player != null) { player.release(); player = null; }
        DefaultMediaSourceFactory msf = new DefaultMediaSourceFactory(httpDs());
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
