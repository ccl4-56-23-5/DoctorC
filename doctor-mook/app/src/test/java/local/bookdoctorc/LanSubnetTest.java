package local.bookdoctorc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.net.InetAddress;
import java.util.List;
import org.junit.Test;

public class LanSubnetTest {
    @Test public void ipv4ChecksPartialOctetsAndHostRoutes() throws Exception {
        InetAddress local = InetAddress.getByName("192.168.4.129");
        InetAddress peer = InetAddress.getByName("192.168.4.254");
        assertTrue(LanSubnet.contains(local, 25, peer));
        assertFalse(LanSubnet.contains(local, 25, InetAddress.getByName("192.168.4.126")));
        assertFalse(LanSubnet.contains(local, 32, peer));
        assertTrue(LanSubnet.contains(local, 32, local));
    }

    @Test public void ipv6ChecksItsOwnAddressFamilyAndPrefix() throws Exception {
        InetAddress local = InetAddress.getByName("fd00:1234:5678:9abc::1");
        InetAddress peer = InetAddress.getByName("fd00:1234:5678:9abc::2");
        assertTrue(LanSubnet.contains(local, 64, peer));
        assertFalse(LanSubnet.contains(local, 64, InetAddress.getByName("fd00:1234:5678:9abd::2")));
        assertFalse(LanSubnet.contains(local, 32, InetAddress.getByName("127.0.0.1")));
        assertFalse(LanSubnet.contains(local, 0, peer));
    }

    @Test public void interfaceFilterAllowsWifiAndHotspotButBlocksCellularAndVpn() {
        assertTrue(LanSubnet.isAllowedInterfaceName("wlan0"));
        assertTrue(LanSubnet.isAllowedInterfaceName("swlan0"));
        assertTrue(LanSubnet.isAllowedInterfaceName("ap0"));
        assertTrue(LanSubnet.isAllowedInterfaceName("eth0"));
        assertTrue(LanSubnet.isAllowedInterfaceName("rndis0"));

        assertFalse(LanSubnet.isAllowedInterfaceName("lo"));
        assertFalse(LanSubnet.isAllowedInterfaceName("tun0"));
        assertFalse(LanSubnet.isAllowedInterfaceName("wg0"));
        assertFalse(LanSubnet.isAllowedInterfaceName("ppp0"));
        assertFalse(LanSubnet.isAllowedInterfaceName("rmnet_data0"));
        assertFalse(LanSubnet.isAllowedInterfaceName("ccmni1"));
        assertFalse(LanSubnet.isAllowedInterfaceName(""));
    }

    @Test public void prioritizeOrdersIpv4FirstAndDropsUnscopedLinkLocalIpv6() throws Exception {
        InetAddress v6Ula = InetAddress.getByName("fd00::2");
        InetAddress v6UnscopedLinkLocal = InetAddress.getByName("fe80::1234");
        InetAddress v4 = InetAddress.getByName("192.168.43.15");
        InetAddress loopback = InetAddress.getByName("127.0.0.1");

        List<InetAddress> ordered = LanSubnet.prioritize(List.of(v6UnscopedLinkLocal, loopback, v6Ula, v4, v4));
        assertEquals(List.of(v4, v6Ula), ordered);
    }
}
