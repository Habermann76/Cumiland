package com.cumiland;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Proxy-Pool fuer die App: laedt Free-Proxy-Listen (socks5+http),
 * testet sie parallel gegen einen schnellen Reachability-Check und
 * haelt die funktionierenden in filesDir/proxies.json.
 * Rotation: neuer "aktiver" Proxy bei Fehlern oder manuell.
 */
public class ProxyManager {

    public static class Proxy {
        public String type;   // "socks5" | "http"
        public String host;
        public int port;
        public int fails;
        public long ms;

        public String key() { return type + "://" + host + ":" + port; }
        public String label() { return type + " " + host + ":" + port; }
    }

    private static final long CACHE_TTL_MS = 30 * 60 * 1000L;
    private static final String CACHE_FILE = "proxies.json";
    private static final String ACTIVE_FILE = "active_proxy.json";
    private static final String TEST_HOST = "www.gstatic.com";
    private static final int TEST_PORT = 80;

    private static ProxyManager sInstance;
    private final Context ctx;
    private final ExecutorService pool = Executors.newFixedThreadPool(24);
    private final Handler ui = new Handler(Looper.getMainLooper());

    private volatile List<Proxy> working = new ArrayList<>();
    private volatile Proxy active;
    private volatile boolean testing;
    private volatile boolean vpnActive;
    private volatile String status = "noch nicht geladen";
    private long fetchedAt;

    /** Erlaubt dem VPN-Service, Test-Sockets an den Tunnel vorbei zu routen. */
    public interface Protector {
        boolean protect(Socket s);
    }
    private volatile Protector protector = s -> false;

    private ProxyManager(Context c) {
        ctx = c.getApplicationContext();
        loadCache();
    }

    public static synchronized ProxyManager get(Context c) {
        if (sInstance == null) sInstance = new ProxyManager(c);
        return sInstance;
    }

    public void setProtector(Protector p) { protector = p; }
    public void setVpnActive(boolean v) { vpnActive = v; }

    // ---------- oeffentliche API ----------

    public Proxy getActive() { return active; }

    public String getStatus() {
        if (testing) return "teste Proxies ...";
        if (active != null) return "aktiv: " + active.label() + " (" + working.size() + " bereit)";
        return status;
    }

    public List<Proxy> getWorking() { return new ArrayList<>(working); }

    /** Cache auffrischen falls noetig; nicht blockierend.
        Bei aktivem VPN wird NICHT gefetcht/getestet - App-Sockets
        laufen sonst durch den eigenen Tunnel (Proxy-Tests waeren
        unsinning und die Listen-Fetches selbst brauchen den Proxy). */
    public void ensureLoaded() {
        if (vpnActive) return;
        if (working.isEmpty() || System.currentTimeMillis() - fetchedAt > CACHE_TTL_MS) {
            refreshAsync();
        } else if (active == null && !working.isEmpty()) {
            pickActive();
        }
    }

    public void refreshAsync() {
        if (testing) return;
        if (vpnActive) {
            status = "VPN aktiv - Proxy-Cache wird genutzt";
            return;
        }
        testing = true;
        status = "lade Proxy-Listen ...";
        new Thread(() -> {
            List<Proxy> candidates = fetchCandidates();
            status = "teste " + candidates.size() + " Proxies ...";
            List<Proxy> ok = testAll(candidates);
            working = ok;
            fetchedAt = System.currentTimeMillis();
            saveCache();
            if (!ok.isEmpty()) pickActive();
            testing = false;
            status = ok.isEmpty() ? "keine funktionierenden Proxies gefunden" : "";
        }, "proxy-fetch").start();
    }

    /** Manueller/proaktiver Wechsel: naechster zufaelliger funktionierender Proxy. */
    public synchronized void rotate() {
        List<Proxy> pool = new ArrayList<>(working);
        pool.remove(active);
        if (!pool.isEmpty()) {
            active = pool.get(new Random().nextInt(pool.size()));
            saveActive();
        }
    }

