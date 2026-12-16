package dev.lantern.browser;

import android.app.AlertDialog;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static dev.lantern.browser.Ui.*;

final class ProfileEditor {
    private final MainActivity activity;
    private final Ui ui;
    private final Profile original;
    private final List<MappingForm> forms = new ArrayList<>();
    private final LinearLayout mappings;
    private final EditText title, host, port, user;
    private final ScrollView scroll;
    private static final int NUMBER = InputType.TYPE_CLASS_NUMBER;

    ProfileEditor(MainActivity activity, Profile original) {
        this.activity = activity;
        this.original = original;
        ui = activity.ui;
        boolean fresh = original == null;
        LinearLayout screen = ui.column();
        LinearLayout bar = ui.bar(fresh ? "新建连接" : "编辑连接", activity::home);
        bar.addView(ui.button("保存", 0, GREEN, this::save));
        screen.addView(bar);
        LinearLayout body = ui.column();
        ui.pad(body, 16, 4);
        scroll = ui.scroll(body);
        ui.add(screen, scroll, MATCH_PARENT, 0, 1);

        LinearLayout ssh = ui.card();
        body.addView(ssh);
        heading(ssh, Glyph.SERVER, "SSH 服务器");
        ui.gap(ssh, 16);
        title = ui.field(ssh, "连接名称", fresh ? "" : original.name, "例如 开发环境", 0);
        ui.gap(ssh, 14);
        LinearLayout[] address = pair(ssh);
        host = ui.field(address[0], "主机", fresh ? "" : original.host, "IP 地址或域名", 0);
        port = ui.field(address[1], "SSH 端口", fresh ? "" : "" + original.port, "22", NUMBER);
        ui.gap(ssh, 14);
        user = ui.field(ssh, "用户名", fresh ? "" : original.username, "连接时再输入密码或选择私钥", 0);
        if (!fresh && activity.credentials.has(original)) {
            LinearLayout saved = ui.row();
            ui.gap(ssh, 10);
            ui.add(saved, ui.icon(Glyph.LOCK, GREEN, 0, 0), 17, 17, 0);
            ui.gap(saved, 6);
            ui.fill(saved, ui.text("已记住登录凭据", 14, GREEN, true));
            saved.addView(ui.button("清除凭据", 0, RED, () ->
                    new AlertDialog.Builder(activity).setTitle("清除登录凭据？")
                            .setMessage("连接和站点配置会保留，下次打开站点需要重新输入密码或选择私钥。")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("清除", (d,w) -> activity.forgetLogin(original, () -> {
                                saved.setVisibility(View.GONE);
                                activity.message("已清除登录凭据");
                            })).show()));
            ssh.addView(saved);
        }
        ui.gap(body, 20);
        LinearLayout label = ui.row();
        ui.fill(label, ui.text("内网站点", 19, INK, true));
        label.addView(ui.button("＋ 添加站点", 0, GREEN, this::append));
        body.addView(label);
        body.addView(ui.text("每个站点对应一条端口映射。目标主机由 SSH 服务器访问，本地端口可留空。", 13, MUTED, false));
        ui.gap(body, 12);
        mappings = ui.column();
        body.addView(mappings);
        if (fresh) addMapping(null);
        else for (Mapping m : original.mappings) addMapping(m);
        body.addView(ui.button("＋ 添加站点", PALE, GREEN, this::append), MATCH_PARENT, WRAP_CONTENT);
        ui.gap(body, 14);
        body.addView(ui.button("保存连接", GREEN, WHITE, this::save), MATCH_PARENT, WRAP_CONTENT);
        if (!fresh) {
            ui.gap(body, 10);
            body.addView(ui.button("查看主机指纹", 0, MUTED, () -> activity.showPin(original)));
            body.addView(ui.button("删除连接", 0, RED, () ->
                    new AlertDialog.Builder(activity).setTitle("删除「" + original.name + "」？")
                            .setMessage("将一并删除该连接的所有站点和保存的登录凭据。")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("删除", (d, w) -> activity.delete(original)).show()));
        }
        ui.gap(body, 32);
        activity.show(screen, activity::home);
    }

