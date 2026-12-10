package local.bookdoctorc;

import android.net.Uri;
import android.util.LruCache;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

final class LanBookDocument extends ReaderDocument {
    private final LanShare share;
    private final Uri book;
    private final boolean plain;
    private final List<Toc> toc;
    private final LruCache<Integer, Page> pages = new LruCache<>(8 * 1024 * 1024) {
        @Override protected int sizeOf(Integer index, Page page) { return 2 * (page.path().length() + page.html().length()); }
    };
    private final LruCache<String, Asset> assets = new LruCache<>(12 * 1024 * 1024) {
        @Override protected int sizeOf(String path, Asset asset) { return asset.bytes().length; }
    };

    LanBookDocument(LanShare share, Uri book) throws IOException {
        this.share = share;
        this.book = book;
        try (LanShare.Connection connection = share.open(book, LanWire.BOOK_INDEX)) {
            connection.out.flush();
            LanWire.requireOk(connection.in);
            plain = connection.in.readBoolean();
            int count = LanWire.count(connection.in);
            if (count < 1) throw new IOException("共享书籍没有可读章节");
            for (int i = 0; i < count; i++) {
                chapters.add(new Chapter(LanWire.text(connection.in), LanWire.text(connection.in), connection.in.readInt(),
                        connection.in.readInt(), connection.in.readInt(), connection.in.readBoolean()));
            }
            int outline = LanWire.count(connection.in);
            List<Toc> entries = new ArrayList<>(outline);
            for (int i = 0; i < outline; i++) {
                String title = LanWire.text(connection.in);
                int chapter = connection.in.readInt();
                String fragment = connection.in.readBoolean() ? LanWire.text(connection.in) : null;
                int level = connection.in.readInt();
                boolean group = connection.in.readBoolean();
                if (chapter >= 0 && chapter < count)
                    entries.add(new Toc(title, chapter, fragment, Math.max(0, Math.min(12, level)), group));
            }
            toc = entries.isEmpty() ? super.contents() : List.copyOf(entries);
        }
    }

    @Override boolean plainText() { return plain; }
    @Override boolean readsOverNetwork() { return true; }
    @Override List<Toc> contents() { return toc; }

    @Override Page page(int index, String appearance) throws IOException {
        Page page = pages.get(index);
        if (page != null) return page;
        try (LanShare.Connection connection = share.open(book, LanWire.BOOK_PAGE)) {
            connection.out.writeInt(index);
            connection.out.flush();
            LanWire.requireOk(connection.in);
            Page loaded = new Page(LanWire.text(connection.in), LanWire.text(connection.in, LanSources.PAGE_LIMIT));
            pages.put(index, loaded);
            return loaded;
        }
    }

    @Override Asset asset(String path) throws IOException {
        if (plain) return null;
        Asset asset = assets.get(path);
        if (asset != null) return asset;
        try (LanShare.Connection connection = share.open(book, LanWire.BOOK_ASSET)) {
            LanWire.text(connection.out, path);
            connection.out.flush();
            LanWire.requireOk(connection.in);
            Asset loaded = new Asset(LanWire.text(connection.in, 256), LanWire.readBytes(connection.in, ASSET_LIMIT));
            assets.put(path, loaded);
            return loaded;
        }
    }

    @Override public void close() {
        pages.evictAll();
        assets.evictAll();
    }
}
