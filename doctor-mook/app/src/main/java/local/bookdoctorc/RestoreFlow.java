package local.bookdoctorc;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Owns the confirmation and the optional per-folder grants for both restore entry points. */
final class RestoreFlow {
    static final int PICK_TARGET = 51;
    private static final int ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
    private final MainActivity host;
    private final Map<String,Uri> chosen = new HashMap<>();
    private MigrationArchive archive;
    private String waiting;
    private String retryFolder;
    private String saved;
    private boolean busy;

    RestoreFlow(MainActivity host, Bundle state) {
        this.host = host;
        if (state != null) {
            saved = state.getString("restoreDraft");
            waiting = state.getString("restoreTarget");
            retryFolder = state.getString("restoreRetry");
            Bundle map = state.getBundle("restoreGrants");
            if (map != null) for (String key : map.keySet()) chosen.put(key, Uri.parse(map.getString(key)));
        }
    }

    void reconnect() {
        if (saved != null && waiting == null) reopen(retryFolder == null ? this::confirm : this::advance);
    }

    void save(Bundle state) {
        if (archive == null && saved == null) return;
        state.putString("restoreDraft", archive == null ? saved : archive.getFile().getName());
        state.putString("restoreTarget", waiting);
        state.putString("restoreRetry", retryFolder);
        Bundle map = new Bundle();
        chosen.forEach((key, uri) -> map.putString(key, uri.toString()));
        state.putBundle("restoreGrants", map);
    }

    void start(Uri uri) {
        if (uri == null || !"content".equals(uri.getScheme())) return;
        if (busy || waiting != null || archive != null) { host.toast("请先完成当前恢复"); return; }
        chosen.clear();
        busy = true;
        host.restoreJob("正在读取迁移清单…", () -> MigrationArchive.prepare(host.getApplicationContext(), uri),
                plan -> { busy = false; archive = plan; confirm(); }, () -> busy = false);
    }

    private void reopen(Runnable next) {
        String name = saved;
        saved = null;
        host.restoreJob("正在恢复迁移任务…", () -> MigrationArchive.Companion.open(host, name),
                plan -> { archive = plan; next.run(); }, this::cancel);
    }

    private void confirm() {
        host.dialog().setTitle("恢复到本机").setMessage(archive.summary())
                .setNegativeButton("取消", (d, w) -> cancel()).setOnCancelListener(d -> cancel())
                .setPositiveButton("恢复", (d, w) -> advance()).show();
    }

    private void advance() {
        List<String> folders = new java.util.ArrayList<>();
        if (retryFolder != null) folders.add(retryFolder);
        folders.addAll(archive.folders(host));
        for (String folder : folders) {
            if (chosen.containsKey(folder)) continue;
            String note = folder.equals(retryFolder) ? "系统媒体库无法写入原路径，授权后将继续校验和恢复。\n" : "";
            host.dialog().setTitle("授权 " + folder + " 文件夹")
                    .setMessage(note + "请选择手机中的 " + folder + " 文件夹。若目录尚不存在，可在系统选择器中新建。其余子目录会自动建立。")
                    .setNegativeButton("取消", (d,w) -> cancel()).setOnCancelListener(d -> cancel())
                    .setPositiveButton("选择文件夹", (d,w) -> {
                        waiting = folder;
                        Uri location = DocumentsContract.buildDocumentUri(LibraryStorage.EXTERNAL, "primary:" + folder);
                        host.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                            .addFlags(ACCESS | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
                            .putExtra(DocumentsContract.EXTRA_INITIAL_URI, location), PICK_TARGET);
                    }).show();
            return;
        }
        MigrationArchive plan = archive;
        archive = null;
        busy = true;
        var locations = new HashMap<>(chosen);
        host.restoreJob("正在写入并逐文件校验…", () -> new MigrationRestore(host.getApplicationContext()).run(plan, locations),
                result -> {
                    busy = false;
                    if (result.getRetry() != null) {
                        archive = result.getRetry();
                        retryFolder = result.getFolder();
                        advance();
                    } else {
                        retryFolder = null;
                        host.afterRestore(result);
                    }
                }, this::cancel);
    }

    void selected(Uri uri) {
        if (uri == null || waiting == null) { cancel(); return; }
        try {
            if (!LibraryStorage.EXTERNAL.equals(uri.getAuthority()) || !DocumentsContract.isTreeUri(uri))
                throw new IllegalArgumentException("请选择手机或存储卡上的文件夹");
            host.getContentResolver().takePersistableUriPermission(uri, ACCESS);
        } catch (Exception error) { cancel(); host.alertError(error); return; }
        String root = waiting;
        waiting = null;
        Runnable accept = () -> {
            String path = DocumentsContract.getTreeDocumentId(uri);
            String prefix = path.substring(path.indexOf(':') + 1) + "/";
            boolean coversAll = path.startsWith("primary:") && archive.getSources().stream()
                    .map(MigrationArchive.Payload::getPath).filter(p -> p.startsWith(root + "/"))
                    .allMatch(p -> p.regionMatches(true, 0, prefix, 0, prefix.length()));
            if (coversAll) {
                chosen.put(root, uri);
                advance();
            } else host.dialog().setTitle("改用所选文件夹？")
                    .setMessage("原路径 " + root + "/ 下的内容将写入 " + path + "/，保留所有子目录。")
                    .setPositiveButton("继续", (d,w) -> { chosen.put(root, uri); advance(); })
                    .setNegativeButton("重选", (d,w) -> advance()).setOnCancelListener(d -> cancel()).show();
        };
        if (archive == null && saved != null) reopen(accept);
        else if (archive != null) accept.run();
    }

    void cancel() {
        if (archive != null) archive.close();
        if (saved != null && saved.matches("restore-[A-Za-z0-9_-]+[.]part"))
            new java.io.File(new java.io.File(host.getCacheDir(), "module-transfers/restore"), saved).delete();
        archive = null;
        chosen.clear();
        retryFolder = null;
        waiting = null;
        saved = null;
        busy = false;
    }
}
