package local.bookdoctorc;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.DataOutputStream;
import java.io.Flushable;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.bouncycastle.crypto.agreement.jpake.JPAKEParticipant;
import org.bouncycastle.crypto.agreement.jpake.JPAKEPrimeOrderGroups;
import org.bouncycastle.crypto.agreement.jpake.JPAKERound1Payload;
import org.bouncycastle.crypto.agreement.jpake.JPAKERound2Payload;
import org.bouncycastle.crypto.agreement.jpake.JPAKERound3Payload;

/** J-PAKE authenticates the TLS endpoint fingerprints using the six-digit code. */
final class LanPairing {
    static byte[] join(DataInput in, DataOutputStream out, String code, String deviceId, String peerId)
            throws IOException {
        LanWire.writeHeader(out, LanWire.PAIR, deviceId);
        out.flush();
        LanWire.requireOk(in);
        return confirm(in, out, code, deviceId, peerId, false);
    }

    static <T extends DataOutput & Flushable> byte[] confirm(
            DataInput in, T out, String code, String deviceId, String peerId, boolean host) throws IOException {
        String local = (host ? "host:" : "join:") + deviceId;
        String peer = (host ? "join:" : "host:") + peerId;
        JPAKEParticipant agreement = new JPAKEParticipant(local, code.toCharArray(), JPAKEPrimeOrderGroups.NIST_3072);
        try {
            JPAKERound1Payload one = agreement.createRound1PayloadToSend();
            out.writeByte(LanWire.OK);
            number(out, one.getGx1());
            number(out, one.getGx2());
            proof(out, one.getKnowledgeProofForX1());
            proof(out, one.getKnowledgeProofForX2());
            out.flush();
            LanWire.requireOk(in);
            agreement.validateRound1PayloadReceived(new JPAKERound1Payload(peer, number(in), number(in),
                    proof(in), proof(in)));

            JPAKERound2Payload two = agreement.createRound2PayloadToSend();
            out.writeByte(LanWire.OK);
            number(out, two.getA());
            proof(out, two.getKnowledgeProofForX2s());
            out.flush();
            LanWire.requireOk(in);
            agreement.validateRound2PayloadReceived(new JPAKERound2Payload(peer, number(in), proof(in)));

            BigInteger material = agreement.calculateKeyingMaterial();
            BigInteger mac = agreement.createRound3PayloadToSend(material).getMacTag();
            out.writeByte(LanWire.OK);
            number(out, mac);
            out.flush();
            LanWire.requireOk(in);
            agreement.validateRound3PayloadReceived(new JPAKERound3Payload(peer, number(in)), material);

            // A distinct application key stays on the two paired devices.
            byte[] secret = material.toByteArray();
            byte[] context = ("Mook LAN v2 " + (host ? local + peer : peer + local)).getBytes(StandardCharsets.UTF_8);
            byte[] input = Arrays.copyOf(secret, secret.length + context.length);
            System.arraycopy(context, 0, input, secret.length, context.length);
            byte[] token = LanWire.sha256(input);
            Arrays.fill(secret, (byte) 0);
            Arrays.fill(input, (byte) 0);
            return token;
        } catch (org.bouncycastle.crypto.CryptoException | IllegalArgumentException error) {
            throw new LanWire.RemoteError(LanWire.AUTH);
        }
    }

    private static void number(DataOutput out, BigInteger value) throws IOException {
        LanWire.bytes(out, value.toByteArray(), 385);
    }

    private static BigInteger number(DataInput in) throws IOException {
        byte[] value = LanWire.readBytes(in, 385);
        if (value.length == 0) throw new IOException("配对数据无效");
        return new BigInteger(value);
    }

    private static void proof(DataOutput out, BigInteger[] proof) throws IOException {
        number(out, proof[0]);
        number(out, proof[1]);
    }

    private static BigInteger[] proof(DataInput in) throws IOException {
        return new BigInteger[]{number(in), number(in)};
    }

    private LanPairing() {}
}