    /** Vom Relay aufgerufen: Verbindung ueber diesen Proxy ist fehlgeschlagen. */
    public synchronized void reportFailure(Proxy p) {
        if (p != null) p.fails++;
        if (p != null && p.fails >= 3) working.remove(p);
        if (active == p) {
            List<Proxy> pool = new ArrayList<>(working);
            active = pool.isEmpty() ? null : pool.get(new Random().nextInt(pool.size()));
            saveActive();
        }
    }

    // ---------- Fetch ----------

    private List<Proxy> fetchCandidates() {
        List<Proxy> out = new ArrayList<>();
        // proxyscrape v4 - http + socks5
        out.addAll(fetchProxyscrape("http"));
        out.addAll(fetchProxyscrape("socks5"));
        // geonode
        out.addAll(fetchGeonode("http"));
        out.addAll(fetchGeonode("socks5"));
        // TheSpeedX GitHub-Listen (groß, oft aktuell)
        out.addAll(fetchPlainList("https://raw.githubusercontent.com/TheSpeedX/PROXY-List/master/socks5.txt", "socks5"));
        out.addAll(fetchPlainList("https://raw.githubusercontent.com/TheSpeedX/PROXY-List/master/http.txt", "http"));
        // proxy-list.download API (ip:port Zeilen)
        out.addAll(fetchPlainList("https://www.proxy-list.download/api/v1/get?type=socks5", "socks5"));
        out.addAll(fetchPlainList("https://www.proxy-list.download/api/v1/get?type=http", "http"));
        // Deduplizieren
        java.util.LinkedHashMap<String, Proxy> map = new java.util.LinkedHashMap<>();
        for (Proxy p : out) map.putIfAbsent(p.key(), p);
        List<Proxy> list = new ArrayList<>(map.values());
        Collections.shuffle(list, new Random());
        // Nur eine Stichprobe testen - die Listen sind riesig
        if (list.size() > 500) list = list.subList(0, 500);
        return list;
    }

