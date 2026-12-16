package dev.lantern.browser;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;

/**
 * Lets WebView retain each site's real origin (Host header, TLS SNI and cookies).
 * The SOCKS5 request is only a lookup key. The only outbound socket this adapter
 * can open is to a pre-bound SSH forward on the phone's IPv4 loopback.
 */
final class MappedBrowserBridge implements Closeable {
    private final Map<String, Integer> ports = new ConcurrentHashMap<>();
    private final Set<Socket> active = ConcurrentHashMap.newKeySet();
    private final ExecutorService workers = Executors.newCachedThreadPool();
    private final Semaphore slots = new Semaphore(32);
    private final ServerSocket listener;

    MappedBrowserBridge(List<Mapping> mappings, int[] localPorts) throws IOException {
        for (int i = 0; i < mappings.size(); i++) {
            register(mappings.get(i), localPorts[i]);
        }
        listener = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
        workers.execute(this::accept);
    }

    int port() { return listener.getLocalPort(); }

    void register(Mapping mapping, int localPort) {
        // Two bookmarks can point to the same TCP endpoint with different paths or schemes.
        ports.putIfAbsent(key(mapping.host, mapping.port), localPort);
    }

    void unregister(Mapping mapping, int localPort) {
        ports.remove(key(mapping.host, mapping.port), localPort);
    }

    private static String key(String host, int port) {
        return Profile.hostKey(host) + ":" + port;
    }

    private void accept() {
        try {
            while (!listener.isClosed()) {
                Socket browser = listener.accept();
                if (!slots.tryAcquire()) {
                    quietClose(browser);
                    continue;
                }
                active.add(browser);
                try {
                    workers.execute(() -> serve(browser));
                } catch (RejectedExecutionException closed) {
                    quietClose(browser);
                    active.remove(browser);
                    return;
                }
            }
        } catch (IOException closed) {
            close();
        }
    }

    private void serve(Socket browser) {
        Socket forward = new Socket(Proxy.NO_PROXY);
        active.add(forward);
        try (Socket client = browser; Socket local = forward) {
            if (listener.isClosed()) return;
            client.setSoTimeout(8000);
            DataInputStream in = new DataInputStream(client.getInputStream());
            OutputStream out = client.getOutputStream();
            if (in.readUnsignedByte() != 5) return;
            int methods = in.readUnsignedByte();
            boolean supportsNoAuth = false;
            for (int i = 0; i < methods; i++) if (in.readUnsignedByte() == 0) supportsNoAuth = true;
            out.write(new byte[]{5, (byte) (supportsNoAuth ? 0 : 255)});
            if (!supportsNoAuth) return;
            if (in.readUnsignedByte() != 5 || in.readUnsignedByte() != 1 || in.readUnsignedByte() != 0) {
                reply(out, 7);
                return;
            }
            int type = in.readUnsignedByte();
            if (type != 1 && type != 3 && type != 4) {
                reply(out, 8);
                return;
            }
            byte[] address = new byte[type == 3 ? in.readUnsignedByte() : type == 1 ? 4 : 16];
            in.readFully(address);
            String host = type == 3 ? new String(address, StandardCharsets.US_ASCII)
                    : InetAddress.getByAddress(address).getHostAddress();
            Integer port = ports.get(key(host, in.readUnsignedShort()));
            if (port == null || listener.isClosed()) {
                reply(out, 2);
                return;
            }
            local.connect(new InetSocketAddress("127.0.0.1", port), 5000);
            reply(out, 0);
            client.setSoTimeout(0);
            workers.execute(() -> copy(client, local));
            copy(local, client);
        } catch (IOException | RejectedExecutionException ignored) {
            // Disconnect and navigation can interrupt either stream.
        } finally {
            active.remove(browser);
            active.remove(forward);
            slots.release();
        }
    }

    private static void reply(OutputStream out, int status) throws IOException {
        out.write(new byte[]{5, (byte) status, 0, 1, 0, 0, 0, 0, 0, 0});
    }

    private static void copy(Socket source, Socket target) {
        try {
            InputStream in = source.getInputStream();
            OutputStream out = target.getOutputStream();
            byte[] buffer = new byte[16384];
            int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            target.shutdownOutput();
        } catch (IOException e) {
            quietClose(target);
        }
    }

    private static void quietClose(Closeable connection) {
        try { connection.close(); } catch (IOException ignored) {}
    }

    @Override public void close() {
        quietClose(listener);
        workers.shutdownNow();
        for (Socket socket : active) quietClose(socket);
    }
}
