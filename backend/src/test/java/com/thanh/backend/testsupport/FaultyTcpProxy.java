package com.thanh.backend.testsupport;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A TCP proxy in front of a real service whose behaviour a test can switch, so an outage can be injected without
 * touching a container shared by other tests.
 * <ul>
 *   <li>{@link #forward()}: transparent.</li>
 *   <li>{@link #refuse()}: the host is gone. Existing connections are dropped and the port stops listening, so new
 *       connections are refused (what {@code docker stop} looks like).</li>
 *   <li>{@link #blackhole()}: a hung peer. Connections stay open but nothing is delivered in either direction (what
 *       {@code docker pause} looks like), so callers only find out through their own timeouts.</li>
 * </ul>
 * Returning to {@link #forward()} drops every old connection so clients reconnect, as after a real restart.
 */
public final class FaultyTcpProxy implements AutoCloseable {

    public enum Mode { FORWARD, REFUSE, BLACKHOLE }

    private final String targetHost;
    private final int targetPort;
    private final int port;
    private final Set<Socket> open = ConcurrentHashMap.newKeySet();
    private final AtomicInteger accepted = new AtomicInteger();
    private volatile Mode mode = Mode.FORWARD;
    private volatile ServerSocket listener;
    private volatile boolean closed;

    public FaultyTcpProxy(String targetHost, int targetPort) {
        this.targetHost = targetHost;
        this.targetPort = targetPort;
        this.listener = listen(0);
        this.port = listener.getLocalPort();
        acceptLoop(listener);
    }

    public int port() {
        return port;
    }

    public int acceptedConnections() {
        return accepted.get();
    }

    public synchronized void forward() {
        dropAll();
        mode = Mode.FORWARD;
        if (listener == null || listener.isClosed()) {
            listener = listen(port);
            acceptLoop(listener);
        }
    }

    public synchronized void refuse() {
        mode = Mode.REFUSE;
        closeQuietly(listener);
        dropAll();
    }

    public synchronized void blackhole() {
        mode = Mode.BLACKHOLE;
    }

    @Override
    public synchronized void close() {
        closed = true;
        closeQuietly(listener);
        dropAll();
    }

    private static ServerSocket listen(int port) {
        for (int attempt = 0; ; attempt++) {
            try {
                ServerSocket socket = new ServerSocket();
                socket.setReuseAddress(true);
                socket.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port));
                return socket;
            } catch (IOException error) {
                if (attempt >= 50) {
                    throw new IllegalStateException("cannot listen on proxy port " + port, error);
                }
                try { Thread.sleep(100); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
        }
    }

    private void acceptLoop(ServerSocket server) {
        Thread thread = new Thread(() -> {
            while (!closed && !server.isClosed()) {
                try {
                    Socket client = server.accept();
                    accepted.incrementAndGet();
                    open.add(client);
                    Socket upstream = new Socket(targetHost, targetPort);
                    open.add(upstream);
                    pump(client, upstream);
                    pump(upstream, client);
                } catch (IOException ignored) {
                    // listener closed or upstream unavailable
                }
            }
        }, "faulty-proxy-accept");
        thread.setDaemon(true);
        thread.start();
    }

    private void pump(Socket from, Socket to) {
        Thread thread = new Thread(() -> {
            byte[] buffer = new byte[8192];
            try {
                InputStream in = from.getInputStream();
                OutputStream out = to.getOutputStream();
                int read;
                while ((read = in.read(buffer)) >= 0) {
                    if (mode == Mode.FORWARD) {
                        out.write(buffer, 0, read);
                        out.flush();
                    } // else: swallow, the peer sees silence
                }
            } catch (IOException ignored) {
                // connection dropped
            } finally {
                closeQuietly(from);
                closeQuietly(to);
            }
        }, "faulty-proxy-pump");
        thread.setDaemon(true);
        thread.start();
    }

    private void dropAll() {
        for (Socket socket : open) {
            closeQuietly(socket);
        }
        open.clear();
    }

    private static void closeQuietly(java.io.Closeable closeable) {
        try {
            if (closeable != null) closeable.close();
        } catch (IOException ignored) {
            // best effort
        }
    }
}
