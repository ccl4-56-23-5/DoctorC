package local.bookdoctorc;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Log;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.util.Calendar;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

final class LanIdentity {
    private static final String TAG = "MookLan";
    private static final String LEGACY_ALIAS = "mook-lan-tls-v1";
    private static final String ALIAS = "mook-lan-tls-v2";
    private static final String IDENTITY_MISMATCH = "Mook device identity changed";

    private final SSLContext server;
    final String id;
    private final java.security.PrivateKey key;
    private final X509Certificate certificate;

    LanIdentity() throws GeneralSecurityException, IOException {
        KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        if (!keys.containsAlias(ALIAS)) {
            generateKeyPair();
        }
        X509Certificate loadedCert = (X509Certificate) keys.getCertificate(ALIAS);
        java.security.PrivateKey loadedKey = (java.security.PrivateKey) keys.getKey(ALIAS, null);
        if (loadedCert == null || loadedKey == null) {
            keys.deleteEntry(ALIAS);
            generateKeyPair();
            loadedCert = (X509Certificate) keys.getCertificate(ALIAS);
            loadedKey = (java.security.PrivateKey) keys.getKey(ALIAS, null);
        }
        if (loadedCert == null || loadedKey == null) {
            throw new GeneralSecurityException("Unable to initialize LAN identity key");
        }
        certificate = loadedCert;
        id = fingerprint(certificate);
        key = loadedKey;
        server = serverContext(key, certificate);
        cleanupLegacy(keys);
    }

