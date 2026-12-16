package dev.lantern.browser;

import android.app.AlertDialog;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static dev.lantern.browser.Ui.*;

final class Dashboard {
    private final MainActivity activity;
    private final Ui ui;
    private final Profile current;
    private final boolean online, busy;
    private final List<Profile> profiles;

    Dashboard(MainActivity activity, List<Profile> profiles) {
        this.activity = activity;
        ui = activity.ui;
        this.profiles = profiles;
        current = profiles.isEmpty() ? null : profiles.get(0);
        online = activity.tunnel != null;
        busy = activity.connecting;
        LinearLayout content = ui.column();
        ui.pad(content, 18, 0);
        LinearLayout bar = ui.row();
        ImageView mark = new ImageView(activity);
        mark.setImageResource(R.drawable.ic_lantern);
        ui.add(bar, mark, 32, 32, 0);
        ui.gap(bar, 10);
        ui.fill(bar, ui.line("内网灯塔", 21, INK, true));
        if (current != null && !online && !busy) {
            if (profiles.size() > 1) ui.add(bar, ui.action(Glyph.SWITCH, "切换连接", this::choose), 44, 46, 0);
            ui.add(bar, ui.action(Glyph.PLUS, "新建连接", () -> edit(null)), 44, 46, 0);
        }
        ui.add(bar, ui.action(Glyph.HELP, "使用帮助", this::help), 44, 46, 0);
        ui.add(content, bar, MATCH_PARENT, 74, 0);
        content.addView(hero(), MATCH_PARENT, WRAP_CONTENT);
        ui.gap(content, 24);
        if (current == null) introduction(content);
        else mappings(content);
        ui.gap(content, 30);
        activity.show(ui.scroll(content), activity::exit);
    }

    private void edit(Profile profile) { new ProfileEditor(activity, profile); }

    private void choose() {
        String[] names = new String[profiles.size()];
        for (int i = 0; i < names.length; i++) {
            Profile p = profiles.get(i);
            names[i] = p.name + "\n" + p.username + "@" + p.host;
        }
        new AlertDialog.Builder(activity).setTitle("切换 SSH 连接")
                .setSingleChoiceItems(names, 0, (d, i) -> { d.dismiss(); activity.save(profiles.get(i)); })
                .setNegativeButton("取消", null)
                .setPositiveButton("新建连接", (d, which) -> edit(null)).show();
    }

    private FrameLayout hero() {
        FrameLayout frame = new FrameLayout(activity);
        frame.setBackground(ui.box(0xff10443f, 24, 0));
        frame.setClipToOutline(true);
        frame.addView(new HarborView(activity), MATCH_PARENT, MATCH_PARENT);
        LinearLayout panel = ui.column();
        ui.pad(panel, 20, 20);
        LinearLayout pill = ui.row();
        ui.pad(pill, 10, 5);
        pill.setBackground(ui.box(0x24ffffff, 16, 0));
        View led = new View(activity);
        led.setBackground(ui.box(online ? MINT : busy ? 0xffffdf91 : 0xffafcfc6, 8, 0));
        ui.add(pill, led, 7, 7, 0);
        ui.gap(pill, 6);
        pill.addView(ui.text(online ? "已连接" : busy ? "连接中…" : "未连接", 12, WHITE, true));
        panel.addView(pill, WRAP_CONTENT, WRAP_CONTENT);
        ui.gap(panel, 16);
        TextView title = ui.line(current == null ? "访问内网" : current.name, 26, WHITE, true);
        title.setPadding(0, 0, ui.dp(85), 0);
        panel.addView(title);
        ui.gap(panel, 5);
        TextView info = ui.line(current == null ? "通过 SSH 隧道打开内网页面" :
                current.username + "@" + current.host + " · " + current.port, 13, 0xffd1e7e0, false);
        info.setPadding(0, 0, ui.dp(69), 0);
        panel.addView(info);
        ui.gap(panel, 23);
        LinearLayout controls = ui.row();
        String label = current == null ? "＋ 新建连接" : online ? "断开连接" : busy ? "取消连接" : "打开浏览器";
        TextView action = ui.button(label, MINT, 0xff103e32, () -> {
            if (current == null) edit(null);
            else if (online || busy) activity.disconnect();
            else if (current.mappings.size() == 1) activity.openSite(0);
            else BrowserPane.chooseSite(activity, current, -1, activity::openSite);
        });
        action.setMinWidth(ui.dp(112));
        controls.addView(action);
        if (current != null && !online && !busy) {
            ui.gap(controls, 10);
            ImageView edit = ui.icon(Glyph.EDIT, WHITE, 0, 12);
            edit.setContentDescription("编辑连接");
            ui.touch(edit, 0x26ffffff, 14, () -> edit(current));
            ui.add(controls, edit, 46, 46, 0);
        }
        panel.addView(controls);
        frame.addView(panel, MATCH_PARENT, WRAP_CONTENT);
        return frame;
    }

