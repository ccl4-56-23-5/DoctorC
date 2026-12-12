package local.bookdoctorc;

import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

final class LanSettings {
    final LinearLayout view;
    private final MainActivity activity;
    private final ShelfUi ui;
    private final LanShare share;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable observer = this::render;
    private final Runnable ticker = this::tickCountdown;
    private final LinearLayout devices, warningBox, codeCard;
    private final TextView statusTitle, statusSub, warningText, codeValue, codeTimer, generate, batterySettings;
    private final View statusDot;
    private final Switch enabled;
    private boolean updating, joining, closed;
    private String lastCodeValue;

    LanSettings(MainActivity activity, ShelfUi ui, LanShare share) {
        this.activity = activity;
        this.ui = ui;
        this.share = share;
        view = ui.column();

        // 1. Hero status & master switch card
        LinearLayout masterCard = sectionCard(view, "");
        LinearLayout topRow = ui.row();
        statusDot = ui.statusDot(ui.secondary, 9);
        LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(ui.dp(9), ui.dp(9));
        dotParams.rightMargin = ui.dp(10);
        topRow.addView(statusDot, dotParams);

        LinearLayout titleCol = ui.column();
        statusTitle = ui.text("局域网共享", 16, ui.ink, true);
        statusSub = ui.text("", 12, ui.secondary, false);
        statusSub.setPadding(0, ui.dp(2), 0, 0);
        titleCol.addView(statusTitle);
        titleCol.addView(statusSub);
        topRow.addView(titleCol, new LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1));

        enabled = compactSwitch(share.enabled(), active -> {
            if (active) activity.enableLan();
            else share.enable(false);
        });
        topRow.addView(enabled);
        masterCard.addView(topRow);

