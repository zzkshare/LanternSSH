package dev.lantern.browser;

import android.app.AlertDialog;
import android.net.ConnectivityManager;
import android.net.Uri;

import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Coordinates the network worker with the first-use host confirmation dialog. */
final class ConnectionAttempt implements Runnable {
    private final MainActivity activity;
    private final ProfileStore store;
    private final Profile profile;
    private final byte[] secret;
    private final Uri key;
    private final boolean remember;
    private boolean usingKey;
    private final CountDownLatch choice = new CountDownLatch(1);
    private volatile boolean cancelled, accepted;
    private volatile SshTunnel pending;
    private String rejected;
    private AlertDialog prompt;

    ConnectionAttempt(MainActivity activity, ProfileStore store, Profile profile, byte[] secret, Uri key,
                      boolean remember) {
        this.activity = activity;
        this.store = store;
        this.profile = profile;
        this.secret = secret;
        this.key = key;
        this.remember = remember;
    }

    @Override public void run() {
        byte[] bytes = null;
        CredentialStore.Credentials saved = null;
        try {
            if (cancelled) return;
            byte[] login = secret;
            if (secret == null) {
                saved = activity.credentials.load(profile);
                if (saved == null) throw new IOException("登录凭据已移除，请重新登录");
                login = saved.secret;
                bytes = saved.key;
            } else {
                bytes = readKey();
            }
            usingKey = bytes != null;
            if (cancelled) return;
            SshTunnel tunnel = new SshTunnel(profile, this::verify);
            pending = tunnel;
            if (cancelled) { tunnel.close(); return; }
            // JSch consumes its buffers. Keep the originals only until authentication succeeds.
            boolean saveNew = saved == null && remember;
            tunnel.connect(saveNew ? login.clone() : login,
                    saveNew && usingKey ? bytes.clone() : bytes);
            if (!cancelled && saved == null) {
                try {
                    if (remember) activity.credentials.save(profile, login, bytes);
                    else if (activity.credentials.has(profile)) activity.credentials.forget(profile);
                } catch (IllegalStateException e) {
                    activity.runOnUiThread(() -> activity.message(e.getMessage()));
                }
            }
            if (cancelled) tunnel.close();
            else activity.runOnUiThread(() -> activity.result(this, tunnel, null));
        } catch (Exception | LinkageError e) {
            if (pending != null) pending.close();
            String reason = rejected == null ? describe(e) : rejected;
            activity.runOnUiThread(() -> activity.result(this, null, reason));
        } finally {
            pending = null;
            if (saved != null) saved.close();
            if (secret != null) Arrays.fill(secret, (byte) 0);
            if (bytes != null) Arrays.fill(bytes, (byte) 0);
        }
    }

    private byte[] readKey() throws IOException {
        if (key == null) return null;
        byte[] buffer = new byte[128 * 1024 + 1];
        try (InputStream in = activity.getContentResolver().openInputStream(key)) {
            if (in == null) throw new IOException();
            int count = 0, n;
            while (count < buffer.length && (n = in.read(buffer, count, buffer.length - count)) != -1) count += n;
            if (count == 0 || count == buffer.length) throw new IOException();
            return Arrays.copyOf(buffer, count);
        } catch (SecurityException | IOException e) {
            throw new IOException("请重新选择可读取的私钥文件，大小应在 128 KB 以内", e);
        } finally { Arrays.fill(buffer, (byte) 0); }
    }

    private boolean verify(String pin) {
        if (cancelled) return false;
        try {
            String known = store.fingerprint(profile.host, profile.port);
            if (known != null) {
                if (known.equals(pin)) return true;
                rejected = "主机指纹与上次不同，已停止连接。请向管理员核实新指纹。\n\n" + pin;
                return false;
            }
            activity.runOnUiThread(() -> {
                if (cancelled || activity.isDestroyed() || activity.isFinishing()) return;
                prompt = new AlertDialog.Builder(activity).setTitle("核对 SSH 主机指纹")
                        .setMessage(profile.host + " · " + profile.port + "\n\n" + pin
                                + "\n\n请与服务器管理员提供的 SHA-256 指纹核对，一致后再信任。")
                        .setNegativeButton("取消", (d,w) -> activity.disconnect())
                        .setOnCancelListener(d -> activity.disconnect())
                        .setPositiveButton("信任并连接", (d,w) -> { accepted = true; choice.countDown(); }).show();
            });
            if (!choice.await(90, TimeUnit.SECONDS) || cancelled || !accepted) {
                rejected = "未能确认主机指纹";
                return false;
            }
            store.trust(profile.host, profile.port, pin);
            return true;
        } catch (IllegalStateException e) {
            rejected = e.getMessage();
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private String describe(Throwable error) {
        for (Throwable e = error; e != null; e = e.getCause()) {
            if ((e instanceof ConnectException || e instanceof UnknownHostException || e instanceof SocketTimeoutException)
                    && activity.getSystemService(ConnectivityManager.class).getActiveNetwork() == null) {
                return "手机当前没有可用网络，请连接能访问 SSH 服务器的 Wi-Fi 或移动网络后重试";
            }
            if (e instanceof UnknownHostException) return "无法解析 SSH 主机，请检查地址";
            if (e instanceof ConnectException) return "无法连接 SSH 服务，请检查主机、端口和网络";
            if (e instanceof SocketTimeoutException) return "连接超时，请检查服务器是否可达";
        }
        if (error instanceof IOException || error instanceof IllegalStateException) {
            return error.getMessage() == null ? "无法读取登录凭据或连接 SSH 服务" : error.getMessage();
        }
        String detail = String.valueOf(error.getMessage());
        if (detail.contains("Auth fail") || detail.contains("Auth cancel")) {
            return !usingKey ? "认证失败，请核对用户名、密码和服务器允许的登录方式" :
                    "私钥认证失败，请核对用户名、私钥文件和口令";
        }
        if (detail.contains("Algorithm") || error instanceof LinkageError) return "与服务器协商 SSH 算法失败";
        return "SSH 握手或连接失败，请检查网络和服务器配置";
    }

    void dismiss() { if (prompt != null) prompt.dismiss(); }
    void cancel() {
        cancelled = true;
        choice.countDown();
        SshTunnel tunnel = pending;
        if (tunnel != null) new Thread(tunnel::abort, "cancel-ssh").start();
        dismiss();
    }
}