    private void introduction(LinearLayout body) {
        body.addView(ui.text("快速开始", 19, INK, true));
        ui.gap(body, 14);
        LinearLayout card = ui.card();
        body.addView(card);
        step(card, Glyph.SERVER, "添加 SSH 服务器", "填写主机、端口和用户名", PALE, GREEN);
        ui.divider(card, 15);
        step(card, Glyph.ROUTE, "添加内网站点", "填写服务器能访问的地址和端口", 0xffe9eefe, 0xff4968ac);
        ui.divider(card, 15);
        step(card, Glyph.WEB, "在内置浏览器打开", "点选站点，登录后直接浏览", 0xffffefdc, 0xffa05a1f);
        ui.gap(body, 21);
        LinearLayout note = ui.row();
        note.setGravity(Gravity.CENTER);
        ui.add(note, ui.icon(Glyph.LOCK, MUTED, 0, 0), 14, 14, 0);
        ui.gap(note, 6);
        note.addView(ui.text("可在本机加密保存 SSH 登录凭据", 12, MUTED, false));
        body.addView(note);
    }

    private void step(LinearLayout card, String glyph, String title, String hint, int bg, int fg) {
        LinearLayout row = ui.row();
        ui.add(row, ui.icon(glyph, fg, bg, 11), 44, 44, 0);
        ui.gap(row, 14);
        LinearLayout labels = ui.column();
        labels.addView(ui.text(title, 16, INK, true));
        ui.gap(labels, 5);
        labels.addView(ui.text(hint, 13, MUTED, false));
        ui.fill(row, labels);
        card.addView(row);
    }

    private void mappings(LinearLayout body) {
        LinearLayout heading = ui.row();
        heading.addView(ui.text("内置浏览器", 19, INK, true));
        ui.gap(heading, 8);
        TextView count = ui.text("" + current.mappings.size(), 13, GREEN, true);
        count.setBackground(ui.box(PALE, 12, 0));
        ui.pad(count, 8, 2);
        heading.addView(count);
        ui.fill(heading, new View(activity));
        if (!online && !busy) heading.addView(ui.button("管理站点", 0, GREEN, () -> edit(current)));
        body.addView(heading);
        ui.gap(body, online || busy ? 14 : 6);
        int i = 0;
        for (Mapping m : current.mappings) {
            final int index = i++;
            LinearLayout item = ui.row();
            ui.pad(item, 14, 16);
            ui.add(item, ui.icon(m.https ? Glyph.LOCK : Glyph.WEB, GREEN, PALE, 10), 42, 42, 0);
            ui.gap(item, 12);
            LinearLayout labels = ui.column();
            labels.addView(ui.line(m.name, 16, INK, true));
            ui.gap(labels, 4);
            labels.addView(ui.line(BrowserPane.url(m), 13, MUTED, false));
            if (online || m.localPort != 0) {
                ui.gap(labels, 4);
                int port = online ? activity.tunnel.localPort(index) : m.localPort;
                labels.addView(ui.line("本地  127.0.0.1:" + port, 12, online ? GREEN : MUTED, false));
            }
            ui.fill(item, labels);
            ui.gap(item, 6);
            if (!busy) {
                TextView open = ui.line("浏览", 14, GREEN, true);
                item.addView(open);
                ui.add(item, ui.icon(Glyph.RIGHT, GREEN, 0, 3), 22, 22, 0);
                item.setTag("site_" + index);
                item.setContentDescription("在内置浏览器打开 " + m.name);
                ui.touch(item, WHITE, 18, () -> activity.openSite(index));
            } else item.setBackground(ui.box(WHITE, 18, 0));
            body.addView(item);
            ui.gap(body, 12);
        }
        if (!online && !busy) {
            ui.gap(body, 6);
            boolean saved = activity.credentials.has(current);
            LinearLayout hint = ui.row();
            hint.setGravity(Gravity.CENTER);
            ui.add(hint, ui.icon(Glyph.LOCK, saved ? GREEN : MUTED, 0, 0), 14, 14, 0);
            ui.gap(hint, 6);
            hint.addView(ui.text(saved ? "已记住登录凭据，点站点即可浏览" : "首次打开站点时登录 SSH",
                    13, saved ? GREEN : MUTED, false));
            body.addView(hint);
            if (profiles.size() > 1) body.addView(ui.button("切换连接  ·  " + profiles.size() + " 个已保存", 0, GREEN, this::choose));
        }
    }

    private void help() {
        new AlertDialog.Builder(activity).setTitle("如何访问内网？")
                .setMessage("1. 新建连接，填写 SSH 服务器和用户名。连接时输入密码，或选择私钥文件。首次连接请向管理员核对指纹。\n\n"
                        + "2. 为每个网站添加映射。例如网站运行在 SSH 服务器的 8080 端口，目标主机填 127.0.0.1，目标端口填 8080，本地端口留空即可。\n\n"
                        + "3. 点站点即可在内置浏览器打开。点击地址栏修改路径，底栏可切换站点。用到其他域名或端口时请添加对应映射。\n\n"
                        + "勾选「记住登录凭据」后，下次打开站点会自动登录 SSH。断开后可从编辑页清除凭据。")
                .setPositiveButton("知道了", null).show();
    }
}
