package local.bookdoctorc;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.io.EOFException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Framing shared by both ends of the local TLS connection. */
final class LanWire {
    static final int MAGIC = 0x4d4f4f4b;
    static final int VERSION = 2;
    static final int PAIR = 1, CATALOG = 2, AUDIO = 3, BOOK_INDEX = 4, BOOK_PAGE = 5, BOOK_ASSET = 6, FORGET = 7;
    static final int MUSIC_METADATA = 8, MUSIC_PLAYBACK = 9, AUDIO_CHECKED = 10;
    static final int OK = 0, AUTH = 1, MISSING = 2, FAILED = 3, BAD_RANGE = 4, CHANGED = 5;
    static final int TEXT_LIMIT = 64 * 1024;
    static final int ITEM_LIMIT = 100_000;
    static final int SECRET_SIZE = 32;

    static byte[] readBytes(DataInput in, int limit) throws IOException {
        int size = in.readInt();
        if (size < 0 || size > limit) throw new IOException("共享数据大小无效");
        byte[] value = new byte[size];
        in.readFully(value);
        return value;
    }

    static void bytes(DataOutput out, byte[] value, int limit) throws IOException {
        if (value.length > limit) throw new IOException("共享数据过大");
        out.writeInt(value.length);
        out.write(value);
    }

    static String text(DataInput in, int limit) throws IOException {
        return new String(readBytes(in, limit), StandardCharsets.UTF_8);
    }

    static void text(DataOutput out, String value, int limit) throws IOException {
        bytes(out, value.getBytes(StandardCharsets.UTF_8), limit);
    }

    static void text(DataOutput out, String value) throws IOException { text(out, value, TEXT_LIMIT); }
    static String text(DataInput in) throws IOException { return text(in, TEXT_LIMIT); }

    static int count(DataInput in) throws IOException {
        int count = in.readInt();
        if (count < 0 || count > ITEM_LIMIT) throw new IOException("共享目录超出上限");
        return count;
    }

    static void writeHeader(DataOutput out, int mode, String clientId) throws IOException {
        out.writeInt(MAGIC);
        out.writeByte(VERSION);
        out.writeByte(mode);
        out.writeUTF(clientId);
    }

    static boolean isId(String value) {
        if (value == null || value.length() != 64) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!((c >= 'a' && c <= 'f') || (c >= '0' && c <= '9'))) return false;
        }
        return true;
    }

    static String id(String value) { return id(value.getBytes(StandardCharsets.UTF_8)); }

    static String id(byte[] value) {
        byte[] digest = sha256(value);
        char[] hex = new char[digest.length * 2];
        for (int i = 0; i < digest.length; i++) {
            hex[2 * i] = Character.forDigit((digest[i] & 0xff) >>> 4, 16);
            hex[2 * i + 1] = Character.forDigit(digest[i] & 0x0f, 16);
        }
        return new String(hex);
    }

    static byte[] sha256(byte[] value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value);
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static void requireOk(DataInput in) throws IOException {
        int status = in.readUnsignedByte();
        if (status == OK) return;
        throw new RemoteError(status);
    }

    static RemoteError remoteError(Throwable failure) {
        for (int i = 0; failure != null && i < 12; i++, failure = failure.getCause()) {
            if (failure instanceof RemoteError error) return error;
        }
        return null;
    }

    static boolean retryAudio(Throwable failure) {
        boolean interrupted = false;
        for (int i = 0; failure != null && i < 12; i++, failure = failure.getCause()) {
            if (failure instanceof RemoteError || failure instanceof java.security.cert.CertificateException) return false;
            if (failure instanceof AudioOffline || failure instanceof EOFException
                    || failure instanceof SocketTimeoutException || failure instanceof SocketException) interrupted = true;
        }
        return interrupted;
    }

    static final class AudioOffline extends IOException {
        AudioOffline() { super("暂时无法连接共享设备"); }
    }

    static final class RemoteError extends IOException {
        final int status;

        RemoteError(int status) {
            super(switch (status) {
                case AUTH -> "配对码已过期、输入错误，或对方已解除绑定";
                case MISSING -> "对方已停止分享，或资源已移除";
                case BAD_RANGE -> "已超出音频可播放范围";
                case CHANGED -> "发送端的音频已更改，请重新打开曲目";
                default -> "设备无法读取这项资源";
            });
            this.status = status;
        }
    }

    private LanWire() {}
}
