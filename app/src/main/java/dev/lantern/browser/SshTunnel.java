package dev.lantern.browser;

import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.HostKeyRepository;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.UserInfo;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.function.Predicate;

/** Owns one SSH session and its complete set of forwards. Called on a serial worker. */
public final class SshTunnel implements AutoCloseable {
    private final Profile profile;
    private final JSch client = new JSch();
    private volatile int[] ports;
    private final Socket transport = new Socket(Proxy.NO_PROXY);
    private volatile Session session;
    private MappedBrowserBridge bridge;

    public SshTunnel(Profile profile, Predicate<String> verifyFingerprint) {
        this.profile = profile;
        ports = new int[profile.mappings.size()];
        client.setHostKeyRepository(new Pins(verifyFingerprint));
    }

    /** Takes ownership of both short-lived buffers and wipes them on every exit. */
    public void connect(byte[] secret, byte[] privateKey) throws Exception {
        try {
            profile.validate();
            session = client.getSession(profile.username, profile.host, profile.port);
            // Own the socket before connect() so cancelling also interrupts a stalled handshake.
            session.setSocketFactory(new com.jcraft.jsch.SocketFactory() {
                @Override public Socket createSocket(String host, int port) throws IOException {
                    transport.connect(new InetSocketAddress(host, port), 15000);
                    return transport;
                }

                @Override public InputStream getInputStream(Socket socket) throws IOException {
                    return socket.getInputStream();
                }

                @Override public OutputStream getOutputStream(Socket socket) throws IOException {
                    return socket.getOutputStream();
                }
            });
            session.setConfig("StrictHostKeyChecking", "yes");
            session.setConfig("server_host_key", "ecdsa-sha2-nistp256,ssh-ed25519,"
                    + "ecdsa-sha2-nistp384,ecdsa-sha2-nistp521,rsa-sha2-512,rsa-sha2-256");
            if (privateKey == null) {
                session.setConfig("PreferredAuthentications", "password");
                session.setPassword(secret);
            } else {
                session.setConfig("PreferredAuthentications", "publickey");
                try {
                    client.addIdentity("session-key", privateKey, null, secret.length == 0 ? null : secret);
                } catch (JSchException e) {
                    throw new IOException("无法读取私钥，请检查文件格式和私钥口令", e);
                }
            }
            session.setServerAliveInterval(15000);
            session.setServerAliveCountMax(3);
            session.connect(15000);
            // Bind fixed ports first so an ephemeral allocation cannot steal one.
            for (boolean automatic : new boolean[]{false, true}) {
                for (int i = 0; i < ports.length; i++) {
                    Mapping m = profile.mappings.get(i);
                    if ((m.localPort == 0) != automatic) continue;
                    ports[i] = bind(m);
                }
            }
            bridge = new MappedBrowserBridge(profile.mappings, ports);
        } catch (Exception | LinkageError e) {
            close();
            throw e;
        } finally {
            Arrays.fill(secret, (byte) 0);
            if (privateKey != null) Arrays.fill(privateKey, (byte) 0);
            try { client.removeAllIdentity(); } catch (JSchException ignored) {}
        }
    }

    public boolean isConnected() {
        Session current = session;
        return current != null && current.isConnected();
    }

    public int localPort(int index) { return ports[index]; }
    public int browserPort() { return bridge.port(); }

    private int bind(Mapping m) throws IOException {
        if (transport.isClosed() || !isConnected()) throw new IOException("SSH 连接已中断");
        try {
            return session.setPortForwardingL("127.0.0.1", m.localPort, m.host, m.port, null, 15000);
        } catch (JSchException e) {
            throw new IOException("无法为「" + m.name + "」绑定本地端口 "
                    + (m.localPort == 0 ? "" : m.localPort) + "，请检查端口占用", e);
        }
    }

    /** The serial worker installs only the one destination confirmed in the browser. */
    void addForward(Mapping site, int index) throws IOException {
        site.validate();
        if (bridge == null || index != ports.length) throw new IOException("连接已变化，请重试");
        int[] expanded = Arrays.copyOf(ports, index + 1);
        expanded[index] = bind(site);
        bridge.register(site, expanded[index]);
        ports = expanded;
    }

    /** Undo a live addition if saving its configuration failed. */
    void rollbackForward(Mapping site, int index) {
        if (ports.length != index + 1 || session == null) return;
        int local = ports[index];
        bridge.unregister(site, local);
        ports = Arrays.copyOf(ports, index);
        try {
            session.delPortForwardingL("127.0.0.1", local);
        } catch (JSchException e) {
            // A listener that can no longer be tracked must not outlive this session.
            close();
        }
    }

    void abort() {
        try { transport.close(); } catch (IOException ignored) {}
    }

    @Override public void close() {
        if (bridge != null) bridge.close();
        if (session != null) session.disconnect();
        abort();
        session = null;
    }

    // JSch consults this repository before user authentication, including on rekey.
    private static final class Pins implements HostKeyRepository {
        private final Predicate<String> verify;
        Pins(Predicate<String> verify) { this.verify = verify; }

        @Override public int check(String host, byte[] key) {
            try {
                byte[] digest = MessageDigest.getInstance("SHA-256").digest(key);
                String pin = "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest);
                return verify.test(pin) ? OK : CHANGED;
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override public String getKnownHostsRepositoryID() { return "Lantern"; }
        @Override public HostKey[] getHostKey() { return new HostKey[0]; }
        @Override public HostKey[] getHostKey(String host, String type) { return new HostKey[0]; }
        @Override public void add(HostKey key, UserInfo ui) {}
        @Override public void remove(String host, String type) {}
        @Override public void remove(String host, String type, byte[] key) {}
    }
}
