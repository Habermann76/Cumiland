package com.cumiland;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/**
 * Katalog Download-bares Apps: kuratierte Direkt-URLs plus die
 * TechDoctorUK- und DocSquiffy-JSON-APIs (gleiche Quellen wie im
 * SysPilot-TV-Setup). Ergebnisse werden 10min gecacht.
 */
public class AppCatalog {

    public static class Entry {
        public String name;
        public String url;
        public String source;   // "VLC" | "TechDoctorUK" | "DocSquiffy" | "F-Droid"
        public String desc;
        public long downloads;
    }

    // ---- Kuratiert (verifizierte Direkt-URLs, armv7-sicher) ----
    private static Entry e(String n, String u, String s, String d) {
        Entry x = new Entry();
        x.name = n; x.url = u; x.source = s; x.desc = d; x.downloads = 0;
        return x;
    }

    private static final List<Entry> CURATED_PLAYERS = new ArrayList<>();
    private static final List<Entry> CURATED_VPN = new ArrayList<>();
    static {
        CURATED_PLAYERS.add(e("VLC for Android (armv7)",
                "https://get.videolan.org/vlc-android/3.7.1/vlc-android-3.7.1-armv7.apk",
                "VideoLAN", "Bewaehrter Open-Source-Player, alle Codecs"));
        CURATED_PLAYERS.add(e("Kodi 21.3 Omega (armv7)",
                "https://mirrors.kodi.tv/releases/android/arm/kodi-21.3-Omega-armeabi-v7a.apk",
                "Kodi", "Vollwertige Medienbibliothek"));
        CURATED_VPN.add(e("OpenVPN for Android",
                "https://f-droid.org/repo/de.blinkt.openvpn_225.apk",
                "F-Droid", "OpenVPN-Client mit OVPN-Profilen (noetig fuer Geo-Block)"));
        CURATED_VPN.add(e("Squiffnet Free VPN",
                "https://dl.docsquiffy.com/apks/uploads/af2a34e6-3209-4f1b-b096-2d451275ca19/Squiffnet_website.apk",
                "DocSquiffy", "Kostenloser VPN-Client"));
    }

    private static final Pattern PLAYER_RE = Pattern.compile(
            "(?i)player|vlc|kodi|exo|mx player|video|stremio|iptv smarter");
    private static final Pattern VPN_RE = Pattern.compile(
            "(?i)openvpn|wireguard|vpn|squiffnet");
    private static final Pattern BAD_PLAYER = Pattern.compile(
            "(?i)iptv|stb emu|tivimate|televizo|remote|launcher|browser|drama");
    private static final Pattern BAD_VPN = Pattern.compile(
            "(?i)proton|nordvpn|expressvpn|surfshark|windscribe|account|login");

    private static final String[] APIS = {
            "https://techdoctoruk.com/api/apps",
            "https://www.docsquiffy.com/api/downloads"
    };

    private static final ExecutorService NET = Executors.newFixedThreadPool(4);
    private static volatile List<Entry> cachedPlayers;
    private static volatile List<Entry> cachedVpn;
    private static volatile long cacheAt;

    public interface Callback { void done(List<Entry> players, List<Entry> vpn); }

    /** Asynchron: kuratiert + Portale, Ergebnis in callback. */
    public static void loadAll(final Callback cb) {
        if (cachedPlayers != null && System.currentTimeMillis() - cacheAt < 10 * 60_000) {
            cb.done(cachedPlayers, cachedVpn);
            return;
        }
        NET.execute(() -> {
            List<Entry> players = new ArrayList<>(CURATED_PLAYERS);
            List<Entry> vpn = new ArrayList<>(CURATED_VPN);
            players.addAll(fetchApi(APIS[0], true));
            players.addAll(fetchApi(APIS[1], true));
            vpn.addAll(fetchApi(APIS[0], false));
            vpn.addAll(fetchApi(APIS[1], false));
            // Dedupe nach URL, Downloads sortieren
            players = dedupeSort(players, true);
            vpn = dedupeSort(vpn, false);
            if (players.size() > 14) players = new ArrayList<>(players.subList(0, 14));
            if (vpn.size() > 10) vpn = new ArrayList<>(vpn.subList(0, 10));
            cachedPlayers = players;
            cachedVpn = vpn;
            cacheAt = System.currentTimeMillis();
            cb.done(players, vpn);
        });
    }

