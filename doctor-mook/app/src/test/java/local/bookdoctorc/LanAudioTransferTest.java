package local.bookdoctorc;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

import static org.junit.Assert.*;

public class LanAudioTransferTest {
    private static final String REVISION = LanWire.id("test audio revision");

    @Test public void resumesAfterLastDeliveredByte() throws Exception {
        var offsets = new ArrayList<Long>();
        var closed = new ArrayList<Long>();
        LanAudioTransfer.OpenRange open = (position, length, revision) -> {
            offsets.add(position);
            if (position == 120) {
                assertEquals("", revision);
                return new LanAudioTransfer.Range(new ByteArrayInputStream(new byte[]{10, 11}),
                        () -> closed.add(position), 5, REVISION);
            }
            assertEquals(122, position);
            assertEquals(3, length);
            assertEquals(REVISION, revision);
            return new LanAudioTransfer.Range(new ByteArrayInputStream(new byte[]{12, 13, 14}),
                    () -> closed.add(position), 3, REVISION);
        };
        byte[] received = new byte[5];
        try (var transfer = new LanAudioTransfer(open, () -> true, 120, 5, "")) {
            assertEquals(5, transfer.length());
            assertEquals(2, transfer.read(received, 0, 5));
            assertEquals(3, transfer.read(received, 2, 3));
            assertEquals(-1, transfer.read(received, 0, 1));
        }
        assertArrayEquals(new byte[]{10, 11, 12, 13, 14}, received);
        assertEquals(List.of(120L, 122L), offsets);
        assertEquals(offsets, closed);
    }

    @Test public void rejectsDifferentFileAtSameLengthAndClosesIt() throws Exception {
        var closed = new ArrayList<Long>();
        LanAudioTransfer.OpenRange open = (position, length, expected) -> {
            String revision = closed.isEmpty() ? REVISION : LanWire.id("changed file, same size");
            return new LanAudioTransfer.Range(new ByteArrayInputStream(new byte[0]),
                    () -> closed.add(position), 2, revision);
        };
        try (var transfer = new LanAudioTransfer(open, () -> true, 0, 2, "")) {
            var error = assertThrows(LanWire.RemoteError.class, () -> transfer.read(new byte[2], 0, 2));
            assertEquals(LanWire.CHANGED, error.status);
        }
        assertEquals(List.of(0L, 0L), closed);
    }

    @Test public void pauseAndUnverifiedLegacyRangesDoNotReopen() throws Exception {
        for (boolean modern : new boolean[]{true, false}) {
            var opens = new ArrayList<Long>();
            LanAudioTransfer.OpenRange open = (position, length, revision) -> {
                opens.add(position);
                return new LanAudioTransfer.Range(new ByteArrayInputStream(new byte[0]), () -> {}, 3,
                        modern ? REVISION : "");
            };
            try (var transfer = new LanAudioTransfer(open, () -> !modern, 0, 3, "")) {
                assertThrows(EOFException.class, () -> transfer.read(new byte[3], 0, 3));
            }
            assertEquals(List.of(0L), opens);
        }
    }
}
