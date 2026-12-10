package local.bookdoctorc;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Base64;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import javax.net.ssl.SSLSocket;
import org.json.JSONArray;
import org.json.JSONException;

final class LanShare {
    static final String SCHEME = "mooklan";
    static final String PERMISSION = Manifest.permission.ACCESS_LOCAL_NETWORK;
    static final long CODE_DURATION = 120_000;

    record Endpoint(String instance, String id, String name, List<InetSocketAddress> addresses) {}
    record Peer(String id, String name, byte[] token) {}
    record Target(String peer, String id) {}
    record Code(String value, long expires) {}
    private record Catalog(Endpoint endpoint, List<LanSources.Entry> entries) {}
    private static final int PAIR_TRIES = 6, MAX_PEERS = 32;
    private static LanShare instance;

    static synchronized LanShare get(Context context) {
        if (instance == null) instance = new LanShare(context.getApplicationContext());
        return instance;
    }

    private final Context app;
    private final SharedPreferences options, saved, positions;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final java.util.concurrent.ExecutorService work = Executors.newFixedThreadPool(4);
    private final Set<Runnable> observers = new HashSet<>();
    private final Map<String, Endpoint> nearby = new ConcurrentHashMap<>();
    private final Map<String, Peer> peers = new ConcurrentHashMap<>();
    private final Map<String, Catalog> catalogs = new ConcurrentHashMap<>();
    private final Set<String> loading = new HashSet<>();
    private final SecureRandom random = new SecureRandom();
    private final Runnable poll = this::poll;
    private final Runnable expire = this::expireCode;
    private volatile LanIdentity identity;
    private volatile boolean running;
    private volatile String warning;
    private Code code;
    private int failedCodes;

    private LanShare(Context app) {
        this.app = app;
        options = app.getSharedPreferences("lan_options", Context.MODE_PRIVATE);
        saved = app.getSharedPreferences("lan_peers", Context.MODE_PRIVATE);
        positions = app.getSharedPreferences("lan_positions", Context.MODE_PRIVATE);
        for (var stored : saved.getAll().entrySet()) {
            if (!LanWire.isId(stored.getKey()) || !(stored.getValue() instanceof String value)) continue;
            try {
                JSONArray entry = new JSONArray(value);
                byte[] token = Base64.decode(entry.getString(1), Base64.NO_WRAP);
                if (token.length == LanWire.SECRET_SIZE)
                    peers.put(stored.getKey(), new Peer(stored.getKey(), cleanName(entry.getString(0)), token));
            } catch (IllegalArgumentException | JSONException invalid) {
                android.util.Log.w("MookLan", "Ignoring invalid paired-device entry");
            }
        }
    }

    static boolean permitted(Context context) {
        return Build.VERSION.SDK_INT < 37 || context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED;
    }

    boolean enabled() { return options.getBoolean("enabled", false); }
    boolean running() { return running; }
    boolean visible() { return options.getBoolean("visible", true); }
    boolean shareMusic() { return options.getBoolean("music", false); }
    boolean shareBooks() { return options.getBoolean("books", false); }
    String warning() { return warning; }
    String deviceId() { return identity == null ? "" : identity.id; }

    String ownName() {
        String name = Settings.Global.getString(app.getContentResolver(), Settings.Global.DEVICE_NAME);
        return cleanName(name == null || name.isBlank() ? Build.MODEL : name);
    }

    static String cleanName(String raw) {
        String cleaned = raw.replaceAll("[\\p{Cntrl}\\p{Cf}]", " ").strip();
        int count = cleaned.codePointCount(0, cleaned.length());
        if (count > 32) cleaned = cleaned.substring(0, cleaned.offsetByCodePoints(0, 32));
        return cleaned.isEmpty() ? "Mook 设备" : cleaned;
    }

    synchronized LanIdentity identity() throws GeneralSecurityException, IOException {
        if (identity == null) identity = new LanIdentity();
        return identity;
    }

    void addObserver(Runnable listener) { observers.add(listener); }
    void removeObserver(Runnable listener) { observers.remove(listener); }

