package com.cumiland;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Lokaler SOCKS5-Server auf 127.0.0.1, an den hev-socks5-tunnel (TUN)
 * weiterreicht. Jede CONNECT-Anfrage wird ueber den aktuellen
 * Remote-Proxy (socks5 oder http) gekettet - der Upstream-Socket
 * wird vorher per VpnService.protect() aus dem Tunnel genommen,
 * sonst wuerde die Proxy-Verbindung selbst in den Tunnel laufen.
 *
 * Threading: begrenzter Pool (TVs haben wenig Address-Space -
 * unbounded thread-per-conn crashte mit pthread_create EAGAIN).
 */
public class LocalSocksRelay {

    public interface UpstreamConnector {
        /** Oeffnet eine Socket-Verbindung zum Ziel - implementiert Proxy-Chaining. */
        Socket connect(String host, int port) throws IOException;
    }

    private static final int MAX_CONNS = 32;
    private static final int MAX_QUEUE = 512;
    private static final int STACK_BYTES = 512 * 1024;

    private ServerSocket server;
    private volatile boolean running;
    private Thread acceptThread;
    private ThreadPoolExecutor pool;
    private volatile UpstreamConnector connector;

    public void setConnector(UpstreamConnector c) { connector = c; }

    public int start() throws IOException {
        server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        server.setReuseAddress(true);
        running = true;
        pool = new ThreadPoolExecutor(4, MAX_CONNS, 60, TimeUnit.SECONDS,
                new ArrayBlockingQueue<Runnable>(MAX_QUEUE),
                new ThreadPoolExecutor.DiscardPolicy());
        pool.setThreadFactory(r -> {
            Thread t = new Thread(null, r, "socks-conn", STACK_BYTES);
            t.setDaemon(true);
            return t;
        });
        acceptThread = new Thread(this::acceptLoop, "socks-relay");
        acceptThread.setDaemon(true);
        acceptThread.start();
        return server.getLocalPort();
    }

    public void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (IOException ignored) {}
        if (pool != null) pool.shutdownNow();
    }

    public int getPort() {
        return server != null ? server.getLocalPort() : -1;
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket client = server.accept();
                client.setTcpNoDelay(true);
                pool.execute(() -> handle(client));
            } catch (IOException e) {
                if (running) {
                    try { Thread.sleep(200); } catch (InterruptedException ignored) {}
                }
            } catch (Throwable t) {
                // pthread_create/StackOverflow etc. duerfen den Prozess nicht toten
                try { Thread.sleep(500); } catch (InterruptedException ignored) {}
            }
        }
    }

    private void handle(Socket client) {
        Socket upstream = null;
        try {
            InputStream in = client.getInputStream();
            OutputStream out = client.getOutputStream();

            // SOCKS5 greeting
            int ver = in.read();
            int nmethods = in.read();
            if (ver != 5 || nmethods < 1) { closeQuiet(client); return; }
            byte[] methods = new byte[nmethods];
            readFully(in, methods);
            out.write(new byte[]{5, 0}); // no-auth
            out.flush();

            // Request: VER CMD RSV ATYP DST.ADDR DST.PORT
            int[] head = new int[4];
            for (int i = 0; i < 4; i++) head[i] = in.read();
            if (head[0] != 5) { closeQuiet(client); return; }
            int cmd = head[1];
            int atyp = head[3];

            String host;
            if (atyp == 1) {
                int[] b = new int[4];
                for (int i = 0; i < 4; i++) b[i] = in.read();
                host = (b[0] & 0xFF) + "." + (b[1] & 0xFF) + "." + (b[2] & 0xFF) + "." + (b[3] & 0xFF);
            } else if (atyp == 3) {
                int len = in.read();
                if (len <= 0 || len > 255) { closeQuiet(client); return; }
                byte[] hb = new byte[len];
                readFully(in, hb);
                host = new String(hb, "US-ASCII");
            } else {
                host = null; // IPv6/andere ATYP nicht unterstuetzt
            }
            int[] pb = new int[2];
            pb[0] = in.read(); pb[1] = in.read();
            int port = pb[0] >= 0 && pb[1] >= 0 ? ((pb[0] << 8) | pb[1]) : -1;

            if (cmd != 1 || host == null || port < 0) {
                // Nur CONNECT unterstuetzt
                out.write(new byte[]{5, 7, 0, 1, 0, 0, 0, 0, 0, 0});
                out.flush();
                closeQuiet(client);
                return;
            }

            UpstreamConnector c = connector;
            try {
                upstream = (c != null) ? c.connect(host, port) : null;
            } catch (Throwable t) {
                android.util.Log.w("Cumiland", "relay connect failed " + host + ":" + port + " - " + t);
                upstream = null;
            }
            if (upstream == null) {
                out.write(new byte[]{5, 5, 0, 1, 0, 0, 0, 0, 0, 0}); // connection refused
                out.flush();
                closeQuiet(client);
                return;
            }

            // Erfolg an hev melden
            out.write(new byte[]{5, 0, 0, 1, 0, 0, 0, 0, 0, 0});
            out.flush();

            // Rueckrichtung in eigenem Thread, dieser Thread macht client->upstream
            Socket up = upstream;
            Thread rev = new Thread(null, () -> copy(up, client), "pipe-rev", STACK_BYTES);
            rev.setDaemon(true);
            try { rev.start(); } catch (Throwable t) { closeQuiet(client); closeQuiet(up); return; }
            copy(client, up);
        } catch (Throwable t) {
            // alles andere: still schliessen, nie den Prozess toten
        } finally {
            closeQuiet(client);
            if (upstream != null) closeQuiet(upstream);
        }
    }

    private void copy(Socket from, Socket to) {
        try {
            InputStream in = from.getInputStream();
            OutputStream out = to.getOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
                out.flush();
            }
        } catch (IOException ignored) {
        } finally {
            try { to.shutdownOutput(); } catch (IOException ignored) {}
            closeQuiet(from);
            closeQuiet(to);
        }
    }

    private void closeQuiet(Socket s) {
        try { if (s != null) s.close(); } catch (IOException ignored) {}
    }

    private void readFully(InputStream in, byte[] b) throws IOException {
        int off = 0;
        while (off < b.length) {
            int r = in.read(b, off, b.length - off);
            if (r < 0) throw new IOException("eof");
            off += r;
        }
    }
}
