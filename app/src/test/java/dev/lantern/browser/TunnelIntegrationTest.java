package dev.lantern.browser;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import org.json.JSONObject;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.URI;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Opt in with LANTERN_INTEGRATION=1 and Python + Paramiko installed. */
public final class TunnelIntegrationTest {
    private static final String LOOPBACK = "127.0.0.1";
    private static Process fixture;
    private static JSONObject config;
    private static String fingerprint;

    @BeforeClass public static void startFixture() throws Exception {
        assumeTrue("1".equals(System.getenv("LANTERN_INTEGRATION")));
        String python = System.getenv().getOrDefault("PYTHON", "python");
        fixture = new ProcessBuilder(python, "../tools/loopback.py")
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        String line = new BufferedReader(new InputStreamReader(fixture.getInputStream(), UTF_8)).readLine();
        assertTrue("The loopback fixture failed to start", line != null);
        config = new JSONObject(line);
        assertEquals(LOOPBACK, config.getString("host"));
        fingerprint = config.getString("fingerprint");
        assertTrue(fingerprint.startsWith("SHA256:"));
    }

    @AfterClass public static void stopFixture() throws InterruptedException {
        if (fixture != null) {
            fixture.destroy();
            if (!fixture.waitFor(3, TimeUnit.SECONDS)) fixture.destroyForcibly().waitFor();
        }
    }

    private static Profile profile(int localA, int localB) throws org.json.JSONException {
        return new Profile("test", "Loopback", LOOPBACK, config.getInt("port"),
                config.getString("username"), List.of(
                new Mapping("A", localA, LOOPBACK, config.getInt("http1"), false, "/"),
                new Mapping("B", localB, LOOPBACK, config.getInt("http2"), false, "/")));
    }

    private static byte[] password() throws org.json.JSONException {
        return config.getString("password").getBytes(UTF_8);
    }

