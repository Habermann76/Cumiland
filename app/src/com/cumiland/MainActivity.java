package com.cumiland;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {

    private static final int REQ_VPN = 42;
    private static final String PREFS = "cumiland";
    private static final int C_BG = Color.rgb(18, 18, 24);
    private static final int C_BTN = Color.rgb(45, 45, 58);
    private static final int C_BTN_FOCUS = Color.rgb(255, 140, 0);
    private static final int C_ROW_FOCUS = Color.rgb(255, 105, 180);

    private ListView list;
    private TextView statusView;
    private Button btnVpn;
    private final List<Site> all = new ArrayList<>();
    private final List<Site> shown = new ArrayList<>();
    private final List<Site> favs = new ArrayList<>();
    private ArrayAdapter<String> adapter;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private ProxyManager pm;
    private boolean vpnRunning;
    private SharedPreferences sp;
    private String sitesUrl = "";
    private static final String SITES_URL_KEY = "sites_url";
    private static final String SITES_CACHE = "sites-remote.json";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        this.sp = sp;
        this.sitesUrl = sp.getString(SITES_URL_KEY, "");
        if (!sp.getBoolean("age_ok", false)) {
            new AlertDialog.Builder(this)
                    .setTitle("Cumiland")
                    .setMessage("Diese App enthält Inhalte nur fuer Erwachsene.\n\nBist du 18 Jahre oder aelter?")
                    .setPositiveButton("Ja, ich bin 18+", (d, w) -> {
                        sp.edit().putBoolean("age_ok", true).apply();
                        buildUi();
                    })
                    .setNegativeButton("Nein", (d, w) -> finish())
                    .setCancelable(false)
                    .show();
            return;
        }
        buildUi();
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(24, 16, 24, 16);
        root.setBackgroundColor(C_BG);

        TextView title = new TextView(this);
        title.setText("CUMILAND");
        title.setTextColor(Color.rgb(255, 105, 180));
        title.setTextSize(26);
        title.setGravity(Gravity.CENTER);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        root.addView(title);

        statusView = new TextView(this);
        statusView.setTextColor(Color.LTGRAY);
        statusView.setTextSize(12);
        statusView.setGravity(Gravity.CENTER);
        statusView.setPadding(0, 4, 0, 8);
        root.addView(statusView);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);

        btnVpn = new Button(this);
        btnVpn.setText("Proxy: AUS");
        btnVpn.setOnClickListener(v -> toggleVpn());
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        bp.setMargins(0, 0, 8, 0);
        btnRow.addView(btnVpn, bp);
        styleTvButton(btnVpn);

        Button btnSwitch = new Button(this);
        btnSwitch.setText("Wechseln");
        btnSwitch.setOnClickListener(v -> {
            pm.rotate();
            ProxyManager.Proxy ap = pm.getActive();
            Toast.makeText(this, "neuer Proxy: " + (ap != null ? ap.label() : "keiner"), Toast.LENGTH_SHORT).show();
            refreshStatus();
        });
        btnRow.addView(btnSwitch, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        styleTvButton(btnSwitch);

        Button btnReload = new Button(this);
        btnReload.setText("Neu laden");
        btnReload.setOnClickListener(v -> {
            pm.refreshAsync();
            Toast.makeText(this, "Proxy-Listen werden neu geladen", Toast.LENGTH_SHORT).show();
        });
        btnRow.addView(btnReload, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        styleTvButton(btnReload);

        Button btnUrl = new Button(this);
        btnUrl.setText("URL");
        btnUrl.setOnClickListener(v -> editSitesUrl());
        btnRow.addView(btnUrl, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        styleTvButton(btnUrl);

        Button btnPx = new Button(this);
        btnPx.setText("Proxy+");
        btnPx.setOnClickListener(v -> editProxies());
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        pp.setMargins(8, 0, 0, 0);
        btnRow.addView(btnPx, pp);
        styleTvButton(btnPx);

        Button btnSearch = new Button(this);
        btnSearch.setText("Suchen");
        btnSearch.setOnClickListener(v -> editSearchTerms());
        LinearLayout.LayoutParams sp3 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        sp3.setMargins(8, 0, 0, 0);
        btnRow.addView(btnSearch, sp3);
        styleTvButton(btnSearch);

        root.addView(btnRow);

        EditText search = new EditText(this);
        search.setHint("Suchen ...");
        search.setTextColor(Color.WHITE);
        search.setHintTextColor(Color.GRAY);
        search.setOnFocusChangeListener((v, has) ->
                v.setBackgroundColor(has ? Color.rgb(35, 35, 50) : C_BG));
        LinearLayout.LayoutParams sp2 = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sp2.setMargins(0, 10, 0, 6);
        root.addView(search, sp2);

        list = new ListView(this);
        adapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, new ArrayList<String>()) {
            @Override public View getView(int position, View convertView, android.view.ViewGroup parent) {
                View v = super.getView(position, convertView, parent);
                TextView t = (TextView) v.findViewById(android.R.id.text1);
                t.setTextColor(Color.WHITE);
                t.setTextSize(16);
                t.setPadding(12, 14, 12, 14);
                return v;
            }
        };
        list.setAdapter(adapter);
        list.setDivider(new android.graphics.drawable.ColorDrawable(Color.rgb(50, 50, 60)));
        list.setSelector(new android.graphics.drawable.ColorDrawable(C_ROW_FOCUS));
        list.setTranscriptMode(ListView.TRANSCRIPT_MODE_NORMAL);
        list.setCacheColorHint(Color.TRANSPARENT);
        list.setOnItemClickListener((p, v, pos, id) -> {
            Site s = shown.get(pos);
            if (s.id.startsWith("favvideo|")) {
                Intent i = new Intent(this, WebActivity.class);
                i.putExtra("url", s.url);
                i.putExtra("title", s.title);
                i.putExtra("region", s.region);
                startActivity(i);
            } else {
                Intent i = new Intent(this, SiteActivity.class);
                i.putExtra("url", s.url);
                i.putExtra("title", s.title);
                i.putExtra("region", s.region);
                i.putExtra("id", s.id.startsWith("favsite|") ? s.id.substring(8) : s.id);
                startActivity(i);
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        loadSites();
        loadSitesRemote();
        setupSearch(search);

        pm = ProxyManager.get(this);
        pm.ensureLoaded();
        refreshStatusLoop();
        // TV-Fokus: Liste hat initial den Fokus, damit D-Pad sofort funktioniert
        list.post(() -> {
            list.requestFocus();
            list.setSelection(0);
        });
    }

    /** TV-tauglicher Fokus-Style: orangener Hintergrund + dunkle Schrift bei Fokus. */
    private void styleTvButton(Button b) {
        b.setTextColor(Color.WHITE);
        b.setOnFocusChangeListener((v, has) -> {
            v.setBackgroundColor(has ? C_BTN_FOCUS : C_BTN);
            b.setTextColor(has ? Color.BLACK : Color.WHITE);
        });
    }

    private void loadSites() {
        try {
            InputStream in = getAssets().open("sites.json");
            BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            r.close();
            JSONArray arr = new JSONArray(sb.toString());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                all.add(new Site(o.optString("id"), o.optString("title"), o.optString("url"),
                        o.optString("region", "")));
            }
        } catch (Exception e) {
            Toast.makeText(this, "sites.json Fehler: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
        applyFilter("");
    }

    private void setupSearch(EditText et) {
        et.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { applyFilter(s.toString()); }
            @Override public void afterTextChanged(Editable s) {}
        });
    }

    // ---------- Remote Site-Liste ----------

    private void editSitesUrl() {
        final EditText et = new EditText(this);
        et.setText(sitesUrl);
        et.setHint("https://.../sites.json (leer = Standardliste)");
        et.setSingleLine(true);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        et.setPadding(pad, pad, pad, pad);
        new AlertDialog.Builder(this)
                .setTitle("Sites-URL")
                .setMessage("JSON-Array wie sites.json. Leer = eingebaute 171er-Liste.\nCache-Datei: filesDir/" + SITES_CACHE)
                .setView(et)
                .setPositiveButton("Speichern", (d, w) -> {
                    sitesUrl = et.getText().toString().trim();
                    sp.edit().putString(SITES_URL_KEY, sitesUrl).apply();
                    Toast.makeText(this, "Sites werden neu geladen", Toast.LENGTH_SHORT).show();
                    loadSitesRemote();
                })
                .setNegativeButton("Abbrechen", null)
                .show();
    }

    /** Dialog fuer eigene/bezahlte Proxies (eine Zeile pro Proxy). */
    private void editProxies() {
        final EditText et = new EditText(this);
        et.setText(pm.getCustomProxiesText());
        et.setHint("socks5://user:pass@host:port\nhttp://host:port\nhost:port:user:pass");
        et.setMinLines(4);
        et.setGravity(Gravity.TOP | Gravity.START);
        et.setTextColor(Color.WHITE);
        et.setHintTextColor(Color.GRAY);
        int pad = (int) (12 * getResources().getDisplayMetrics().density);
        et.setPadding(pad, pad, pad, pad);
        ScrollView sv = new ScrollView(this);
        sv.addView(et);
        new AlertDialog.Builder(this)
                .setTitle("Eigene Proxies")
                .setMessage("Eine Zeile pro Proxy. Eigene Proxies haben Vorrang vor Free-Listen.\nMit Auth: socks5://user:pass@host:port")
                .setView(sv)
                .setPositiveButton("Speichern", (d, w) -> {
                    pm.setCustomProxiesText(et.getText().toString());
                    Toast.makeText(this, "Proxies gespeichert", Toast.LENGTH_SHORT).show();
                    refreshStatus();
                })
                .setNegativeButton("Abbrechen", null)
                .show();
    }

    /** Remote-Liste laden: erst Cache, dann URL im Hintergrund. */
    private void loadSitesRemote() {
        // 1) Cache aus letztem erfolgreichen Fetch
        try {
            java.io.File cf = new java.io.File(getFilesDir(), SITES_CACHE);
            if (cf.exists()) {
                java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(cf));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = r.readLine()) != null) sb.append(line);
                r.close();
                List<Site> cached = parseSites(sb.toString());
                if (!cached.isEmpty()) { setSites(cached); return; }
            }
        } catch (Exception ignored) {}
        // 2) Remote-URL fetchen
        final String url = sitesUrl;
        if (url.isEmpty()) return;
        new Thread(() -> {
            try {
                java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
                c.setConnectTimeout(10000);
                c.setReadTimeout(15000);
                c.setRequestProperty("User-Agent", "Cumiland/0.1");
                if (c.getResponseCode() != 200) return;
                java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(c.getInputStream(), "UTF-8"));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = r.readLine()) != null) sb.append(line);
                r.close();
                c.disconnect();
                final String body = sb.toString();
                final List<Site> parsed = parseSites(body);
                if (parsed.isEmpty()) return;
                // Cache speichern
                try {
                    java.io.FileWriter w = new java.io.FileWriter(new java.io.File(getFilesDir(), SITES_CACHE));
                    w.write(body);
                    w.close();
                } catch (Exception ignored) {}
                runOnUiThread(() -> {
                    setSites(parsed);
                    Toast.makeText(this, parsed.size() + " Sites von Remote-URL", Toast.LENGTH_SHORT).show();
                });
            } catch (Exception ignored) {}
        }, "sites-fetch").start();
    }

    private List<Site> parseSites(String json) {
        List<Site> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                String id = o.optString("id", "site" + i);
                String title = o.optString("title", id);
                String u = o.optString("url", "");
                if (u.startsWith("http")) out.add(new Site(id, title, u, o.optString("region", "")));
            }
        } catch (Exception ignored) {}
        return out;
    }

    private void setSites(List<Site> sites) {
        all.clear();
        all.addAll(sites);
        applyFilter("");
    }

    private String lastQuery = "";

    /** Globale Suchbegriffe verwalten (eine Zeile pro Begriff). */
    private void editSearchTerms() {
        final EditText et = new EditText(this);
        StringBuilder sb = new StringBuilder();
        for (String t : UserStore.getSearchTerms(this)) sb.append(t).append("\n");
        et.setText(sb.toString().trim());
        et.setHint("Suchbegriffe - eine Zeile pro Begriff");
        et.setMinLines(5);
        et.setGravity(Gravity.TOP | Gravity.START);
        et.setTextColor(Color.WHITE);
        et.setHintTextColor(Color.GRAY);
        int pad = (int) (12 * getResources().getDisplayMetrics().density);
        et.setPadding(pad, pad, pad, pad);
        ScrollView sv = new ScrollView(this);
        sv.addView(et);
        new AlertDialog.Builder(this)
                .setTitle("Meine Suchbegriffe (global)")
                .setMessage("Erscheinen auf jeder Site als 'SUCHE: ...'-Kategorie.\\nZeilen loeschen = Begriff entfernen.")
                .setView(sv)
                .setPositiveButton("Speichern", (d, w) -> {
                    List<String> terms = new ArrayList<>();
                    for (String line : et.getText().toString().split("\\R")) {
                        String t = line.trim();
                        if (!t.isEmpty()) terms.add(t);
                    }
                    UserStore.setSearchTerms(this, terms);
                    Toast.makeText(this, terms.size() + " Suchbegriffe gespeichert", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Abbrechen", null)
                .show();
    }

    /** Favoriten als pseudo-Sites vor die normale Liste setzen. */
    private void rebuildFavs() {
        favs.clear();
        for (UserStore.FavSite f : UserStore.getFavSites(this)) {
            favs.add(new Site("favsite|" + f.url, "[FAV] " + f.title, f.url, f.region));
        }
        for (UserStore.FavVideo f : UserStore.getFavVideos(this)) {
            favs.add(new Site("favvideo|" + f.url, "[FAV-VIDEO] " + f.title, f.url, ""));
        }
    }

    private void applyFilter(String q) {
        lastQuery = q;
        shown.clear();
        String lq = q.toLowerCase();
        rebuildFavs();
        for (Site s : favs) {
            if (q.isEmpty() || s.title.toLowerCase().contains(lq) || s.url.toLowerCase().contains(lq))
                shown.add(s);
        }
        for (Site s : all) {
            if (q.isEmpty() || s.title.toLowerCase().contains(lq) || s.url.toLowerCase().contains(lq))
                shown.add(s);
        }
        List<String> labels = new ArrayList<>();
        for (Site s : shown) labels.add(s.title);
        adapter.clear();
        adapter.addAll(labels);
        adapter.notifyDataSetChanged();
    }

    // ---------- VPN ----------

    private void toggleVpn() {
        if (vpnRunning) {
            Intent i = new Intent(this, ProxyVpnService.class);
            i.setAction(ProxyVpnService.ACTION_STOP);
            startService(i);
            vpnRunning = false;
            btnVpn.setText("Proxy: AUS");
            return;
        }
        Intent prepare = VpnService.prepare(this);
        if (prepare != null) {
            startActivityForResult(prepare, REQ_VPN);
        } else {
            startVpn();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_VPN) {
            if (resultCode == RESULT_OK) startVpn();
            else Toast.makeText(this, "VPN-Freigabe abgelehnt", Toast.LENGTH_SHORT).show();
        }
    }

    private void startVpn() {
        Intent i = new Intent(this, ProxyVpnService.class);
        i.setAction(ProxyVpnService.ACTION_START);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
        else startService(i);
        vpnRunning = true;
        btnVpn.setText("Proxy: AN");
        pm.refreshAsync();
    }

    private void refreshStatusLoop() {
        ui.postDelayed(() -> {
            refreshStatus();
            refreshStatusLoop();
        }, 2000);
    }

    private void refreshStatus() {
        if (statusView == null) return;
        statusView.setText("Proxy: " + pm.getStatus() + (vpnRunning ? " | VPN an" : " | VPN aus"));
    }

    @Override
    protected void onResume() {
        super.onResume();
        vpnRunning = isVpnRunning();
        if (btnVpn != null) btnVpn.setText(vpnRunning ? "Proxy: AN" : "Proxy: AUS");
        if (adapter != null) applyFilter(lastQuery); // Favoriten-Liste frisch halten
    }

    private boolean isVpnRunning() {
        // Heuristik: Service ist startssticky; Icon-Status reicht fuer MVP
        return vpnRunning;
    }
}
