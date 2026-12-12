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
import android.util.Log;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class LanDiscovery implements AutoCloseable {
    record DirectLink(Network network, String interfaceName, InetAddress local, int prefix) {}
    private static final String TAG = "MookLan";
    private static final String TYPE = "_mookdoctor._tcp.";
    private final Context app;
    private final LanShare share;
    private final NsdManager nsd;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayDeque<NsdServiceInfo> waiting = new ArrayDeque<>();
    private final Map<String, Object> callbacks = new HashMap<>();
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
        info.setAttribute("audio", "1");
        info.setAttribute("range", "1");
        try {
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, registration);
            advertising = true;
            nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, discovery);
            scanning = true;
        } catch (RuntimeException failure) {
            Log.w(TAG, "Unable to start NSD", failure);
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
                if (closed) return;
                String name = service.getServiceName();
                if (name == null || name.isBlank()) return;
                if (Build.VERSION.SDK_INT >= 34) {
                    trackServiceApi34(name, service);
                } else {
                    waiting.removeIf(existing -> name.equals(existing.getServiceName()));
                    waiting.addLast(service);
                    resolveNext();
                }
            });
        }
        @Override public void onServiceLost(NsdServiceInfo service) {
            main.post(() -> {
                String name = service.getServiceName();
                if (name == null) return;
                if (Build.VERSION.SDK_INT >= 34) {
                    untrackServiceApi34(name);
                }
                waiting.removeIf(info -> name.equals(info.getServiceName()));
                if (!closed) share.lost(name);
            });
        }
    };

    private void trackServiceApi34(String name, NsdServiceInfo service) {
        if (Build.VERSION.SDK_INT < 34) return;
        if (callbacks.containsKey(name)) return;
        NsdManager.ServiceInfoCallback callback = new NsdManager.ServiceInfoCallback() {
            @Override public void onServiceInfoCallbackRegistrationFailed(int errorCode) {
                main.post(() -> callbacks.remove(name, this));
            }
            @Override public void onServiceUpdated(NsdServiceInfo info) {
                main.post(() -> {
                    if (!closed && callbacks.get(name) == this) deliver(info);
                });
            }
            @Override public void onServiceLost() {
                main.post(() -> {
                    if (callbacks.get(name) == this) {
                        untrackServiceApi34(name);
                        if (!closed) share.lost(name);
                    }
                });
            }
            @Override public void onServiceInfoCallbackUnregistered() { }
        };
        callbacks.put(name, callback);
        try {
            nsd.registerServiceInfoCallback(service, main::post, callback);
        } catch (RuntimeException failure) {
            callbacks.remove(name, callback);
            Log.w(TAG, "registerServiceInfoCallback failed for " + name, failure);
        }
    }

    private void untrackServiceApi34(String name) {
        if (Build.VERSION.SDK_INT < 34) return;
        Object raw = callbacks.remove(name);
        if (raw instanceof NsdManager.ServiceInfoCallback callback) {
            try { nsd.unregisterServiceInfoCallback(callback); }
            catch (IllegalArgumentException ignored) { }
        }
    }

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
                        resolveNext();
                    });
                }
                @Override public void onServiceResolved(NsdServiceInfo service) {
                    main.post(() -> {
                        resolving = false;
                        if (!closed) deliver(service);
                        resolveNext();
                    });
                }
            });
        } catch (RuntimeException unavailable) {
            resolving = false;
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
        byte[] audio = service.getAttributes().get("audio");
        boolean playbackUpdates = audio != null && audio.length == 1 && audio[0] == '1';
        byte[] range = service.getAttributes().get("range");
        boolean checkedAudio = range != null && range.length == 1 && range[0] == '1';
        List<InetAddress> addresses = Build.VERSION.SDK_INT >= 34 ? service.getHostAddresses()
                : Collections.singletonList(service.getHost());
        List<InetSocketAddress> routes = new ArrayList<>();
        for (InetAddress address : LanSubnet.prioritize(addresses)) {
            if (isDirect(app, address, null)) routes.add(new InetSocketAddress(address, service.getPort()));
        }
        if (!routes.isEmpty()) {
            share.found(new LanShare.Endpoint(service.getServiceName(), id,
                    LanShare.cleanName(name), List.copyOf(routes), playbackUpdates, checkedAudio));
        }
    }

    /** Prevent connecting to routed internet hosts or accepting an incoming connection from one. */
    static boolean isDirect(Context context, InetAddress peer) {
        return isDirect(context, peer, null);
    }

    static boolean isDirect(Context context, InetAddress peer, InetAddress localBind) {
        return directLink(context, peer, localBind) != null;
    }

    static DirectLink directLink(Context context, InetAddress peer, InetAddress localBind) {
        if (!LanSubnet.isEligiblePeer(peer)) return null;
        ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
        if (cm != null) {
            for (Network network : cm.getAllNetworks()) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(network);
                if (caps == null || !(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                        || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) continue;
                LinkProperties link = cm.getLinkProperties(network);
                if (link == null) continue;
                for (var address : link.getLinkAddresses()) {
                    InetAddress local = address.getAddress();
                    int prefix = address.getPrefixLength();
                    if ((localBind == null || localBind.equals(local)) && LanSubnet.contains(local, prefix, peer))
                        return new DirectLink(network, link.getInterfaceName(), local, prefix);
                }
            }
        }
        // Fallback for local hotspot / AP / tethering interfaces not exposed in ConnectivityManager.getAllNetworks().
        return localInterfaceLink(peer, localBind);
    }

    private static DirectLink localInterfaceLink(InetAddress peer, InetAddress localBind) {
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces == null) return null;
            while (interfaces.hasMoreElements()) {
                NetworkInterface iface = interfaces.nextElement();
                if (!iface.isUp() || iface.isLoopback() || iface.isPointToPoint() || iface.isVirtual()) continue;
                if (!LanSubnet.isAllowedInterfaceName(iface.getName())) continue;
                for (InterfaceAddress addr : iface.getInterfaceAddresses()) {
                    InetAddress local = addr.getAddress();
                    short prefix = addr.getNetworkPrefixLength();
                    if (local == null || prefix <= 0) continue;
                    if (localBind != null && !localBind.equals(local)) continue;
                    if (LanSubnet.contains(local, prefix, peer))
                        return new DirectLink(null, iface.getName(), local, prefix);
                }
            }
        } catch (SocketException ignored) {
            return null;
        }
        return null;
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
        if (Build.VERSION.SDK_INT >= 34) {
            for (Object raw : new ArrayList<>(callbacks.values())) {
                if (raw instanceof NsdManager.ServiceInfoCallback callback) {
                    try { nsd.unregisterServiceInfoCallback(callback); }
                    catch (IllegalArgumentException ignored) { }
                }
            }
            callbacks.clear();
        }
        stopAdvertising();
        stopScanning();
        waiting.clear();
        if (multicast != null && multicast.isHeld()) multicast.release();
    }
}
