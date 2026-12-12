package local.bookdoctorc;

import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.function.BooleanSupplier;

/** Continues a verified byte range without returning bytes twice to the extractor. */
final class LanAudioTransfer implements Closeable {
    record Range(InputStream input, Closeable connection, long length, String revision) implements Closeable {
        @Override public void close() throws IOException { connection.close(); }
    }

    interface OpenRange {
        Range open(long position, long length, String revision) throws IOException;
    }

    private final OpenRange open;
    private final BooleanSupplier retryAllowed;
    private final long length;
    private final String revision;
    private Range range;
    private long position, remaining;

    LanAudioTransfer(OpenRange open, BooleanSupplier retryAllowed, long position, long requested, String expected)
            throws IOException {
        this.open = open;
        this.retryAllowed = retryAllowed;
        this.position = position;
        range = open.open(position, requested, expected);
        length = remaining = range.length();
        revision = range.revision();
    }

    long length() { return length; }
    String revision() { return revision; }

    int read(byte[] data, int offset, int count) throws IOException {
        if (count == 0) return 0;
        if (remaining == 0) return -1;
        try {
            return readCurrent(data, offset, count);
        } catch (IOException failure) {
            if (revision.isEmpty() || !LanWire.retryAudio(failure) || !retryAllowed.getAsBoolean()
                    || Thread.currentThread().isInterrupted()) throw failure;
            try { close(); }
            catch (IOException close) { failure.addSuppressed(close); }
            if (!retryAllowed.getAsBoolean()) throw failure;
            Range replacement = open.open(position, remaining, revision);
            if (!retryAllowed.getAsBoolean()) {
                try { replacement.close(); }
                catch (IOException close) { failure.addSuppressed(close); }
                throw failure;
            }
            if (!revision.equals(replacement.revision()) || remaining != replacement.length()) {
                var changed = new LanWire.RemoteError(LanWire.CHANGED);
                try { replacement.close(); }
                catch (IOException close) { changed.addSuppressed(close); }
                throw changed;
            }
            range = replacement;
            return readCurrent(data, offset, count);
        }
    }

    private int readCurrent(byte[] data, int offset, int count) throws IOException {
        if (range == null) throw new LanWire.AudioOffline();
        int read = range.input().read(data, offset, remaining < 0 ? count : (int)Math.min(count, remaining));
        if (read < 0) {
            if (remaining > 0) throw new EOFException("共享音频连接中断");
            return -1;
        }
        position += read;
        if (remaining > 0) remaining -= read;
        return read;
    }

    @Override public void close() throws IOException {
        Range old = range;
        range = null;
        if (old != null) old.close();
    }
}
