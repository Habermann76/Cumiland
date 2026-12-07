package com.cumiland;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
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
import android.view.KeyEvent;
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
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {

    private static final int REQ_VPN = 42;
    private static final int REQ_OVPN = 43;
    private static final String PREFS = "cumiland";
    private static final int C_BG = Color.rgb(18, 18, 24);
    private static final int C_BTN = Color.rgb(45, 45, 58);
    private static final int C_BTN_FOCUS = Color.argb(130, 80, 80, 110);
    private static final int C_ROW_FOCUS = Color.argb(130, 80, 80, 110);

    private ListView list;
    private EditText searchField;
    private TextView statusView;
    private final List<Site> all = new ArrayList<>();
    private final List<Site> shown = new ArrayList<>();
    private final List<Site> favs = new ArrayList<>();
    private ArrayAdapter<String> adapter;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private ProxyManager pm;
    private OvpnManager ovpn;
    private String ovpnPendingUuid;
    private boolean vpnRunning;
    private SharedPreferences sp;
    private String sitesUrl = "";
    private static final String SITES_URL_KEY = "sites_url";
    private static final String SITES_CACHE = "sites-remote.json";
    private String activeCat = "";   // Kategorie-Filter ("" = alle)
    private Button btnCat;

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

        // Header-Zeile: Titel + Settings-Zahnrad
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("CUMILAND");
        title.setTextColor(Color.rgb(255, 105, 180));
        title.setTextSize(26);
        title.setGravity(Gravity.CENTER);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button btnCfg = new Button(this);
        btnCfg.setText("\u2699");
        btnCfg.setTextSize(22);
        btnCfg.setOnClickListener(v -> showSettings());
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        header.addView(btnCfg, cp);
        styleTvButton(btnCfg);

        btnCat = new Button(this);
        btnCat.setText("Kat");
        btnCat.setTextSize(14);
        btnCat.setOnClickListener(v -> pickCategory());
        LinearLayout.LayoutParams kp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        kp.leftMargin = 8;
        header.addView(btnCat, kp);
        styleTvButton(btnCat);
        root.addView(header);

        statusView = new TextView(this);
        statusView.setTextColor(Color.LTGRAY);
        statusView.setTextSize(12);
        statusView.setGravity(Gravity.CENTER);
        statusView.setPadding(0, 4, 0, 8);
        root.addView(statusView);

        EditText search = new EditText(this);
        searchField = search;
        search.setHint("Suchen ... (OK = alle Sites, BACK = leeren)");
        // Single-Line + IME_ACTION_SEARCH: sonst frisst ENTER den
        // Umbruch statt die globale Suche zu starten (MultiLine-Falle)
        search.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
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
                Intent i = new Intent(this, PlayerActivity.class);
                i.putExtra("url", s.url);
                i.putExtra("title", s.title);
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

        // Spenden-Hinweis einmalig beim Start (wegklickbar, Settings wiederholbar)
        // Spenden-Hinweis bei jedem Start (kurz, auto-dismiss ~6s)
        ui.postDelayed(() -> DonateDialog.show(MainActivity.this), 2000);
        // Update-Check beim Start (auto: nur Dialog wenn was Neues)
        ui.postDelayed(() -> {
            if (!isFinishing() && !isDestroyed() && !updateChecked) {
                updateChecked = true;
                checkUpdate(true);
            }
        }, 5000);
    }

    private static boolean updateChecked = false;

    // ---------- Update (GitHub-Release) ----------

    private void checkUpdate(boolean auto) {
        String cur = UpdateChecker.versionName(this);
        ProgressDialog pd = new ProgressDialog(this);
        pd.setMessage("Pruefe auf Updates...");
        pd.setCancelable(false);
        pd.show();
        UpdateChecker.checkLatest(this, (latest, url) -> runOnUiThread(() -> {
            pd.dismiss();
            if (latest == null) {
                if (!auto) Toast.makeText(this, "Update-Check fehlgeschlagen",
                        Toast.LENGTH_LONG).show();
                return;
            }
            if (!UpdateChecker.isNewer(latest, cur)) {
                if (!auto) new AlertDialog.Builder(this)
                        .setTitle("Update")
                        .setMessage(cur + " - du bist aktuell (" + latest + ")")
                        .setPositiveButton("OK", null).show();
                return;
            }
            new AlertDialog.Builder(this)
                    .setTitle("Update verfuegbar")
                    .setMessage(cur + " -> " + latest)
                    .setPositiveButton("Herunterladen & Installieren", (d, w) -> downloadAndInstall(url))
                    .setNegativeButton("Spaeter", null).show();
        }));
    }

    private void downloadAndInstall(String url) {
        ProgressDialog pd = new ProgressDialog(this);
        pd.setMessage("Lade Update herunter...");
        pd.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        pd.setMax(100);
        pd.setCancelable(false);
        pd.show();
        new Thread(() -> {
            boolean ok = UpdateChecker.download(this, url, (done, total) -> runOnUiThread(() -> {
                if (total > 0) pd.setProgress((int) (done * 100 / total));
            }));
            runOnUiThread(() -> {
                pd.dismiss();
                if (ok) UpdateChecker.install(this);
                else Toast.makeText(this, "Update-Download fehlgeschlagen",
                        Toast.LENGTH_LONG).show();
            });
        }).start();
    }

    /** TV-tauglicher Fokus-Style: orangener Hintergrund + dunkle Schrift bei Fokus. */
    private void styleTvButton(Button b) {
        b.setTextColor(Color.WHITE);
        b.setOnFocusChangeListener((v, has) -> {
            v.setBackgroundColor(has ? C_BTN_FOCUS : C_BTN);
            b.setTextColor(Color.WHITE);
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
        // OK/Enter = globale Suche ueber alle Sites (Titel/Description via Site-Suche)
        et.setOnEditorActionListener((v, actionId, event) -> {
            String q = et.getText().toString().trim();
            if (q.isEmpty()) return false;
            Intent i = new Intent(this, GlobalSearchActivity.class);
            i.putExtra("q", q);
            startActivity(i);
            return true;
        });
        et.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == android.view.KeyEvent.ACTION_DOWN
                    && (keyCode == android.view.KeyEvent.KEYCODE_ENTER
                        || keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER)) {
                String q = et.getText().toString().trim();
                if (!q.isEmpty()) {
                    Intent i = new Intent(this, GlobalSearchActivity.class);
                    i.putExtra("q", q);
                    startActivity(i);
                    return true;
                }
            }
            return false;
        });
    }

    // ---------- Remote Site-Liste ----------

    private void editSitesUrl() {
        final EditText et = new EditText(this);
        et.setText(sitesUrl);
        et.setHint("https://.../sites.json (leer = Standardliste)");
        et.setSingleLine(true);
        et.setTextColor(Color.WHITE);
        et.setHintTextColor(Color.GRAY);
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
    /** Proxy-Dropdown: eigene (paid) zuerst, dann getestete Free-Proxies. */
    private void pickProxy() {
        pm.ensureLoaded();
        List<ProxyManager.Proxy> all = new ArrayList<>();
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        for (ProxyManager.Proxy p : pm.getManual())
            if (seen.add(p.key())) all.add(p);
        List<ProxyManager.Proxy> work = new ArrayList<>(pm.getWorking());
        java.util.Collections.sort(work, new java.util.Comparator<ProxyManager.Proxy>() {
            public int compare(ProxyManager.Proxy a, ProxyManager.Proxy b) {
                return Long.compare(a.ms <= 0 ? Long.MAX_VALUE : a.ms,
                                    b.ms <= 0 ? Long.MAX_VALUE : b.ms);
            }
        });
        for (ProxyManager.Proxy p : work)
            if (seen.add(p.key())) all.add(p);
        final ProxyManager.Proxy act = pm.getActive();
        if (all.isEmpty()) {
            Toast.makeText(this, "Keine Proxies - Listen werden geladen", Toast.LENGTH_SHORT).show();
            pm.refreshAsync();
            return;
        }
        final int cap = Math.min(all.size(), 60);
        final List<ProxyManager.Proxy> shown = all.subList(0, cap);
        String[] names = new String[cap + 3];
        for (int i = 0; i < cap; i++) {
            ProxyManager.Proxy p = shown.get(i);
            boolean isAct = act != null && act.key().equals(p.key());
            names[i] = (isAct ? "● " : "   ") + p.label()
                    + (p.manual ? " (eigen)" : " (" + p.ms + "ms)")
                    + (isAct ? " (aktiv)" : "");
        }
        names[cap] = "Proxies neu laden";
        names[cap + 1] = "Eigene / Paid-Proxies eintragen ...";
        names[cap + 2] = "Abbrechen";
        new AlertDialog.Builder(this)
                .setTitle("Proxy waehlen (" + pm.getWorking().size() + " bereit)")
                .setItems(names, (d, w) -> {
                    if (w < cap) {
                        pm.setActive(shown.get(w));
                        Toast.makeText(this, "Proxy: " + shown.get(w).label(),
                                Toast.LENGTH_SHORT).show();
                        refreshStatus();
                    } else if (w == cap) {
                        pm.refreshAsync();
                        Toast.makeText(this, "Proxy-Listen werden neu geladen",
                                Toast.LENGTH_SHORT).show();
                    } else if (w == cap + 1) {
                        editProxies();
                    }
                })
                .show();
    }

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
                if (u.startsWith("http")) out.add(new Site(id, title, u,
                        o.optString("region", ""), o.optString("cat", "")));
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

    /** Kategorie-Filter: alle "cat"-Werte der geladenen Sites. */
    private void pickCategory() {
        java.util.TreeMap<String, Integer> counts = new java.util.TreeMap<>();
        for (Site s : all) {
            if (s.cat == null || s.cat.isEmpty()) continue;
            Integer n = counts.get(s.cat);
            counts.put(s.cat, n == null ? 1 : n + 1);
        }
        if (counts.isEmpty()) {
            Toast.makeText(this, "Keine Kategorien in der Site-Liste", Toast.LENGTH_SHORT).show();
            return;
        }
        final List<String> cats = new ArrayList<>();
        cats.add("Alle Sites");
        final List<String> labels = new ArrayList<>();
        labels.add("Alle Sites");
        for (java.util.Map.Entry<String, Integer> e : counts.entrySet()) {
            cats.add(e.getKey());
            labels.add(e.getKey() + "  (" + e.getValue() + ")");
        }
        int sel = activeCat.isEmpty() ? 0 : cats.indexOf(activeCat);
        new AlertDialog.Builder(this)
                .setTitle("Kategorie")
                .setSingleChoiceItems(labels.toArray(new CharSequence[0]), Math.max(sel, 0),
                        (d, which) -> {
                            activeCat = which <= 0 ? "" : cats.get(which);
                            if (btnCat != null)
                                btnCat.setText(activeCat.isEmpty() ? "Kat" : "Kat: " + activeCat);
                            applyFilter(lastQuery);
                            d.dismiss();
                        })
                .setNegativeButton("Abbrechen", null)
                .show();
    }

    private void applyFilter(String q) {
        lastQuery = q;
        shown.clear();
        String lq = q.toLowerCase();
        rebuildFavs();
        // Favoriten nur ohne Kategorie-Filter
        if (activeCat.isEmpty()) {
            for (Site s : favs) {
                if (q.isEmpty() || s.title.toLowerCase().contains(lq) || s.url.toLowerCase().contains(lq))
                    shown.add(s);
            }
        }
        for (Site s : all) {
            if (!activeCat.isEmpty() && !activeCat.equals(s.cat)) continue;
            if (q.isEmpty() || s.title.toLowerCase().contains(lq) || s.url.toLowerCase().contains(lq))
                shown.add(s);
        }
        List<String> labels = new ArrayList<>();
        for (Site s : shown) labels.add(UserStore.marker(this, s.id) + s.title);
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
        } else if (requestCode == REQ_OVPN && ovpn != null) {
            ovpn.onPermissionResult();
            if (resultCode == RESULT_OK && ovpnPendingUuid != null) {
                String uuid = ovpnPendingUuid;
                ovpnPendingUuid = null;
                ovpn.startProfile(uuid);
            } else if (resultCode != RESULT_OK) {
                ovpnPendingUuid = null;
                Toast.makeText(this, "VPN-Freigabe abgelehnt", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void startVpn() {
        Intent i = new Intent(this, ProxyVpnService.class);
        i.setAction(ProxyVpnService.ACTION_START);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
        else startService(i);
        vpnRunning = true;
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
        String st = "Proxy: " + pm.getStatus();
        if (vpnRunning) st += " | VPN an";
        if (ovpn != null && ovpn.isBound()) st += " | OVPN: " + ovpn.getState();
        if (!AutoGeo.MODE_OFF.equals(AutoGeo.getMode(this)))
            st += " | Auto:" + AutoGeo.modeLabel(AutoGeo.getMode(this));
        ProxyManager.Proxy ap = pm.getActive();
        if (ap != null) st += " | " + ap.label();
        statusView.setText(st);
    }

    // ---------- Settings (Zahnrad) ----------

    /** Zentrale Einstellungen: Proxy, Player, Listen, Suche. */
    private void showSettings() {
        String[] items = {
                vpnRunning ? "Proxy: AN  (ausschalten)" : "Proxy: AUS  (einschalten)",
                "Proxy wechseln",
                "Proxy waehlen ...",
                "Proxies neu laden",
                "Eigene Proxies ...",
                "Externer Player ...",
                "Video-Player: " + videoPlayerLabel(),
                "Sites-URL ...",
                "OpenVPN (Geo-Block) ...",
                "Auto-Modus: " + AutoGeo.modeLabel(AutoGeo.getMode(this)),
                "Auto-Land: " + AutoGeo.countryLabel(AutoGeo.getCountry(this)),
                "Opal Router (GL.iNet) ...",
                "Sprache: " + Translator.langLabel(this),
                "Suchbegriffe ...",
                "Sites-Status pruefen ...",
                "Update pruefen ...",
                "Spenden / Ueber ..."
        };
        new AlertDialog.Builder(this)
                .setTitle("Einstellungen")
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0: toggleVpn(); break;
                        case 1:
                            pm.rotate();
                            ProxyManager.Proxy ap = pm.getActive();
                            Toast.makeText(this, "neuer Proxy: " + (ap != null ? ap.label() : "keiner"), Toast.LENGTH_SHORT).show();
                            break;
                        case 2: pickProxy(); break;
                        case 3:
                            pm.refreshAsync();
                            Toast.makeText(this, "Proxy-Listen werden neu geladen", Toast.LENGTH_SHORT).show();
                            break;
                        case 4: editProxies(); break;
                        case 5: pickExternalPlayer(); break;
                        case 6: pickVideoPlayer(); break;
                        case 7: editSitesUrl(); break;
                        case 8: ovpnMenu(); break;
                        case 9: pickAutoMode(); break;
                        case 10: pickAutoCountry(); break;
                        case 11: opalMenu(); break;
                        case 12: pickLanguage(); break;
                        case 13: editSearchTerms(); break;
                        case 14: checkSiteStatuses(); break;
                        case 15: checkUpdate(false); break;
                        case 16: DonateDialog.show(this); break;
                    }
                })
                .show();
    }

    /** Auto-Modus waehlen: aus / Proxy / VPN (mit Auto-Test bei Geo-Block). */
    private void pickAutoMode() {
        String[] modes = {AutoGeo.MODE_OFF, AutoGeo.MODE_PROXY, AutoGeo.MODE_VPN, AutoGeo.MODE_OPAL};
        String[] labels = {"aus", "Proxy (HTTP/SOCKS, auto-rotieren)",
                "VPN (OpenVPN-Profil, auto-Land)",
                "Opal (GL.iNet Router-VPN, netzwerkweit)"};
        int sel = 0;
        for (int i = 0; i < modes.length; i++)
            if (modes[i].equals(AutoGeo.getMode(this))) sel = i;
        new AlertDialog.Builder(this)
                .setTitle("Auto-Modus (Geo-Block)")
                .setSingleChoiceItems(labels, sel, (d, which) -> {
                    d.dismiss();
                    AutoGeo.setMode(this, modes[which]);
                    Toast.makeText(this, "Auto-Modus: " + labels[which], Toast.LENGTH_SHORT).show();
                    showSettings();
                })
                .setNegativeButton("Abbrechen", null)
                .show();
    }

    /** Video-Player-Modus: ExoPlayer / WebView-Browser / pro Video fragen. */
    private String videoPlayerLabel() {
        String m = UserStore.getVideoPlayerMode(this);
        if (UserStore.VP_WEB.equals(m)) return "WebView-Browser";
        if (UserStore.VP_ASK.equals(m)) return "Fragen";
        return "ExoPlayer";
    }

    private void pickVideoPlayer() {
        String[] modes = {UserStore.VP_EXO, UserStore.VP_WEB, UserStore.VP_ASK};
        String[] labels = {"ExoPlayer (direkt, werbefrei, eigene Steuerung)",
                "WebView-Browser (komplette Seite, Player der Site)",
                "Fragen (bei jedem Video waehlen)"};
        String cur = UserStore.getVideoPlayerMode(this);
        int sel = 0;
        for (int i = 0; i < modes.length; i++) if (modes[i].equals(cur)) sel = i;
        new AlertDialog.Builder(this)
                .setTitle("Video-Player")
                .setSingleChoiceItems(labels, sel, (d, which) -> {
                    d.dismiss();
                    UserStore.setVideoPlayerMode(this, modes[which]);
                    Toast.makeText(this, "Player: " + labels[which].split(" ")[0],
                            Toast.LENGTH_SHORT).show();
                    showSettings();
                })
                .setNegativeButton("Abbrechen", null)
                .show();
    }

    /** App-Sprache: Ziel-Sprache fuer alle uebersetzten Titel (global). */
    private void pickLanguage() {
        String[] labels = new String[Translator.LANGS.length];
        int sel = 0;
        String cur = Translator.getLang(this);
        for (int i = 0; i < Translator.LANGS.length; i++) {
            labels[i] = Translator.LANGS[i][1];
            if (Translator.LANGS[i][0].equals(cur)) sel = i;
        }
        new AlertDialog.Builder(this)
                .setTitle("Sprache (Titel-Uebersetzung, global)")
                .setSingleChoiceItems(labels, sel, (d, which) -> {
                    d.dismiss();
                    Translator.setLang(this, Translator.LANGS[which][0]);
                    Toast.makeText(this, "Sprache: " + labels[which], Toast.LENGTH_SHORT).show();
                    showSettings();
                })
                .setNegativeButton("Abbrechen", null)
                .show();
    }

    /** Opal-Router: Status + Passwort (nur lokal gespeichert). */
    private void opalMenu() {
        boolean cfg = OpalManager.isConfigured(this);
        String[] items = {
                "Status / Test ...",
                "VPN-Tunnel waehlen ...",
                cfg ? "Passwort ändern ..." : "Passwort setzen ...",
                "Router-Adresse: " + OpalManager.getHost(this),
                "Was ist Opal? (GL.iNet-Modelle) ...",
                "Kostenlose VPNs (TCP)? ..."
        };
        new AlertDialog.Builder(this)
                .setTitle("Opal Router (GL.iNet)")
                .setItems(items, (d, which) -> {
                    if (which == 0) opalStatus();
                    else if (which == 1) opalPick();
                    else if (which == 2) opalPassword();
                    else if (which == 3) opalHost();
                    else if (which == 4) infoOpal();
                    else infoVpn();
                })
                .setNegativeButton("Abbrechen", null)
                .show();
    }

    /** Aufklaerung: Opal = GL.iNet-Router, alle Modelle kompatibel. */
    private void infoOpal() {
        new AlertDialog.Builder(this)
                .setTitle("Was ist Opal?")
                .setMessage("Opal ist ein GL.iNet-Router mit VPN-Firmware "
                        + "(GL.iNet Opal, aber auch Slate, Flint, Beryl, "
                        + "Puli u.a. - die Router-API ist identisch).\n\n"
                        + "noetig: das Router-Admin-Passwort (root - steht "
                        + "auf dem Aufkleber bzw. in der Router-Weboberflaeche) "
                        + "und die Router-IP. Standard ist http://192.168.8.1; "
                        + "hat dein Router eine andere IP, oben unter "
                        + "'Router-Adresse' eintragen. Ohne gesetzte Adresse "
                        + "wird sie automatisch am DHCP-Gateway erkannt.\n\n"
                        + "Der Tunnel laeuft dann netzwerkweit - PC, TV und "
                        + "Handy gehen ueber denselben Exit.")
                .setPositiveButton("OK", null)
                .show();
    }

    /** Aufklaerung: welche kostenlosen VPNs mit TCP-Support es gibt. */
    private void infoVpn() {
        new AlertDialog.Builder(this)
                .setTitle("Kostenlose TCP-VPNs")
                .setMessage("Fuer Geo-Blocks ein VPN mit TCP-Protokoll "
                        + "waehlen (UDP wird in vielen Netzen gedrosselt).\n\n"
                        + "KOSTENLOS:\n"
                        + "- ProtonVPN Free: groesstes Free-Netz, "
                        + "OpenVPN-Profile mit TCP-Servern\n"
                        + "- hide.me Free: 10 GB/Monat, TCP-Server verfuegbar\n"
                        + "- Windscribe Free: 10 GB/Monat\n"
                        + "- VPN Jantit (vpnjantit.com): Free-OpenVPN-Accounts, "
                        + "TCP-Port 443, unbegrenzt, 62 Laender - Account "
                        + "haelt 7 Tage, taeglich neu erstellbar\n"
                        + "- VPNBook (vpnbook.com): Free-OpenVPN/PPTP, TCP 443, "
                        + "keine Registrierung - alt, nur Notfall\n"
                        + "- VPNGate/telexy.net: oeffentliche TCP-Server, "
                        + "keine Registrierung - unsicher, nur Notfall "
                        + "(in SysPilot als Notfall-Fleet pflegbar)\n\n"
                        + "GUENSTIG (Paid):\n"
                        + "- FastestVPN: Lifetime-Deals, viele TCP-Server, "
                        + "Apps fuer alle Geraete - beste Billig-Alternative\n\n"
                        + "Tipp: in der OpenVPN-App oder als Opal-Exit "
                        + "immer TCP-Profile waehlen (Namen mit 'tcp').")
                .setPositiveButton("OK", null)
                .show();
    }

    private void opalPassword() {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        et.setHint("Router-Admin-Passwort (root)");
        et.setTextColor(Color.WHITE);
        et.setHintTextColor(Color.GRAY);
        new AlertDialog.Builder(this)
                .setTitle("Opal-Passwort")
                .setView(et)
                .setPositiveButton("Speichern", (d, w) -> {
                    OpalManager.setPassword(this, et.getText().toString().trim());
                    Toast.makeText(this, "Opal-Passwort gespeichert", Toast.LENGTH_SHORT).show();
                    showSettings();
                })
                .setNegativeButton("Abbrechen", null)
                .show();
    }

    private void opalHost() {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setText(OpalManager.getHost(this));
        et.setHint("http://192.168.8.1");
        et.setTextColor(Color.WHITE);
        et.setHintTextColor(Color.GRAY);
        new AlertDialog.Builder(this)
                .setTitle("Opal-Adresse")
                .setView(et)
                .setPositiveButton("Speichern", (d, w) -> {
                    OpalManager.setHost(this, et.getText().toString().trim());
                    Toast.makeText(this, "Opal-Adresse gespeichert", Toast.LENGTH_SHORT).show();
                    showSettings();
                })
                .setNegativeButton("Abbrechen", null)
                .show();
    }

    /** Login + Tunnel-Status vom Router holen und anzeigen. */
    private void opalStatus() {
        Toast.makeText(this, "Opal: verbinde ...", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            OpalManager op = new OpalManager(this);
            try {
                JSONArray st = op.vpnStatus();
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < st.length(); i++) {
                    JSONObject t = st.optJSONObject(i);
                    if (t == null) continue;
                    sb.append(t.optString("name")).append(": ")
                            .append(t.optString("peer_name"))
                            .append(" (").append(t.optInt("status") == 1 ? "an" : "aus").append(")\n");
                }
                String res = sb.length() == 0 ? "keine Tunnel" : sb.toString().trim();
                final String r = res;
                ui.post(() -> new AlertDialog.Builder(this)
                        .setTitle("Opal-Status")
                        .setMessage(r)
                        .setPositiveButton("OK", null)
                        .show());
            } catch (Exception e) {
                android.util.Log.e("Opal", "status failed", e);
                final String m = e.getMessage() != null ? e.getMessage() : "Fehler";
                ui.post(() -> Toast.makeText(this, "Opal: " + m, Toast.LENGTH_LONG).show());
            } finally {
                op.restoreTunnel();
            }
        }, "opal-status").start();
    }

    /** Opal: Tunnel holen, Exit-Kandidaten auflisten, Auswahl anwenden. */
    private void opalPick() {
        if (!OpalManager.isConfigured(this)) {
            Toast.makeText(this, "Erst Opal-Passwort setzen", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, "Opal: verbinde mit Router ...", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            final OpalManager op = new OpalManager(this);
            final int[] tidBox = {-1};
            final int[] viaBox = {-1, -1};
            final List<OpalManager.ExitCandidate> cands = new ArrayList<>();
            try {
                JSONArray tunnels = op.tunnels();
                JSONObject tun = null;
                for (int i = 0; i < tunnels.length(); i++) {
                    JSONObject t = tunnels.optJSONObject(i);
                    if (t == null) continue;
                    if (tun == null || t.optBoolean("enabled")) tun = t;
                    if (t.optBoolean("enabled")) break;
                }
                if (tun == null) throw new Exception("kein VPN-Tunnel auf dem Router");
                tidBox[0] = tun.optInt("tunnel_id", -1);
                JSONObject via = tun.optJSONObject("via");
                if (via != null && "openvpn".equals(via.optString("type", ""))) {
                    viaBox[0] = via.optInt("group_id", -1);
                    viaBox[1] = via.optInt("client_id", -1);
                }
                cands.addAll(op.collectCandidates(AutoGeo.getCountry(this), tidBox[0]));
            } catch (Exception e) {
                final String m = e.getMessage() != null ? e.getMessage() : "Fehler";
                ui.post(() -> Toast.makeText(this, "Opal: " + m, Toast.LENGTH_LONG).show());
                return;
            }
            if (cands.isEmpty()) {
                ui.post(() -> Toast.makeText(this,
                        "Opal: keine OVPN-Exits gefunden", Toast.LENGTH_LONG).show());
                return;
            }
            ui.post(() -> {
                final int tid = tidBox[0];
                final int vg = viaBox[0], vc = viaBox[1];
                String[] names = new String[cands.size()];
                for (int i = 0; i < cands.size(); i++) {
                    OpalManager.ExitCandidate cc = cands.get(i);
                    boolean active = cc.groupId == vg && cc.clientId == vc;
                    names[i] = (active ? "● " : "") + cc.label()
                            + (active ? " (aktiv)" : "");
                }
                new AlertDialog.Builder(this)
                        .setTitle("Opal: Exit waehlen")
                        .setItems(names, (d, w) -> applyOpalCandidate(op, cands.get(w)))
                        .setNeutralButton("Tunnel aus", (d, w) -> opalTunnelOff(op, tid))
                        .setNegativeButton("Abbrechen", null)
                        .show();
            });
        }, "opal-pick").start();
    }

    /** Gewaehlten Opal-Exit setzen + Tunnel toggeln + Status pruefen. */
    private void applyOpalCandidate(final OpalManager op, final OpalManager.ExitCandidate c) {
        Toast.makeText(this, "Opal: verbinde " + c.name + " ...", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            boolean ok = false;
            try {
                op.setTunnelViaOpenVpn(c.tunnelId, c.groupId, c.clientId);
                op.setTunnelEnabled(c.tunnelId, false);
                Thread.sleep(2500);
                op.setTunnelEnabled(c.tunnelId, true);
                long deadline = System.currentTimeMillis() + 35000;
                while (System.currentTimeMillis() < deadline) {
                    JSONArray st = op.vpnStatus();
                    for (int i = 0; i < st.length(); i++) {
                        JSONObject t = st.optJSONObject(i);
                        if (t != null && t.optInt("tunnel_id", -1) == c.tunnelId
                                && t.optInt("status", 0) == 1) { ok = true; break; }
                    }
                    if (ok) break;
                    Thread.sleep(1500);
                }
            } catch (Exception e) { /* ok bleibt false */ }
            final boolean up = ok;
            ui.post(() -> Toast.makeText(this,
                    up ? "Opal verbunden: " + c.name : "Opal: " + c.name + " fehlgeschlagen",
                    Toast.LENGTH_LONG).show());
            op.restoreTunnel();
        }, "opal-apply").start();
    }

    private void opalTunnelOff(final OpalManager op, final int tid) {
        new Thread(() -> {
            try { op.setTunnelEnabled(tid, false); } catch (Exception ignored) {}
            op.restoreTunnel();
            ui.post(() -> Toast.makeText(this, "Opal-Tunnel aus",
                    Toast.LENGTH_SHORT).show());
        }, "opal-off").start();
    }

    /** Land fuer Auto-Proxy/-VPN waehlen. */
    private void pickAutoCountry() {
        String[] keys = AutoGeo.countryKeys();
        String[] labels = AutoGeo.countryLabels();
        int sel = 0;
        for (int i = 0; i < keys.length; i++)
            if (keys[i].equals(AutoGeo.getCountry(this))) sel = i;
        new AlertDialog.Builder(this)
                .setTitle("Auto-Land (bevorzugt)")
                .setSingleChoiceItems(labels, sel, (d, which) -> {
                    d.dismiss();
                    AutoGeo.setCountry(this, keys[which]);
                    Toast.makeText(this, "Auto-Land: " + labels[which], Toast.LENGTH_SHORT).show();
                    showSettings();
                })
                .setNegativeButton("Abbrechen", null)
                .show();
    }

    /** Externen Player waehlen (wie bei IPTV Smarters) + Download-Angebot. */
    private void pickExternalPlayer() {
        Intent probe = new Intent(Intent.ACTION_VIEW).setType("video/*");
        List<android.content.pm.ResolveInfo> apps = getPackageManager().queryIntentActivities(probe, 0);
        List<String> names = new ArrayList<>();
        List<String> pkgs = new ArrayList<>();
        names.add("Automatisch (System-Auswahl)");
        pkgs.add("");
        for (android.content.pm.ResolveInfo ri : apps) {
            String label = ri.loadLabel(getPackageManager()).toString();
            String pkg = ri.activityInfo.packageName;
            if (pkgs.contains(pkg)) continue;
            names.add(label);
            pkgs.add(pkg);
        }
        String cur = getSharedPreferences(PREFS, MODE_PRIVATE).getString("pref_player", "");
        int sel = pkgs.indexOf(cur);

        // Installierte Apps sofort zeigen, Download-Katalog kommt async dazu
        showPlayerDialog(names, pkgs, null, sel);
        AppCatalog.loadAll((players, vpn) -> runOnUiThread(() -> {
            // Dialog neu aufbauen mit Download-Eintraegen
            List<String> n2 = new ArrayList<>(names);
            List<String> p2 = new ArrayList<>(pkgs);
            n2.add("── LADEN ──");
            p2.add(null);
            List<AppCatalog.Entry> dl = new ArrayList<>();
            for (AppCatalog.Entry en : players) {
                n2.add("⬇ " + en.name + "  [" + en.source + "]");
                p2.add("dl:" + dl.size());
                dl.add(en);
            }
            showPlayerDialog(n2, p2, dl, sel);
        }));
    }

    private void showPlayerDialog(List<String> names, List<String> pkgs,
                                  List<AppCatalog.Entry> dl, int sel) {
        new AlertDialog.Builder(this)
                .setTitle("Externer Player")
                .setSingleChoiceItems(names.toArray(new String[0]), Math.max(0, sel), (d, which) -> {
                    String p = pkgs.get(which);
                    if (p == null) return; // Trennlinie
                    if (p.startsWith("dl:")) {
                        downloadAndInstall(dl.get(Integer.parseInt(p.substring(3))));
                    } else {
                        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                                .putString("pref_player", p).apply();
                        Toast.makeText(this, "Player: " + names.get(which), Toast.LENGTH_SHORT).show();
                    }
                    d.dismiss();
                })
                .setNegativeButton("Abbrechen", null)
                .show();
    }

    /** APK herunterladen und Installations-Dialog oeffnen. */
    private void downloadAndInstall(final AppCatalog.Entry en) {
        final android.app.AlertDialog.Builder b = new AlertDialog.Builder(this);
        final android.widget.ProgressBar pb = new android.widget.ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        pb.setMax(100);
        final TextView tv = new TextView(this);
        tv.setText("Lade " + en.name + " ...");
        tv.setTextColor(Color.WHITE);
        tv.setPadding(40, 20, 40, 10);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(tv);
        box.addView(pb);
        final AlertDialog dlg = b.setView(box).setCancelable(false).create();
        dlg.show();

        final File dir = new File(getFilesDir(), "apks");
        AppCatalog.download(en, dir, (done, total) -> runOnUiThread(() -> {
            if (total > 0) pb.setProgress((int) (done * 100 / total));
            tv.setText("Lade " + en.name + " ... " + (done / 1048576) + " MB"
                    + (total > 0 ? " / " + (total / 1048576) : ""));
        }), () -> {
            dlg.dismiss();
            // Neueste APK im Ordner finden (Name = bereinigt)
            String fname = en.name.replaceAll("[^A-Za-z0-9._-]", "_") + ".apk";
            File apk = new File(dir, fname);
            if (apk.exists()) installApk(apk);
            else Toast.makeText(this, "Download unvollstaendig", Toast.LENGTH_LONG).show();
        }, msg -> runOnUiThread(() -> {
            dlg.dismiss();
            Toast.makeText(this, "Download fehlgeschlagen: " + msg, Toast.LENGTH_LONG).show();
        }));
    }

    /** Package-Installer-Dialog oeffnen (content:// via ApkProvider). */
    private void installApk(File apk) {
        // Android 8+: "Unbekannte Apps installieren"-Recht noetig
        if (android.os.Build.VERSION.SDK_INT >= 26
                && !getPackageManager().canRequestPackageInstalls()) {
            Intent s = new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    android.net.Uri.parse("package:" + getPackageName()));
            startActivity(s);
            Toast.makeText(this, "BitteInstallation aus dieser App erlauben, dann erneut tippen", Toast.LENGTH_LONG).show();
            return;
        }
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(AppCatalog.apkUri(this, apk), "application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(i);
        } catch (Exception e) {
            Toast.makeText(this, "Installations-Dialog fehlgeschlagen: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /** OpenVPN-Steuerung ueber die Remote-API von "OpenVPN for Android". */
    /** Alle Sites live anpingen (up/down/geo/login) und Status neu lernen. */
    private void checkSiteStatuses() {
        final List<Site> targets = new ArrayList<>();
        // s69site-Wrapper ueberspringen: alle zeigen auf 69search.com,
        // 275 identische Pings waeren reine Last ohne Erkenntnisgewinn
        for (Site s : all) if (s.id != null && !s.id.startsWith("favsite|")
                && !s.url.contains("s69site=")) targets.add(s);
        if (targets.isEmpty()) { Toast.makeText(this, "Keine Sites", Toast.LENGTH_SHORT).show(); return; }
        Toast.makeText(this, "Pruefe " + targets.size() + " Sites ...", Toast.LENGTH_SHORT).show();
        SiteStatusCheck.run(this, targets, new SiteStatusCheck.Callback() {
            @Override public void onProgress(int done, int total) {
                ui.post(() -> {
                    if (statusView != null)
                        statusView.setText("Site-Check: " + done + "/" + total);
                });
            }
            @Override public void onDone(int checked, int ok, int geo, int down, int login, int leer) {
                ui.post(() -> {
                    if (statusView != null) refreshStatus();
                    Toast.makeText(MainActivity.this,
                            "Check fertig: " + checked + " Sites - ok:" + ok
                                    + " geo:" + geo + " down:" + down
                                    + " login:" + login + " leer:" + leer,
                            Toast.LENGTH_LONG).show();
                    applyFilter(lastQuery);
                });
            }
        });
    }

    private void ovpnMenu() {
        if (ovpn == null) {
            ovpn = new OvpnManager(this, new OvpnManager.Listener() {
                @Override public void onState(String state, String message) {
                    refreshStatus();
                }
                @Override public void onProfiles(List<de.blinkt.openvpn.api.APIVpnProfile> profiles) {
                    showOvpnProfiles();
                }
                @Override public void onError(String msg) {
                    Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show();
                }
            });
        }
        if (!ovpn.isInstalled()) {
            // OpenVPN-App fehlt -> Download-Angebot (kuriert + Katalog)
            AppCatalog.loadAll((players, vpnApps) -> runOnUiThread(() -> {
                List<String> names = new ArrayList<>();
                for (AppCatalog.Entry en : vpnApps) names.add("⬇ " + en.name + "  [" + en.source + "]");
                names.add("Abbrechen");
                new AlertDialog.Builder(this)
                        .setTitle("OpenVPN for Android fehlt - laden?")
                        .setMessage("Geo-Block-Umschaltung braucht einen OpenVPN-Client.\nEmpfehlung: OpenVPN for Android (F-Droid).")
                        .setItems(names.toArray(new String[0]), (d, which) -> {
                            if (which < vpnApps.size()) downloadAndInstall(vpnApps.get(which));
                        })
                        .show();
            }));
            return;
        }
        ovpn.bind();
        // Falls schon verbunden + Profile da: direkt Auswahl zeigen
        if (ovpn.isPermitted() && !ovpn.getProfiles().isEmpty()) showOvpnProfiles();
        else Toast.makeText(this, "Verbinde mit OpenVPN-App ...", Toast.LENGTH_SHORT).show();
    }

    private void showOvpnProfiles() {
        List<de.blinkt.openvpn.api.APIVpnProfile> ps = ovpn.getProfiles();
        List<String> names = new ArrayList<>();
        for (de.blinkt.openvpn.api.APIVpnProfile p : ps) names.add(p.mName);
        names.add("Trennen");
        names.add("VPN-Tipp: kostenlose TCP-VPNs");
        names.add("Abbrechen");
        new AlertDialog.Builder(this)
                .setTitle("OpenVPN - " + ovpn.getState()
                        + (ovpn.getMessage().isEmpty() ? "" : " (" + ovpn.getMessage() + ")"))
                .setItems(names.toArray(new String[0]), (d, which) -> {
                    if (which < ps.size()) {
                        ovpnStartProfile(ps.get(which).mUUID, ps.get(which).mName);
                    } else if (which == ps.size()) {
                        ovpn.disconnect();
                    } else if (which == ps.size() + 1) {
                        infoVpn();
                    }
                })
                .show();
    }

    /** Profil starten - vorher Android-VPN-Freigabe sicherstellen. */
    private void ovpnStartProfile(String uuid, String name) {
        Intent prep = ovpn.vpnPermissionIntent();
        if (prep != null) {
            ovpnPendingUuid = uuid;
            Toast.makeText(this, "Android fragt gleich die VPN-Freigabe - bitte OK", Toast.LENGTH_LONG).show();
            try {
                startActivityForResult(prep, REQ_OVPN);
            } catch (Exception e) {
                ovpnPendingUuid = null;
                Toast.makeText(this, "VPN-Freigabe fehlgeschlagen: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        } else {
            ovpn.startProfile(uuid);
            Toast.makeText(this, "Verbinde: " + name, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onDestroy() {
        if (ovpn != null) ovpn.unbind();
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        vpnRunning = isVpnRunning();
        if (adapter != null) applyFilter(lastQuery); // Favoriten-Liste frisch halten
        if (ovpn != null) ovpn.onPermissionResult(); // ConfirmDialog-Rueckkehr abfangen
    }

    private boolean isVpnRunning() {
        // Heuristik: Service ist startssticky; Icon-Status reicht fuer MVP
        return vpnRunning;
    }

    /** TV: BACK im Suchfeld = Text loeschen + Fokus zur Liste,
     *  sonst bleibt die gefilterte Ein-Eintrag-Liste eine Sackgasse. */
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK
                && event.getAction() == KeyEvent.ACTION_DOWN
                && searchField != null) {
            if (searchField.getText().length() > 0) {
                searchField.setText("");
                list.requestFocus();
                return true;
            }
            if (searchField.isFocused()) {
                list.requestFocus();
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent ev) {
        if (TvCursor.handleKey(this, ev)) return true;
        return super.dispatchKeyEvent(ev);
    }
}
