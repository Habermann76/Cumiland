package com.cumiland;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * GL.iNet Opal Router (JSON-RPC 2.0 auf /rpc).
 *
 * Login: challenge -> sha256-crypt($5$) -> sha256(user:crypt:nonce) -> sid.
 * Tunnel-Steuerung ueber vpn-client.* (Firmware 4.x, Hyphen-Module!).
 * Passwort liegt nur in SharedPreferences "cumiland"/opal_pass -
 * wird niemals committed.
 */
public class OpalManager {

    private static final String DEF_HOST = "http://192.168.8.1";
    private static final String K_HOST = "opal_host";
    private static final String K_PASS = "opal_pass";
    private static final long SID_TTL = 30000; // sid idle-timeout ~5min, sicherheitshalber 30s

    private final Context ctx;
    private String sid;
    private long sidAt;
    private String lastErr = "";
    private boolean stoppedTunnel;

    public OpalManager(Context c) { ctx = c.getApplicationContext(); }

    /**
     * Der eigene Proxy-VPN-Tunnel kapert den GANZEN Traffic - inklusive
     * zum Router (192.168.8.1). Vor Opal-RPC kurz stoppen und danach
     * per restoreTunnel() wieder hochfahren (nur wenn wir ihn stoppten).
     */
    public void ensureDirect() throws Exception {
        android.util.Log.i("Opal", "ensureDirect: tunnelActive=" + ProxyVpnService.tunnelActive);
        if (!ProxyVpnService.tunnelActive) return;
        stoppedTunnel = true;
        Intent i = new Intent(ctx, ProxyVpnService.class);
        i.setAction(ProxyVpnService.ACTION_STOP);
        ctx.startService(i);
        for (int n = 0; n < 25 && ProxyVpnService.tunnelActive; n++) Thread.sleep(400);
        android.util.Log.i("Opal", "ensureDirect: nach Stopp tunnelActive=" + ProxyVpnService.tunnelActive);
    }

    public void restoreTunnel() {
        if (!stoppedTunnel || ProxyVpnService.tunnelActive) return;
        stoppedTunnel = false;
        Intent i = new Intent(ctx, ProxyVpnService.class);
        i.setAction(ProxyVpnService.ACTION_START);
        if (Build.VERSION.SDK_INT >= 26) {
            try { ctx.startForegroundService(i); } catch (Exception e) { ctx.startService(i); }
        } else ctx.startService(i);
    }

    public static boolean isConfigured(Context c) {
        return !sp(c).getString(K_PASS, "").isEmpty();
    }

    public static void setPassword(Context c, String pw) {
        sp(c).edit().putString(K_PASS, pw == null ? "" : pw).apply();
    }

    public static void setHost(Context c, String host) {
        String h = host == null ? "" : host.trim();
        if (!h.isEmpty() && !h.startsWith("http://") && !h.startsWith("https://"))
            h = "http://" + h;
        sp(c).edit().putString(K_HOST, h.isEmpty() ? DEF_HOST : h).apply();
    }

    public static String getHost(Context c) {
        String h = sp(c).getString(K_HOST, DEF_HOST);
        return h == null || h.isEmpty() ? DEF_HOST : h;
    }

    private String hostCache;

    /**
     * Effektive Router-Adresse. Explizite Einstellung gewinnt; ohne
     * Einstellung erst der GL.iNet-Standard (192.168.8.1), dann das
     * DHCP-Gateway - so funktionieren auch andere GL.iNet-Modelle
     * (Slate/Flint/Beryl/...) und Router mit angepasster LAN-IP.
     */
    private String host() {
        if (hostCache != null) return hostCache;
        String h = sp(ctx).getString(K_HOST, "");
        h = h == null ? "" : h.trim();
        if (!h.isEmpty()) { hostCache = h; return h; }
        if (reachable(DEF_HOST)) { hostCache = DEF_HOST; return hostCache; }
        String gw = gatewayHost();
        if (gw != null) {
            String g = "http://" + gw;
            if (reachable(g)) { hostCache = g; return hostCache; }
        }
        hostCache = DEF_HOST;
        return hostCache;
    }

