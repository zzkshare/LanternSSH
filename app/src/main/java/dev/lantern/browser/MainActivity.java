package dev.lantern.browser;

import android.app.AlertDialog;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.IntConsumer;

public final class MainActivity extends ComponentActivity {
    Ui ui;
    private FrameLayout root;
    private ProfileStore store;
    CredentialStore credentials;
    private int requestedSite;
    private List<Profile> profiles;
    private Runnable back;
    private BrowserPane browser;
    private SshTunnel addingTo;
    private boolean browsed;
    private LoginDialog login;
    private ConnectionAttempt attempt;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    SshTunnel tunnel;
    boolean connecting;

    private final ActivityResultLauncher<String[]> files = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(), this::selectLoginKey);

    void selectLoginKey(Uri result) {
        if (login != null && result != null) login.selectKey(result);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        ui = new Ui(this);
        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets pad = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
            v.setPadding(pad.left, pad.top, pad.right, pad.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
        setContentView(root);
        WindowCompat.getInsetsController(getWindow(), root).setAppearanceLightNavigationBars(true);
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (back != null) back.run(); else finish();
            }
        });
        store = new ProfileStore(this);
        credentials = new CredentialStore(this);
        try {
            profiles = store.load();
            home();
        } catch (IllegalStateException error) {
            new AlertDialog.Builder(this).setMessage(error.getMessage()).setCancelable(false)
                    .setPositiveButton("关闭", (d,w) -> finish()).show();
        }
    }

    void show(View view, Runnable onBack) {
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(root.getWindowToken(), 0);
        root.removeAllViews();
        root.addView(view, new FrameLayout.LayoutParams(contentWidth(), -1, Gravity.CENTER_HORIZONTAL));
        back = onBack;
    }

    private int contentWidth() {
        return browser == null && getResources().getConfiguration().screenWidthDp > 650 ? ui.dp(620) : -1;
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        if (root != null && root.getChildCount() > 0) {
            View page = root.getChildAt(0);
            page.getLayoutParams().width = contentWidth();
            page.requestLayout();
        }
    }

    void home() {
        closeBrowser();
        new Dashboard(this, profiles);
    }

    private void closeBrowser() {
        if (browser != null) {
            browser.destroy();
            browser = null;
        }
    }

    void message(String text) { Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }

    void save(Profile profile) { update(profile, false); }
    void delete(Profile profile) { update(profile, true); }

    private void update(Profile profile, boolean deleting) {
        List<Profile> all = new ArrayList<>(profiles);
        Profile previous = null;
        for (Profile p : all) if (p.id.equals(profile.id)) previous = p;
        all.removeIf(p -> p.id.equals(profile.id));
        if (!deleting) all.add(0, profile);
        try {
            store.save(all);
            profiles = all;
            if (previous != null && (deleting || !previous.host.equals(profile.host)
                    || previous.port != profile.port || !previous.username.equals(profile.username))) {
                forgetLogin(previous, null);
            }
            requestedSite = 0;
            home();
        } catch (IllegalStateException e) {
            message(e.getMessage());
        }
    }

    void forgetLogin(Profile profile, Runnable onSuccess) {
        worker.execute(() -> {
            try {
                credentials.forget(profile);
                if (onSuccess != null) runOnUiThread(onSuccess);
            } catch (IllegalStateException e) {
                runOnUiThread(() -> message(e.getMessage()));
            }
        });
    }

    void showPin(Profile profile) {
        try {
            String pin = store.fingerprint(profile.host, profile.port);
            AlertDialog.Builder dialog = new AlertDialog.Builder(this)
                    .setTitle(profile.host + " · " + profile.port)
                    .setMessage(pin == null ? "尚未信任此主机" : pin)
                    .setPositiveButton("关闭", null);
            if (pin != null) dialog.setNeutralButton("重置信任", (d, w) ->
                    new AlertDialog.Builder(this).setTitle("确认重置主机指纹？")
                            .setMessage("将清除该主机和端口下所有连接保存的登录凭据。请先向管理员核实主机密钥是否已更换。")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("重置", (d2,w2) -> {
                                try {
                                    store.forget(profile.host, profile.port);
                                    for (Profile p : profiles) {
                                        if (p.host.equals(profile.host) && p.port == profile.port) forgetLogin(p, null);
                                    }
                                    message("已重置信任");
                                    home();
                                }
                                catch (IllegalStateException e) { message(e.getMessage()); }
                            }).show());
            dialog.show();
        } catch (IllegalStateException e) { message(e.getMessage()); }
    }

    void openSite(int index) {
        if (connecting || profiles.isEmpty()) return;
        Profile profile = profiles.get(0);
        requestedSite = index;
        if (tunnel != null) {
            browse(index);
        } else if (credentials.has(profile)) {
            connect(null, null, false);
        } else {
            authenticate();
        }
    }

    private void authenticate() {
        login = new LoginDialog(this, profiles.get(0), () -> files.launch(new String[]{"*/*"}));
        login.show();
    }

    void connect(byte[] secret, Uri key, boolean remember) {
        login = null;
        connecting = true;
        attempt = new ConnectionAttempt(this, store, profiles.get(0), secret, key, remember);
        home();
        worker.execute(attempt);
    }

    void result(ConnectionAttempt origin, SshTunnel connected, String error) {
        if (attempt != origin || isFinishing() || isDestroyed()) {
            if (connected != null) new Thread(connected::close, "close-ssh").start();
            return;
        }
        attempt.dismiss();
        attempt = null;
        connecting = false;
        tunnel = connected;
        if (tunnel != null) {
            handler.postDelayed(checkConnection, 2000);
            browse(requestedSite);
        } else {
            home();
            AlertDialog.Builder failure = new AlertDialog.Builder(this).setTitle("未能建立连接")
                    .setMessage(error).setNegativeButton("关闭", null)
                    .setPositiveButton("重试", (d, w) -> openSite(requestedSite));
            if (credentials.has(profiles.get(0))) {
                failure.setNeutralButton("重新登录", (d, w) -> authenticate());
            }
            failure.show();
        }
    }

    private final Runnable checkConnection = new Runnable() {
        @Override public void run() {
            if (tunnel == null) return;
            if (tunnel.isConnected()) handler.postDelayed(this, 2000);
            else { disconnect(); message("SSH 连接已中断，请重新连接"); }
        }
    };

    void browse(int index) {
        if (tunnel == null || !tunnel.isConnected()) { disconnect(); return; }
        if (android.webkit.WebView.getCurrentWebViewPackage() == null) {
            home();
            message("请安装或启用 Android System WebView");
            return;
        }
        closeBrowser();
        browser = new BrowserPane(this, profiles.get(0), tunnel.browserPort());
        browser.start(index, !browsed);
        browsed = true;
    }

    /** Publish a new immutable snapshot without leaving the page or changing the login identity. */
    private boolean saveSites(List<Mapping> sites) {
        Profile active = profiles.get(0);
        Profile updated = new Profile(active.id, active.name, active.host, active.port, active.username, sites);
        List<Profile> all = new ArrayList<>(profiles);
        all.set(0, updated);
        try {
            store.save(all);
        } catch (IllegalStateException | IllegalArgumentException e) {
            message(e.getMessage());
            return false;
        }
        profiles = all;
        if (browser != null) browser.updateProfile(updated);
        else home();
        return true;
    }

    void nameSite(BrowserPane source, int index, Mapping original, String title) {
        if (source != browser || tunnel == null) return;
        List<Mapping> sites = profiles.get(0).mappings;
        if (index >= sites.size() || sites.get(index) != original) return;
        Mapping named = original.namedFromTitle(title);
        if (named == original) return;
        List<Mapping> next = new ArrayList<>(sites);
        next.set(index, named);
        saveSites(next);
    }

    void addSite(BrowserPane source, Mapping site, IntConsumer onAdded) {
        SshTunnel active = tunnel;
        if (active == null || source != browser || !active.isConnected()) return;
        if (addingTo == active) { message("正在添加端口映射"); return; }
        Profile current = profiles.get(0);
        int existing = WebTarget.match(current, site.host, site.port, site.https);
        if (existing >= 0) { onAdded.accept(existing); return; }
        int index = current.mappings.size();
        addingTo = active;
        worker.execute(() -> {
            try {
                active.addForward(site, index);
            } catch (java.io.IOException | RuntimeException e) {
                runOnUiThread(() -> {
                    if (addingTo == active) addingTo = null;
                    if (tunnel == active) message("添加端口失败：" + e.getMessage());
                });
                return;
            }
            runOnUiThread(() -> {
                if (addingTo == active) addingTo = null;
                // A disconnected session already has close() queued on this worker.
                if (tunnel != active || !active.isConnected()) return;
                List<Mapping> next = new ArrayList<>(profiles.get(0).mappings);
                next.add(site);
                if (!saveSites(next)) {
                    worker.execute(() -> active.rollbackForward(site, index));
                    return;
                }
                if (browser == source) onAdded.accept(index);
            });
        });
    }

    private void release() {
        handler.removeCallbacks(checkConnection);
        closeBrowser();
        if (attempt != null) {
            attempt.cancel();
            attempt = null;
        }
        connecting = false;
        if (tunnel != null) {
            worker.execute(tunnel::close);
            tunnel = null;
            if (browsed) BrowserPane.clearSession();
            browsed = false;
        }
    }

    void disconnect() {
        release();
        home();
    }

    void exit() {
        if (!connecting && tunnel == null) { finish(); return; }
        new AlertDialog.Builder(this).setTitle("断开连接并退出？")
                .setMessage("本次 SSH 会话和全部端口映射将关闭。")
                .setNegativeButton("取消", null).setPositiveButton("退出", (d,w) -> finish()).show();
    }

    @Override protected void onDestroy() {
        release();
        worker.shutdown();
        super.onDestroy();
    }
}
