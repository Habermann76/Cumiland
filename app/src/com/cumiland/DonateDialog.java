package com.cumiland;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

/**
 * Spenden-Dialog: Ko-fi-Link + QR-Code (api.qrserver.com, wie in
 * SysPilot). Erscheint bei JEDEM Start kurz (~6s) und schliesst
 * sich von selbst - nicht stoerend, jederzeit per "Später"/BACK
 * wegklickbar. Auch ueber die Einstellungen oeffnbar.
 */
public class DonateDialog {

    private static final String KOFI_URL = "https://ko-fi.com/Habermann76";

    private static final String PURPOSE =
            "Cumiland 0.1 Alpha - der universelle Werkzeugkasten fuer "
            + "sanfte Handentspannung.\n\n"
            + "Man liest ja ueberall, man solle 5x pro Woche 'abspritzen', "
            + "um Hoden- und Prostatakrebs vorzubeugen. Diese App ist der "
            + "technische Beitrag dazu: 220 Tube-Sites, eigene "
            + "Proxy-Rotation gegen Geo-Blocks, Auto-Scraping und "
            + "Kodi-artige Bedienung.\n\n"
            + "Das Projekt steckt in der Alpha - ich arbeite weiter "
            + "daran und erweitere es. Es basiert auf dem Kodi-Addon "
            + "'Cumination' als Vorbild.\n\n"
            + "Wenn's dir gefällt: ein kleiner Beitrag auf Ko-fi hilft, "
            + "Kaffee fuer die Weiterentwicklung zu kaufen.";

    public static void show(final Activity act) {
        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(30, 20, 30, 10);
        root.setBackgroundColor(Color.rgb(18, 18, 24));

        TextView txt = new TextView(act);
        txt.setText(PURPOSE);
        txt.setTextColor(Color.WHITE);
        txt.setTextSize(13);
        txt.setLineSpacing(0, 1.12f);
        ScrollView sv = new ScrollView(act);
        sv.addView(txt);
        // Feste Hoehe: sonst waechst der Dialog ueber den Screen
        // und die Buttons werden abgeschnitten (TV-Falle!)
        int scrollH = (int) (act.getResources().getDisplayMetrics()
                .heightPixels * 0.36);
        root.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, scrollH));

        // QR-Code (Ko-fi) - async laden, Fehler = still ausblenden
        final ImageView qr = new ImageView(act);
        qr.setAdjustViewBounds(true);
        qr.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int qrSize = (int) (110 * act.getResources().getDisplayMetrics().density);
        LinearLayout.LayoutParams qrp = new LinearLayout.LayoutParams(qrSize, qrSize);
        qrp.gravity = Gravity.CENTER_HORIZONTAL;
        qrp.topMargin = 10;
        qr.setVisibility(ImageView.GONE);
        root.addView(qr, qrp);

        TextView url = new TextView(act);
        url.setText(KOFI_URL);
        url.setTextColor(Color.rgb(80, 200, 255));
        url.setTextSize(15);
        url.setGravity(Gravity.CENTER);
        url.setPadding(0, 8, 0, 8);
        root.addView(url);

        loadQr(act, qr);

        AlertDialog dlg = new AlertDialog.Builder(act)
                .setTitle("Cumiland - Unterstuetzen?")
                .setView(root)
                .setPositiveButton("Ko-fi oeffnen", (d, w) -> openKofi(act))
                .setNegativeButton("Spaeter", null)
                .show();
        // Bei jedem Start nur kurz zeigen, dann von selbst weg
        new android.os.Handler(act.getMainLooper()).postDelayed(() -> {
            try { if (dlg.isShowing()) dlg.dismiss(); } catch (Exception ignored) { }
        }, 6000);
    }

    private static void openKofi(Activity act) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW,
                    new android.net.Uri.Builder().scheme("https")
                            .authority("ko-fi.com").path("Habermann76").build());
            act.startActivity(i);
        } catch (Exception e) {
            Toast.makeText(act, KOFI_URL, Toast.LENGTH_LONG).show();
        }
    }

    /** QR-PNG von api.qrserver.com holen (gleiches Verfahren wie SysPilot). */
    private static void loadQr(final Activity act, final ImageView qr) {
        new Thread(() -> {
            try {
                String enc = URLEncoder.encode(KOFI_URL, "UTF-8");
                String api = "https://api.qrserver.com/v1/create-qr-code/"
                        + "?size=400x400&margin=1&data=" + enc;
                HttpURLConnection c = (HttpURLConnection)
                        new URL(api).openConnection();
                c.setConnectTimeout(8000);
                c.setReadTimeout(8000);
                if (c.getResponseCode() != 200) return;
                InputStream in = c.getInputStream();
                final Bitmap bmp = BitmapFactory.decodeStream(in);
                in.close();
                c.disconnect();
                if (bmp == null) return;
                act.runOnUiThread(() -> {
                    if (!act.isFinishing()) {
                        qr.setImageBitmap(bmp);
                        qr.setVisibility(ImageView.VISIBLE);
                    }
                });
            } catch (Exception ignored) { }
        }).start();
    }
}
