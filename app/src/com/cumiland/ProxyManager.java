package com.cumiland;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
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
        public String user;   // null = ohne Auth
        public String pass;
        public String country; // ISO-Code des Exit-IP (z.B. "DE"), "" = unbekannt
        public boolean manual; // User-eigener Proxy - wird nie aus der Liste geworfen
        public int fails;
        public long ms;

        public String key() { return type + "://" + host + ":" + port; }
        public String label() {
            String c = (country != null && !country.isEmpty()) ? " [" + country + "]" : "";
            return type + " " + host + ":" + port + c;
        }
    }

    private static final long CACHE_TTL_MS = 30 * 60 * 1000L;
    private static final String CACHE_FILE = "proxies.json";
    private static final String ACTIVE_FILE = "active_proxy.json";
    private static final String PREFS = "cumiland";
    private static final String CUSTOM_KEY = "custom_proxies";
    private static final String HOSTMAP_KEY = "host_country_map";
    private static final String TEST_HOST = "www.gstatic.com";
    private static final int TEST_PORT = 80;
    private static final String GEO_HOST = "ip-api.com";

    // Age-Gate: viele Sites liefern eine 18+-Zwischenseite; per Cookie
    // (CookieManager, global) + Accept-Link durchklickbar machen.
    private static final java.util.regex.Pattern AGE_GATE = java.util.regex.Pattern.compile(
            "(?i)(i'?m 18|i am 18|over 18|verify your age|confirm your age|are you 18" +
            "|age verification|adult content only|adults only|volljährig|altersprüfung" +
            "|18 oder älter|enter if you are)");
    private static final java.util.regex.Pattern AGE_ACCEPT = java.util.regex.Pattern.compile(
            "(?i)(enter|verify|confirm|agree|yes|over.?18|i'?m 18|adult|continue|access|" +
            "bereuen|zustimmen|weiter|ja|einverstanden)");

    static {
        // Cookies fuer ALLE HttpURLConnections (direkter Pfad) merken -
        // noetig damit Age-Gate/Session-Cookies ueberleben.
        try { java.net.CookieHandler.setDefault(new java.net.CookieManager()); }
        catch (Exception ignored) {}
    }

    private static ProxyManager sInstance;
    private final Context ctx;
    private final ExecutorService pool = Executors.newFixedThreadPool(24);
    private final Handler ui = new Handler(Looper.getMainLooper());

    private volatile List<Proxy> working = new ArrayList<>();
    private volatile List<Proxy> manual = new ArrayList<>();
    private volatile Proxy active;
    private volatile boolean testing;
    private volatile boolean vpnActive;
    private volatile String status = "noch nicht geladen";
    private long fetchedAt;
    private JSONObject hostMap;

    /** Erlaubt dem VPN-Service, Test-Sockets an den Tunnel vorbei zu routen. */
    public interface Protector {
        boolean protect(Socket s);
    }
    private volatile Protector protector = s -> false;

    private ProxyManager(Context c) {
        ctx = c.getApplicationContext();
        loadCustom();
        loadCache();
        loadHostMap();
    }

    public static synchronized ProxyManager get(Context c) {
        if (sInstance == null) sInstance = new ProxyManager(c);
        return sInstance;
    }

    public void setProtector(Protector p) { protector = p; }
    public void setVpnActive(boolean v) { vpnActive = v; }
    public boolean isTunnelUsed() { return vpnActive && ProxyVpnService.relayPort > 0; }

    // ---------- oeffentliche API ----------

    public Proxy getActive() { return active; }

    public String getStatus() {
        if (testing) return "teste Proxies ...";
        if (active != null) return "aktiv: " + active.label() + " (" + working.size() + " bereit)";
        return status;
    }

    public List<Proxy> getWorking() { return new ArrayList<>(working); }
    public List<Proxy> getManual() { return new ArrayList<>(manual); }

    /** Kandidaten-Pool: eigene Proxies haben Vorrang, sonst Free-Pool. */
    private List<Proxy> pickPool() {
        List<Proxy> m = manual;
        if (m != null && !m.isEmpty()) return new ArrayList<>(m);
        return new ArrayList<>(working);
    }

    /** Cache auffrischen falls noetig; nicht blockierend.
        Bei aktivem VPN wird NICHT gefetcht/getestet - App-Sockets
        laufen sonst durch den eigenen Tunnel (Proxy-Tests waeren
        unsinning und die Listen-Fetches selbst brauchen den Proxy). */
    public void ensureLoaded() {
        if (vpnActive) {
            if (active == null) pickActive();
            return;
        }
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
            // eigene Proxies sind trusted - immer vorne, nie durch Churn entfernt
            List<Proxy> merged = new ArrayList<>(manual);
            Set<String> seenKeys = new LinkedHashSet<>();
            for (Proxy p : manual) seenKeys.add(p.key());
            for (Proxy p : ok) if (seenKeys.add(p.key())) merged.add(p);
            working = merged;
            fetchedAt = System.currentTimeMillis();
            saveCache();
            detectCountries(merged);
            if (!merged.isEmpty()) pickActive();
            testing = false;
            status = merged.isEmpty() ? "keine funktionierenden Proxies gefunden" : "";
        }, "proxy-fetch").start();
    }

    /** Manueller/proaktiver Wechsel: naechster zufaelliger funktionierender Proxy. */
    public synchronized void rotate() {
        List<Proxy> pool = pickPool();
        pool.remove(active);
        if (!pool.isEmpty()) {
            active = pool.get(new Random().nextInt(pool.size()));
            saveActive();
        }
    }

    /** Geo-Block-Rotation: bevorzugt Proxies mit passendem Exit-Land. */
    public synchronized void rotateForRegion(String cc) {
        List<Proxy> pool = pickPool();
        if (cc != null && !cc.isEmpty()) {
            List<Proxy> match = new ArrayList<>();
            for (Proxy p : pool)
                if (cc.equalsIgnoreCase(p.country)) match.add(p);
            if (!match.isEmpty()) pool = match;
        }
        pool.remove(active);
        if (!pool.isEmpty()) {
            active = pool.get(new Random().nextInt(pool.size()));
            saveActive();
        }
    }

    /** Konkreten Proxy (aus Liste oder Custom-Eingabe) als aktiv setzen. */
    public synchronized void setActive(Proxy p) {
        if (p == null) return;
        active = p;
        saveActive();
    }

    /** Vom Relay aufgerufen: Verbindung ueber diesen Proxy ist fehlgeschlagen. */
    public synchronized void reportFailure(Proxy p) {
        if (p != null) p.fails++;
        if (p != null && p.fails >= 3 && !p.manual) working.remove(p);
        if (active == p) {
            List<Proxy> pool = pickPool();
            pool.remove(p);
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

    // ---------- Eigene Proxies (manuell, mit Auth) ----------

    /** Rohe Eingabe zeilenweise: socks5://[user:pass@]host:port oder host:port[:user:pass] */
    public void setCustomProxiesText(String text) {
        List<Proxy> list = new ArrayList<>();
        if (text != null) {
            for (String line : text.split("\\R")) {
                Proxy p = parseProxyLine(line);
                if (p != null) list.add(p);
            }
        }
        manual = list;
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(CUSTOM_KEY, text == null ? "" : text).apply();
        } catch (Exception ignored) {}
        // in working einfuegen (vorne), alte manuelle entfernen
        List<Proxy> merged = new ArrayList<>(list);
        Set<String> keys = new LinkedHashSet<>();
        for (Proxy p : list) keys.add(p.key());
        for (Proxy p : working) if (!p.manual && keys.add(p.key())) merged.add(p);
        working = merged;
        if (active == null || !containsProxy(merged, active)) pickActive();
    }

    private boolean containsProxy(List<Proxy> list, Proxy p) {
        for (Proxy q : list) if (q.key().equals(p.key())) return true;
        return false;
    }

    public String getCustomProxiesText() {
        try {
            return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(CUSTOM_KEY, "");
        } catch (Exception e) { return ""; }
    }

    private void loadCustom() {
        try {
            String text = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(CUSTOM_KEY, "");
            if (text == null || text.isEmpty()) return;
            List<Proxy> list = new ArrayList<>();
            for (String line : text.split("\\R")) {
                Proxy p = parseProxyLine(line);
                if (p != null) list.add(p);
            }
            manual = list;
        } catch (Exception ignored) {}
    }

    /** Format: [socks5://|http://][user:pass@]host:port  oder  host:port:user:pass */
    private Proxy parseProxyLine(String raw) {
        String line = raw == null ? "" : raw.trim();
        if (line.isEmpty() || line.startsWith("#")) return null;
        String type = "http";
        int si = line.indexOf("://");
        if (si > 0) {
            String sch = line.substring(0, si).toLowerCase();
            if (sch.equals("socks5") || sch.equals("socks5h")) type = "socks5";
            else if (sch.equals("http") || sch.equals("https")) type = "http";
            line = line.substring(si + 3);
        }
        while (line.startsWith("/")) line = line.substring(1);
        String user = null, pass = null;
        int at = line.lastIndexOf('@');
        if (at >= 0) {
            String auth = line.substring(0, at);
            line = line.substring(at + 1);
            int c = auth.indexOf(':');
            if (c >= 0) { user = auth.substring(0, c); pass = auth.substring(c + 1); }
            else user = auth;
        }
        String[] parts = line.split(":");
        String host; int port;
        if (parts.length >= 4 && user == null) {
            // host:port:user:pass
            host = parts[0]; port = parsePort(parts[1]);
            user = parts[2]; pass = parts[3];
        } else if (parts.length >= 2) {
            host = parts[0]; port = parsePort(parts[1]);
        } else return null;
        if (host == null || !host.matches("[0-9a-zA-Z.\\-]+") || port <= 0 || port > 65535) return null;
        Proxy p = new Proxy();
        p.type = type; p.host = host; p.port = port;
        p.user = user; p.pass = pass; p.manual = true;
        return p;
    }

    private int parsePort(String s) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return -1; }
    }

    // ---------- Geo: Exit-Laender + Host-Lernen ----------

    /** Exit-Land je Proxy ermitteln (ip-api.com durch den Proxy), cache-freundlich. */
    private void detectCountries(List<Proxy> proxies) {
        new Thread(() -> {
            boolean changed = false;
            for (Proxy p : proxies) {
                if (p.country != null && !p.country.isEmpty()) continue;
                String cc = lookupCountry(p);
                if (cc != null) { p.country = cc; changed = true; }
                try { Thread.sleep(150); } catch (InterruptedException ignored) {}
            }
            if (changed) saveCache();
        }, "geo-detect").start();
    }

    /** CONNECT zu ip-api.com:80, GET /json -> countryCode. null bei Fehler. */
    private String lookupCountry(Proxy p) {
        Socket s = null;
        try {
            s = new Socket();
            protector.protect(s);
            s.connect(new InetSocketAddress(p.host, p.port), 6000);
            s.setSoTimeout(10000);
            s.setTcpNoDelay(true);
            if (!handshake(s, p, GEO_HOST, 80)) { s.close(); return null; }
            String get = "GET /json/?fields=status,countryCode,query HTTP/1.1\r\nHost: " + GEO_HOST +
                    "\r\nConnection: close\r\nUser-Agent: Cumiland/0.1\r\n\r\n";
            s.getOutputStream().write(get.getBytes("US-ASCII"));
            s.getOutputStream().flush();
            // Header ueberspringen
            String line;
            while ((line = readLine(s)) != null) {
                if (line.isEmpty()) break;
            }
            StringBuilder body = new StringBuilder();
            byte[] buf = new byte[4096];
            int n;
            InputStream in = s.getInputStream();
            long deadline = System.currentTimeMillis() + 8000;
            while ((n = in.read(buf)) != -1 && System.currentTimeMillis() < deadline) {
                body.append(new String(buf, 0, n, "UTF-8"));
                if (body.length() > 8192) break;
            }
            s.close();
            String j = body.toString();
            int i = j.indexOf("\"countryCode\":\"");
            if (i < 0) return null;
            int j2 = j.indexOf('"', i + 16);
            if (j2 < 0) return null;
            String cc = j.substring(i + 16, j2);
            return cc.length() == 2 ? cc.toUpperCase() : null;
        } catch (Exception e) {
            try { if (s != null) s.close(); } catch (Exception ignored) {}
            return null;
        }
    }

    /** SOCKS5/HTTP-Handshake inkl. Auth - vom Geo-Lookup benutzt. */
    private boolean handshake(Socket s, Proxy p, String host, int port) throws Exception {
        if ("socks5".equals(p.type)) {
            if (p.user != null) {
                s.getOutputStream().write(new byte[]{5, 2, 0, 2}); // no-auth + user/pass
            } else {
                s.getOutputStream().write(new byte[]{5, 1, 0});
            }
            s.getOutputStream().flush();
            int[] resp = readN(s, 2);
            if (resp == null || resp[0] != 5) return false;
            if (resp[1] == 2) {
                byte[] u = p.user.getBytes("UTF-8"), pw = (p.pass == null ? "" : p.pass).getBytes("UTF-8");
                byte[] auth = new byte[3 + u.length + pw.length];
                auth[0] = 1; auth[1] = (byte) u.length;
                System.arraycopy(u, 0, auth, 2, u.length);
                auth[2 + u.length] = (byte) pw.length;
                System.arraycopy(pw, 0, auth, 3 + u.length, pw.length);
                s.getOutputStream().write(auth);
                s.getOutputStream().flush();
                int[] ar = readN(s, 2);
                if (ar == null || ar[0] != 1 || ar[1] != 0) return false;
            } else if (resp[1] != 0) return false;
            byte[] hb = host.getBytes("US-ASCII");
            byte[] req = new byte[4 + 1 + hb.length + 2];
            req[0] = 5; req[1] = 1; req[2] = 0; req[3] = 3;
            req[4] = (byte) hb.length;
            System.arraycopy(hb, 0, req, 5, hb.length);
            req[5 + hb.length] = (byte) (port >> 8);
            req[6 + hb.length] = (byte) (port & 0xFF);
            s.getOutputStream().write(req);
            s.getOutputStream().flush();
            int[] head = readN(s, 4);
            return head != null && head[1] == 0;
        } else {
            StringBuilder cmd = new StringBuilder("CONNECT " + host + ":" + port + " HTTP/1.1\r\nHost: " + host + ":" + port + "\r\n");
            if (p.user != null) {
                String cred = Base64.encodeToString((p.user + ":" + (p.pass == null ? "" : p.pass)).getBytes("UTF-8"), Base64.NO_WRAP);
                cmd.append("Proxy-Authorization: Basic ").append(cred).append("\r\n");
            }
            cmd.append("\r\n");
            s.getOutputStream().write(cmd.toString().getBytes("US-ASCII"));
            s.getOutputStream().flush();
            String status = readStatusLine(s);
            return status != null && status.contains(" 200");
        }
    }

    /** Lernt: welche Exit-Region funktionierte zuletzt fuer welchen Host. */
    public synchronized void noteHostCountry(String host, String cc) {
        if (host == null || cc == null || cc.isEmpty()) return;
        try {
            if (hostMap == null) hostMap = new JSONObject();
            host = host.replaceFirst("^www\\.", "");
            hostMap.put(host, cc.toUpperCase());
            // grob begrenzen
            if (hostMap.length() > 300) hostMap = new JSONObject();
            saveHostMap();
        } catch (Exception ignored) {}
    }

    public synchronized String getHostCountry(String host) {
        try {
            if (hostMap == null) loadHostMap();
            if (hostMap == null || host == null) return null;
            return hostMap.optString(host.replaceFirst("^www\\.", ""), null);
        } catch (Exception e) { return null; }
    }

    private void saveHostMap() {
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(HOSTMAP_KEY, hostMap == null ? "" : hostMap.toString()).apply();
        } catch (Exception ignored) {}
    }

    private void loadHostMap() {
        try {
            String s = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(HOSTMAP_KEY, "");
            if (s != null && !s.isEmpty()) hostMap = new JSONObject(s);
            else hostMap = new JSONObject();
        } catch (Exception e) { hostMap = new JSONObject(); }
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

    // ---------- Oeffentlicher Fetch (Scraper) ----------

    /**
     * Holt eine HTTP-Ressource als String. Bei aktivem VPN-Tunnel laeuft
     * der Fetch ueber den lokalen SOCKS5-Relay (127.0.0.1) - also durch
     * den gewaehlten Remote-Proxy. Sonst direkt.
     */
    public String fetchText(String urlStr) throws Exception {
        String html = fetchTextInner(urlStr);
        // Age-Gate? Accept-Link suchen, durchklicken, Seite erneut laden
        if (html != null && AGE_GATE.matcher(html).find()) {
            String accept = findAgeAccept(html, urlStr);
            if (accept != null) {
                try { fetchTextOnce(accept); } catch (Exception ignored) {}
                String retry = fetchTextInner(urlStr);
                if (retry != null && !AGE_GATE.matcher(retry).find()) return retry;
            }
        }
        return html;
    }

    private String fetchTextInner(String urlStr) throws Exception {
        try {
            return fetchTextOnce(urlStr);
        } catch (Exception e) {
            // www.-Variante versuchen (manche Sites blocken apex,
            // leiten sonst per 301 auf www weiter)
            try {
                URL u = new URL(urlStr);
                if (!u.getHost().startsWith("www.")) {
                    URL v = new URL(u.getProtocol(), "www." + u.getHost(), u.getPort(), u.getFile());
                    return fetchTextOnce(v.toString());
                }
            } catch (Exception ignored) {}
            throw e;
        }
    }

    /** Sucht im Age-Gate-HTML den "Ich bin volljaehrig"-Link. */
    private String findAgeAccept(String html, String pageUrl) {
        // Anker-Elemente: href + sichtbarer Text zusammen pruefen
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "<a\\b[^>]*?href\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>(.*?)</a>",
                java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.DOTALL)
                .matcher(html);
        String firstMatch = null;
        while (m.find()) {
            String href = m.group(1);
            String text = m.group(2).replaceAll("<[^>]+>", " ").trim();
            String probe = (href + " " + text);
            if (!AGE_ACCEPT.matcher(probe).find()) continue;
            // Relative URLs gegen die Seiten-URL aufloesen
            try {
                java.net.URL base = new java.net.URL(pageUrl);
                String abs;
                if (href.startsWith("http")) abs = href;
                else if (href.startsWith("//")) abs = base.getProtocol() + ":" + href;
                else if (href.startsWith("/")) abs = base.getProtocol() + "://" + base.getHost() + href;
                else abs = base.getProtocol() + "://" + base.getHost()
                        + (base.getPath().contains("/")
                            ? base.getPath().substring(0, base.getPath().lastIndexOf('/') + 1) : "/")
                        + href;
                // Grobe Qualitaetswahl: explizite Enter/Verify-Links zuerst
                if (firstMatch == null) firstMatch = abs;
                if (java.util.regex.Pattern.compile("(?i)(enter|verify|confirm|i'?m 18|over.?18|agree|yes)")
                        .matcher(probe).find()) return abs;
            } catch (Exception ignored) {}
        }
        return firstMatch;
    }

    private String fetchTextOnce(String urlStr) throws Exception {
        URL u = new URL(urlStr);
        int port = u.getPort() > 0 ? u.getPort() : 80;
        String path = u.getPath();
        if (path == null || path.isEmpty()) path = "/";
        if (u.getQuery() != null) path += "?" + u.getQuery();

        if (vpnActive && ProxyVpnService.relayPort > 0) {
            return fetchViaRelay(u.getHost(), port, path);
        }
        return fetchDirect(u);
    }

    private static final String BROWSER_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    private String fetchDirect(URL u) throws Exception {
        Exception last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            if (attempt > 0) {
                try { Thread.sleep(800); } catch (InterruptedException ignored) {}
            }
            try {
                return fetchDirectOnce(u);
            } catch (Exception e) {
                last = e;
                // nur bei HTTP-Fehlern retryen (CF-Challenges sind oft transient)
                if (e.getMessage() == null || !e.getMessage().startsWith("HTTP ")) break;
            }
        }
        throw last;
    }

    private String fetchDirectOnce(URL u) throws Exception {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) u.openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(20000);
        c.setRequestProperty("User-Agent", BROWSER_UA);
        c.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
        c.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
        c.setRequestProperty("Accept-Encoding", "identity");
        c.setRequestProperty("Connection", "close");
        c.setRequestProperty("Upgrade-Insecure-Requests", "1");
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        if (in == null) { c.disconnect(); throw new Exception("HTTP " + code); }
        String body = readAll(in);
        c.disconnect();
        if (code >= 400) throw new Exception("HTTP " + code);
        return body;
    }

    /** SOCKS5-Client zum lokalen Relay -> Remote-Proxy -> Ziel. */
    private String fetchViaRelay(String host, int port, String path) throws Exception {
        Socket s = new Socket();
        s.connect(new InetSocketAddress("127.0.0.1", ProxyVpnService.relayPort), 5000);
        s.setSoTimeout(25000);
        s.setTcpNoDelay(true);
        java.io.OutputStream out = s.getOutputStream();
        InputStream in = s.getInputStream();
        // greeting no-auth
        out.write(new byte[]{5, 1, 0});
        out.flush();
        int[] g = readN(s, 2);
        if (g == null || g[0] != 5 || g[1] != 0) throw new Exception("relay greeting failed");
        // CONNECT domain
        byte[] hb = host.getBytes("US-ASCII");
        byte[] req = new byte[4 + 1 + hb.length + 2];
        req[0] = 5; req[1] = 1; req[2] = 0; req[3] = 3;
        req[4] = (byte) hb.length;
        System.arraycopy(hb, 0, req, 5, hb.length);
        req[5 + hb.length] = (byte) (port >> 8);
        req[6 + hb.length] = (byte) (port & 0xFF);
        out.write(req);
        out.flush();
        int[] head = readN(s, 4);
        if (head == null || head[1] != 0) throw new Exception("relay connect rep=" + (head != null ? head[1] : -1));
        String get = "GET " + path + " HTTP/1.1\r\nHost: " + host + "\r\n" +
                "User-Agent: " + BROWSER_UA + "\r\n" +
                "Accept: text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8\r\n" +
                "Accept-Language: en-US,en;q=0.9\r\n" +
                "Accept-Encoding: identity\r\nConnection: close\r\n" +
                "Upgrade-Insecure-Requests: 1\r\n\r\n";
        out.write(get.getBytes("US-ASCII"));
        out.flush();
        String raw = readAll(in);
        try { s.close(); } catch (Exception ignored) {}
        return decodeHttp(raw);
    }

    private String decodeHttp(String raw) throws Exception {
        int sep = raw.indexOf("\r\n\r\n");
        if (sep < 0) sep = raw.indexOf("\n\n");
        if (sep < 0) throw new Exception("kein HTTP-Header");
        String head = raw.substring(0, sep);
        String body = raw.substring(sep + (raw.charAt(sep) == '\r' ? 4 : 2));
        String status = head.split("\\R")[0];
        if (!status.contains(" 200") && !status.contains(" 30"))
            throw new Exception("HTTP " + status.trim());
        if (head.toLowerCase().contains("transfer-encoding: chunked")) {
            body = decodeChunked(body);
        }
        return body;
    }

    private String decodeChunked(String body) {
        StringBuilder out = new StringBuilder(body.length());
        int i = 0;
        while (i < body.length()) {
            int eol = body.indexOf("\r\n", i);
            if (eol < 0) eol = body.indexOf("\n", i);
            if (eol < 0) break;
            String sizeLine = body.substring(i, eol).trim();
            int semi = sizeLine.indexOf(';');
            if (semi >= 0) sizeLine = sizeLine.substring(0, semi);
            int size;
            try { size = Integer.parseInt(sizeLine.trim(), 16); }
            catch (Exception ex) { break; }
            if (size <= 0) break;
            int start = eol + (body.charAt(eol) == '\r' ? 2 : 1);
            if (start + size > body.length()) {
                out.append(body.substring(start));
                break;
            }
            out.append(body, start, start + size);
            i = start + size + 2; // chunk + CRLF
        }
        return out.toString();
    }

    private String readAll(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder(1 << 16);
        byte[] buf = new byte[16384];
        int n;
        long deadline = System.currentTimeMillis() + 30000;
        while ((n = in.read(buf)) != -1) {
            sb.append(new String(buf, 0, n, "UTF-8"));
            if (sb.length() > 4_000_000) break;
            if (System.currentTimeMillis() > deadline) break;
        }
        return sb.toString();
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
                if (p.user != null) {
                    s.getOutputStream().write(new byte[]{5, 2, 0, 2}); // no-auth + user/pass
                } else {
                    s.getOutputStream().write(new byte[]{5, 1, 0});
                }
                s.getOutputStream().flush();
                int[] resp = readN(s, 2);
                if (resp == null || resp[0] != 5) return false;
                if (resp[1] == 2) {
                    byte[] u = p.user.getBytes("UTF-8"), pw = (p.pass == null ? "" : p.pass).getBytes("UTF-8");
                    byte[] auth = new byte[3 + u.length + pw.length];
                    auth[0] = 1; auth[1] = (byte) u.length;
                    System.arraycopy(u, 0, auth, 2, u.length);
                    auth[2 + u.length] = (byte) pw.length;
                    System.arraycopy(pw, 0, auth, 3 + u.length, pw.length);
                    s.getOutputStream().write(auth);
                    s.getOutputStream().flush();
                    int[] ar = readN(s, 2);
                    if (ar == null || ar[0] != 1 || ar[1] != 0) return false;
                } else if (resp[1] != 0) return false;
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
                StringBuilder cmd = new StringBuilder("CONNECT " + TEST_HOST + ":" + TEST_PORT + " HTTP/1.1\r\nHost: " +
                        TEST_HOST + ":" + TEST_PORT + "\r\n");
                if (p.user != null) {
                    String cred = Base64.encodeToString((p.user + ":" + (p.pass == null ? "" : p.pass)).getBytes("UTF-8"), Base64.NO_WRAP);
                    cmd.append("Proxy-Authorization: Basic ").append(cred).append("\r\n");
                }
                cmd.append("\r\n");
                s.getOutputStream().write(cmd.toString().getBytes("US-ASCII"));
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
        List<Proxy> pool = pickPool();
        if (pool.isEmpty()) { active = null; return; }
        if (active != null) pool.remove(active);
        active = pool.isEmpty() ? pickPool().get(0)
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
                if (p.manual) continue; // Credentials bleiben in SharedPreferences
                JSONObject po = new JSONObject();
                po.put("t", p.type); po.put("h", p.host); po.put("p", p.port);
                po.put("ms", p.ms); po.put("f", p.fails);
                if (p.country != null && !p.country.isEmpty()) po.put("c", p.country);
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
                    p.country = po.optString("c", "");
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
