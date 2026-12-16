package dev.lantern.browser;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.net.Uri;
import android.net.http.SslError;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.webkit.ProxyConfig;
import androidx.webkit.ProxyController;
import androidx.webkit.WebViewFeature;

import org.json.JSONArray;
import org.json.JSONException;

import java.io.ByteArrayInputStream;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.function.IntConsumer;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static dev.lantern.browser.Ui.*;

final class BrowserPane {
    private final MainActivity activity;
    // WebView calls shouldInterceptRequest on its own thread.
    private volatile Profile profile;
    private final int port;
    private WebView web;
    private TextView address, title, error;
    private ImageView back, forward;
    private ProgressBar progress;
    private LinearLayout failure, missingResource;
    private TextView resourceLabel;
    private AlertDialog addDialog;
    private final Set<String> notices = new HashSet<>();
    private boolean finished, failed;
    private volatile int navigation;
    private boolean ready;
    private int selected;

    BrowserPane(MainActivity activity, Profile profile, int port) {
        this.activity = activity;
        this.profile = profile;
        this.port = port;
    }

    static String url(Mapping mapping) { return WebTarget.origin(mapping) + mapping.path; }

    void updateProfile(Profile updated) {
        profile = updated;
        title.setText(updated.mappings.get(selected).name);
    }

