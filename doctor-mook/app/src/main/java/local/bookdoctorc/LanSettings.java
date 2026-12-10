package local.bookdoctorc;

import android.content.res.ColorStateList;
import android.text.InputFilter;
import android.text.InputType;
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
    private final Runnable observer = this::render;
    private final LinearLayout devices;
    private final TextView status, code, generate;
    private final Switch enabled;
    private boolean updating, joining;

    LanSettings(MainActivity activity, ShelfUi ui, LanShare share) {
        this.activity = activity;
        this.ui = ui;
        this.share = share;
        view = ui.column();
        enabled = toggle("启用局域网共享", share.enabled(), active -> {
            if (active) activity.enableLan();
            else share.enable(false);
        });
        view.addView(enabled);
        status = ui.text("", 13, ui.secondary, false);
        view.addView(status);
        ui.spacer(view, 12);
        view.addView(toggle("显示共享资源", share.visible(), share::setVisible));
        view.addView(ui.text("控制书架、音乐和搜索中是否显示其他设备的资源。", 13, ui.secondary, false));
        ui.spacer(view, 12);
        view.addView(toggle("共享本机小说", share.shareBooks(), value -> share.setExport(false, value)));
        view.addView(toggle("共享本机音乐", share.shareMusic(), value -> share.setExport(true, value)));
        view.addView(ui.text("启用后，已绑定设备可以访问本机已导入的对应资源。", 13, ui.secondary, false));
        ui.spacer(view, 12);
        generate = ui.action("生成六位配对码", share::newCode);
        view.addView(generate);
        code = ui.text("", 24, ui.ink, true);
        view.addView(code);
        devices = ui.column();
        view.addView(devices);
        share.addObserver(observer);
        render();
    }

    private Switch toggle(String caption, boolean checked, java.util.function.Consumer<Boolean> action) {
        Switch item = new Switch(activity);
        item.setText(caption);
        item.setTextColor(ui.ink);
        item.setTextSize(16);
        item.setMinHeight(ui.dp(48));
        item.setShowText(false);
        item.setChecked(checked);
        item.setThumbTintList(ColorStateList.valueOf(ui.accent));
        item.setOnCheckedChangeListener((view, value) -> { if (!updating) action.accept(value); });
        return item;
    }

    private void render() {
        updating = true;
        boolean permitted = LanShare.permitted(activity);
        enabled.setChecked(share.enabled() && permitted);
        updating = false;
        status.setText(share.warning() != null ? share.warning()
                : share.running() ? "本机 · " + share.ownName()
                : share.enabled() && permitted ? "正在启动局域网共享…" : "开启后可发现同一局域网内的设备。");
        generate.setEnabled(share.running());
        LanShare.Code invitation = share.currentCode();
        code.setVisibility(invitation == null ? View.GONE : View.VISIBLE);
        if (invitation != null) {
            code.setText(invitation.value() + "  ·  2分钟内有效");
            code.setTextIsSelectable(true);
        }

        devices.removeAllViews();
        var paired = share.paired();
        if (!paired.isEmpty()) {
            ui.spacer(devices, 11);
            devices.addView(ui.text("已绑定设备", 15, ui.ink, true));
            for (LanShare.Peer peer : paired) {
                LinearLayout row = ui.row();
                String state = share.online(peer.id()) ? "在线" : "离线";
                TextView name = ui.text(peer.name() + " · " + state, 14, ui.ink, false);
                row.addView(name, new LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1));
                row.addView(ui.action("解除绑定", () -> activity.dialog().setTitle("解除绑定")
                        .setMessage("此设备将无法再访问本机共享资源。")
                        .setNegativeButton("取消", null).setPositiveButton("解除", (dialog, which) ->
                                share.forget(peer.id(), failure -> activity.toast(failure == null ? "已解除绑定" : failure.getMessage())))
                        .show()));
                devices.addView(row);
            }
        }
        if (!share.running()) return;
        ui.spacer(devices, 11);
        devices.addView(ui.text("附近设备", 15, ui.ink, true));
        var invitations = share.invitations();
        if (invitations.isEmpty()) {
            devices.addView(ui.text("请在另一台设备上开启局域网共享。", 13, ui.secondary, false));
        } else {
            for (LanShare.Endpoint endpoint : invitations) {
                TextView item = ui.action(endpoint.name() + " · " + endpoint.id().substring(0, 6), () -> pair(endpoint));
                item.setEnabled(!joining);
                devices.addView(item);
            }
        }
        if (!paired.isEmpty()) devices.addView(ui.action("刷新共享资源", share::refresh));
    }

    private void pair(LanShare.Endpoint endpoint) {
        EditText pin = activity.input("六位配对码", "");
        pin.setInputType(InputType.TYPE_CLASS_NUMBER);
        pin.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
        pin.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        pin.setSaveEnabled(false);
        var dialog = activity.dialog().setTitle("绑定 " + endpoint.name()).setView(pin)
                .setNegativeButton("取消", null).setPositiveButton("绑定", null).create();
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

    void close() { share.removeObserver(observer); }
}
