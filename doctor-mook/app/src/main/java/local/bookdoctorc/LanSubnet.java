package local.bookdoctorc;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

final class LanSubnet {
    private static final String[] BLOCKED_IFACE_PREFIXES = {
            "lo", "tun", "tap", "ppp", "wg", "ipsec", "utun", "vti", "sit", "gre", "dummy",
            "rmnet", "ccmni", "pdp", "wwan", "cellular", "v4-rmnet", "clat"
    };

    static boolean contains(InetAddress local, int prefixLength, InetAddress peer) {
        if (local == null || peer == null) return false;
        byte[] localBytes = local.getAddress();
        byte[] peerBytes = peer.getAddress();
        if (localBytes.length != peerBytes.length || prefixLength <= 0 || prefixLength > localBytes.length * 8) {
            return false;
        }
        if (peer instanceof Inet6Address peer6 && peer6.isLinkLocalAddress()
                && local instanceof Inet6Address local6 && local6.isLinkLocalAddress()) {
            int peerScope = peer6.getScopeId();
            int localScope = local6.getScopeId();
            if (peerScope > 0 && localScope > 0 && peerScope != localScope) return false;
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

    static boolean isEligiblePeer(InetAddress peer) {
        if (peer == null || peer.isLoopbackAddress() || peer.isAnyLocalAddress() || peer.isMulticastAddress()) {
            return false;
        }
        if (peer instanceof Inet6Address v6 && v6.isLinkLocalAddress()) {
            return v6.getScopeId() > 0 || v6.getScopedInterface() != null;
        }
        return true;
    }

    static boolean isAllowedInterfaceName(String name) {
        if (name == null || name.isBlank()) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        for (String prefix : BLOCKED_IFACE_PREFIXES) {
            if (lower.equals(prefix) || lower.startsWith(prefix)) return false;
        }
        return true;
    }

    /** Order candidate addresses: direct IPv4 first, then non-link-local IPv6, then scoped link-local IPv6. */
    static List<InetAddress> prioritize(List<InetAddress> raw) {
        if (raw == null || raw.isEmpty()) return List.of();
        LinkedHashSet<InetAddress> ipv4 = new LinkedHashSet<>();
        LinkedHashSet<InetAddress> ipv6 = new LinkedHashSet<>();
        LinkedHashSet<InetAddress> ipv6LinkLocal = new LinkedHashSet<>();
        for (InetAddress address : raw) {
            if (!isEligiblePeer(address)) continue;
            if (address instanceof Inet4Address) {
                ipv4.add(address);
            } else if (address instanceof Inet6Address v6) {
                if (v6.isLinkLocalAddress()) ipv6LinkLocal.add(v6);
                else ipv6.add(v6);
            }
        }
        List<InetAddress> ordered = new ArrayList<>(ipv4.size() + ipv6.size() + ipv6LinkLocal.size());
        ordered.addAll(ipv4);
        ordered.addAll(ipv6);
        ordered.addAll(ipv6LinkLocal);
        return ordered;
    }

    private LanSubnet() {}
}
