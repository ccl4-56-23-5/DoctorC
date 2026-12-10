package local.bookdoctorc;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.util.Calendar;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

final class LanIdentity {
    private static final String ALIAS = "mook-lan-tls-v1";
    private final SSLContext server;
    final String id;
    private final java.security.PrivateKey key;
    private final X509Certificate certificate;

    LanIdentity() throws GeneralSecurityException, IOException {
        KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        if (!keys.containsAlias(ALIAS)) {
            Calendar expiry = Calendar.getInstance();
            expiry.add(Calendar.YEAR, 30);
            KeyPairGenerator generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
            generator.initialize(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                    .setCertificateNotAfter(expiry.getTime()).build());
            generator.generateKeyPair();
        }
        certificate = (X509Certificate) keys.getCertificate(ALIAS);
        id = fingerprint(certificate);
        key = (java.security.PrivateKey) keys.getKey(ALIAS, null);
        server = serverContext(key, certificate);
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
                        throw new CertificateException("Mook device identity changed");
                    chain[0].checkValidity();
                }
                @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            }}, null);
            raw.connect(address, 2_000);
            secured = (SSLSocket) client.getSocketFactory()
                    .createSocket(raw, address.getAddress().getHostAddress(), address.getPort(), true);
            secured.setEnabledProtocols(modern(secured.getSupportedProtocols()));
            secured.setSoTimeout(timeout);
            secured.startHandshake();
            return secured;
        } catch (GeneralSecurityException | IOException failure) {
            try { if (secured != null) secured.close(); else raw.close(); }
            catch (IOException close) { failure.addSuppressed(close); }
            throw new IOException("无法连接共享设备", failure);
        }
    }

    private static String[] modern(String[] supported) {
        return java.util.Arrays.stream(supported).filter(p -> p.equals("TLSv1.3") || p.equals("TLSv1.2"))
                .toArray(String[]::new);
    }

    private static String fingerprint(X509Certificate certificate) {
        return LanWire.id(certificate.getPublicKey().getEncoded());
    }
}
