package local.bookdoctorc;

import android.view.View;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.function.IntConsumer;

final class TransferPanel {
    static LinearLayout create(MainActivity host, ShelfUi ui, int maskAtOpen,
                               IntConsumer sendSelection, Runnable pick, View.OnClickListener moveBatch) {
        LinearLayout content = ui.column();
        content.addView(ui.text("选择模块后，文件、子目录和使用记录会打包到同一份迁移文件。", 14, ui.secondary, false));
        ui.spacer(content, 8);
        CheckBox[] boxes = new CheckBox[3];
        String[] details = {"书籍、书匣、书签和阅读记录", "CLM、有声书进度和收听记录", "曲目、目录、倍速与播放记录"};
        for (int index = 0; index < boxes.length; index++) {
            CheckBox item = new ChoiceTile(ui, false);
            item.setText(ModuleTabs.LABELS[index] + " · " + details[index]);
            item.setTextColor(ui.ink);
            item.setTextSize(14);
            item.setMinHeight(ui.dp(60));
            item.setChecked((maskAtOpen & (1 << index)) != 0);
            boxes[index] = item;
            content.addView(item);
        }
        ui.spacer(content, 12);
        TextView send = ui.action("交给 FileDoctorC", () -> {
            int mask = 0;
            for (int index = 0; index < boxes.length; index++) if (boxes[index].isChecked()) mask |= 1 << index;
            if (mask == 0) { host.toast("请选择模块"); return; }
            int selected = mask;
            sendSelection.accept(selected);
        });
        send.setTextColor(ui.paper);
        send.setBackground(PaperMenu.press(ui, ui.accent, 18));
        content.addView(send, new LinearLayout.LayoutParams(ShelfUi.MATCH, ui.dp(50)));
        ui.spacer(content, 10);
        content.addView(ui.action("恢复迁移文件", pick));
        TextView move = ui.action("移出已导入的音乐", () -> {});
        move.setOnClickListener(moveBatch);
        content.addView(move);
        return content;
    }
}