    private static List<Entry> fetchApi(String api, boolean wantPlayer) {
        List<Entry> out = new ArrayList<>();
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(api).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(20000);
            c.setRequestProperty("User-Agent", "Cumiland/0.1");
            if (c.getResponseCode() != 200) { c.disconnect(); return out; }
            StringBuilder sb = new StringBuilder();
            BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            r.close();
            c.disconnect();
            JSONArray arr = new JSONArray(sb.toString());
            boolean isTd = api.contains("techdoctoruk");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                if ("removed".equals(o.optString("status"))) continue;
                String name = isTd ? o.optString("name") : o.optString("title");
                String desc = isTd ? (o.optString("category") + " - " + o.optString("description"))
                                    : (o.optString("category") + " - " + o.optString("fileSize"));
                String url = isTd ? o.optString("url") : o.optString("fileUrl");
                if (url == null || !url.matches("(?i).*\\.apk($|\\?).*")) continue;
                String hay = name + " " + desc + " " + o.optString("category");
                boolean match = wantPlayer
                        ? PLAYER_RE.matcher(hay).find() && !BAD_PLAYER.matcher(name).find()
                        : VPN_RE.matcher(hay).find() && !BAD_VPN.matcher(name).find();
                if (!match) continue;
                Entry en = new Entry();
                en.name = name;
                en.url = url;
                en.source = isTd ? "TechDoctorUK" : "DocSquiffy";
                en.desc = desc.length() > 80 ? desc.substring(0, 80) : desc;
                Object dl = o.opt("downloads");
                if (dl instanceof JSONArray && ((JSONArray) dl).length() > 0)
                    en.downloads = ((JSONArray) dl).optLong(0);
                else if (dl instanceof Number) en.downloads = ((Number) dl).longValue();
                else en.downloads = o.optLong("downloadCount");
                out.add(en);
            }
        } catch (Exception ignored) {}
        return out;
    }

    private static List<Entry> dedupeSort(List<Entry> in, boolean players) {
        Map<String, Entry> map = new LinkedHashMap<>();
        for (Entry en : in) {
            String key = en.url;
            Entry old = map.get(key);
            if (old == null || en.downloads > old.downloads) map.put(key, en);
        }
        List<Entry> out = new ArrayList<>(map.values());
        out.sort((a, b) -> Long.compare(b.downloads, a.downloads));
        return out;
    }

    // ---------- Download ----------

    /** Lädt eine APK nach filesDir/apks/<name>.apk. Fortschritt via cb. */
    public interface Progress { void onProgress(long done, long total); }

    public static void download(final Entry en, final File destDir,
                                final Progress cb, final Runnable done,
                                final java.util.function.Consumer<String> err) {
        NET.execute(() -> {
            try {
                destDir.mkdirs();
                String fname = en.name.replaceAll("[^A-Za-z0-9._-]", "_") + ".apk";
                File out = new File(destDir, fname);
                HttpURLConnection c = (HttpURLConnection) new URL(en.url).openConnection();
                c.setConnectTimeout(15000);
                c.setReadTimeout(60000);
                c.setInstanceFollowRedirects(true);
                c.setRequestProperty("User-Agent", "Cumiland/0.1");
                if (c.getResponseCode() != 200) {
                    err.accept("HTTP " + c.getResponseCode());
                    c.disconnect();
                    return;
                }
                long total = c.getContentLengthLong();
                InputStream in = c.getInputStream();
                FileOutputStream fos = new FileOutputStream(out);
                byte[] buf = new byte[65536];
                long doneBytes = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    fos.write(buf, 0, n);
                    doneBytes += n;
                    final long d = doneBytes, t = total;
                    cb.onProgress(d, t);
                }
                fos.close();
                in.close();
                c.disconnect();
                done.run();
            } catch (Exception ex) {
                err.accept(ex.getMessage());
            }
        });
    }

    /** content://-URI fuer eine APK-Datei (ApkProvider). */
    public static android.net.Uri apkUri(android.content.Context ctx, File f) {
        return android.net.Uri.parse("content://com.cumiland.apks/apks/" + f.getName());
    }
}
