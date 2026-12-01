package com.cumiland;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;

/**
 * Lokaler SOCKS5-Server auf 127.0.0.1, an den hev-socks5-tunnel (TUN)
 * weiterreicht. Jede CONNECT-Anfrage wird ueber den aktuellen
 * Remote-Proxy (socks5 oder http) gekettet - der Upstream-Socket
 * wird vorher per VpnService.protect() aus dem Tunnel genommen,
 * sonst wuerde die Proxy-Verbindung selbst in den Tunnel laufen.
 */
public class LocalSocksRelay {

    public interface UpstreamConnector {
        /** Oeffnet eine Socket-Verbindung zum Ziel - implementiert Proxy-Chaining. */
        Socket connect(String host, int port) throws IOException;
    }

    private ServerSocket server;
    private volatile boolean running;
    private Thread acceptThread;

    public int start() throws IOException {
        server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        server.setReuseAddress(true);
        running = true;
        acceptThread = new Thread(this::acceptLoop, "socks-relay");
        acceptThread.setDaemon(true);
        acceptThread.start();
        return server.getLocalPort();
    }

    public void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (IOException ignored) {}
    }

    public int getPort() {
        return server != null ? server.getLocalPort() : -1;
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket client = server.accept();
                Thread t = new Thread(() -> handle(client), "socks-conn");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                if (running) {
                    try { Thread.sleep(200); } catch (InterruptedException ignored) {}
                }
            }
        }
    }

    private void handle(Socket client) {
        try {
            client.setTcpNoDelay(true);
            InputStream in = client.getInputStream();
            OutputStream out = client.getOutputStream();

            // SOCKS5 greeting
            int ver = in.read();
            int nmethods = in.read();
            if (ver != 5 || nmethods < 1) { client.close(); return; }
            byte[] methods = new byte[nmethods];
            readFully(in, methods);
            out.write(new byte[]{5, 0}); // no-auth
            out.flush();

            // Request: VER CMD RSV ATYP DST.ADDR DST.PORT
            int[] head = new int[4];
            for (int i = 0; i < 4; i++) head[i] = in.read();
            if (head[0] != 5) { client.close(); return; }
            int cmd = head[1];
            int atyp = head[3];

            String host;
            if (atyp == 1) {
                int[] b = new int[4];
                for (int i = 0; i < 4; i++) b[i] = in.read();
                host = (b[0] & 0xFF) + "." + (b[1] & 0xFF) + "." + (b[2] & 0xFF) + "." + (b[3] & 0xFF);
            } else if (atyp == 3) {
                int len = in.read();
                byte[] hb = new byte[len];
                readFully(in, hb);
                host = new String(hb, "US-ASCII");
            } else if (atyp == 4) {
                int[] b = new int[16];
                for (int i = 0; i < 16; i++) b[i] = in.read();
                host = null; // IPv6-Literal - als Domain durchreichen unmöglich; rare
            } else {
                client.close();
                return;
            }
            int[] pb = new int[2];
            pb[0] = in.read(); pb[1] = in.read();
            int port = (pb[0] << 8) | pb[1];

            if (cmd != 1 || host == null) {
                // Nur CONNECT unterstuetzt
                out.write(new byte[]{5, 7, 0, 1, 0, 0, 0, 0, 0, 0});
                out.flush();
                client.close();
                return;
            }

            UpstreamConnector c = connector;
            Socket upstream;
            try {
                upstream = (c != null) ? c.connect(host, port) : null;
            } catch (IOException e) {
                upstream = null;
            }
            if (upstream == null) {
                out.write(new byte[]{5, 5, 0, 1, 0, 0, 0, 0, 0, 0}); // connection refused
                out.flush();
                client.close();
                return;
            }

            // Erfolg an hev melden
            out.write(new byte[]{5, 0, 0, 1, 0, 0, 0, 0, 0, 0});
            out.flush();

            pipe(client, upstream);
        } catch (Exception e) {
            try { client.close(); } catch (IOException ignored) {}
        }
    }

    /** Setzt die Chaining-Implementierung (vom VPN-Service injiziert). */
    public void setConnector(UpstreamConnector c) { connector = c; }
    private volatile UpstreamConnector connector;

    private void pipe(Socket a, Socket b) {
        Thread t1 = new Thread(() -> copy(a, b), "pipe-a");
        Thread t2 = new Thread(() -> copy(b, a), "pipe-b");
        t1.setDaemon(true);
        t2.setDaemon(true);
        t1.start();
        t2.start();
        try {
            t1.join();
            t2.join(5000);
        } catch (InterruptedException ignored) {}
        closeQuiet(a);
        closeQuiet(b);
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
