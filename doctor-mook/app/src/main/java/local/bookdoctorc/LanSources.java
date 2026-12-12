package local.bookdoctorc;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.Build;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Only sources already indexed in this device's library can be addressed by the LAN protocol. */
final class LanSources implements AutoCloseable {
    static final int PAGE_LIMIT = 12 * 1024 * 1024;
    private static final long INDEX_AGE = 4_000, DOCUMENT_AGE = 120_000;
    private static final int MAX_DOCUMENTS = 3;

    record Entry(String id, boolean song, String name, String title, String author, String folder,
                 String folderId, boolean epub, long bytes, long modified, long added) {
        void write(DataOutputStream out) throws IOException {
            out.writeUTF(id);
            out.writeBoolean(song);
            for (String value : List.of(name, title, author, folder, folderId)) LanWire.text(out, value, 4096);
            out.writeBoolean(epub);
            out.writeLong(bytes);
            out.writeLong(modified);
            out.writeLong(added);
        }

        static Entry read(DataInputStream in) throws IOException {
            String id = in.readUTF();
            if (!LanWire.isId(id)) throw new IOException("共享资源编号无效");
            return new Entry(id, in.readBoolean(), LanWire.text(in, 4096), LanWire.text(in, 4096),
                    LanWire.text(in, 4096), LanWire.text(in, 4096), LanWire.text(in, 4096),
                    in.readBoolean(), in.readLong(), in.readLong(), in.readLong());
        }
    }

    private record Local(Entry entry, Uri uri, Library.Book book, MusicStore.Song song) {}
    private record Cached(ReaderDocument document, long opened) {}

    private final Context app;
    private final LanShare sharing;
    private final Library library;
    private final SourceFiles files;
    private final MusicMetadataStore musicMetadata;
    private final Map<String, Cached> documents = new LinkedHashMap<>(4, .75f, true);
    private Map<String, Local> indexed = Map.of();
    private long indexedAt = -INDEX_AGE;

    LanSources(Context app, LanShare sharing) {
        this.app = app;
        this.sharing = sharing;
        library = Library.get(app);
        files = new SourceFiles(app);
        musicMetadata = MusicMetadataStore.get(app);
    }

    synchronized void invalidate() { indexedAt = -INDEX_AGE; }

    private static String shortLabel(String label) {
        if (label == null) return "";
        if (label.length() <= 1024) return label;
        int end = Character.isHighSurrogate(label.charAt(1023)) ? 1023 : 1024;
        return label.substring(0, end);
    }

    private static boolean isLocal(Uri uri) { return "content".equals(uri.getScheme()); }

    private void index() {
        long now = SystemClock.elapsedRealtime();
        if (now - indexedAt < INDEX_AGE) return;
        Map<String, Local> result = new LinkedHashMap<>();
        if (sharing.shareBooks()) {
            for (Library.Book book : library.allBooks()) {
                if (result.size() >= LanWire.ITEM_LIMIT) break;
                if (!isLocal(book.uri())) continue;
                String id = LanWire.id("book:" + book.uri());
                Entry item = new Entry(id, false, shortLabel(book.name()), shortLabel(book.title()),
                        shortLabel(book.author()), "", "", book.epub(), -1, 0, 0);
                result.putIfAbsent(id, new Local(item, book.uri(), book, null));
            }
        }
        if (sharing.shareMusic()) {
            for (MusicStore.Song song : MusicStore.INSTANCE.songs(library.getReadableDatabase(), true)) {
                if (result.size() >= LanWire.ITEM_LIMIT) break;
                if (!isLocal(song.getUri())) continue;
                String id = LanWire.id("song:" + song.getUri());
                Entry item = new Entry(id, true, shortLabel(song.getName()), shortLabel(song.getDisplayName()), "",
                        shortLabel(song.getFolder()), LanWire.id(song.getFolderId()), false, song.getBytes(),
                        song.getModified(), song.getAdded());
                result.putIfAbsent(id, new Local(item, song.getUri(), null, song));
            }
        }
        indexed = result;
        indexedAt = now;
    }

    synchronized List<Entry> catalog() {
        index();
        return indexed.values().stream().map(Local::entry)
                .filter(item -> item.song() ? sharing.shareMusic() : sharing.shareBooks())
                .sorted(Comparator.comparing(Entry::id)).collect(java.util.stream.Collectors.toList());
    }

    private synchronized Local source(String id, boolean song) throws IOException {
        if (song ? !sharing.shareMusic() : !sharing.shareBooks()) throw new LanWire.RemoteError(LanWire.MISSING);
        index();
        Local local = indexed.get(id);
        if (local == null || local.entry().song() != song) throw new LanWire.RemoteError(LanWire.MISSING);
        return local;
    }

    byte[] musicMetadata(String id, boolean detailed) throws IOException {
        MusicStore.Song song = source(id, true).song();
        var info = MusicMetadata.INSTANCE.read(app, song, musicMetadata);
        return LanMusicMetadata.encode(info, detailed);
    }

    void requireAudio(String id) throws IOException {
        source(id, true);
    }