    private static ServerSocket bind(int port) throws IOException {
        return new ServerSocket(port, 1, InetAddress.getByName(LOOPBACK));
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = bind(0)) {
            return socket.getLocalPort();
        }
    }

    private static URI origin(int port) {
        return URI.create("http://" + LOOPBACK + ":" + port + "/");
    }

    private static String get(URI uri, Proxy proxy) throws IOException {
        try (Socket socket = new Socket(proxy)) {
            InetSocketAddress target = proxy == Proxy.NO_PROXY
                    ? new InetSocketAddress(uri.getHost(), uri.getPort())
                    : InetSocketAddress.createUnresolved(uri.getHost(), uri.getPort());
            socket.connect(target, 5000);
            socket.setSoTimeout(5000);
            String request = "GET " + uri.getRawPath() + " HTTP/1.0\r\nHost: "
                    + uri.getAuthority() + "\r\nConnection: close\r\n\r\n";
            socket.getOutputStream().write(request.getBytes(UTF_8));
            String response = new String(socket.getInputStream().readAllBytes(), UTF_8);
            assertTrue(response, response.startsWith("HTTP/1.0 200 "));
            return response;
        }
    }

    @Test public void forwardsFixedAndAutomaticPortsConcurrently() throws Exception {
        int fixed = freePort();
        try (SshTunnel tunnel = new SshTunnel(profile(fixed, 0), fingerprint::equals)) {
            tunnel.connect(password(), null);
            assertTrue(tunnel.isConnected());
            assertEquals(fixed, tunnel.localPort(0));
            int automatic = tunnel.localPort(1);
            assertTrue(automatic > 0);
            assertNotEquals(fixed, automatic);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                Future<String> a = pool.submit(() -> get(origin(fixed), Proxy.NO_PROXY));
                Future<String> b = pool.submit(() -> get(origin(automatic), Proxy.NO_PROXY));
                assertTrue(a.get(12, TimeUnit.SECONDS).contains("Service A"));
                assertTrue(b.get(12, TimeUnit.SECONDS).contains("Service B"));
            } finally {
                pool.shutdownNow();
            }
        }
    }

    @Test public void browserKeepsOriginalOriginAndDeniesUnmappedDestinations() throws Exception {
        try (SshTunnel tunnel = new SshTunnel(profile(0, 0), fingerprint::equals)) {
            tunnel.connect(password(), null);
            Proxy proxy = new Proxy(Proxy.Type.SOCKS,
                    new InetSocketAddress(LOOPBACK, tunnel.browserPort()));
            URI first = origin(config.getInt("http1"));
            String html = get(first, proxy);
            assertTrue(html.contains("Service A"));
            Matcher link = Pattern.compile("href=\"([^\"]+)\"").matcher(html);
            assertTrue(link.find());
            URI detail = first.resolve(link.group(1));
            assertEquals(first.resolve("/detail"), detail);
            assertTrue(get(detail, proxy).contains("详情页"));
            assertTrue(get(origin(config.getInt("http2")), proxy).contains("Service B"));
            // Reject both an unmapped listener and an unlisted alias for a mapped port.
            for (InetSocketAddress target : List.of(
                    new InetSocketAddress(LOOPBACK, config.getInt("port")),
                    InetSocketAddress.createUnresolved("localhost", first.getPort()))) {
                try (Socket socket = new Socket(proxy)) {
                    assertThrows(SocketException.class, () -> socket.connect(target, 5000));
                }
            }
        }
    }

    @Test public void verifiesFingerprintBeforeRejectingBadPassword() throws Exception {
        AtomicReference<String> seen = new AtomicReference<>();
        try (SshTunnel tunnel = new SshTunnel(profile(0, 0), actual -> {
            seen.set(actual);
            return fingerprint.equals(actual);
        })) {
            assertThrows(Exception.class, () -> tunnel.connect("invalid".getBytes(UTF_8), null));
            assertEquals(fingerprint, seen.get());
            assertFalse(tunnel.isConnected());
        }
    }

    @Test public void addAndUndoOneForwardWithoutReconnecting() throws Exception {
        Mapping third = new Mapping("", 0, LOOPBACK, config.getInt("http3"), false, "/");
        try (SshTunnel tunnel = new SshTunnel(profile(0, 0), fingerprint::equals)) {
            tunnel.connect(password(), null);
            Proxy proxy = new Proxy(Proxy.Type.SOCKS, new InetSocketAddress(LOOPBACK, tunnel.browserPort()));
            int first = tunnel.localPort(0);
            assertThrows(SocketException.class, () -> get(origin(third.port), proxy));
            tunnel.addForward(third, 2);
            assertTrue(get(origin(third.port), proxy).contains("Service C"));
            assertTrue(get(origin(tunnel.localPort(2)), Proxy.NO_PROXY).contains("Service C"));
            assertThrows(IOException.class, () -> tunnel.addForward(third, 2));
            tunnel.rollbackForward(third, 2);
            assertThrows(SocketException.class, () -> get(origin(third.port), proxy));
            assertEquals(first, tunnel.localPort(0));
            assertTrue(get(origin(config.getInt("http1")), proxy).contains("Service A"));
            assertTrue(tunnel.isConnected());
        }
    }

    @Test public void failedLiveBindDoesNotBreakExistingRoutes() throws Exception {
        try (SshTunnel tunnel = new SshTunnel(profile(0, 0), fingerprint::equals);
                ServerSocket occupied = bind(0)) {
            tunnel.connect(password(), null);
            Mapping bad = new Mapping("", occupied.getLocalPort(), LOOPBACK, config.getInt("http3"), false, "/");
            assertThrows(IOException.class, () -> tunnel.addForward(bad, 2));
            assertTrue(get(origin(tunnel.localPort(1)), Proxy.NO_PROXY).contains("Service B"));
            Mapping ok = new Mapping("", 0, LOOPBACK, bad.port, false, "/");
            tunnel.addForward(ok, 2);
            assertTrue(get(origin(tunnel.localPort(2)), Proxy.NO_PROXY).contains("Service C"));
        }
    }

    @Test public void rejectsUntrustedKeyEvenWithCorrectPassword() throws Exception {
        AtomicReference<String> seen = new AtomicReference<>();
        try (SshTunnel tunnel = new SshTunnel(profile(0, 0), actual -> {
            seen.set(actual);
            return false;
        })) {
            assertThrows(Exception.class, () -> tunnel.connect(password(), null));
            assertEquals(fingerprint, seen.get());
            assertFalse(tunnel.isConnected());
        }
    }

    @Test public void occupiedSecondPortRollsBackFirstBeforeClose() throws Exception {
        try (ServerSocket occupied = bind(0)) {
            int first = freePort();
            Profile profile = profile(first, occupied.getLocalPort());
            try (SshTunnel tunnel = new SshTunnel(profile, fingerprint::equals)) {
                assertThrows(Exception.class, () -> tunnel.connect(password(), null));
                assertFalse(tunnel.isConnected());
                try (ServerSocket rebound = bind(first)) {
                    assertEquals(first, rebound.getLocalPort());
                }
            }
        }
    }

    @Test public void cancelInterruptsStalledHandshake() throws Exception {
        try (ServerSocket stalled = bind(0)) {
            stalled.setSoTimeout(4000);
            Profile p = new Profile("cancel", "cancel", LOOPBACK, stalled.getLocalPort(), "demo",
                    profile(0, 0).mappings);
            ExecutorService pool = Executors.newSingleThreadExecutor();
            try (SshTunnel tunnel = new SshTunnel(p, fingerprint::equals)) {
                Future<?> attempt = pool.submit(() ->
                        assertThrows(Exception.class, () -> tunnel.connect(password(), null)));
                try (Socket ignored = stalled.accept()) {
                    tunnel.abort();
                    attempt.get(3, TimeUnit.SECONDS);
                    assertFalse(tunnel.isConnected());
                }
            } finally { pool.shutdownNow(); }
        }
    }
}