    private void heading(LinearLayout parent, String path, String title) {
        LinearLayout l = ui.row();
        ui.add(l, ui.icon(path, GREEN, 0, 0), 21, 21, 0);
        ui.gap(l, 10);
        l.addView(ui.text(title, 17, INK, true));
        parent.addView(l);
    }

    private LinearLayout[] pair(LinearLayout parent) {
        LinearLayout row = ui.row(), a = ui.column(), b = ui.column();
        ui.fill(row, a);
        ui.gap(row, 10);
        ui.add(row, b, 96, WRAP_CONTENT, 0);
        parent.addView(row);
        return new LinearLayout[]{a, b};
    }

    private void addMapping(Mapping m) {
        MappingForm f = new MappingForm(m);
        forms.add(f);
        mappings.addView(f.card);
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) f.card.getLayoutParams();
        lp.bottomMargin = ui.dp(12);
        renumber();
    }

    private void append() {
        addMapping(null);
        View last = forms.get(forms.size() - 1).card;
        scroll.post(() -> scroll.smoothScrollTo(0, mappings.getTop() + last.getTop()));
    }

    private void renumber() {
        int i = 1;
        for (MappingForm f : forms) {
            f.label.setText(activity.getString(R.string.mapping_number, i++));
            f.remove.setVisibility(forms.size() > 1 ? View.VISIBLE : View.GONE);
        }
    }

    private static String value(EditText field) { return field.getText().toString().trim(); }

    private static int number(EditText field, int fallback) {
        String text = value(field);
        if (text.isEmpty()) return fallback;
        try { return Integer.parseInt(text); }
        catch (NumberFormatException e) { throw new IllegalArgumentException("请输入有效的端口号"); }
    }

    private void save() {
        try {
            List<Mapping> list = new ArrayList<>();
            for (MappingForm f : forms) list.add(f.mapping());
            Profile p = new Profile(original == null ? UUID.randomUUID().toString() : original.id,
                    value(title), value(host), number(port, 22), value(user), list);
            p.validate();
            activity.save(p);
        } catch (IllegalArgumentException e) {
            activity.message(e.getMessage());
        }
    }

    private final class MappingForm {
        final LinearLayout card = ui.card();
        final EditText name, remote, targetPort, local, path;
        final Switch tls;
        final TextView label;
        final View remove;

        MappingForm(Mapping m) {
            LinearLayout top = ui.row();
            label = ui.text("", 16, INK, true);
            ui.fill(top, label);
            tls = new Switch(activity);
            tls.setText(R.string.https_label);
            tls.setSwitchPadding(ui.dp(8));
            tls.setTextSize(13);
            tls.setTextColor(GREEN);
            tls.setChecked(m != null && m.https);
            tls.setMinHeight(ui.dp(40));
            top.addView(tls);
            remove = ui.action(Glyph.DELETE, "删除站点", () -> {
                forms.remove(this);
                mappings.removeView(card);
                renumber();
            });
            ui.add(top, remove, 44, 44, 0);
            card.addView(top);
            ui.gap(card, 10);
            name = ui.field(card, "站点名称", m == null || m.autoName ? "" : m.name,
                    "留空，首次打开后使用网页标题", 0);
            ui.gap(card, 14);
            LinearLayout[] address = pair(card);
            remote = ui.field(address[0], "目标主机", m == null ? "" : m.host, "127.0.0.1", 0);
            targetPort = ui.field(address[1], "目标端口", m == null ? "" : "" + m.port, "80", NUMBER);
            targetPort.setHint(tls.isChecked() ? "443" : "80");
            tls.setOnCheckedChangeListener((v, checked) -> targetPort.setHint(checked ? "443" : "80"));
            ui.gap(card, 14);
            LinearLayout[] route = pair(card);
            path = ui.field(route[0], "网页路径", m == null ? "" : m.path, "/", 0);
            local = ui.field(route[1], "本地端口", m == null || m.localPort == 0 ? "" : "" + m.localPort,
                    "自动", NUMBER);
        }

        Mapping mapping() {
            int port = number(targetPort, tls.isChecked() ? 443 : 80);
            return new Mapping(value(name),
                    number(local, 0), value(remote).isEmpty() ? "127.0.0.1" : value(remote), port,
                    tls.isChecked(), value(path));
        }
    }
}
