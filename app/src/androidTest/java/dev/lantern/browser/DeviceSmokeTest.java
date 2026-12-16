package dev.lantern.browser;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import android.system.Os;
import android.system.OsConstants;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** Separate test APK. Initial credentials arrive through an app-private FIFO only. */
public final class DeviceSmokeTest extends Instrumentation {
    private Bundle options;
    private final Bundle report = new Bundle();
    private MainActivity app;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        options = arguments;
        start();
    }

    private void waitFor(BooleanSupplier condition, String failure) {
        long limit = SystemClock.elapsedRealtime() + 30000;
        while (SystemClock.elapsedRealtime() < limit) {
            boolean[] ok = {false};
            runOnMainSync(() -> ok[0] = condition.getAsBoolean());
            if (ok[0]) return;
            SystemClock.sleep(250);
        }
        throw new IllegalStateException(failure);
    }

    private <T> T find(View v, Class<T> type) {
        return find(v, type, candidate -> true);
    }

    private <T> T find(View v, Class<T> type, Predicate<T> matches) {
        if (type.isInstance(v) && matches.test(type.cast(v))) return type.cast(v);
        if (v instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                T w = find(group.getChildAt(i), type, matches);
                if (w != null) return w;
            }
        }
        return null;
    }

    private WebView browser() {
        return find(app.getWindow().getDecorView(), WebView.class);
    }

    private void tap(String label) {
        waitFor(() -> {
            View target = find(app.getWindow().getDecorView(), View.class,
                    v -> label.equals(v.getContentDescription()) && v.isShown() && v.isEnabled());
            return target != null && target.performClick();
        }, "Control unavailable: " + label);
    }

    private void tapCard(int index) {
        waitFor(() -> {
            View card = app.getWindow().getDecorView().findViewWithTag("site_" + index);
            return card != null && card.isShown() && card.isEnabled() && card.performClick();
        }, "Site card unavailable");
    }

    private void submit(int index, byte[] password, Uri key, boolean remember) {
        if (android.os.Build.VERSION.SDK_INT < 29) {
            runOnMainSync(() -> app.connect(password, key, remember));
            return;
        }
        tapCard(index);
        waitFor(() -> {
            for (View window : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                View connect = window.findViewById(android.R.id.button1);
                if (connect == null || !connect.isShown() || !connect.isEnabled()) continue;
                EditText field = find(window, EditText.class);
                CompoundButton save = find(window, CompoundButton.class,
                        v -> app.getString(R.string.remember_login).contentEquals(v.getText()));
                if (field == null || save == null) continue;
                save.setChecked(remember);
                if (key != null) app.selectLoginKey(key);
                else {
                    field.setText(new String(password, StandardCharsets.UTF_8));
                    Arrays.fill(password, (byte) 0);
                }
                return connect.performClick();
            }
            return false;
        }, "Login dialog unavailable");
    }

    private void switchSite(int index, Mapping site) {
        if (android.os.Build.VERSION.SDK_INT < 29) {
            runOnMainSync(app::home);
            tapCard(index);
            return;
        }
        tap("切换站点");
        waitFor(() -> {
            for (View window : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                ListView list = find(window, ListView.class);
                if (list == null || !list.isShown() || index >= list.getCount()) continue;
                String entry = String.valueOf(list.getItemAtPosition(index));
                if (!site.name.equals(entry.split("\n", 2)[0])) continue;
                View row = list.getChildAt(index - list.getFirstVisiblePosition());
                if (row == null) {
                    list.setSelection(index);
                    continue;
                }
                return list.performItemClick(row, index, list.getItemIdAtPosition(index));
            }
            return false;
        }, "Site chooser unavailable");
    }

    private void checkPage(int index, Mapping site, boolean fixture, String path) throws IOException {
        // On a reused WebView getProgress() may still describe the previous document.
        // Require the expected origin in both the WebView and the loaded DOM.
        String title = "Service " + (char) ('A' + index);
        if (index == 2 && path.equals("/detail")) title += " Detail";
        String check = "location.protocol === 'http:' && location.hostname === '127.0.0.1'"
                + " && Number(location.port || 80) === " + site.port
                + " && document.readyState === 'complete' && !!document.documentElement"
                + (fixture ? " && location.pathname + location.search + location.hash === '" + path
                + "' && document.title === '" + title + "'" : "")
                + " ? performance.getEntriesByType('navigation')[0].responseStatus : null";
        AtomicReference<String> result = new AtomicReference<>();
        waitFor(() -> {
            WebView w = browser();
            if (w == null || w.getProgress() != 100 || w.getUrl() == null) return false;
            Uri url = Uri.parse(w.getUrl());
            if (!"http".equals(url.getScheme()) || !site.host.equals(url.getHost())
                    || (url.getPort() == -1 ? 80 : url.getPort()) != site.port
                    || (fixture && !url.toString().equals("http://" + site.host + ":" + site.port + path)))
                return false;
            if (result.get() != null) return true;
            w.evaluateJavascript(check, status -> {
                if (status != null && status.matches("[0-9]{3}")) result.compareAndSet(null, status);
            });
            return false;
        }, "Expected site did not finish loading");
        if (!"200".equals(result.get())) throw new IOException("Expected HTTP 200");
        report.putInt("web" + index, 200);
    }

    private void touchFixtureLink(String id) {
        // Chromium may skip a programmatic click when navigating back. Use a real WebView
        // touch at the disposable fixture's link, adjusted for density and viewport scale.
        AtomicReference<float[]> center = new AtomicReference<>();
        runOnMainSync(() -> browser().evaluateJavascript(
                "(()=>{let a=document.getElementById('" + id + "');"
                        + "a.scrollIntoView({block:'nearest'});let r=a.getBoundingClientRect();"
                        + "return [(r.x+r.width/2)/innerWidth,(r.y+r.height/2)/innerHeight]})()",
                result -> {
                    try {
                        org.json.JSONArray point = new org.json.JSONArray(result);
                        center.set(new float[]{(float)point.getDouble(0), (float)point.getDouble(1)});
                    } catch (org.json.JSONException ignored) {}
                }));
        waitFor(() -> center.get() != null, "Fixture link not found");
        long start = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            runOnMainSync(() -> {
                WebView view = browser();
                MotionEvent touch = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                        center.get()[0] * view.getWidth(), center.get()[1] * view.getHeight(), 0);
                touch.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
                view.dispatchTouchEvent(touch);
                touch.recycle();
            });
            SystemClock.sleep(60);
        }
    }

    private void exerciseFixtureLink(int index, Mapping site) throws IOException {
        touchFixtureLink("detail-link");
        checkPage(index, site, true, "/detail");
        if (index == 1 && options.containsKey("extraPort")) {
            tap("忽略缺少的端口");
            report.putString("resourcePrompt", "yes");
        }
        tap("上一页");
        checkPage(index, site, true, "/");
        report.putString("relativeLinkAndBack", "yes");
    }

    private void respondToPortPrompt(boolean accept) {
        waitFor(() -> {
            for (View window : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                TextView add = window.findViewById(android.R.id.button1);
                if (add == null || !"添加并打开".contentEquals(add.getText())) continue;
                TextView title = find(window, TextView.class,
                        v -> "添加端口映射？".contentEquals(v.getText()));
                if (title == null) continue;
                View button = accept ? add : window.findViewById(android.R.id.button2);
                return button != null && button.isShown() && button.isEnabled() && button.performClick();
            }
            return false;
        }, "Missing add-port prompt");
        waitForIdleSync();
    }

    private List<Mapping> savedSites(ProfileStore store, Profile fixture) throws IOException {
        Profile saved = store.load().get(0);
        if (!saved.id.equals(fixture.id) || saved.mappings.size() < 2)
            throw new IOException("Fixture profile changed unexpectedly");
        for (int i = 0; i < 2; i++) {
            Mapping original = fixture.mappings.get(i);
            Mapping current = saved.mappings.get(i);
            if (current.port != original.port || !original.name.equals(current.name) || current.autoName)
                throw new IOException("Explicit site name or port changed");
        }
        return saved.mappings;
    }

    private void exerciseNewPort(ProfileStore store, Profile fixture, int extraPort) throws IOException {
        if (android.os.Build.VERSION.SDK_INT < 29) {
            report.putString("portPrompt", "skipped-api-below-29");
            return;
        }
        SshTunnel original = app.tunnel;
        touchFixtureLink("add-port");
        respondToPortPrompt(false);
        checkPage(0, fixture.mappings.get(0), true, "/");
        if (savedSites(store, fixture).size() != 2) throw new IOException("Cancel added a mapping");
        report.putString("portCancelled", "yes");

        touchFixtureLink("add-port");
        respondToPortPrompt(true);
        Mapping expected = new Mapping("Service C", 0, "127.0.0.1", extraPort, false, "/");
        checkPage(2, expected, true, "/?from=service-a#intro");
        if (app.tunnel != original || !original.isConnected() || original.localPort(2) <= 0)
            throw new IOException("Third site did not join the existing tunnel");
        report.putString("sameTunnel", "yes");

        // The page can finish before the title callback has been persisted.
        long deadline = SystemClock.elapsedRealtime() + 10000;
        while (true) {
            List<Mapping> sites = savedSites(store, fixture);
            if (sites.size() == 3) {
                Mapping added = sites.get(2);
                if (added.host.equals(expected.host) && added.port == expected.port && !added.https
                        && !added.autoName && added.name.equals(expected.name)) break;
            }
            if (SystemClock.elapsedRealtime() >= deadline)
                throw new IOException("No persisted title for the new port");
            SystemClock.sleep(100);
        }
        report.putString("autoNamed", "yes");

        touchFixtureLink("detail-link");
        checkPage(2, expected, true, "/detail");
        waitForIdleSync();
        List<Mapping> sites = savedSites(store, fixture);
        if (sites.size() != 3 || !expected.name.equals(sites.get(2).name) || sites.get(2).autoName)
            throw new IOException("A later title overwrote the site name");
        report.putString("titlePreserved", "yes");
    }

    private void checkErrorTitle(ProfileStore store, Profile fixture) throws IOException {
        // Only the disposable fixture may be altered. An error page has a real HTML title
        // but must not prevent the next successful document from naming the site.
        List<Mapping> sites = new ArrayList<>(savedSites(store, fixture));
        if (sites.size() != 3 || sites.get(2).autoName) throw new IOException("Site was not retained");
        Mapping third = sites.get(2);
        sites.set(2, new Mapping("", 0, third.host, third.port, false, "/missing"));
        Profile edited = new Profile(fixture.id, fixture.name, fixture.host, fixture.port, fixture.username, sites);
        runOnMainSync(() -> { app.disconnect(); app.save(edited); });
        tapCard(2);
        awaitTunnel();
        AtomicReference<String> status = new AtomicReference<>();
        waitFor(() -> {
            WebView w = browser();
            if (w == null || w.getProgress() != 100 || w.getUrl() == null || !w.getUrl().endsWith("/missing"))
                return false;
            if ("404".equals(status.get())) return true;
            w.evaluateJavascript("performance.getEntriesByType('navigation')[0].responseStatus", status::set);
            return false;
        }, "Expected the fixture 404");
        if (!savedSites(store, fixture).get(2).autoName) throw new IOException("Named from a 404 page");
        runOnMainSync(() -> browser().loadUrl(BrowserPane.url(third)));
        checkPage(2, third, true, "/");
        waitFor(() -> "Service C".equals(store.load().get(0).mappings.get(2).name), "Recovery title missing");
        report.putString("errorTitleIgnored", "yes");
    }

    private byte[] fixturePassword(File input) throws IOException {
        byte[] buffer = new byte[256];
        try (FileInputStream in = new FileInputStream(input)) {
            int length = 0, count;
            while (length < buffer.length && (count = in.read(buffer, length, buffer.length - length)) > 0)
                length += count;
            if (length == 0 || length == buffer.length) throw new IOException("Invalid fixture input");
            return Arrays.copyOf(buffer, length);
        } finally {
            Arrays.fill(buffer, (byte) 0);
        }
    }

    private void awaitTunnel() {
        waitFor(() -> !app.connecting && app.tunnel != null && app.tunnel.isConnected(),
                "SSH did not connect");
    }

    @Override public void onStart() {
        if (options == null || !options.containsKey("host")) {
            report.putString("error", "Use tools/test_device.py to run the loopback test.");
            finish(Activity.RESULT_CANCELED, report);
            return;
        }
        int code = Activity.RESULT_CANCELED;
        ProfileStore store = new ProfileStore(getTargetContext());
        List<Profile> existing = store.load();
        boolean withPassword = "password".equals(options.getString("auth"));
        String host = options.getString("host");
        boolean reconnect = "true".equals(options.getString("reconnect"));
        boolean temporary = !reconnect && (withPassword || !"true".equals(options.getString("keep")));
        boolean verifySaved = !reconnect && withPassword && "true".equals(options.getString("verifySaved"));
        int sshPort = Integer.parseInt(options.getString("sshPort", "22"));
        String known = store.fingerprint(host, sshPort);
        String id = "smoke-" + host + "-" + sshPort;
        Profile disposable = null;
        byte[] secret = new byte[0];
        try {
            Profile profile;
            File input = null;
            if (reconnect) {
                profile = existing.stream().filter(p -> p.id.equals(id) && p.host.equals(Profile.normalizeHost(host))
                        && p.port == sshPort).findFirst().orElseThrow(() -> new IOException("Missing saved profile"));
                if (known == null) throw new IOException("Missing saved fingerprint");
            } else {
                input = new File(getTargetContext().getCacheDir(), "lantern_input");
                if (!OsConstants.S_ISFIFO(Os.lstat(input.getAbsolutePath()).st_mode))
                    throw new IOException("Missing private pipe");
                if (temporary && existing.stream().anyMatch(p -> p.id.equals(id)))
                    throw new IOException("Temporary profile would replace a saved profile");
                List<Mapping> routes = new ArrayList<>();
                for (String str : options.getString("ports").split(",")) {
                    int port = Integer.parseInt(str);
                    routes.add(new Mapping("Web · " + port, 0, "127.0.0.1", port, false, "/"));
                }
                profile = new Profile(id, temporary ? "本机联调" : "内网服务器",
                        host, sshPort, options.getString("user"), routes);
                profile.validate();
                store.trust(host, sshPort, options.getString("pin"));
                if (temporary) disposable = profile;
            }
            Intent launch = new Intent(getTargetContext(), MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            app = (MainActivity) startActivitySync(launch);
            if (!reconnect || existing.get(0) != profile) runOnMainSync(() -> app.save(profile));
            if (!store.load().get(0).id.equals(id)) throw new IOException("Profile not active");
            List<Mapping> routes = profile.mappings;
            boolean fixture = withPassword && temporary && "127.0.0.1".equals(host)
                    && "demo".equals(profile.username) && routes.size() == 2;
            // Before API 29 there is no WindowInspector to drive the separate login dialog.
            // The fallback connect() opens site 0 automatically.
            int first = fixture && android.os.Build.VERSION.SDK_INT >= 29 ? 1 : 0;
            if (reconnect) {
                tapCard(first);
            } else {
                if (withPassword) secret = fixturePassword(input);
                submit(first, secret, withPassword ? null : Uri.fromFile(input), !temporary || verifySaved);
            }
            awaitTunnel();
            report.putString("authenticated", "yes");
            if (reconnect) report.putString("savedLogin", "yes");
            for (int step = 0; step < routes.size(); step++) {
                int i = (first + step) % routes.size();
                report.putInt("local" + i, app.tunnel.localPort(i));
                if (step > 0) switchSite(i, routes.get(i));
                checkPage(i, routes.get(i), fixture, "/");
                if (fixture && step == 0) exerciseFixtureLink(i, routes.get(i));
                if (fixture && i == 0 && options.containsKey("extraPort"))
                    exerciseNewPort(store, profile, Integer.parseInt(options.getString("extraPort")));
            }
            if (verifySaved) {
                runOnMainSync(app::disconnect);
                tapCard(first);
                awaitTunnel();
                checkPage(first, routes.get(first), fixture, "/");
                report.putString("savedLogin", "yes");
                if (fixture && options.containsKey("extraPort") && android.os.Build.VERSION.SDK_INT >= 29)
                    checkErrorTitle(store, profile);
            }
            code = Activity.RESULT_OK;
        } catch (Exception e) {
            report.putString("error", e instanceof IllegalStateException || e.getClass() == IOException.class
                    ? e.getMessage() : e.getClass().getSimpleName());
        } finally {
            Arrays.fill(secret, (byte) 0);
            if (app != null) runOnMainSync(() -> { app.disconnect(); app.finish(); });
            if (disposable != null) {
                try {
                    new CredentialStore(getTargetContext()).forget(disposable);
                } catch (Exception cleanup) {
                    code = Activity.RESULT_CANCELED;
                    report.putString("error", "Temporary credential cleanup failed");
                } finally {
                    store.save(existing);
                    if (known == null) store.forget(host, sshPort);
                }
            }
            finish(code, report);
        }
    }
}