    private List<Proxy> fetchProxyscrape(String proto) {
        List<Proxy> out = new ArrayList<>();
        String url = "https://api.proxyscrape.com/v4/free-proxy-list/get?request=display_proxies&protocol="
                + proto + "&timeout=3000&ssl=all&country=all&format=json";
        try {
            String body = httpGet(url, 15000);
            JSONObject j = new JSONObject(body);
            JSONArray arr = j.optJSONArray("proxies");
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                String host = o.optString("proxy");
                int port = o.optInt("port", 0);
                if (host.contains(".")) {
                    Proxy p = new Proxy();
                    p.type = proto.equals("socks5") ? "socks5" : "http";
                    p.host = host;
                    p.port = port;
                    out.add(p);
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    private List<Proxy> fetchGeonode(String proto) {
        List<Proxy> out = new ArrayList<>();
        String url = "https://proxylist.geonode.com/api/proxy-list?limit=100&page=1"
                + "&sort_by=lastChecked&sort_type=desc&protocols=" + proto;
        try {
            String body = httpGet(url, 15000);
            JSONObject j = new JSONObject(body);
            JSONArray arr = j.optJSONArray("data");
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                String host = o.optString("ip");
                int port = o.optInt("port", 0);
                JSONArray prots = o.optJSONArray("protocols");
                boolean has = false;
                if (prots != null) {
                    for (int k = 0; k < prots.length(); k++)
                        if (proto.equals(prots.getString(k))) has = true;
                }
                if (has && host.contains(".")) {
                    Proxy p = new Proxy();
                    p.type = proto;
                    p.host = host;
                    p.port = port;
                    out.add(p);
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    /** Plain-Text-Listen im Format "ip:port" (optional mit Protokoll-Praefix). */
    private List<Proxy> fetchPlainList(String url, String type) {
        List<Proxy> out = new ArrayList<>();
        try {
            String body = httpGet(url, 15000);
            for (String line : body.split("\\R")) {
                line = line.trim();
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("^(?:https?|socks[45])?://?([0-9]{1,3}(?:\\.[0-9]{1,3}){3}):(\\d{2,5})")
                        .matcher(line);
                if (m.find()) {
                    Proxy p = new Proxy();
                    p.type = type;
                    p.host = m.group(1);
                    p.port = Integer.parseInt(m.group(2));
                    out.add(p);
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    private String httpGet(String url, int timeoutMs) throws Exception {
        URL u = new URL(url);
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) u.openConnection();
        c.setConnectTimeout(timeoutMs);
        c.setReadTimeout(timeoutMs);
        c.setRequestProperty("User-Agent", "Cumiland/0.1");
        InputStream in = c.getInputStream();
        BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = r.readLine()) != null) sb.append(line);
        r.close();
        c.disconnect();
        return sb.toString();
    }

    // ---------- Test ----------

    private List<Proxy> testAll(List<Proxy> candidates) {
        List<Future<Proxy>> futs = new ArrayList<>();
        for (Proxy p : candidates) {
            futs.add(pool.submit(() -> {
                long t0 = System.currentTimeMillis();
                if (testProxy(p)) {
                    p.ms = System.currentTimeMillis() - t0;
                    return p;
                }
                return null;
            }));
        }
        List<Proxy> ok = new ArrayList<>();
        for (Future<Proxy> f : futs) {
            try {
                Proxy p = f.get(20, TimeUnit.SECONDS);
                if (p != null) ok.add(p);
            } catch (Exception ignored) {}
        }
        ok.sort(Comparator.comparingLong(p -> p.ms));
        // nur die besten 40 behalten - Rotation braucht Reserve
        if (ok.size() > 40) ok = new ArrayList<>(ok.subList(0, 40));
        return ok;
    }

    /** CONNECT-Test durch den Proxy auf gstatic:80 - misst echte Tunnel-Tauglichkeit. */
    private boolean testProxy(Proxy p) {
        Socket s = null;
        try {
            s = new Socket();
            protector.protect(s);
            s.connect(new InetSocketAddress(p.host, p.port), 5000);
            s.setSoTimeout(6000);
            if ("socks5".equals(p.type)) {
                // greeting: VER5, 1 method, no-auth
                s.getOutputStream().write(new byte[]{5, 1, 0});
                s.getOutputStream().flush();
                int[] resp = readN(s, 2);
                if (resp == null || resp[0] != 5 || resp[1] != 0) return false;
                // CONNECT TEST_HOST:80 (ATYP=domain)
                byte[] hb = TEST_HOST.getBytes("US-ASCII");
                byte[] req = new byte[4 + 1 + hb.length + 2];
                req[0] = 5; req[1] = 1; req[2] = 0; req[3] = 3;
                req[4] = (byte) hb.length;
                System.arraycopy(hb, 0, req, 5, hb.length);
                req[5 + hb.length] = 0; req[6 + hb.length] = (byte) TEST_PORT;
                s.getOutputStream().write(req);
                s.getOutputStream().flush();
                // reply: VER REP RSV ATYP ...
                int[] head = readN(s, 4);
                if (head == null || head[1] != 0) return false;
            } else {
                String cmd = "CONNECT " + TEST_HOST + ":" + TEST_PORT + " HTTP/1.1\r\nHost: " +
                        TEST_HOST + ":" + TEST_PORT + "\r\n\r\n";
                s.getOutputStream().write(cmd.getBytes("US-ASCII"));
                s.getOutputStream().flush();
                String status = readStatusLine(s);
                if (status == null || !status.contains(" 200")) return false;
            }
            // kurzer Payload-Test: HTTP GET generieren 204er
            String get = "GET /generate_204 HTTP/1.1\r\nHost: " + TEST_HOST + "\r\nConnection: close\r\n\r\n";
            s.getOutputStream().write(get.getBytes("US-ASCII"));
            s.getOutputStream().flush();
            String line = readLine(s);
            return line != null && line.contains("204");
        } catch (Exception e) {
            return false;
        } finally {
            try { if (s != null) s.close(); } catch (Exception ignored) {}
        }
    }

    private int[] readN(Socket s, int n) throws Exception {
        byte[] b = new byte[n];
        int off = 0;
        while (off < n) {
            int r = s.getInputStream().read(b, off, n - off);
            if (r < 0) return null;
            off += r;
        }
        int[] out = new int[n];
        for (int i = 0; i < n; i++) out[i] = b[i] & 0xFF;
        return out;
    }

    private String readLine(Socket s) throws Exception {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = s.getInputStream().read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') sb.append((char) c);
            if (sb.length() > 4096) break;
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private String readStatusLine(Socket s) throws Exception {
        // Header bis leerer Zeile lesen (CONNECT-Antwort kann Header haben)
        String line;
        String first = null;
        while ((line = readLine(s)) != null) {
            if (first == null) first = line;
            if (line.isEmpty()) break;
        }
        return first;
    }

    // ---------- Persistenz ----------

    private synchronized void pickActive() {
        if (working.isEmpty()) { active = null; return; }
        List<Proxy> pool = new ArrayList<>(working);
        if (active != null) pool.remove(active);
        active = pool.isEmpty() ? working.get(0)
                : pool.get(new Random().nextInt(pool.size()));
        saveActive();
    }

    private void saveActive() {
        try {
            File f = new File(ctx.getFilesDir(), ACTIVE_FILE);
            JSONObject o = new JSONObject();
            if (active != null) {
                o.put("type", active.type);
                o.put("host", active.host);
                o.put("port", active.port);
            }
            FileWriter w = new FileWriter(f);
            w.write(o.toString());
            w.close();
        } catch (Exception ignored) {}
    }

    private void saveCache() {
        try {
            File f = new File(ctx.getFilesDir(), CACHE_FILE);
            JSONObject o = new JSONObject();
            o.put("ts", fetchedAt);
            JSONArray arr = new JSONArray();
            for (Proxy p : working) {
                JSONObject po = new JSONObject();
                po.put("t", p.type); po.put("h", p.host); po.put("p", p.port);
                po.put("ms", p.ms); po.put("f", p.fails);
                arr.put(po);
            }
            o.put("proxies", arr);
            FileWriter w = new FileWriter(f);
            w.write(o.toString());
            w.close();
        } catch (Exception ignored) {}
    }

    private void loadCache() {
        try {
            File f = new File(ctx.getFilesDir(), CACHE_FILE);
            if (!f.exists()) return;
            BufferedReader r = new BufferedReader(new FileReader(f));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            r.close();
            JSONObject o = new JSONObject(sb.toString());
            fetchedAt = o.optLong("ts", 0);
            JSONArray arr = o.optJSONArray("proxies");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject po = arr.getJSONObject(i);
                    Proxy p = new Proxy();
                    p.type = po.optString("t", "http");
                    p.host = po.optString("h");
                    p.port = po.optInt("p", 0);
                    p.ms = po.optLong("ms", 9999);
                    p.fails = po.optInt("f", 0);
                    if (p.host.contains(".")) working.add(p);
                }
            }
            // aktiven Proxy wiederherstellen
            File af = new File(ctx.getFilesDir(), ACTIVE_FILE);
            if (af.exists()) {
                BufferedReader ar = new BufferedReader(new FileReader(af));
                StringBuilder asb = new StringBuilder();
                while ((line = ar.readLine()) != null) asb.append(line);
                ar.close();
                JSONObject ao = new JSONObject(asb.toString());
                String ah = ao.optString("host");
                if (ah != null) {
                    for (Proxy p : working) {
                        if (p.host.equals(ah) && p.port == ao.optInt("port")
                                && p.type.equals(ao.optString("type"))) {
                            active = p;
                            break;
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
    }
}
