package dev.lantern.browser;

import android.app.AlertDialog;
import android.net.Uri;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static dev.lantern.browser.Ui.*;

final class LoginDialog {
    private final AlertDialog dialog;
    private final TextView passwordMode, keyMode, pick;
    private final LinearLayout passwordFields, keyFields;
    private final EditText password, passphrase;
    private Uri key;
    private boolean useKey;

    LoginDialog(MainActivity activity, Profile profile, Runnable chooser) {
        Ui ui = activity.ui;
        LinearLayout inputs = ui.column();
        ui.pad(inputs, 23, 10);
        inputs.addView(ui.text(profile.username + "@" + profile.host + " · " + profile.port, 14, MUTED, false));
        ui.gap(inputs, 16);
        LinearLayout choice = ui.row();
        passwordMode = ui.button("密码", PALE, GREEN, () -> switchMode(false));
        keyMode = ui.button("私钥", FIELD, MUTED, () -> switchMode(true));
        ui.fill(choice, passwordMode);
        ui.gap(choice, 8);
        ui.fill(choice, keyMode);
        inputs.addView(choice);
        ui.gap(inputs, 16);
        passwordFields = ui.column();
        keyFields = ui.column();
        int type = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;
        password = ui.field(passwordFields, "SSH 密码", "", "输入密码", type);
        pick = ui.button("选择私钥文件", GREEN, WHITE, chooser);
        keyFields.addView(pick);
        ui.gap(keyFields, 14);
        passphrase = ui.field(keyFields, "私钥口令", "", "未加密可留空", type);
        inputs.addView(passwordFields);
        inputs.addView(keyFields);
        inputs.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        ui.gap(inputs, 10);
        CheckBox remember = new CheckBox(activity);
        remember.setText(R.string.remember_login);
        remember.setChecked(true);
        remember.setTextColor(INK);
        remember.setTextSize(14);
        remember.setMinHeight(ui.dp(44));
        inputs.addView(remember);
        inputs.addView(ui.text("在本机加密保存，今后点站点即可打开。取消勾选则仅使用一次。", 12, MUTED, false));
        switchMode(false);
        dialog = new AlertDialog.Builder(activity).setTitle("连接「" + profile.name + "」")
                .setView(ui.scroll(inputs)).setPositiveButton("连接并打开", null).setNegativeButton("取消", null)
                .setOnDismissListener(d -> {
                    password.getText().clear();
                    passphrase.getText().clear();
                    key = null;
                }).create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (useKey && key == null) { activity.message("请选择私钥文件"); return; }
            if (!useKey && password.length() == 0) { password.setError("请输入 SSH 密码"); return; }
            ByteBuffer encoded = StandardCharsets.UTF_8.encode(CharBuffer.wrap((useKey ? passphrase : password).getText()));
            byte[] secret = new byte[encoded.remaining()];
            encoded.get(secret);
            if (encoded.hasArray()) Arrays.fill(encoded.array(), (byte) 0);
            activity.connect(secret, useKey ? key : null, remember.isChecked());
            dialog.dismiss();
        }));
    }

    void show() {
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }

    void selectKey(Uri value) {
        key = value;
        switchMode(true);
        String path = value.getLastPathSegment();
        pick.setText(path == null ? "已选择私钥" : "已选  " + path.substring(path.lastIndexOf('/') + 1));
    }

    private void switchMode(boolean useKey) {
        this.useKey = useKey;
        passwordFields.setVisibility(useKey ? View.GONE : View.VISIBLE);
        keyFields.setVisibility(useKey ? View.VISIBLE : View.GONE);
        passwordMode.setTextColor(useKey ? MUTED : GREEN);
        keyMode.setTextColor(useKey ? GREEN : MUTED);
        passwordMode.setBackgroundTintList(android.content.res.ColorStateList.valueOf(useKey ? FIELD : PALE));
        keyMode.setBackgroundTintList(android.content.res.ColorStateList.valueOf(useKey ? PALE : FIELD));
    }
}
