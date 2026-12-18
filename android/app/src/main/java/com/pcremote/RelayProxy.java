package com.pcremote;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Built-in tunnel client for our own relay server.
 *
 * Opens a local loopback HTTP proxy: every connection to 127.0.0.1:<port> is
 * forwarded through the relay to the Windows server's HTTPS port. The
 * Android<->Windows TLS session (with certificate fingerprint pinning) stays
 * end-to-end, so the relay only transports encrypted bytes. The relay's own
 * TLS certificate is not trusted for authentication for this reason.
 */
public class RelayProxy {
    private final String relayHost;
    private final int relayPort;
    private final String room;
    private final String secret;
    private volatile boolean running;
    private ServerSocket serverSocket;

    public RelayProxy(String relayHost, int relayPort, String room, String secret) {
        this.relayHost = relayHost;
        this.relayPort = relayPort;
        this.room = room;
        this.secret = secret;
    }

    /** Starts the loopback proxy and returns its local port. */
    public int start() throws IOException {
        serverSocket = new ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"));
        running = true;
        Thread acceptor = new Thread(new Runnable() {
            @Override public void run() {
                while (running) {
                    try {
                        final Socket local = serverSocket.accept();
                        Thread worker = new Thread(new Runnable() {
                            @Override public void run() { handle(local); }
                        }, "relay-conn");
                        worker.setDaemon(true);
                        worker.start();
                    } catch (IOException e) {
                        if (!running) break;
                    }
                }
            }
        }, "relay-accept");
        acceptor.setDaemon(true);
        acceptor.start();
        return serverSocket.getLocalPort();
    }

    public void stop() {
        running = false;
        try { if (serverSocket != null) serverSocket.close(); } catch (IOException ignored) { }
        serverSocket = null;
    }

    private static SSLSocketFactory trustAllFactory() throws Exception {
        TrustManager[] managers = new TrustManager[]{new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType) { }
            @Override public void checkServerTrusted(X509Certificate[] chain, String authType) { }
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }};
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, managers, new SecureRandom());
        return context.getSocketFactory();
    }

    private Socket connectRelay() throws Exception {
        Socket raw = new Socket();
        raw.connect(new InetSocketAddress(relayHost, relayPort), 10000);
        raw.setSoTimeout(15000);
        SSLSocket ssl = (SSLSocket) trustAllFactory().createSocket(raw, relayHost, relayPort, true);
        ssl.startHandshake();
        return ssl;
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        while (sb.length() < 256) {
            int b = in.read();
            if (b < 0) break;
            if (b == '\n') break;
            sb.append((char) b);
        }
        return sb.toString().trim();
    }

    private void handle(Socket local) {
        Socket relay = null;
        try {
            relay = connectRelay();
            OutputStream out = relay.getOutputStream();
            out.write(("PCREMOTE-RELAY 1 client " + room + " " + secret + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            String answer = readLine(relay.getInputStream());
            if (!answer.startsWith("OK")) throw new IOException("Релей недоступен: " + answer);
            relay.setSoTimeout(0);
            local.setSoTimeout(0);
            final Socket relayFinal = relay;
            Thread uplink = new Thread(new Runnable() {
                @Override public void run() { copy(local, relayFinal); }
            });
            uplink.setDaemon(true);
            uplink.start();
            copy(relay, local);
            uplink.join(1500);
        } catch (Exception ignored) {
            // Connection failed: the HTTP client will report the network error.
        } finally {
            closeQuietly(local);
            closeQuietly(relay);
        }
    }

    private static void copy(Socket from, Socket to) {
        try {
            InputStream in = from.getInputStream();
            OutputStream out = to.getOutputStream();
            byte[] buffer = new byte[32768];
            int count;
            while ((count = in.read(buffer)) != -1) {
                out.write(buffer, 0, count);
                out.flush();
            }
        } catch (Exception ignored) {
        } finally {
            try { to.shutdownOutput(); } catch (Exception ignored) { }
        }
    }

    private static void closeQuietly(Socket socket) {
        if (socket == null) return;
        try { socket.close(); } catch (Exception ignored) { }
    }
}