    /** Port-80/-443-Socket-Test auf einen base-URL-String. */
    private static boolean reachable(String base) {
        java.net.Socket s = null;
        try {
            String h = base;
            int port = 80;
            if (h.startsWith("https://")) { port = 443; h = h.substring(8); }
            else if (h.startsWith("http://")) h = h.substring(7);
            int colon = h.lastIndexOf(':');
            if (colon > 0 && h.indexOf(':') == colon) {
                try { port = Integer.parseInt(h.substring(colon + 1)); h = h.substring(0, colon); }
                catch (Exception ignored) {}
            }
            s = new java.net.Socket();
            s.connect(new java.net.InetSocketAddress(h, port), 1500);
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            if (s != null) try { s.close(); } catch (Exception ignored) {}
        }
    }

    /** DHCP-Gateway-IP (WiFi DhcpInfo, Fallback: active LinkProperties). */
    private String gatewayHost() {
        try {
            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager)
                    ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                android.net.DhcpInfo dhcp = wm.getDhcpInfo();
                if (dhcp != null && dhcp.gateway != 0)
                    return intToIp(dhcp.gateway);
            }
        } catch (Exception ignored) {}
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager)
                    ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            android.net.Network n = cm != null ? cm.getActiveNetwork() : null;
            android.net.LinkProperties lp = n != null ? cm.getLinkProperties(n) : null;
            if (lp != null) {
                for (android.net.RouteInfo r : lp.getRoutes()) {
                    java.net.InetAddress gw = r.getGateway();
                    if (gw instanceof java.net.Inet4Address
                            && !gw.isAnyLocalAddress())
                        return gw.getHostAddress();
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static String intToIp(int v) {
        return ((v >> 0) & 0xFF) + "." + ((v >> 8) & 0xFF) + "."
                + ((v >> 16) & 0xFF) + "." + ((v >> 24) & 0xFF);
    }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences("cumiland", Context.MODE_PRIVATE);
    }

    public String lastError() { return lastErr; }

    // ---------- RPC ----------

    private JSONObject rpc(String method, Object params) throws Exception {
        JSONObject body = new JSONObject();
        body.put("jsonrpc", "2.0");
        body.put("id", 1);
        body.put("method", method);
        body.put("params", params);
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(host() + "/rpc").openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(15000);
            c.setRequestMethod("POST");
            c.setRequestProperty("Content-Type", "application/json");
            c.setDoOutput(true);
            byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = c.getOutputStream()) { os.write(payload); }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String resp = in == null ? "" : readAll(in);
            JSONObject r = new JSONObject(resp);
            if (r.has("error")) {
                JSONObject e = r.optJSONObject("error");
                throw new Exception("RPC " + method + ": "
                        + (e != null ? e.optString("message") : resp));
            }
            return r.optJSONObject("result") != null ? r.optJSONObject("result") : r;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private void login() throws Exception {
        ensureDirect();
        // VPN-Abbau ist async - Flag weg heisst nicht Route weg.
        // Probe auf den Router, bis er wirklich antwortet (max ~12s).
        Exception last = null;
        for (int i = 0; i < 4; i++) {
            try { probe(); last = null; break; }
            catch (Exception e) {
                last = e;
                android.util.Log.w("Opal", "probe " + i + " fehlgeschlagen: " + e
                        + " | internet-test: " + probeHost("detectportal.firefox.com", 80));
                Thread.sleep(1500);
            }
        }
        if (last != null) throw last;
        String pw = sp(ctx).getString(K_PASS, "");
        if (pw.isEmpty()) throw new Exception("Opal-Passwort nicht gesetzt");

        JSONObject ch = rpc("challenge", new JSONObject().put("username", "root"));
        int alg = ch.optInt("alg", 5);
        String salt = ch.optString("salt", "");
        String nonce = ch.optString("nonce", "");
        if (alg != 5) throw new Exception("Opal: nur sha256-crypt (alg 5) unterstuetzt, Router hat alg " + alg);

        String crypt = Sha256Crypt.crypt5(pw, salt);
        String hashMethod = ch.optString("hash-method", "sha256");
        String preimage = "root:" + crypt + ":" + nonce;
        String hash = "md5".equals(hashMethod) ? md5Hex(preimage) : Sha256Crypt.sha256Hex(preimage);

        JSONObject lr = rpc("login", new JSONObject()
                .put("username", "root").put("hash", hash));
        sid = lr.optString("sid", "");
        if (sid.isEmpty()) throw new Exception("Opal-Login ohne sid");
        sidAt = System.currentTimeMillis();
    }

    /** Roh-Socket-Connect auf den Router - umgeht OkHttp/ProxySelector. */
    private void probe() throws Exception {
        java.net.Socket s = null;
        try {
            String h = host();
            int port = 80;
            if (h.startsWith("https://")) { port = 443; h = h.substring(8); }
            else if (h.startsWith("http://")) h = h.substring(7);
            int colon = h.lastIndexOf(':');
            if (colon > 0) {
                try { port = Integer.parseInt(h.substring(colon + 1)); h = h.substring(0, colon); }
                catch (Exception ignored) {}
            }
            s = new java.net.Socket();
            s.connect(new java.net.InetSocketAddress(h, port), 4000);
        } finally {
            if (s != null) try { s.close(); } catch (Exception ignored) {}
        }
    }

    private static String probeHost(String host, int port) {
        java.net.Socket s = null;
        try {
            s = new java.net.Socket();
            s.connect(new java.net.InetSocketAddress(host, port), 4000);
            return "OK";
        } catch (Exception e) {
            return "FAIL " + e.getClass().getSimpleName();
        } finally {
            if (s != null) try { s.close(); } catch (Exception ignored) {}
        }
    }

    private void ensureSid() throws Exception {
        if (sid == null || System.currentTimeMillis() - sidAt > SID_TTL) {
            sid = null;
            login();
        }
    }

    /** call [sid, module, function, args] - bei Session-Fehler einmal neu einloggen. */
    public JSONObject call(String module, String fn, JSONObject args) throws Exception {
        ensureSid();
        try {
            return rpc("call", new JSONArray()
                    .put(sid).put(module).put(fn).put(args == null ? new JSONObject() : args));
        } catch (Exception e) {
            sid = null;
            ensureSid();
            return rpc("call", new JSONArray()
                    .put(sid).put(module).put(fn).put(args == null ? new JSONObject() : args));
        }
    }

    // ---------- Convenience ----------

    /** vpn-client.get_status -> status_list (name, peer_name, status 0/1/2). */
    public JSONArray vpnStatus() throws Exception {
        return call("vpn-client", "get_status", new JSONObject()).optJSONArray("status_list");
    }

    /** Alle Tunnel-Definitionen (vpn-client.get_tunnel). */
    public JSONArray tunnels() throws Exception {
        JSONObject r = call("vpn-client", "get_tunnel", new JSONObject().put("tunnel_id", 0));
        JSONArray t = r.optJSONArray("tunnels");
        return t != null ? t : new JSONArray();
    }

    public void setTunnelEnabled(int tunnelId, boolean enabled) throws Exception {
        call("vpn-client", "set_tunnel", new JSONObject()
                .put("tunnel_id", tunnelId).put("enabled", enabled));
    }

    public void setTunnelViaOpenVpn(int tunnelId, int groupId, int clientId) throws Exception {
        call("vpn-client", "set_tunnel", new JSONObject()
                .put("tunnel_id", tunnelId)
                .put("via", new JSONObject()
                        .put("type", "openvpn")
                        .put("group_id", groupId)
                        .put("client_id", clientId)));
    }

    /** OVPN-Gruppen (ovpn-client.get_group_list). */
    public JSONArray ovpnGroups() throws Exception {
        return call("ovpn-client", "get_group_list", new JSONObject()).optJSONArray("groups");
    }

    /** Clients einer OVPN-Gruppe (ovpn-client.get_config_list {group_id}). */
    public JSONArray ovpnClients(int groupId) throws Exception {
        return call("ovpn-client", "get_config_list",
                new JSONObject().put("group_id", groupId)).optJSONArray("clients");
    }

    // ---------- Kandidaten ----------

    public static class ExitCandidate {
        public int tunnelId;
        public int groupId;
        public int clientId;
        public String name;
        public String proto = "";
        public String origType = "";
        public int origGroupId, origClientId;
        public boolean origEnabled;

        public boolean isTcp() { return "tcp".equalsIgnoreCase(proto); }

        public String label() {
            return name + (isTcp() ? " [TCP]" : "")
                    + " (gid " + groupId + "/cid " + clientId + ")";
        }
    }

    /** Laender-Tokens fuer Opal-Clientnamen (deutsch: "USA-8", "Deutschland-4" ...). */
    public static String[] countryTokens(String cc) {
        if (cc == null || "any".equals(cc)) return new String[0];
        switch (cc) {
            case "us": return new String[]{"usa", "vereinigte staaten", "u.s."};
            case "de": return new String[]{"deutschland", "de-"};
            case "nl": return new String[]{"niederlande", "nl-"};
            case "gb": return new String[]{"grossbritannien", "uk", "britain"};
            case "fr": return new String[]{"frankreich", "fr-"};
            default: return new String[0];
        }
    }

    public static boolean nameMatches(String name, String[] tokens) {
        if (tokens.length == 0 || name == null) return tokens.length == 0;
        String n = name.toLowerCase();
        for (String t : tokens) if (n.contains(t)) return true;
        return false;
    }

    /** Alle OVPN-Exit-Kandidaten über alle Gruppen, Land-Matches zuerst. */
    public List<ExitCandidate> collectCandidates(String country, int maxTunnelIdHint) throws Exception {
        List<ExitCandidate> out = new ArrayList<>();
        JSONArray groups = ovpnGroups();
        if (groups == null) return out;
        String[] tokens = countryTokens(country);
        for (int gi = 0; gi < groups.length(); gi++) {
            JSONObject g = groups.optJSONObject(gi);
            if (g == null) continue;
            int gid = g.optInt("group_id", -1);
            if (gid < 0) continue;
            JSONArray clients;
            try { clients = ovpnClients(gid); }
            catch (Exception e) { continue; } // Gruppe ohne Clients/Android-Auth
            if (clients == null) continue;
            for (int ci = 0; ci < clients.length(); ci++) {
                JSONObject cl = clients.optJSONObject(ci);
                if (cl == null) continue;
                String name = cl.optString("name", "client-" + cl.optInt("client_id"));
                ExitCandidate c = new ExitCandidate();
                c.tunnelId = maxTunnelIdHint;
                c.groupId = gid;
                c.clientId = cl.optInt("client_id", -1);
                c.name = name;
                c.proto = cl.optString("proto", "");
                out.add(c);
            }
        }
        // TCP bevorzugen (UDP wird im Freifunk meist gedrosselt/geblockt),
        // dann Land-Match, dann alphabetisch für deterministische Reihenfolge.
        final String[] ft = tokens;
        Collections.sort(out, new Comparator<ExitCandidate>() {
            public int compare(ExitCandidate a, ExitCandidate b) {
                if (a.isTcp() != b.isTcp()) return a.isTcp() ? -1 : 1;
                boolean am = nameMatches(a.name, ft), bm = nameMatches(b.name, ft);
                if (am != bm) return am ? -1 : 1;
                return a.name.compareTo(b.name);
            }
        });
        return out;
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        in.close();
        return bos.toString("UTF-8");
    }

    private static String md5Hex(String s) {
        try {
            byte[] d = MessageDigest.getInstance("MD5")
                    .digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder h = new StringBuilder(32);
            for (byte b : d) h.append(String.format("%02x", b));
            return h.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