    private void changed() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(this::changed);
            return;
        }
        List.copyOf(observers).forEach(Runnable::run);
    }

    void enable(boolean value) {
        options.edit().putBoolean("enabled", value).apply();
        warning = null;
        if (value) ensureService();
        else {
            stopped(null);
            app.stopService(new Intent(app, LanShareService.class));
        }
        changed();
    }

    void ensureService() {
        if (!enabled() || running || !permitted(app)) return;
        try {
            app.startForegroundService(new Intent(app, LanShareService.class));
        } catch (RuntimeException failure) {
            stopped("无法启动共享，请在前台重新开启");
        }
    }

    void setVisible(boolean value) {
        options.edit().putBoolean("visible", value).apply();
        changed();
        if (value) refresh();
    }

    void setExport(boolean songs, boolean value) {
        options.edit().putBoolean(songs ? "music" : "books", value).apply();
        changed();
    }

    void started() {
        if (!enabled()) return;
        running = true;
        warning = null;
        poll();
        changed();
    }

    void stopped(String reason) {
        running = false;
        warning = reason;
        synchronized (this) { code = null; }
        main.removeCallbacks(poll);
        main.removeCallbacks(expire);
        nearby.clear();
        catalogs.clear();
        loading.clear();
        changed();
    }

    void discoveryWarning(String value) {
        warning = value;
        changed();
    }

    synchronized Code currentCode() {
        return code == null || code.expires() <= SystemClock.elapsedRealtime() ? null : code;
    }

    synchronized long codeRemainingMs() {
        Code current = currentCode();
        return current == null ? 0L : Math.max(0L, current.expires() - SystemClock.elapsedRealtime());
    }

    void newCode() {
        if (!running) return;
        synchronized (this) {
            code = new Code(String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000)),
                    SystemClock.elapsedRealtime() + CODE_DURATION);
            failedCodes = 0;
        }
        main.removeCallbacks(expire);
        main.postDelayed(expire, CODE_DURATION);
        changed();
    }

    private void expireCode() {
        synchronized (this) { if (currentCode() == null) code = null; }
        changed();
    }

    synchronized Code beginPair() throws IOException {
        Code current = currentCode();
        if (current == null || failedCodes >= PAIR_TRIES || !running)
            throw new LanWire.RemoteError(LanWire.AUTH);
        failedCodes++;
        return current;
    }

    synchronized void accept(Code session, Peer peer) throws IOException {
        if (session != currentCode() || !running) throw new LanWire.RemoteError(LanWire.AUTH);
        save(peer);
        failedCodes = Math.max(0, failedCodes - 1);
        main.post(() -> {
            changed();
            refresh();
        });
    }

    private synchronized void save(Peer peer) throws IOException {
        if (!peers.containsKey(peer.id()) && peers.size() >= MAX_PEERS) throw new IOException("已达到绑定设备上限");
        String entry = new JSONArray().put(peer.name()).put(Base64.encodeToString(peer.token(), Base64.NO_WRAP)).toString();
        if (!saved.edit().putString(peer.id(), entry).commit()) throw new IOException("无法保存绑定设备");
        peers.put(peer.id(), peer);
    }

    Peer authenticate(String id, byte[] token) throws IOException {
        Peer peer = peers.get(id);
        if (!running || peer == null || !MessageDigest.isEqual(peer.token(), token))
            throw new LanWire.RemoteError(LanWire.AUTH);
        return peer;
    }

    boolean trusted(Peer peer) { return running && peers.get(peer.id()) == peer; }

    List<Peer> paired() {
        return peers.values().stream().sorted(Comparator.comparing(Peer::name).thenComparing(Peer::id))
                .collect(java.util.stream.Collectors.toList());
    }

    boolean online(String id) { return nearby.containsKey(id); }

    List<Endpoint> invitations() {
        return nearby.values().stream().filter(endpoint -> !peers.containsKey(endpoint.id()))
                .sorted(Comparator.comparing(Endpoint::name).thenComparing(Endpoint::id))
                .collect(java.util.stream.Collectors.toList());
    }

    void found(Endpoint endpoint) {
        if (!running) return;
        nearby.put(endpoint.id(), endpoint);
        refresh(endpoint);
        changed();
    }

    void lost(String service) {
        nearby.values().removeIf(endpoint -> {
            if (!endpoint.instance().equals(service)) return false;
            catalogs.remove(endpoint.id());
            return true;
        });
        changed();
    }

    void join(Endpoint endpoint, String code, Consumer<Exception> done) {
        work.execute(() -> {
            Exception problem = null;
            try {
                if (!running || !endpoint.equals(nearby.get(endpoint.id()))) throw new IOException("设备已离线，请重新发现");
                LanIdentity mine = identity();
                try (Connection connection = connect(endpoint)) {
                    byte[] token = LanPairing.join(connection.in, connection.out, code, mine.id, endpoint.id());
                    LanWire.text(connection.out, ownName(), 256);
                    LanWire.bytes(connection.out, mine.publicKey(), 512);
                    LanWire.bytes(connection.out, mine.sign(token), 160);
                    connection.out.flush();
                    LanWire.requireOk(connection.in);
                    String confirmedName = LanWire.text(connection.in, 256);
                    if (!running) throw new IOException("局域网共享已关闭");
                    save(new Peer(endpoint.id(), cleanName(confirmedName), token));
                }
            } catch (java.io.EOFException interrupted) {
                problem = new IOException("配对未完成，连接已中断或配对码已失效", interrupted);
            } catch (IOException | GeneralSecurityException failure) {
                problem = failure;
            }
            Exception outcome = problem;
            main.post(() -> {
                refresh();
                changed();
                done.accept(outcome);
            });
        });
    }

    void forget(String id, Consumer<Exception> done) {
        work.execute(() -> {
            Exception error = null;
            Peer peer = peers.get(id);
            if (peer != null) {
                try {
                    revoke(peer);
                    Endpoint endpoint = nearby.get(id);
                    if (endpoint != null && running) {
                        try (Connection connection = request(endpoint, peer, LanWire.FORGET)) {
                            connection.out.flush();
                            LanWire.requireOk(connection.in);
                        } catch (IOException unavailable) {
                            // Local revocation works even if the peer is offline.
                        }
                    }
                } catch (IOException failure) {
                    error = failure;
                }
            }
            Exception outcome = error;
            main.post(() -> {
                changed();
                done.accept(outcome);
            });
        });
    }

    synchronized void revoke(Peer peer) throws IOException {
        if (peers.get(peer.id()) != peer) return;
        if (!saved.edit().remove(peer.id()).commit()) throw new IOException("无法解除绑定");
        peers.remove(peer.id());
        catalogs.remove(peer.id());
        changed();
    }

    private void poll() {
        main.removeCallbacks(poll);
        if (!running) return;
        refresh();
        main.postDelayed(poll, 15_000);
    }

    void refresh() {
        if (running && visible()) nearby.values().forEach(this::refresh);
    }

    private void refresh(Endpoint endpoint) {
        Peer peer = peers.get(endpoint.id());
        if (!visible() || peer == null || !loading.add(endpoint.id())) return;
        work.execute(() -> {
            Catalog catalog = null;
            try (Connection connection = request(endpoint, peer, LanWire.CATALOG)) {
                connection.out.flush();
                LanWire.requireOk(connection.in);
                int count = LanWire.count(connection.in);
                List<LanSources.Entry> items = new ArrayList<>(count);
                for (int i = 0; i < count; i++) items.add(LanSources.Entry.read(connection.in));
                catalog = new Catalog(endpoint, List.copyOf(items));
            } catch (IOException unavailable) {
                android.util.Log.d("MookLan", "Shared catalog temporarily unavailable", unavailable);
            }
            Catalog outcome = catalog;
            main.post(() -> {
                loading.remove(endpoint.id());
                if (!running || !trusted(peer) || !endpoint.equals(nearby.get(endpoint.id()))) return;
                Catalog old = outcome == null ? catalogs.remove(endpoint.id()) : catalogs.put(endpoint.id(), outcome);
                if (!java.util.Objects.equals(old, outcome)) changed();
            });
        });
    }

    static boolean remote(Uri uri) { return uri != null && SCHEME.equals(uri.getScheme()); }

    static boolean remote(String uri) { return uri != null && uri.startsWith(SCHEME + "://"); }

    static Uri uri(String peer, String id) {
        return new Uri.Builder().scheme(SCHEME).authority(peer).appendPath(id).build();
    }

    private static Target target(Uri uri) throws IOException {
        if (!remote(uri) || !LanWire.isId(uri.getHost()) || !LanWire.isId(uri.getLastPathSegment()))
            throw new IOException("共享资源编号无效");
        return new Target(uri.getHost(), uri.getLastPathSegment());
    }

    static long bookId(Uri uri) {
        return -1L - Long.parseLong(LanWire.id(uri.toString()).substring(0, 15), 16);
    }

    List<Library.Book> books() {
        if (!running || !visible()) return List.of();
        List<Library.Book> result = new ArrayList<>();
        for (Catalog catalog : catalogs.values()) {
            for (LanSources.Entry item : catalog.entries()) {
                if (item.song()) continue;
                Uri uri = uri(catalog.endpoint().id(), item.id());
                String prefix = uri.toString();
                result.add(new Library.Book(bookId(uri), 0, uri, item.name(), item.title(), item.author(),
                        item.epub(), positions.getInt(prefix + ":chapter", 0),
                        Float.intBitsToFloat(positions.getInt(prefix + ":position", 0)), positions.getLong(prefix + ":read", 0),
                        positions.getInt(prefix + ":offset", -1), "", ""));
            }
        }
        result.sort(Comparator.comparing(Library.Book::title, String.CASE_INSENSITIVE_ORDER)
                .thenComparingLong(Library.Book::id));
        return result;
    }

    Library.Book book(long id) {
        for (Library.Book book : books()) if (book.id() == id) return book;
        return null;
    }

    List<MusicStore.Song> songs() {
        if (!running || !visible()) return List.of();
        List<MusicStore.Song> result = new ArrayList<>();
        for (Catalog catalog : catalogs.values()) {
            Peer peer = peers.get(catalog.endpoint().id());
            if (peer == null) continue;
            for (LanSources.Entry item : catalog.entries()) {
                if (!item.song()) continue;
                Uri uri = uri(peer.id(), item.id());
                String folder = peer.name() + " · " + item.folder();
                result.add(new MusicStore.Song(uri, item.name(), folder, peer.id() + ":" + item.folderId(),
                        item.bytes(), item.modified(), item.added(), 0, 0, positions.getLong(uri.toString() + ":music", 0)));
            }
        }
        result.sort(Comparator.comparing(MusicStore.Song::getKey));
        return result;
    }

    void saveProgress(Library.Book book, int chapter, double position, int offset, boolean opened) {
        String key = book.uri().toString();
        SharedPreferences.Editor change = positions.edit().putInt(key + ":chapter", chapter)
                .putInt(key + ":position", Float.floatToIntBits((float) position)).putInt(key + ":offset", offset);
        if (opened) change.putLong(key + ":read", System.currentTimeMillis());
        change.apply();
    }

    void saveSong(String key, long position) {
        positions.edit().putLong(key + ":music", position).apply();
    }

    String name(Uri uri) {
        Peer peer = peers.get(uri.getHost());
        return peer == null ? "共享设备" : peer.name();
    }

    Connection open(Uri uri, int mode) throws IOException {
        Target target = target(uri);
        Peer peer = peers.get(target.peer());
        Endpoint endpoint = nearby.get(target.peer());
        if (!running || endpoint == null || peer == null)
            throw new IOException("共享设备已离线，请确认两台设备仍在同一局域网");
        Connection connection = request(endpoint, peer, mode);
        try {
            connection.out.writeUTF(target.id());
            return connection;
        } catch (IOException failure) {
            connection.close();
            throw failure;
        }
    }

    private Connection request(Endpoint endpoint, Peer peer, int mode) throws IOException {
        Connection connection = connect(endpoint);
        try {
            connection.header(mode, deviceId());
            connection.out.write(peer.token());
            return connection;
        } catch (IOException failure) {
            connection.close();
            throw failure;
        }
    }

    private Connection connect(Endpoint endpoint) throws IOException {
        IOException failure = new IOException("设备不在当前局域网");
        for (InetSocketAddress address : endpoint.addresses()) {
            if (!LanDiscovery.isDirect(app, address.getAddress())) continue;
            try { return new Connection(LanIdentity.connect(address, endpoint.id(), 9_000)); }
            catch (IOException unavailable) { failure = unavailable; }
        }
        throw failure;
    }

    static final class Connection implements Closeable {
        final SSLSocket socket;
        final DataInputStream in;
        final DataOutputStream out;

        Connection(SSLSocket socket) throws IOException {
            this.socket = socket;
            try {
                in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
                out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            } catch (IOException failure) {
                socket.close();
                throw failure;
            }
        }

        void header(int mode, String clientId) throws IOException {
            LanWire.writeHeader(out, mode, clientId);
        }

        @Override public void close() throws IOException { socket.close(); }
    }
}
