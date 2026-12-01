package com.cumiland;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.VpnService;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import hev.htproxy.TProxyService;

/**
 * VPN-Service: TUN-Geraet via hev-socks5-tunnel (native, AAR).
 * hev verbindet sich mit einem lokalen SOCKS5-Relay (127.0.0.1),
 * das jeden CONNECT ueber den aktuellen Remote-Proxy (socks5/http)
 * ketten kann. Der Upstream-Socket wird per protect() aus dem
 * Tunnel genommen - sonst wuerde die Proxy-Verbindung sich
 * selbst ins Tunnel loops routen.
 */
public class ProxyVpnService extends VpnService implements LocalSocksRelay.UpstreamConnector {

    public static final String ACTION_START = "com.cumiland.START";
    public static final String ACTION_STOP = "com.cumiland.STOP";
    private static final String CH = "cumiland";
    private static final int ID = 1;

    /** true solange der TUN-Tunnel laeuft - Scraper/Geo-Logik fragen das ab. */
    public static volatile boolean tunnelActive;
    /** Lokaler SOCKS5-Relay-Port - App-interner Fetch geht darueber (Loopback). */
    public static volatile int relayPort = -1;

    private ParcelFileDescriptor tunFd;
    private LocalSocksRelay relay;
    private Network underlyingNet;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Runnable rotateTask;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopTunnel();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (tunFd != null) return START_STICKY;
        new Thread(this::startTunnel, "vpn-start").start();
        return START_STICKY;
    }

    private void startTunnel() {
        showForeground();
        ProxyManager pm = ProxyManager.get(this);
        pm.setProtector(this::protect);
        pm.ensureLoaded();
        // Warte kurz auf erste Proxies falls Cache kalt ist
        for (int i = 0; i < 30 && pm.getActive() == null && pm.getWorking().isEmpty(); i++) {
            try { Thread.sleep(1000); } catch (InterruptedException ignored) {}
            pm.ensureLoaded();
        }
        if (pm.getActive() == null) {
            // Trotzdem starten - Relay gibt Fehler zurueck bis Proxies da sind
        }

        // Ab jetzt laufen App-Sockets durch den Tunnel - keine Fetches/Tests mehr
        pm.setVpnActive(true);
        // Unterliegendes Netz (WLAN) merken - Upstream-Sockets werden per
        // bindSocket darauf gebunden, da protect() auf diesem Geraet false liefert
        try {
            ConnectivityManager cm = getSystemService(ConnectivityManager.class);
            underlyingNet = cm.getActiveNetwork();
        } catch (Exception ignored) {}
        try {
            relay = new LocalSocksRelay();
            relay.setConnector(this);
            int port = relay.start();
            relayPort = port;

            File cfg = writeTproxyConfig(port);

            Builder b = new Builder()
                    .setSession("Cumiland")
                    .setMtu(8500)
                    .addAddress("198.18.0.1", 32)
                    .addDnsServer("198.18.0.2")
                    .addRoute("0.0.0.0", 0);
            if (Build.VERSION.SDK_INT >= 29) {
                try { b.addAllowedApplication(getPackageName()); } catch (Exception ignored) {}
            }
            tunFd = b.establish();
            if (tunFd == null) {
                stopTunnel();
                return;
            }
            boolean ok = TProxyService.TProxyStartService(cfg.getAbsolutePath(), tunFd.getFd());
            if (!ok) {
                stopTunnel();
                return;
            }
            tunnelActive = true;
            startRotation();
            updateNotification("Tunnel aktiv - " + pm.getStatus());
        } catch (Exception e) {
            stopTunnel();
        }
    }

    /** UpstreamConnector: baut CONNECT-Kette zum Ziel ueber aktiven Remote-Proxy. */
    @Override
    public Socket connect(String host, int port) throws IOException {
        ProxyManager pm = ProxyManager.get(this);
        pm.ensureLoaded();
        List<ProxyManager.Proxy> attempts = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        ProxyManager.Proxy a = pm.getActive();
        if (a != null) { attempts.add(a); seen.add(a.key()); }
        for (ProxyManager.Proxy p : pm.getWorking()) {
            if (attempts.size() >= 4) break;
            if (seen.add(p.key())) attempts.add(p);
        }
        if (attempts.isEmpty()) throw new IOException("keine Proxies verfuegbar");
        IOException last = null;
        for (ProxyManager.Proxy p : attempts) {
            try {
                return openVia(p, host, port);
            } catch (IOException e) {
                android.util.Log.w("Cumiland", "proxy fail " + p.label() + " -> " + host + ":" + port + " : " + e.getMessage());
                last = e;
            }
        }
        // Alle Versuche fehlgeschlagen - aktiven Proxy rotieren
        pm.rotate();
        pm.reportFailure(a);
        throw last != null ? last : new IOException("proxy connect failed");
    }

    private Socket openVia(ProxyManager.Proxy p, String host, int port) throws IOException {
        Socket s = new Socket();
        boolean bypassed = false;
        try {
            if (underlyingNet != null) {
                underlyingNet.bindSocket(s);
                bypassed = true;
            }
        } catch (Exception e) {
            android.util.Log.w("Cumiland", "bindSocket failed, fallback protect(): " + e.getMessage());
        }
        if (!bypassed && !protect(s)) {
            android.util.Log.w("Cumiland", "protect() returned false for " + p.label());
        }
        s.connect(new InetSocketAddress(p.host, p.port), 6000);
        s.setSoTimeout(15000);
        s.setTcpNoDelay(true);
        if ("socks5".equals(p.type)) {
            if (p.user != null) {
                s.getOutputStream().write(new byte[]{5, 2, 0, 2}); // no-auth + user/pass
            } else {
                s.getOutputStream().write(new byte[]{5, 1, 0});
            }
            s.getOutputStream().flush();
            int[] resp = readN(s, 2);
            if (resp == null || resp[0] != 5) {
                s.close();
                throw new IOException("socks5 greeting failed");
            }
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
                if (ar == null || ar[0] != 1 || ar[1] != 0) {
                    s.close();
                    throw new IOException("socks5 auth refused");
                }
            } else if (resp[1] != 0) {
                s.close();
                throw new IOException("socks5 auth method refused: " + resp[1]);
            }
            byte[] hb;
            try { hb = host.getBytes("US-ASCII"); }
            catch (Exception e) { hb = host.getBytes(); }
            byte[] req = new byte[4 + 1 + hb.length + 2];
            req[0] = 5; req[1] = 1; req[2] = 0; req[3] = 3;
            req[4] = (byte) hb.length;
            System.arraycopy(hb, 0, req, 5, hb.length);
            req[5 + hb.length] = (byte) (port >> 8);
            req[6 + hb.length] = (byte) (port & 0xFF);
            s.getOutputStream().write(req);
            s.getOutputStream().flush();
            int[] head = readN(s, 4);
            if (head == null || head[1] != 0) {
                s.close();
                throw new IOException("socks5 connect rep=" + (head != null ? head[1] : -1));
            }
        } else {
            StringBuilder cmd = new StringBuilder("CONNECT " + host + ":" + port + " HTTP/1.1\r\nHost: " + host + ":" + port + "\r\n");
            if (p.user != null) {
                String cred = android.util.Base64.encodeToString(
                        (p.user + ":" + (p.pass == null ? "" : p.pass)).getBytes("UTF-8"),
                        android.util.Base64.NO_WRAP);
                cmd.append("Proxy-Authorization: Basic ").append(cred).append("\r\n");
            }
            cmd.append("\r\n");
            s.getOutputStream().write(cmd.toString().getBytes("US-ASCII"));
            s.getOutputStream().flush();
            String status = readStatusLine(s);
            if (status == null || !status.contains(" 200")) {
                s.close();
                throw new IOException("http connect: " + status);
            }
        }
        s.setSoTimeout(0);
        return s;
    }

    private int[] readN(Socket s, int n) throws IOException {
        byte[] b = new byte[n];
        int off = 0;
        InputStream in = s.getInputStream();
        while (off < n) {
            int r = in.read(b, off, n - off);
            if (r < 0) return null;
            off += r;
        }
        int[] out = new int[n];
        for (int i = 0; i < n; i++) out[i] = b[i] & 0xFF;
        return out;
    }

    private String readLine(Socket s) throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = s.getInputStream().read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') sb.append((char) c);
            if (sb.length() > 8192) break;
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private String readStatusLine(Socket s) throws IOException {
        String first = null;
        String line;
        while ((line = readLine(s)) != null) {
            if (first == null) first = line;
            if (line.isEmpty()) break;
        }
        return first;
    }

    private File writeTproxyConfig(int port) throws IOException {
        String yaml = "misc:\n" +
                "  tcp-read-write-timeout: 480000\n" +
                "  udp-read-write-timeout: 15000\n" +
                "  log-file: '" + new File(getFilesDir(), "hev.log").getAbsolutePath() + "'\n" +
                "  log-level: debug\n" +
                "tunnel:\n" +
                "  mtu: 8500\n" +
                "  ipv4: 198.18.0.1\n" +
                "  icmp: 'off'\n" +
                "socks5:\n" +
                "  address: '127.0.0.1'\n" +
                "  port: " + port + "\n" +
                "  udp: 'udp'\n" +
                "mapdns:\n" +
                "  address: 198.18.0.2\n" +
                "  port: 53\n" +
                "  network: 100.64.0.0\n" +
                "  netmask: 255.192.0.0\n" +
                "  cache-size: 10000\n";
        File f = new File(getFilesDir(), "tproxy.yml");
        FileWriter w = new FileWriter(f);
        w.write(yaml);
        w.close();
        return f;
    }

    private void startRotation() {
        rotateTask = new Runnable() {
            @Override public void run() {
                ProxyManager.get(ProxyVpnService.this).rotate();
                ui.postDelayed(this, 10 * 60 * 1000L);
            }
        };
        ui.postDelayed(rotateTask, 10 * 60 * 1000L);
    }

    private void showForeground() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CH, "Cumiland", NotificationManager.IMPORTANCE_LOW));
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CH)
                .setContentTitle("Cumiland")
                .setContentText("Proxy-Tunnel wird aufgebaut ...")
                .setSmallIcon(android.R.drawable.ic_lock_lock)
                .setContentIntent(pi)
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(ID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(ID, n);
        }
    }

    private void updateNotification(String text) {
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            Intent open = new Intent(this, MainActivity.class);
            PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(this, CH)
                    .setContentTitle("Cumiland Proxy")
                    .setContentText(text)
                    .setSmallIcon(android.R.drawable.ic_lock_lock)
                    .setContentIntent(pi)
                    .build();
            nm.notify(ID, n);
        } catch (Exception ignored) {}
    }

    private void stopTunnel() {
        tunnelActive = false;
        relayPort = -1;
        if (rotateTask != null) ui.removeCallbacks(rotateTask);
        try { TProxyService.TProxyStopService(); } catch (Throwable ignored) {}
        if (relay != null) { relay.stop(); relay = null; }
        if (tunFd != null) {
            try { tunFd.close(); } catch (IOException ignored) {}
            tunFd = null;
        }
        ProxyManager pm = ProxyManager.get(this);
        pm.setProtector(s -> false);
        pm.setVpnActive(false);
    }

    @Override
    public void onDestroy() {
        stopTunnel();
        super.onDestroy();
    }

    @Override
    public void onRevoke() {
        stopTunnel();
        super.onRevoke();
    }
}