    private static void generateKeyPair() throws GeneralSecurityException {
        Calendar expiry = Calendar.getInstance();
        expiry.add(Calendar.YEAR, 30);
        KeyPairGenerator generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
        // Conscrypt/BoringSSL signs pre-hashed TLS handshake transcripts via NONEwithECDSA,
        // so DIGEST_NONE must be authorized alongside SHA-* digests on AndroidKeyStore EC keys.
        generator.initialize(new KeyGenParameterSpec.Builder(
                ALIAS, KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                .setDigests(
                        KeyProperties.DIGEST_NONE,
                        KeyProperties.DIGEST_SHA256,
                        KeyProperties.DIGEST_SHA384,
                        KeyProperties.DIGEST_SHA512)
                .setCertificateNotAfter(expiry.getTime())
                .build());
        generator.generateKeyPair();
    }

    private static void cleanupLegacy(KeyStore keys) {
        try {
            if (keys.containsAlias(LEGACY_ALIAS)) keys.deleteEntry(LEGACY_ALIAS);
        } catch (GeneralSecurityException | RuntimeException ignored) {
            Log.w(TAG, "Failed to remove legacy LAN key alias", ignored);
        }
    }

    static SSLContext serverContext(java.security.PrivateKey key, X509Certificate certificate)
            throws GeneralSecurityException {
        // The key manager exposes a single alias in both socket and engine handshakes.
        javax.net.ssl.X509ExtendedKeyManager keyManager = new javax.net.ssl.X509ExtendedKeyManager() {
            private boolean supports(String type) {
                return type != null && (type.equals("EC") || type.startsWith("EC_"));
            }

            @Override public String[] getClientAliases(String type, java.security.Principal[] issuers) { return null; }
            @Override public String chooseClientAlias(String[] types, java.security.Principal[] issuers, Socket socket) { return null; }
            @Override public String[] getServerAliases(String type, java.security.Principal[] issuers) {
                return supports(type) ? new String[]{ALIAS} : null;
            }
            @Override public String chooseServerAlias(String type, java.security.Principal[] issuers, Socket socket) {
                return supports(type) ? ALIAS : null;
            }
            @Override public String chooseEngineServerAlias(String type, java.security.Principal[] issuers,
                                                            javax.net.ssl.SSLEngine engine) {
                return supports(type) ? ALIAS : null;
            }
            @Override public java.security.PrivateKey getPrivateKey(String alias) {
                return ALIAS.equals(alias) ? key : null;
            }
            @Override public X509Certificate[] getCertificateChain(String alias) {
                return ALIAS.equals(alias) ? new X509Certificate[]{certificate} : null;
            }
        };
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(new javax.net.ssl.KeyManager[]{keyManager}, null, null);
        return context;
    }

    byte[] publicKey() { return certificate.getPublicKey().getEncoded(); }

    byte[] sign(byte[] token) throws GeneralSecurityException {
        var signature = java.security.Signature.getInstance("SHA256withECDSA");
        signature.initSign(key);
        signature.update(token);
        return signature.sign();
    }

    static boolean verify(String fingerprint, byte[] token, byte[] key, byte[] proof)
            throws GeneralSecurityException {
        if (!LanWire.id(key).equals(fingerprint)) return false;
        var publicKey = java.security.KeyFactory.getInstance("EC")
                .generatePublic(new java.security.spec.X509EncodedKeySpec(key));
        var signature = java.security.Signature.getInstance("SHA256withECDSA");
        signature.initVerify(publicKey);
        signature.update(token);
        return signature.verify(proof);
    }

    SSLServerSocket listen() throws IOException {
        SSLServerSocket socket = (SSLServerSocket) server.getServerSocketFactory().createServerSocket(0, 24);
        socket.setEnabledProtocols(modern(socket.getSupportedProtocols()));
        return socket;
    }

    static SSLSocket connect(InetSocketAddress address, String id, int timeout) throws IOException {
        return connect(address, id, timeout, null);
    }

    static SSLSocket connect(InetSocketAddress address, String id, int timeout, LanDiscovery.DirectLink link)
            throws IOException {
        SSLSocket secured = null;
        Socket raw = new Socket();
        try {
            SSLContext client = SSLContext.getInstance("TLS");
            client.init(null, new TrustManager[]{new X509TrustManager() {
                @Override public void checkClientTrusted(X509Certificate[] chain, String auth) throws CertificateException {
                    throw new CertificateException("Client certificate is not expected");
                }
                @Override public void checkServerTrusted(X509Certificate[] chain, String auth) throws CertificateException {
                    if (chain == null || chain.length != 1 || !id.equals(fingerprint(chain[0])))
                        throw new CertificateException(IDENTITY_MISMATCH);
                    chain[0].checkValidity();
                }
                @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            }}, null);
            if (link != null) {
                if (link.network() != null) link.network().bindSocket(raw);
                raw.bind(new InetSocketAddress(link.local(), 0));
            }
            raw.connect(address, Math.min(timeout, 3_000));
            secured = (SSLSocket) client.getSocketFactory()
                    .createSocket(raw, address.getAddress().getHostAddress(), address.getPort(), true);
            secured.setEnabledProtocols(modern(secured.getSupportedProtocols()));
            secured.setSoTimeout(timeout);
            secured.startHandshake();
            return secured;
        } catch (GeneralSecurityException | IOException failure) {
            Log.w(TAG, "LAN connect failed to " + address, failure);
            try { if (secured != null) secured.close(); else raw.close(); }
            catch (IOException close) { failure.addSuppressed(close); }
            throw new IOException(describeFailure(failure), failure);
        }
    }

    static String describeFailure(Throwable failure) {
        if (containsCause(failure, CertificateException.class, IDENTITY_MISMATCH)) {
            return "设备身份已变更，请解除绑定后重新配对";
        }
        if (containsCause(failure, SocketTimeoutException.class, null)) {
            return "连接设备超时，请确认两台设备在同一局域网";
        }
        if (containsCause(failure, ConnectException.class, null)) {
            return "对方暂未响应连接，请确认对方已开启局域网共享";
        }
        if (containsCause(failure, SSLException.class, null)) {
            return "安全握手失败，请确认双方已升级到新版并重试";
        }
        return "无法连接共享设备";
    }

    private static boolean containsCause(Throwable error, Class<?> type, String messageSnippet) {
        Throwable cursor = error;
        int depth = 0;
        while (cursor != null && depth++ < 8) {
            if (type.isInstance(cursor)) {
                if (messageSnippet == null) return true;
                String msg = cursor.getMessage();
                if (msg != null && msg.contains(messageSnippet)) return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    private static String[] modern(String[] supported) {
        return java.util.Arrays.stream(supported).filter(p -> p.equals("TLSv1.3") || p.equals("TLSv1.2"))
                .toArray(String[]::new);
    }

    private static String fingerprint(X509Certificate certificate) {
        return LanWire.id(certificate.getPublicKey().getEncoded());
    }
}
