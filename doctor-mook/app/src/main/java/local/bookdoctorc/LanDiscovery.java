package local.bookdoctorc;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

final class LanDiscovery implements AutoCloseable {
    private static final String TYPE = "_mookdoctor._tcp.";
    private final Context app;
    private final LanShare share;
    private final NsdManager nsd;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayDeque<NsdServiceInfo> waiting = new ArrayDeque<>();
    private final List<String> announced = new ArrayList<>();
    private WifiManager.MulticastLock multicast;
    private boolean closed, registered, advertising, scanning, resolving;

    LanDiscovery(Context app, LanShare share) {
        this.app = app;
        this.share = share;
        nsd = app.getSystemService(NsdManager.class);
    }

    void start(int port, String id, String name) {
        if (closed || nsd == null) return;
        var wifi = app.getSystemService(WifiManager.class);
        if (wifi != null) {
            multicast = wifi.createMulticastLock("MookDoctorC LAN discovery");
            multicast.setReferenceCounted(false);
            multicast.acquire();
        }
        var info = new NsdServiceInfo();
        info.setServiceType(TYPE);
        info.setServiceName("Mook " + id.substring(0, 12));
        info.setPort(port);
        info.setAttribute("id", id);
        info.setAttribute("name", name);
        try {
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, registration);
            advertising = true;
            nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, discovery);
            scanning = true;
        } catch (RuntimeException failure) {
            share.discoveryWarning("无法启用局域网发现，请检查 Wi-Fi 或系统权限");
        }
    }

    private final NsdManager.RegistrationListener registration = new NsdManager.RegistrationListener() {
        @Override public void onServiceRegistered(NsdServiceInfo service) {
            main.post(() -> {
                registered = true;
                if (closed) stopAdvertising();
            });
        }
        @Override public void onRegistrationFailed(NsdServiceInfo service, int code) {
            main.post(() -> {
                advertising = registered = false;
                if (!closed) share.discoveryWarning("设备广播失败，请关掉局域网共享后重新开启");
            });
        }
        @Override public void onServiceUnregistered(NsdServiceInfo service) { }
        @Override public void onUnregistrationFailed(NsdServiceInfo service, int code) { }
    };

    private final NsdManager.DiscoveryListener discovery = new NsdManager.DiscoveryListener() {
        @Override public void onDiscoveryStarted(String type) {
            main.post(() -> { if (closed) stopScanning(); });
        }
        @Override public void onStartDiscoveryFailed(String type, int code) {
            main.post(() -> {
                stopScanning();
                if (!closed) share.discoveryWarning("设备发现失败，请关掉局域网共享后重新开启");
            });
        }
        @Override public void onDiscoveryStopped(String type) { }
        @Override public void onStopDiscoveryFailed(String type, int code) { }
        @Override public void onServiceFound(NsdServiceInfo service) {
            main.post(() -> {
                String name = service.getServiceName();
                if (closed || announced.contains(name)) return;
                announced.add(name);
                waiting.addLast(service);
                resolveNext();
            });
        }
        @Override public void onServiceLost(NsdServiceInfo service) {
            main.post(() -> {
                String name = service.getServiceName();
                announced.remove(name);
                waiting.removeIf(info -> info.getServiceName().equals(name));
                if (!closed) share.lost(name);
            });
        }
    };

    @SuppressWarnings("deprecation")
    private void resolveNext() {
        if (closed || resolving || waiting.isEmpty()) return;
        NsdServiceInfo advertised = waiting.removeFirst();
        resolving = true;
        try {
            nsd.resolveService(advertised, new NsdManager.ResolveListener() {
                @Override public void onResolveFailed(NsdServiceInfo service, int code) {
                    main.post(() -> {
                        resolving = false;
                        announced.remove(advertised.getServiceName());
                        resolveNext();
                    });
                }
                @Override public void onServiceResolved(NsdServiceInfo service) {
                    main.post(() -> {
                        resolving = false;
                        if (!closed && announced.contains(advertised.getServiceName())) deliver(service);
                        resolveNext();
                    });
                }
            });
        } catch (RuntimeException unavailable) {
            resolving = false;
            announced.remove(advertised.getServiceName());
            main.post(this::resolveNext);
        }
    }

    @SuppressWarnings("deprecation")
    private void deliver(NsdServiceInfo service) {
        byte[] rawId = service.getAttributes().get("id");
        if (rawId == null) return;
        String id = new String(rawId, StandardCharsets.UTF_8);
        if (!LanWire.isId(id) || id.equals(share.deviceId()) || service.getPort() <= 0) return;
        byte[] rawName = service.getAttributes().get("name");
        String name = rawName == null ? "" : new String(rawName, StandardCharsets.UTF_8);
        List<InetAddress> addresses = Build.VERSION.SDK_INT >= 34 ? service.getHostAddresses()
                : java.util.Collections.singletonList(service.getHost());
        List<InetSocketAddress> routes = new ArrayList<>();
        for (InetAddress address : addresses) {
            if (address != null && isDirect(app, address)) routes.add(new InetSocketAddress(address, service.getPort()));
        }
        if (!routes.isEmpty()) share.found(new LanShare.Endpoint(service.getServiceName(), id,
                LanShare.cleanName(name), List.copyOf(routes)));
    }

    /** Prevent connecting to routed internet hosts or accepting an incoming connection from one. */
    static boolean isDirect(Context context, InetAddress peer) {
        if (peer.isLoopbackAddress() || peer.isAnyLocalAddress() || peer.isMulticastAddress()) return false;
        ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
        if (cm == null) return false;
        for (Network network : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(network);
            if (caps == null || !(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) continue;
            LinkProperties link = cm.getLinkProperties(network);
            if (link == null) continue;
            if (link.getLinkAddresses().stream().anyMatch(address ->
                    LanSubnet.contains(address.getAddress(), address.getPrefixLength(), peer)))
                return true;
        }
        return false;
    }

    private void stopAdvertising() {
        if (!advertising || !registered) return;
        advertising = registered = false;
        try { nsd.unregisterService(registration); }
        catch (IllegalArgumentException ignored) { }
    }

    private void stopScanning() {
        if (!scanning) return;
        scanning = false;
        try { nsd.stopServiceDiscovery(discovery); }
        catch (IllegalArgumentException ignored) { }
    }

    @Override public void close() {
        closed = true;
        stopAdvertising();
        stopScanning();
        waiting.clear();
        announced.clear();
        if (multicast != null && multicast.isHeld()) multicast.release();
    }
}
