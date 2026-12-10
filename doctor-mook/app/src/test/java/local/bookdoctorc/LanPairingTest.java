package local.bookdoctorc;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

public class LanPairingTest {
    private static final String HOST = LanWire.id("host"), JOIN = LanWire.id("join");

    private record Result(byte[] token, IOException error) {}

    @Test public void samePinConfirmsSameUniqueTokenForEachPeer() throws Exception {
        Result[] first = simulate("004908", "004908", HOST, JOIN);
        assertNull(first[0].error());
        assertNull(first[1].error());
        assertEquals(LanWire.SECRET_SIZE, first[0].token().length);
        assertArrayEquals(first[0].token(), first[1].token());

        Result[] second = simulate("004908", "004908", HOST, JOIN);
        assertNotNull(second[0].token());
        assertFalse(Arrays.equals(first[0].token(), second[0].token()));
    }

    @Test public void mismatchedPinDoesNotAuthenticateEitherSide() throws Exception {
        assertRejected(simulate("004908", "004909", HOST, JOIN));
    }

    @Test public void bufferedPairRequestArrivesBeforeTheJoinerWaitsForAReply() throws Exception {
        var workers = Executors.newFixedThreadPool(2);
        try (var fromJoin = new PipedInputStream(8192); var toHost = new PipedOutputStream(fromJoin);
             var fromHost = new PipedInputStream(8192); var toJoin = new PipedOutputStream(fromHost);
             var hostIn = new DataInputStream(fromJoin); var hostOut = new DataOutputStream(new BufferedOutputStream(toJoin));
             var joinIn = new DataInputStream(fromHost); var joinOut = new DataOutputStream(new BufferedOutputStream(toHost))) {
            var host = workers.submit(() -> {
                assertEquals(LanWire.MAGIC, hostIn.readInt());
                assertEquals(LanWire.VERSION, hostIn.readUnsignedByte());
                assertEquals(LanWire.PAIR, hostIn.readUnsignedByte());
                assertEquals(JOIN, hostIn.readUTF());
                hostOut.writeByte(LanWire.OK);
                hostOut.flush();
                return LanPairing.confirm(hostIn, hostOut, "004908", HOST, JOIN, true);
            });
            var join = workers.submit(() -> LanPairing.join(joinIn, joinOut, "004908", JOIN, HOST));
            assertArrayEquals(host.get(5, TimeUnit.SECONDS), join.get(5, TimeUnit.SECONDS));
        } finally {
            workers.shutdownNow();
        }
    }

    @Test public void fingerprintMustMatchThePairingTranscriptOnBothSides() throws Exception {
        assertRejected(simulate("123456", "123456", LanWire.id("different cert"), JOIN));
        assertRejected(simulate("123456", "123456", HOST, LanWire.id("different client")));
    }

    private static void assertRejected(Result[] replies) {
        for (Result reply : replies) {
            assertNotNull(reply.error());
            assertNull(reply.token());
        }
    }

    private static Result[] simulate(String hostCode, String joinCode, String hostSeenByJoin, String joinSeenByHost)
            throws Exception {
        var workers = Executors.newFixedThreadPool(2);
        try (var inHost = new PipedInputStream(8192); var outJoin = new PipedOutputStream(inHost);
             var inJoin = new PipedInputStream(8192); var outHost = new PipedOutputStream(inJoin)) {
            var host = workers.submit(() -> exchange(new DataInputStream(inHost), new DataOutputStream(outHost),
                    hostCode, HOST, joinSeenByHost, true));
            var join = workers.submit(() -> exchange(new DataInputStream(inJoin), new DataOutputStream(outJoin),
                    joinCode, JOIN, hostSeenByJoin, false));
            return new Result[]{host.get(12, TimeUnit.SECONDS), join.get(12, TimeUnit.SECONDS)};
        } finally {
            workers.shutdownNow();
        }
    }

    private static Result exchange(DataInputStream in, DataOutputStream out, String code, String me, String peer,
                                   boolean host) {
        try (in; out) {
            return new Result(LanPairing.confirm(in, out, code, me, peer, host), null);
        } catch (IOException failure) {
            return new Result(null, failure);
        }
    }
}
