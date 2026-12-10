package local.bookdoctorc;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.net.InetAddress;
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
}
