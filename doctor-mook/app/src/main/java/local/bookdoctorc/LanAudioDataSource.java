package local.bookdoctorc;

import android.content.Context;
import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.TransferListener;
import java.io.EOFException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@UnstableApi
final class LanAudioDataSource extends BaseDataSource {
    private final LanShare share;
    private LanShare.Connection connection;
    private Uri uri;
    private long remaining;
    private boolean started;

    private LanAudioDataSource(LanShare share) {
        super(true);
        this.share = share;
    }

    static DataSource.Factory factory(Context context) {
        Context app = context.getApplicationContext();
        LanShare share = LanShare.get(app);
        return () -> new Route(app, share);
    }

    @Override public long open(DataSpec spec) throws IOException {
        transferInitializing(spec);
        uri = spec.uri;
        try {
            connection = share.open(uri, LanWire.AUDIO);
            connection.out.writeLong(spec.position);
            connection.out.writeLong(spec.length);
            connection.out.flush();
            LanWire.requireOk(connection.in);
            remaining = connection.in.readLong();
            if (remaining < C.LENGTH_UNSET || spec.length != C.LENGTH_UNSET && remaining > spec.length)
                throw new IOException("共享音频范围无效");
            started = true;
            transferStarted(spec);
            return remaining;
        } catch (LanWire.RemoteError failure) {
            close();
            if (failure.status == LanWire.BAD_RANGE)
                throw new androidx.media3.datasource.DataSourceException(
                        androidx.media3.common.PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE);
            throw failure;
        } catch (IOException failure) {
            try { close(); }
            catch (IOException close) { failure.addSuppressed(close); }
            throw failure;
        }
    }

    @Override public int read(byte[] data, int offset, int length) throws IOException {
        if (length == 0) return 0;
        if (remaining == 0) return C.RESULT_END_OF_INPUT;
        if (!share.running()) throw new IOException("局域网共享已关闭");
        int read = connection.in.read(data, offset, remaining < 0 ? length : (int) Math.min(length, remaining));
        if (read < 0) {
            if (remaining > 0) throw new EOFException("共享音频连接中断");
            return C.RESULT_END_OF_INPUT;
        }
        if (remaining > 0) remaining -= read;
        bytesTransferred(read);
        return read;
    }

    @Override public Uri getUri() { return uri; }

    @Override public void close() throws IOException {
        uri = null;
        try { if (connection != null) connection.close(); }
        finally {
            connection = null;
            if (started) {
                started = false;
                transferEnded();
            }
        }
    }

    private static final class Route implements DataSource {
        private final Context app;
        private final LanShare share;
        private final List<TransferListener> listeners = new ArrayList<>();
        private DataSource source;

        Route(Context app, LanShare share) {
            this.app = app;
            this.share = share;
        }

        @Override public void addTransferListener(TransferListener listener) {
            if (!listeners.contains(listener)) listeners.add(listener);
            if (source != null) source.addTransferListener(listener);
        }

        @Override public long open(DataSpec spec) throws IOException {
            source = LanShare.remote(spec.uri) ? new LanAudioDataSource(share) : new DefaultDataSource(app, false);
            listeners.forEach(source::addTransferListener);
            return source.open(spec);
        }

        @Override public int read(byte[] bytes, int start, int size) throws IOException {
            return source.read(bytes, start, size);
        }

        @Override public Uri getUri() { return source == null ? null : source.getUri(); }

        @Override public Map<String, List<String>> getResponseHeaders() {
            return source == null ? Map.of() : source.getResponseHeaders();
        }

        @Override public void close() throws IOException {
            try { if (source != null) source.close(); }
            finally { source = null; }
        }
    }
}
