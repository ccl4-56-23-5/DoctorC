package local.bookdoctorc;

import java.net.InetAddress;

final class LanSubnet {
    static boolean contains(InetAddress local, int prefixLength, InetAddress peer) {
        byte[] localBytes = local.getAddress();
        byte[] peerBytes = peer.getAddress();
        if (localBytes.length != peerBytes.length || prefixLength <= 0 || prefixLength > localBytes.length * 8) {
            return false;
        }
        int fullBytes = prefixLength / 8;
        for (int i = 0; i < fullBytes; i++) {
            if (localBytes[i] != peerBytes[i]) return false;
        }
        int remainingBits = prefixLength % 8;
        if (remainingBits == 0) return true;
        int mask = (0xff << (8 - remainingBits)) & 0xff;
        return ((localBytes[fullBytes] ^ peerBytes[fullBytes]) & mask) == 0;
    }

    private LanSubnet() {}
}