    @SuppressLint("SetJavaScriptEnabled")
    void start(int index, boolean firstPage) {
        Ui ui = activity.ui;
        LinearLayout screen = ui.column();
        LinearLayout top = ui.row();
        ui.pad(top, 4, 6);
        ui.add(top, ui.action(Glyph.CLOSE, "关闭网页", activity::home), 46, 46, 0);
        LinearLayout location = ui.row();
        ui.pad(location, 10, 6);
        ui.add(location, ui.icon(Glyph.WEB, GREEN, 0, 0), 19, 19, 0);
        ui.gap(location, 9);
        LinearLayout heading = ui.column();
        Mapping initial = profile.mappings.get(index);
        title = ui.line(initial.name, 14, INK, true);
        address = ui.line(url(initial), 12, GREEN, false);
        heading.addView(title);
        ui.gap(heading, 2);
        heading.addView(address);
        ui.fill(location, heading);
        ui.gap(location, 6);
        ui.add(location, ui.icon(Glyph.EDIT, MUTED, 0, 0), 15, 15, 0);
        ui.touch(location, WHITE, 16, this::editAddress);
        ui.fill(top, location);
        ui.add(top, ui.action(Glyph.REFRESH, "刷新网页", this::refresh), 48, 48, 0);
        screen.addView(top);
        progress = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        ui.add(screen, progress, MATCH_PARENT, 3, 0);

        FrameLayout page = new FrameLayout(activity);
        ui.add(screen, page, MATCH_PARENT, 0, 1);
        web = new WebView(activity);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowContentAccess(false);
        settings.setAllowFileAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false);
        web.setWebViewClient(new Client());
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onReceivedTitle(WebView view, String ignored) {
                if (view == web && finished) readTitle(view);
            }
            @Override public void onProgressChanged(WebView view, int value) {
                progress.setProgress(value);
                progress.setVisibility(value < 100 ? View.VISIBLE : View.INVISIBLE);
                controls();
            }
        });
        page.addView(web, MATCH_PARENT, MATCH_PARENT);
        failure = ui.column();
        failure.setGravity(Gravity.CENTER);
        ui.pad(failure, 25, 20);
        failure.setBackgroundColor(WHITE);
        failure.addView(ui.text("网页无法打开", 20, INK, true));
        ui.gap(failure, 12);
        error = ui.text("", 14, MUTED, false);
        error.setGravity(Gravity.CENTER);
        failure.addView(error);
        ui.gap(failure, 18);
        failure.addView(ui.button("重新打开", GREEN, WHITE, () -> load(selected)));
        failure.setVisibility(View.GONE);
        page.addView(failure, MATCH_PARENT, MATCH_PARENT);

        missingResource = ui.row();
        missingResource.setBackgroundColor(PALE);
        missingResource.setPadding(ui.dp(14), 0, ui.dp(4), 0);
        resourceLabel = ui.line("", 13, GREEN, true);
        ui.fill(missingResource, resourceLabel);
        missingResource.addView(ui.button("添加端口", 0, GREEN, () -> {
            WebTarget target = (WebTarget) missingResource.getTag();
            missingResource.setVisibility(View.GONE);
            if (target != null) offer(target, true);
        }));
        ui.add(missingResource, ui.action(Glyph.CLOSE, "忽略缺少的端口",
                () -> missingResource.setVisibility(View.GONE)), 44, 44, 0);
        missingResource.setVisibility(View.GONE);
        screen.addView(missingResource);

        LinearLayout nav = ui.row();
        ui.pad(nav, 10, 4);
        back = ui.action(Glyph.LEFT, "上一页", () -> { if (web.canGoBack()) web.goBack(); });
        forward = ui.action(Glyph.RIGHT, "下一页", () -> { if (web.canGoForward()) web.goForward(); });
        for (View item : new View[]{back, forward, ui.action(Glyph.HOME, "站点首页", () -> load(selected))}) {
            ui.add(nav, item, 0, 48, 1);
        }
        LinearLayout sites = ui.row();
        ui.pad(sites, 15, 0);
        ui.add(sites, ui.icon(Glyph.ROUTE, GREEN, 0, 0), 18, 18, 0);
        ui.gap(sites, 6);
        sites.addView(ui.text("站点", 14, GREEN, true));
        sites.setContentDescription("切换站点");
        ui.touch(sites, PALE, 16, () -> chooseSite(activity, profile, selected, this::load));
        ui.add(nav, sites, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 42, 0);
        screen.addView(nav);
        activity.show(screen, this::back);
        controls();
        selected = index;
        try {
            ProxyConfig config = new ProxyConfig.Builder().addProxyRule("socks://127.0.0.1:" + port)
                    .removeImplicitRules().build();
            // No direct fallback. Never start a navigation before the override is applied.
            if (WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                ProxyController.getInstance().setProxyOverride(config, activity::runOnUiThread, () -> {
                    if (web == null) return;
                    if (firstPage) {
                        // Also cover a previous process that was killed before disconnect.
                        WebStorage.getInstance().deleteAllData();
                        CookieManager.getInstance().removeAllCookies(ignored -> begin());
                    } else begin();
                });
            } else fail("请更新 Android System WebView 后使用隧道浏览");
        } catch (IllegalArgumentException | UnsupportedOperationException e) {
            fail("当前 WebView 不支持设置隧道代理，请更新系统 WebView。");
        }
    }

    private void begin() {
        if (web == null) return;
        ready = true;
        load(selected);
    }

    private void editAddress() {
        if (!ready || web == null) return;
        Ui ui = activity.ui;
        LinearLayout fields = ui.column();
        ui.pad(fields, 22, 12);
        EditText input = ui.field(fields, "输入网址、端口号或以 / 开头的路径",
                web.getUrl(), "/dashboard", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setSelectAllOnFocus(true);
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle("打开网址")
                .setView(fields).setNegativeButton("取消", null).setPositiveButton("打开", null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (web == null) { dialog.dismiss(); return; }
            WebTarget target = WebTarget.fromInput(input.getText().toString(), profile.mappings.get(selected));
            if (target == null) {
                input.setError("请输入有效的 HTTP 或 HTTPS 地址，例如 8080 或 127.0.0.1:8080");
                return;
            }
            dialog.dismiss();
            if (target.match(profile) == -1) offer(target, false);
            else web.loadUrl(target.url);
        });
    }

    private void controls() {
        if (web == null || back == null) return;
        back.setEnabled(web.canGoBack());
        back.setAlpha(back.isEnabled() ? 1f : .3f);
        forward.setEnabled(web.canGoForward());
        forward.setAlpha(forward.isEnabled() ? 1f : .3f);
    }

    static void chooseSite(MainActivity activity, Profile profile, int selected, IntConsumer open) {
        String[] names = new String[profile.mappings.size()];
        for (int i = 0; i < names.length; i++) {
            Mapping site = profile.mappings.get(i);
            names[i] = site.name + "\n" + WebTarget.origin(site);
        }
        new AlertDialog.Builder(activity).setTitle(selected < 0 ? "选择站点" : "切换站点")
                .setSingleChoiceItems(names, selected, (dialog, i) -> {
                    dialog.dismiss();
                    open.accept(i);
                }).setNegativeButton("取消", null).show();
    }

    private void load(int index) {
        if (web == null || !ready) return;
        Mapping mapping = profile.mappings.get(index);
        selected = index;
        title.setText(mapping.name);
        address.setText(url(mapping));
        failure.setVisibility(View.GONE);
        web.loadUrl(url(mapping));
    }

    private void refresh() {
        if (failure.getVisibility() == View.VISIBLE) load(selected);
        else if (ready) web.reload();
    }

    private void back() {
        if (web.canGoBack()) web.goBack();
        else activity.home();
    }

    private int match(Uri uri) {
        if (uri.getUserInfo() != null || uri.getHost() == null) return -1;
        boolean https = "https".equalsIgnoreCase(uri.getScheme());
        if (!https && !"http".equalsIgnoreCase(uri.getScheme())) return -1;
        int p = uri.getPort();
        return WebTarget.match(profile, uri.getHost(), p == -1 ? (https ? 443 : 80) : p, https);
    }

    private void offer(WebTarget target, boolean resource) {
        if (web == null || !ready || addDialog != null || target.match(profile) != -1) return;
        Ui ui = activity.ui;
        LinearLayout fields = ui.column();
        ui.pad(fields, 23, 10);
        fields.addView(ui.text("此地址还没有映射到当前 SSH 连接。", 14, MUTED, false));
        ui.gap(fields, 12);
        TextView endpoint = ui.text(target.origin, 16, GREEN, true);
        endpoint.setBackground(ui.box(PALE, 12, 0));
        ui.pad(endpoint, 12, 12);
        fields.addView(endpoint);
        ui.gap(fields, 14);
        EditText name = ui.field(fields, "站点名称（可选）", "", "留空时使用首次打开的网页标题", 0);
        ui.gap(fields, 12);
        fields.addView(ui.text(resource ? "将保存映射并刷新当前页面。"
                : "将自动分配本地端口、保存站点并打开原网址。", 13, MUTED, false));
        int visit = navigation;
        addDialog = new AlertDialog.Builder(activity).setTitle("添加端口映射？")
                .setView(ui.scroll(fields)).setNegativeButton("取消", null)
                .setPositiveButton(resource ? "添加并刷新" : "添加并打开", null)
                .setOnDismissListener(d -> addDialog = null).show();
        addDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            Mapping mapping = target.mapping(name.getText().toString(), resource);
            try { mapping.validate(); }
            catch (IllegalArgumentException invalid) { name.setError(invalid.getMessage()); return; }
            addDialog.dismiss();
            activity.addSite(this, mapping, index -> {
                if (web == null || navigation != visit) return;
                missingResource.setVisibility(View.GONE);
                if (resource) web.reload();
                else {
                    selected = index;
                    failure.setVisibility(View.GONE);
                    web.loadUrl(target.url);
                }
            });
        });
    }

    private void unmapped(WebResourceRequest request) {
        WebTarget target = WebTarget.parse(request.getUrl().toString());
        if (target == null) return;
        boolean main = request.isForMainFrame();
        int visit = navigation;
        activity.runOnUiThread(() -> {
            if (web == null || navigation != visit || target.match(profile) >= 0) return;
            if (main && "GET".equalsIgnoreCase(request.getMethod())) {
                offer(target, false);
            } else if (!main && Profile.hostKey(profile.mappings.get(selected).host).equals(Profile.hostKey(target.host))
                    && missingResource.getVisibility() != View.VISIBLE && notices.add(target.origin)) {
                // A blocked asset must never take over the page or trigger a background forward.
                resourceLabel.setText(activity.getString(R.string.missing_port, target.port));
                missingResource.setTag(target);
                missingResource.setVisibility(View.VISIBLE);
            }
        });
    }

    private void readTitle(WebView view) {
        int index = selected;
        Mapping original = profile.mappings.get(index);
        if (failed || !finished || !original.autoName || view.getUrl() == null
                || match(Uri.parse(view.getUrl())) < 0) return;
        int visit = navigation;
        // Read the current document, not a transient WebView title left over from the last tab.
        view.evaluateJavascript("(function(){var n=performance.getEntriesByType('navigation')[0];"
                + "return [location.href,document.title.slice(0,512),n&&n.responseStatus||0];})()", result -> {
            if (view != web || failed || !finished || visit != navigation || index != selected || result == null) return;
            try {
                JSONArray values = new JSONArray(result);
                int status = values.getInt(2);
                if (status != 0 && (status < 200 || status >= 300)) return;
                Uri location = Uri.parse(values.getString(0));
                int current = match(location);
                if (current < 0 || current != WebTarget.match(profile, original.host, original.port, original.https)) return;
                activity.nameSite(this, index, original, values.getString(1));
            } catch (JSONException ignored) {
                // No committed document, e.g. a navigation superseded this callback.
            }
        });
    }

    private void fail(String message) {
        error.setText(message);
        failure.setVisibility(View.VISIBLE);
    }

    private final class Client extends WebViewClient {
        @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            if (view == web) {
                ((FrameLayout) view.getParent()).removeView(view);
                web = null;
                view.destroy();
                activity.home();
                activity.message("网页进程已关闭，请重新打开映射");
            }
            return true;
        }

        @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            if (match(request.getUrl()) != -1) return false;
            unmapped(request);
            return true;
        }

        @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            Uri uri = request.getUrl();
            if (match(uri) >= 0 || "data".equals(uri.getScheme()) || "blob".equals(uri.getScheme())) return null;
            unmapped(request);
            return new WebResourceResponse("text/plain", "utf-8", 403, "Not mapped",
                    Collections.emptyMap(), new ByteArrayInputStream(new byte[0]));
        }

        @Override public void onPageStarted(WebView view, String url, Bitmap favicon) {
            navigation++;
            finished = failed = false;
            notices.clear();
            missingResource.setVisibility(View.GONE);
            failure.setVisibility(View.GONE);
            Uri uri = Uri.parse(url);
            int index = match(uri);
            if (index >= 0) {
                Mapping target = profile.mappings.get(index);
                Mapping previous = profile.mappings.get(selected);
                if (!previous.host.equals(target.host) || previous.port != target.port || previous.https != target.https)
                    selected = index;
                title.setText(profile.mappings.get(selected).name);
                address.setText(activity.getString(R.string.site_address, uri.getScheme(), uri.getAuthority(), uri.getPath()));
            }
        }

        @Override public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
            Uri uri = Uri.parse(url);
            if (match(uri) >= 0) address.setText(uri.buildUpon().clearQuery().fragment(null).build().toString());
            controls();
        }

        @Override public void onPageFinished(WebView view, String url) {
            controls();
            if (view == web && url != null && url.equals(view.getUrl())) {
                finished = true;
                readTitle(view);
            }
        }

        @Override public void onReceivedHttpError(WebView view, WebResourceRequest request,
                                                  WebResourceResponse response) {
            if (request.isForMainFrame()) failed = true;
        }

        @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError why) {
            if (request.isForMainFrame()) {
                failed = true;
                if (match(request.getUrl()) < 0) unmapped(request);
                fail("请检查目标服务、SSH 转发权限和协议。\n" + why.getDescription());
            }
        }

        @Override public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError why) {
            handler.cancel();
            failed = true;
            fail("HTTPS 证书验证失败，请检查域名和证书。");
        }
    }

    void destroy() {
        ready = false;
        if (addDialog != null) addDialog.dismiss();
        if (web != null) {
            web.stopLoading();
            ((FrameLayout) web.getParent()).removeView(web);
            web.destroy();
            web = null;
        }
    }

    static void clearSession() {
        CookieManager.getInstance().removeAllCookies(null);
        WebStorage.getInstance().deleteAllData();
        // Leave the now-closed loopback override in place until the next mapped session.
    }
}
