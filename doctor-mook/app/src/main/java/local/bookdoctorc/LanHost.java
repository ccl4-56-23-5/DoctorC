package local.bookdoctorc;

import android.content.Context;
import android.os.PowerManager;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;

final class LanHost implements AutoCloseable {
    private final Context app;
    private final LanShare sharing;
    private final LanIdentity identity;
    private final LanSources sources;
    private final SSLServerSocket listener;
    private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor requests = new ThreadPoolExecutor(0, 16, 25, TimeUnit.SECONDS,
            new java.util.concurrent.SynchronousQueue<>());

    LanHost(Context app, LanShare sharing) throws IOException, GeneralSecurityException {
        this.app = app;
        this.sharing = sharing;
        identity = sharing.identity();
        sources = new LanSources(app, sharing);
        listener = identity.listen();
    }

    int port() { return listener.getLocalPort(); }

    void start() {
        new Thread(this::accept, "mook-lan-listener").start();
    }

    private void accept() {
        while (!listener.isClosed()) {
            try {
                SSLSocket socket = (SSLSocket) listener.accept();
                if (!LanDiscovery.isDirect(app, socket.getInetAddress(), socket.getLocalAddress())) {
                    android.util.Log.w("MookLan", "Rejected non-direct peer " + socket.getInetAddress()
                            + " on local " + socket.getLocalAddress());
                    closeSocket(socket);
                    continue;
                }
                sockets.add(socket);
                try {
                    requests.execute(() -> handle(socket));
                } catch (RejectedExecutionException busy) {
                    sockets.remove(socket);
                    closeSocket(socket);
                }
            } catch (IOException failure) {
                if (!listener.isClosed()) android.util.Log.w("MookLan", "LAN listener closed", failure);
                break;
            }
        }
    }

    private void handle(SSLSocket socket) {
        try (socket) {
            socket.setSoTimeout(9_000);
            socket.startHandshake();
            var in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            var reply = new Reply(new BufferedOutputStream(socket.getOutputStream()));
            var out = new DataOutputStream(reply);
            try {
                if (!sharing.running() || in.readInt() != LanWire.MAGIC || in.readUnsignedByte() != LanWire.VERSION)
                    return;
                int mode = in.readUnsignedByte();
                String id = in.readUTF();
                if (!LanWire.isId(id) || identity.id.equals(id)) throw new LanWire.RemoteError(LanWire.AUTH);
                if (mode == LanWire.PAIR) {
                    pair(id, in, out);
                } else {
                    byte[] token = new byte[LanWire.SECRET_SIZE];
                    in.readFully(token);
                    LanShare.Peer peer = sharing.authenticate(id, token);
                    serve(mode, peer, in, out);
                }
                out.flush();
            } catch (IOException | GeneralSecurityException | RuntimeException failure) {
                android.util.Log.w("MookLan", "LAN request failed", failure);
                if (!reply.started) {
                    int status = failure instanceof LanWire.RemoteError error ? error.status : LanWire.FAILED;
                    out.writeByte(status);
                    out.flush();
                }
            }
        } catch (IOException unavailable) {
            android.util.Log.w("MookLan", "LAN peer connection/handshake failed", unavailable);
        } finally {
            sockets.remove(socket);
        }
    }

    private void pair(String id, DataInputStream in, DataOutputStream out) throws IOException, GeneralSecurityException {
        LanShare.Code code = sharing.beginPair();
        out.writeByte(LanWire.OK);
        out.flush();
        byte[] token = LanPairing.confirm(in, out, code.value(), identity.id, id, true);
        String name = LanShare.cleanName(LanWire.text(in, 256));
        byte[] key = LanWire.readBytes(in, 512);
        byte[] signature = LanWire.readBytes(in, 160);
        if (!LanIdentity.verify(id, token, key, signature)) {
            out.writeByte(LanWire.AUTH);
            return;
        }
        try {
            sharing.accept(code, new LanShare.Peer(id, name, token));
        } catch (IOException failure) {
            out.writeByte(failure instanceof LanWire.RemoteError error ? error.status : LanWire.FAILED);
            return;
        }
        out.writeByte(LanWire.OK);
        LanWire.text(out, sharing.ownName(), 256);
    }

    private void serve(int mode, LanShare.Peer peer, DataInputStream in, DataOutputStream out) throws IOException {
        if (mode == LanWire.FORGET) {
            sharing.revoke(peer);
            out.writeByte(LanWire.OK);
            return;
        }
        if (mode == LanWire.CATALOG) {
            List<LanSources.Entry> entries = sources.catalog();
            out.writeByte(LanWire.OK);
            out.writeInt(entries.size());
            for (LanSources.Entry entry : entries) entry.write(out);
            return;
        }
        String item = in.readUTF();
        if (!LanWire.isId(item)) throw new LanWire.RemoteError(LanWire.MISSING);
        if (mode == LanWire.AUDIO) {
            long offset = in.readLong();
            long length = in.readLong();
            if (!sharing.trusted(peer)) throw new LanWire.RemoteError(LanWire.AUTH);
            streamAudio(item, offset, length, peer, out);
        } else if (mode == LanWire.BOOK_INDEX) {
            sources.bookIndex(item, out);
        } else if (mode == LanWire.BOOK_PAGE) {
            var page = sources.page(item, in.readInt());
            byte[] html = page.html().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            if (html.length > LanSources.PAGE_LIMIT) throw new IOException("章节过大");
            out.writeByte(LanWire.OK);
            LanWire.text(out, page.path());
            LanWire.bytes(out, html, LanSources.PAGE_LIMIT);
        } else if (mode == LanWire.BOOK_ASSET) {
            var asset = sources.asset(item, LanWire.text(in));
            out.writeByte(LanWire.OK);
            LanWire.text(out, asset.mime(), 256);
            LanWire.bytes(out, asset.bytes(), ReaderDocument.ASSET_LIMIT);
        } else {
            throw new IOException("未知的共享请求");
        }
    }

    private void streamAudio(String item, long offset, long length, LanShare.Peer peer,
                             DataOutputStream out) throws IOException {
        PowerManager power = app.getSystemService(PowerManager.class);
        PowerManager.WakeLock wake = power == null ? null : power.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK, "MookDoctorC:lanAudio");
        try {
            if (wake != null) wake.acquire(TimeUnit.HOURS.toMillis(2));
            sources.audio(item, offset, length, out, () -> sharing.trusted(peer));
        } finally {
            if (wake != null && wake.isHeld()) wake.release();
        }
    }

    @Override public void close() {
        try { listener.close(); }
        catch (IOException ignored) { }
        sockets.forEach(LanHost::closeSocket);
        requests.shutdownNow();
        // A provider may still be unwinding on an I/O thread.
        new Thread(sources::close, "mook-lan-release").start();
    }

    private static void closeSocket(Socket socket) {
        try { socket.close(); }
        catch (IOException ignored) { }
    }

    private static final class Reply extends FilterOutputStream {
        boolean started;

        Reply(OutputStream out) { super(out); }

        @Override public void write(int value) throws IOException {
            started = true;
            out.write(value);
        }

        @Override public void write(byte[] bytes, int start, int count) throws IOException {
            started = true;
            out.write(bytes, start, count);
        }
    }
}