    void audio(String id, long offset, long wanted, String expected, DataOutputStream out,
               java.util.function.BooleanSupplier trusted, Runnable keepAwake) throws IOException {
        if (offset < 0 || wanted < -1) throw new LanWire.RemoteError(LanWire.BAD_RANGE);
        Local local = source(id, true);
        keepAwake.run();
        ParcelFileDescriptor descriptor = files.descriptor(local.uri());
        try (FileInputStream in = new ParcelFileDescriptor.AutoCloseInputStream(descriptor)) {
            long size = descriptor.getStatSize();
            if (size < 0 && local.entry().bytes() > 0) size = local.entry().bytes();
            String revision = expected == null ? null : audioRevision(descriptor);
            if (expected != null && !expected.isEmpty() && !expected.equals(revision))
                throw new LanWire.RemoteError(LanWire.CHANGED);
            if (size >= 0 && offset > size) throw new LanWire.RemoteError(LanWire.BAD_RANGE);
            if (offset > 0) {
                try {
                    in.getChannel().position(offset);
                } catch (IOException seekUnavailable) {
                    long left = offset;
                    while (left > 0) {
                        long skipped = in.skip(left);
                        if (skipped > 0) left -= skipped;
                        else if (in.read() >= 0) left--;
                        else throw new LanWire.RemoteError(LanWire.BAD_RANGE);
                    }
                }
            }
            long length = size < 0 ? wanted : wanted < 0 ? size - offset : Math.min(wanted, size - offset);
            out.writeByte(LanWire.OK);
            out.writeLong(length);
            if (revision != null) out.writeUTF(revision);
            out.flush();
            byte[] buffer = new byte[32 * 1024];
            long remaining = length;
            long renewAt = SystemClock.elapsedRealtime() + 5_000;
            while (remaining != 0 && sharing.shareMusic() && trusted.getAsBoolean()) {
                int read = in.read(buffer, 0, remaining < 0 ? buffer.length : (int) Math.min(buffer.length, remaining));
                if (read < 0) return;
                out.write(buffer, 0, read);
                long now = SystemClock.elapsedRealtime();
                if (now >= renewAt) {
                    keepAwake.run();
                    renewAt = now + 5_000;
                }
                if (remaining > 0) remaining -= read;
            }
            out.flush();
        }
    }

    private static String audioRevision(ParcelFileDescriptor descriptor) {
        try {
            var stat = Os.fstat(descriptor.getFileDescriptor());
            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_ino == 0) return "";
            String exactTimes = Build.VERSION.SDK_INT >= 27 ? ":" + stat.st_mtim.tv_nsec + ":" + stat.st_ctim.tv_nsec : "";
            return LanWire.id(stat.st_dev + ":" + stat.st_ino + ":" + stat.st_size + ":" + stat.st_mtime
                    + ":" + stat.st_ctime + exactTimes);
        } catch (ErrnoException unavailable) {
            return "";
        }
    }

    private ReaderDocument document(String id) throws IOException {
        Local local = source(id, false);
        Cached current = documents.get(id);
        long now = SystemClock.elapsedRealtime();
        if (current != null && now - current.opened() < DOCUMENT_AGE) return current.document();
        if (current != null) closeDocument(documents.remove(id));
        ReaderDocument document = ReaderDocument.open(app, files, local.book());
        documents.put(id, new Cached(document, now));
        if (documents.size() > MAX_DOCUMENTS) closeDocument(documents.remove(documents.keySet().iterator().next()));
        return document;
    }

    synchronized void bookIndex(String id, DataOutputStream out) throws IOException {
        ReaderDocument doc = document(id);
        List<ReaderDocument.Toc> contents = new ArrayList<>(doc.contents());
        if (doc.chapters.isEmpty() || doc.chapters.size() > LanWire.ITEM_LIMIT || contents.size() > LanWire.ITEM_LIMIT)
            throw new IOException("章节目录超出上限");
        out.writeByte(LanWire.OK);
        out.writeBoolean(doc.plainText());
        out.writeInt(doc.chapters.size());
        for (ReaderDocument.Chapter chapter : doc.chapters) {
            LanWire.text(out, chapter.title());
            LanWire.text(out, chapter.path());
            out.writeInt(chapter.start());
            out.writeInt(chapter.end());
            out.writeInt(chapter.volume());
            out.writeBoolean(chapter.heading());
        }
        out.writeInt(contents.size());
        for (ReaderDocument.Toc toc : contents) {
            LanWire.text(out, toc.title());
            out.writeInt(toc.chapter());
            out.writeBoolean(toc.fragment() != null);
            if (toc.fragment() != null) LanWire.text(out, toc.fragment());
            out.writeInt(toc.level());
            out.writeBoolean(toc.group());
        }
    }

    synchronized ReaderDocument.Page page(String id, int chapter) throws IOException {
        ReaderDocument doc = document(id);
        if (chapter < 0 || chapter >= doc.chapters.size()) throw new LanWire.RemoteError(LanWire.MISSING);
        return doc.page(chapter, "");
    }

    synchronized ReaderDocument.Asset asset(String id, String path) throws IOException {
        ReaderDocument.Asset asset = document(id).asset(path);
        if (asset == null) throw new LanWire.RemoteError(LanWire.MISSING);
        return asset;
    }

    @Override public synchronized void close() {
        documents.values().forEach(LanSources::closeDocument);
        documents.clear();
        indexed = Map.of();
        invalidate();
    }

    private static void closeDocument(Cached cached) {
        try { cached.document().close(); }
        catch (IOException ignored) { }
    }
}
