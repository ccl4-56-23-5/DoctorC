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
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

@UnstableApi
final class LanAudioDataSource extends BaseDataSource {
    private final LanShare share;
    private final Predicate<Uri> retryAllowed;
    private LanAudioTransfer transfer;
    private Uri uri;
    private Uri pinnedUri;
    private String pinnedRevision = "";
    private boolean started;

    private LanAudioDataSource(LanShare share, Predicate<Uri> retryAllowed) {
        super(true);
        this.share = share;
        this.retryAllowed = retryAllowed;
    }

    static DataSource.Factory factory(Context context, Predicate<Uri> retryAllowed) {
        Context app = context.getApplicationContext();
        LanShare share = LanShare.get(app);
        return () -> new Route(app, share, retryAllowed);
    }

    @Override public long open(DataSpec spec) throws IOException {
        transferInitializing(spec);
        uri = spec.uri;
        if (!uri.equals(pinnedUri)) pinnedRevision = "";
        pinnedUri = uri;
        try {
            transfer = new LanAudioTransfer(
                    (position, length, revision) -> share.audioRange(spec.uri, position, length, revision),
                    () -> retryAllowed.test(spec.uri), spec.position, spec.length, pinnedRevision);
            pinnedRevision = transfer.revision();
            started = true;
            transferStarted(spec);
            return transfer.length();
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
        if (!share.audioAllowed(uri)) throw new LanWire.RemoteError(LanWire.AUTH);
        int read = transfer.read(data, offset, length);
        if (read > 0) bytesTransferred(read);
        return read < 0 ? C.RESULT_END_OF_INPUT : read;
    }

    @Override public Uri getUri() { return uri; }

    @Override public void close() throws IOException {
        uri = null;
        try { if (transfer != null) transfer.close(); }
        finally {
            transfer = null;
            if (started) {
                started = false;
                transferEnded();
            }
        }
    }

    private static final class Route implements DataSource {
        private final Context app;
        private final LanAudioDataSource remote;
        private final List<TransferListener> listeners = new ArrayList<>();
        private DataSource source;

        Route(Context app, LanShare share, Predicate<Uri> retryAllowed) {
            this.app = app;
            remote = new LanAudioDataSource(share, retryAllowed);
        }

        @Override public void addTransferListener(TransferListener listener) {
            if (!listeners.contains(listener)) listeners.add(listener);
            if (source != null) source.addTransferListener(listener);
        }

        @Override public long open(DataSpec spec) throws IOException {
            source = LanShare.remote(spec.uri) ? remote : new DefaultDataSource(app, false);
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