        warningBox = ui.row();
        warningBox.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        warningBox.setBackground(ui.pillSurface(
                ui.dark ? 0x2cff6b6b : 0x16c63d3d,
                ui.dark ? 0x55ff8f8f : 0x33c63d3d, 13));
        warningText = ui.text("", 12, ui.dark ? 0xffffa6a6 : 0xffb42323, false);
        warningBox.addView(warningText, new LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1));
        LinearLayout.LayoutParams warnParams = new LinearLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.WRAP);
        warnParams.topMargin = ui.dp(10);
        masterCard.addView(warningBox, warnParams);

        ui.spacer(view, 12);

        LinearLayout permCard = sectionCard(view, "共享权限");
        permCard.addView(switchRow("共享本机小说", "允许已绑定设备在线阅读本机已导入图书",
                share.shareBooks(), value -> share.setExport(false, value)));
        addRowDivider(permCard);
        permCard.addView(switchRow("共享本机音乐", "允许已绑定设备串流播放本机音乐曲目",
                share.shareMusic(), value -> share.setExport(true, value)));
        batterySettings = ui.action("锁屏共享的系统设置", this::openBatterySettings);
        permCard.addView(batterySettings, new LinearLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.WRAP));

        ui.spacer(view, 12);

        // 3. Pairing code card
        LinearLayout pairCard = sectionCard(view, "设备配对");
        TextView pairHint = ui.text("生成六位配对码后，在另一台设备的「附近设备」中输入即可建立加密绑定。", 12, ui.secondary, false);
        pairHint.setPadding(ui.dp(2), 0, ui.dp(2), ui.dp(10));
        pairCard.addView(pairHint);

        generate = ui.pillButton("生成六位配对码", true, share::newCode);
        pairCard.addView(generate, new LinearLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.WRAP));

        codeCard = ui.column();
        codeCard.setGravity(Gravity.CENTER_HORIZONTAL);
        codeCard.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14));
        codeCard.setBackground(ui.pillSurface(
                ui.dark ? 0xff22364d : 0xffeaf2fb,
                ui.dark ? 0xff365476 : 0xffc8dbf0, 16));
        codeValue = ui.text("", 30, ui.accent, true);
        codeValue.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        codeValue.setLetterSpacing(.18f);
        codeValue.setTextIsSelectable(true);
        codeCard.addView(codeValue);
        codeTimer = ui.text("", 12, ui.secondary, false);
        codeTimer.setPadding(0, ui.dp(4), 0, 0);
        codeCard.addView(codeTimer);
        LinearLayout.LayoutParams codeParams = new LinearLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.WRAP);
        codeParams.topMargin = ui.dp(12);
        pairCard.addView(codeCard, codeParams);

        ui.spacer(view, 12);

        // 4. Paired & nearby devices container
        devices = ui.column();
        view.addView(devices);

        share.addObserver(observer);
        render();
        Transitions.staggerIn(view, ui.dp(10), 6);
    }

    private LinearLayout sectionCard(LinearLayout parent, String title) {
        LinearLayout card = ui.column();
        card.setPadding(ui.dp(15), ui.dp(13), ui.dp(15), ui.dp(13));
        ui.settingsCardSurface(parent, card);
        if (!title.isEmpty()) {
            TextView heading = ui.text(title, 12, ui.accent, true);
            heading.setLetterSpacing(.08f);
            heading.setPadding(ui.dp(2), 0, 0, ui.dp(8));
            card.addView(heading);
        }
        parent.addView(card, new LinearLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.WRAP));
        return card;
    }

    private void addRowDivider(LinearLayout parent) {
        View line = new View(activity);
        line.setBackgroundColor(ui.dark ? 0x26ffffff : 0x100a1830);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ShelfUi.MATCH, Math.max(1, ui.dp(.8f)));
        params.topMargin = ui.dp(4);
        params.bottomMargin = ui.dp(4);
        parent.addView(line, params);
    }

    private Switch compactSwitch(boolean checked, java.util.function.Consumer<Boolean> action) {
        Switch item = new Switch(activity);
        item.setShowText(false);
        item.setChecked(checked);
        item.setThumbTintList(ColorStateList.valueOf(ui.accent));
        item.setTrackTintList(ColorStateList.valueOf(ui.dark ? 0x5593c5fd : 0x442a537d));
        item.setOnCheckedChangeListener((v, value) -> { if (!updating) action.accept(value); });
        return item;
    }

    private LinearLayout switchRow(String title, String subtitle, boolean checked, java.util.function.Consumer<Boolean> action) {
        LinearLayout row = ui.row();
        row.setMinimumHeight(ui.dp(52));
        row.setPadding(ui.dp(2), ui.dp(4), ui.dp(2), ui.dp(4));
        LinearLayout words = ui.column();
        words.addView(ui.text(title, 15, ui.ink, true));
        TextView detail = ui.text(subtitle, 12, ui.secondary, false);
        detail.setPadding(0, ui.dp(2), 0, 0);
        words.addView(detail);
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1);
        textParams.rightMargin = ui.dp(12);
        row.addView(words, textParams);
        row.addView(compactSwitch(checked, action));
        return row;
    }

    private void render() {
        if (closed) return;
        updating = true;
        boolean permitted = LanShare.permitted(activity);
        enabled.setChecked(share.enabled() && permitted);
        updating = false;

        boolean running = share.running();
        String warn = share.warning();
        int dotColor = warn != null ? 0xffef4444
                : running ? 0xff22c55e
                : (share.enabled() && permitted ? 0xfff59e0b : ui.secondary);
        statusDot.setBackground(ui.rounded(dotColor, 9));
        statusTitle.setText(running ? "本机 · " + share.ownName() : "启用局域网共享");
        int clients = share.playbackClients();
        statusSub.setText(clients > 0 ? "正在向" + clients + "台设备共享音频 · 后台驻留中"
                : running ? "正在同一局域网内广播并等待连接"
                : share.enabled() && permitted ? "正在启动安全通道与局域网发现…"
                : "开启后可在同一 Wi-Fi 或热点下互访小说与音乐");
        batterySettings.setVisibility(share.shareMusic() ? View.VISIBLE : View.GONE);

        warningBox.setVisibility(warn == null ? View.GONE : View.VISIBLE);
        if (warn != null) warningText.setText(warn);

        generate.setEnabled(running);
        generate.setAlpha(running ? 1f : .45f);

        LanShare.Code invitation = share.currentCode();
        if (invitation == null) {
            lastCodeValue = null;
            codeCard.setVisibility(View.GONE);
            main.removeCallbacks(ticker);
        } else {
            codeCard.setVisibility(View.VISIBLE);
            String formatted = invitation.value().length() == 6
                    ? invitation.value().substring(0, 3) + " " + invitation.value().substring(3)
                    : invitation.value();
            codeValue.setText(formatted);
            if (!invitation.value().equals(lastCodeValue)) {
                lastCodeValue = invitation.value();
                Transitions.pulseReveal(codeCard);
            }
            tickCountdown();
        }

        devices.removeAllViews();
        var paired = share.paired();
        if (!paired.isEmpty()) {
            LinearLayout pairedCard = sectionCard(devices, "已绑定设备 (" + paired.size() + ")");
            for (int i = 0; i < paired.size(); i++) {
                if (i > 0) addRowDivider(pairedCard);
                LanShare.Peer peer = paired.get(i);
                boolean online = share.online(peer.id());
                LinearLayout row = ui.row();
                row.setMinimumHeight(ui.dp(50));
                row.setPadding(ui.dp(2), ui.dp(6), ui.dp(2), ui.dp(6));

                View dot = ui.statusDot(online ? 0xff22c55e : ui.secondary, 8);
                LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(ui.dp(8), ui.dp(8));
                dp.rightMargin = ui.dp(10);
                row.addView(dot, dp);

                LinearLayout info = ui.column();
                info.addView(ui.text(peer.name(), 15, ui.ink, true));
                TextView badge = ui.text(online ? "在线 · 可访问资源" : "离线", 12,
                        online ? (ui.dark ? 0xff86efac : 0xff15803d) : ui.secondary, false);
                badge.setPadding(0, ui.dp(2), 0, 0);
                info.addView(badge);
                row.addView(info, new LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1));

                TextView remove = DesignHome.action(ui, "解绑",
                        ui.dark ? 0xffffa6a6 : 0xffb42323,
                        ui.dark ? 0x26ff6b6b : 0x14c63d3d, 12, v -> activity.dialog()
                                .setTitle("解除绑定")
                                .setMessage("解除后，" + peer.name() + " 将无法再访问本机共享资源。")
                                .setNegativeButton("取消", null)
                                .setPositiveButton("解除", (dialog, which) -> share.forget(peer.id(),
                                        failure -> activity.toast(failure == null ? "已解除绑定" : failure.getMessage())))
                                .show());
                row.addView(remove);
                pairedCard.addView(row);
            }
            if (running) {
                ui.spacer(pairedCard, 10);
                TextView refresh = ui.pillButton("刷新共享资源", false, share::refresh);
                pairedCard.addView(refresh, new LinearLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.WRAP));
            }
            ui.spacer(devices, 12);
        }

        if (!running) return;
        LinearLayout nearbyCard = sectionCard(devices, "附近设备");
        var invitations = share.invitations();
        if (invitations.isEmpty()) {
            TextView empty = ui.text("正在搜索同一局域网内的 Mook 设备…\n请在另一台设备上开启局域网共享。", 13, ui.secondary, false);
            empty.setPadding(ui.dp(2), ui.dp(4), ui.dp(2), ui.dp(4));
            nearbyCard.addView(empty);
        } else {
            for (int i = 0; i < invitations.size(); i++) {
                if (i > 0) addRowDivider(nearbyCard);
                LanShare.Endpoint endpoint = invitations.get(i);
                LinearLayout row = ui.row();
                row.setMinimumHeight(ui.dp(54));
                row.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8));
                row.setBackground(PaperMenu.press(ui, Color.TRANSPARENT, 14));
                Transitions.attachPress(row, 0.975f);
                row.setEnabled(!joining);
                row.setAlpha(joining ? .5f : 1f);

                LinearLayout info = ui.column();
                info.addView(ui.text(endpoint.name(), 15, ui.ink, true));
                TextView idTag = ui.text("指纹 " + endpoint.id().substring(0, 6).toUpperCase(java.util.Locale.ROOT),
                        12, ui.secondary, false);
                idTag.setPadding(0, ui.dp(2), 0, 0);
                info.addView(idTag);
                row.addView(info, new LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1));

                TextView actionPill = ui.text(joining ? "配对中…" : "配对  ›", 13, ui.accent, true);
                actionPill.setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(6));
                actionPill.setBackground(ui.pillSurface(ui.dark ? 0xff24374e : 0xffeaf2fb, 0, 12));
                row.addView(actionPill);

                row.setOnClickListener(v -> pair(endpoint));
                nearbyCard.addView(row);
            }
        }
    }

    private void openBatterySettings() {
        PowerManager power = activity.getSystemService(PowerManager.class);
        String app = activity.getPackageName();
        Intent intent = power != null && !power.isIgnoringBatteryOptimizations(app)
                ? new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.fromParts("package", app, null))
                : new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
        try {
            activity.startActivity(intent);
        } catch (android.content.ActivityNotFoundException unavailable) {
            activity.toast("请在系统的应用电池设置中允许后台使用");
        }
    }

    private void tickCountdown() {
        main.removeCallbacks(ticker);
        if (closed) return;
        LanShare.Code invitation = share.currentCode();
        if (invitation == null) {
            codeCard.setVisibility(View.GONE);
            return;
        }
        long remainingMs = share.codeRemainingMs();
        long seconds = (remainingMs + 999L) / 1000L;
        codeTimer.setText(seconds > 0 ? "剩余 " + seconds + " 秒有效 · 可同时供多台设备加入" : "配对码已过期");
        if (remainingMs > 0) main.postDelayed(ticker, 1_000L);
    }

    private void pair(LanShare.Endpoint endpoint) {
        EditText pin = activity.input("输入对方屏幕上的六位数字", "");
        pin.setInputType(InputType.TYPE_CLASS_NUMBER);
        pin.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
        pin.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        pin.setSaveEnabled(false);
        var dialog = activity.dialog().setTitle("绑定 " + endpoint.name()).setView(activity.padded(pin))
                .setNegativeButton("取消", null).setPositiveButton("开始配对", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                .setOnClickListener(button -> {
                    String value = pin.getText().toString();
                    if (!value.matches("[0-9]{6}")) {
                        pin.setError("请输入六位数字");
                        return;
                    }
                    dialog.dismiss();
                    joining = true;
                    render();
                    share.join(endpoint, value, failure -> {
                        joining = false;
                        if (!activity.isDestroyed() && !activity.isFinishing()) {
                            render();
                            activity.toast(failure == null ? "已绑定 " + endpoint.name()
                                    : (failure.getMessage() == null ? "配对失败，请重新生成配对码" : failure.getMessage()));
                        }
                    });
                }));
        dialog.show();
    }

    void close() {
        closed = true;
        main.removeCallbacks(ticker);
        share.removeObserver(observer);
    }
}
