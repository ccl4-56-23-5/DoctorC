package local.bookdoctorc;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import java.io.File;
import java.io.IOException;

/** Each activity result owns exactly one draft. A failed handoff cannot discard a local save. */
final class TransferDelivery {
    private static final int SAVE = 48, HANDOFF = 49;
    private final MainActivity host;
    private File draft;
    private int pending;

    TransferDelivery(MainActivity host, Bundle saved) {
        this.host = host;
        if (saved == null) return;
        String name = saved.getString("migrationDraft");
        if (name == null || !name.equals(new File(name).getName()) || !name.endsWith(".bdcm")) return;
        draft = new File(new File(host.getCacheDir(), "module-transfers"), name);
        pending = saved.getInt("deliveryMode");
        if (pending == 0) host.getWindow().getDecorView().post(this::localSave);
    }

    void save(Bundle state) {
        if (draft == null) return;
        state.putString("migrationDraft", draft.getName());
        state.putInt("deliveryMode", pending);
    }

    void offer(ModuleTransfer transfer, File file) {
        draft = file;
        try {
            Intent send = transfer.sendingIntent(file);
            if (send.resolveActivity(host.getPackageManager()) == null) {
                localSave();
                return;
            }
            pending = HANDOFF;
            host.startActivityForResult(send, HANDOFF);
        } catch (ActivityNotFoundException unavailable) {
            localSave();
        } catch (RuntimeException error) {
            discard();
            host.alertError(error);
        }
    }

    private void localSave() {
        pending = 0;
        host.dialog().setTitle("保存迁移文件")
                .setMessage("没有找到兼容的FileDoctorC。可先保存到本机，再用FileDoctorC发送。")
                .setPositiveButton("保存到本机", (d, which) -> {
                    Intent save = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType(ModuleTransfer.MIME)
                            .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, draft.getName());
                    pending = SAVE;
                    try { host.startActivityForResult(save, SAVE); }
                    catch (RuntimeException error) { discard(); host.alertError(error); }
                }).setNegativeButton("关闭", (d, which) -> discard())
                .setOnCancelListener(d -> discard()).show();
    }

    boolean result(int request, Uri uri) {
        if (request != SAVE && request != HANDOFF) return false;
        if (pending != request) return true;
        if (request == HANDOFF || uri == null) { discard(); return true; }
        File candidate = draft;
        draft = null;
        pending = 0;
        host.job("正在保存并校验迁移文件…", () -> {
            if (candidate == null || !candidate.isFile() || candidate.length() == 0)
                throw new IOException("暂存文件不可用，请重新生成迁移包");
            try {
                MigrationBytes.INSTANCE.save(host.getContentResolver(), candidate, uri);
                return true;
            } finally { candidate.delete(); }
        }, done -> host.toast("迁移文件已保存并校验"));
        return true;
    }

    private void discard() {
        if (draft != null) draft.delete();
        draft = null;
        pending = 0;
    }
}
