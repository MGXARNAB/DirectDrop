package com.mgxarnab.directdrop.server;

import android.content.Context;
import android.net.wifi.WifiManager;
import com.mgxarnab.directdrop.util.E2eCrypto;
import com.mgxarnab.directdrop.util.PrefsStore;
import com.mgxarnab.directdrop.util.SecurityUtils;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class UdpDiscoveryDaemon {
    private static final int UDP_PORT = 41876;
    private static final String UDP_MAGIC = "DIRECTDROP_LAN_V4";
    private static final String MULTICAST_GROUP = "224.0.0.167";
    private static final int MULTICAST_PORT = 53317;

    private final Context context;
    private final LanRoomHub hub;
    private final String selfDeviceId;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean scanning = new AtomicBoolean(false);
    private final List<Thread> threads = new ArrayList<>();
    private WifiManager.MulticastLock multicastLock;
    private volatile Set<String> cachedLocalIps = java.util.Collections.emptySet();
    private volatile long cachedLocalIpsAtMs = 0L;

    public UdpDiscoveryDaemon(Context context, LanRoomHub hub) {
        this.context = context.getApplicationContext();
        this.hub = hub;
        this.selfDeviceId = PrefsStore.getDeviceId(this.context);
    }

    public boolean isScanningSubnet() {
        return scanning.get();
    }

    public synchronized void startListenerOnly() {
        stop();
        running.set(true);
        acquireMulticastLock();
        Thread rxB = new Thread(this::listenBroadcast, "dd-udp-rx");
        Thread rxM = new Thread(this::listenMulticast, "dd-mcast-rx");
        rxB.setDaemon(true);
        rxM.setDaemon(true);
        threads.add(rxB);
        threads.add(rxM);
        rxB.start();
        rxM.start();
    }

    public synchronized void start(final String lanIp, int port, String deviceName) {
        stop();
        running.set(true);
        acquireMulticastLock();

        byte[] beaconBytes;
        try {
            beaconBytes = new JSONObject()
                    .put("magic", UDP_MAGIC)
                    .put("deviceId", selfDeviceId)
                    .put("alias", deviceName)
                    .put("name", deviceName)
                    .put("os", "Android")
                    .put("deviceType", "mobile")
                    .put("port", port)
                    .put("protocol", E2eCrypto.PROTOCOL_ID)
                    .put("encrypted", true)
                    .toString()
                    .getBytes(StandardCharsets.UTF_8);
        } catch (Exception e) {
            return;
        }
        final byte[] beacon = beaconBytes;

        Thread tx = new Thread(() -> broadcastLoop(lanIp, beacon), "dd-udp-tx");
        Thread rxB = new Thread(this::listenBroadcast, "dd-udp-rx");
        Thread rxM = new Thread(this::listenMulticast, "dd-mcast-rx");
        tx.setDaemon(true);
        rxB.setDaemon(true);
        rxM.setDaemon(true);
        threads.add(tx);
        threads.add(rxB);
        threads.add(rxM);
        tx.start();
        rxB.start();
        rxM.start();
    }

    public synchronized void stop() {
        running.set(false);
        for (Thread t : threads) t.interrupt();
        threads.clear();
        try {
            if (multicastLock != null && multicastLock.isHeld()) multicastLock.release();
        } catch (Exception ignored) {
        }
        multicastLock = null;
    }

    /** Concurrent /24 HTTP subnet scan fallback (cherry-picked from LocalSend discovery) for hotspots/routers blocking UDP multicast. */
    public void scanSubnetAsync(final String lanIp, final int targetPort, final Runnable onDone) {
        if (lanIp == null || lanIp.isEmpty() || !scanning.compareAndSet(false, true)) {
            if (onDone != null) onDone.run();
            return;
        }
        final String[] parts = lanIp.split("\\.");
        if (parts.length != 4 || "127".equals(parts[0])) {
            scanning.set(false);
            if (onDone != null) onDone.run();
            return;
        }
        final String prefix = parts[0] + "." + parts[1] + "." + parts[2] + ".";
        final Set<String> localIps = NetworkMonitor.getAllLocalIpv4s();

        Thread runner = new Thread(() -> {
            ExecutorService pool = Executors.newFixedThreadPool(48);
            try {
                for (int host = 1; host <= 254; host++) {
                    final String candidate = prefix + host;
                    if (localIps.contains(candidate) || SecurityUtils.isNonLanIp(candidate)) continue;
                    pool.execute(() -> probeHost(candidate, targetPort));
                }
                pool.shutdown();
                pool.awaitTermination(5L, TimeUnit.SECONDS);
            } catch (Exception ignored) {
            } finally {
                pool.shutdownNow();
                scanning.set(false);
                if (onDone != null) onDone.run();
            }
        }, "dd-subnet-scan");
        runner.setDaemon(true);
        runner.start();
    }

    private void probeHost(String ip, int port) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL("http://" + ip + ":" + port + "/api/v1/info").openConnection();
            conn.setRequestMethod("GET");
            int t = PrefsStore.getDiscoveryTimeoutMs(context);
            conn.setConnectTimeout(t);
            conn.setReadTimeout(Math.max(600, t + 150));
            if (conn.getResponseCode() != 200) return;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (InputStream is = conn.getInputStream()) {
                byte[] buf = new byte[1024];
                int n;
                while ((n = is.read(buf)) > 0 && bos.size() < 4096) bos.write(buf, 0, n);
            }
            JSONObject info = new JSONObject(new String(bos.toByteArray(), StandardCharsets.UTF_8));
            if (!"DirectDrop".equals(info.optString("app"))) return;
            String remoteDevId = info.optString("deviceId", "");
            if (!remoteDevId.isEmpty() && SecurityUtils.constantTimeEquals(selfDeviceId, remoteDevId)) return;
            String name = info.optString("deviceName", "DirectDrop");
            String os = info.optString("os", "android".equals(info.optString("platform")) ? "Android" : "Desktop");
            hub.updateNearbyHost(ip, info.optInt("port", port), name, os, true, remoteDevId);
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void acquireMulticastLock() {
        try {
            WifiManager wm = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                multicastLock = wm.createMulticastLock("directdrop_udp");
                multicastLock.setReferenceCounted(false);
                multicastLock.acquire();
            }
        } catch (Exception ignored) {
        }
    }

    private void broadcastLoop(String lanIp, byte[] beacon) {
        try {
            InetAddress bcastAll = InetAddress.getByName("255.255.255.255");
            InetAddress mcastGroup = InetAddress.getByName(PrefsStore.getMulticastGroup(context));
            InetAddress subnetBcast = null;
            String[] parts = lanIp.split("\\.");
            if (parts.length == 4 && !"127".equals(parts[0])) {
                try { subnetBcast = InetAddress.getByName(parts[0] + "." + parts[1] + "." + parts[2] + ".255"); }
                catch (Exception ignored) {}
            }

            try (DatagramSocket bcastSock = new DatagramSocket()) {
                bcastSock.setBroadcast(true);
                while (running.get()) {
                    try { bcastSock.send(new DatagramPacket(beacon, beacon.length, bcastAll, UDP_PORT)); } catch (Exception ignored) {}
                    if (subnetBcast != null) {
                        try { bcastSock.send(new DatagramPacket(beacon, beacon.length, subnetBcast, UDP_PORT)); } catch (Exception ignored) {}
                    }
                    // Per-interface multicast send so Android hotspot/Wi-Fi adapters always transmit on the right interface
                    sendMulticastPerInterface(mcastGroup, beacon);
                    try { Thread.sleep(2500L); } catch (InterruptedException e) { break; }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void sendMulticastPerInterface(InetAddress group, byte[] beacon) {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            if (ifaces == null) return;
            while (ifaces.hasMoreElements()) {
                NetworkInterface iface = ifaces.nextElement();
                if (!iface.isUp() || iface.isLoopback() || !iface.supportsMulticast()) continue;
                boolean hasLanV4 = false;
                Enumeration<InetAddress> addrs = iface.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address && !SecurityUtils.isNonLanIp(a.getHostAddress())) {
                        hasLanV4 = true;
                        break;
                    }
                }
                if (!hasLanV4) continue;
                try (MulticastSocket ms = new MulticastSocket()) {
                    ms.setNetworkInterface(iface);
                    ms.setTimeToLive(2);
                    ms.send(new DatagramPacket(beacon, beacon.length, group, MULTICAST_PORT));
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void listenBroadcast() {
        try (DatagramSocket sock = new DatagramSocket(null)) {
            sock.setReuseAddress(true);
            sock.setSoTimeout(1000);
            sock.bind(new InetSocketAddress(UDP_PORT));
            byte[] buf = new byte[2048];
            while (running.get()) {
                try {
                    DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                    sock.receive(pkt);
                    handlePacket(pkt.getAddress() != null ? pkt.getAddress().getHostAddress() : null,
                            new String(pkt.getData(), 0, pkt.getLength(), StandardCharsets.UTF_8));
                } catch (SocketTimeoutException ignored) {}
            }
        } catch (Exception ignored) {}
    }

    @SuppressWarnings("deprecation")
    private void listenMulticast() {
        try (MulticastSocket sock = new MulticastSocket(MULTICAST_PORT)) {
            sock.setReuseAddress(true);
            sock.setSoTimeout(1000);
            InetAddress group = InetAddress.getByName(PrefsStore.getMulticastGroup(context));
            InetSocketAddress groupAddr = new InetSocketAddress(group, MULTICAST_PORT);
            List<NetworkInterface> joinedIfaces = new ArrayList<>();
            try {
                Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
                while (ifaces != null && ifaces.hasMoreElements()) {
                    NetworkInterface iface = ifaces.nextElement();
                    if (!iface.isUp() || iface.isLoopback() || !iface.supportsMulticast()) continue;
                    boolean hasLanV4 = false;
                    Enumeration<InetAddress> addrs = iface.getInetAddresses();
                    while (addrs.hasMoreElements()) {
                        InetAddress a = addrs.nextElement();
                        if (a instanceof Inet4Address && !SecurityUtils.isNonLanIp(a.getHostAddress())) {
                            hasLanV4 = true;
                            break;
                        }
                    }
                    if (!hasLanV4) continue;
                    try {
                        sock.joinGroup(groupAddr, iface);
                        joinedIfaces.add(iface);
                    } catch (Exception ignored) {}
                }
            } catch (Exception ignored) {}
            if (joinedIfaces.isEmpty()) {
                try { sock.joinGroup(group); } catch (Exception ignored) {}
            }
            byte[] buf = new byte[2048];
            while (running.get()) {
                try {
                    DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                    sock.receive(pkt);
                    handlePacket(pkt.getAddress() != null ? pkt.getAddress().getHostAddress() : null,
                            new String(pkt.getData(), 0, pkt.getLength(), StandardCharsets.UTF_8));
                } catch (SocketTimeoutException ignored) {}
            }
            for (NetworkInterface iface : joinedIfaces) {
                try { sock.leaveGroup(groupAddr, iface); } catch (Exception ignored) {}
            }
            if (joinedIfaces.isEmpty()) {
                try { sock.leaveGroup(group); } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
    }

    private Set<String> getLocalIpsCached() {
        long now = System.currentTimeMillis();
        if (now - cachedLocalIpsAtMs > 5000L || cachedLocalIps.isEmpty()) {
            cachedLocalIps = NetworkMonitor.getAllLocalIpv4s();
            cachedLocalIpsAtMs = now;
        }
        return cachedLocalIps;
    }

    private void handlePacket(String rawIp, String rawJson) {
        String srcIp = SecurityUtils.normalizeIp(rawIp);
        if (srcIp.isEmpty() || SecurityUtils.isNonLanIp(srcIp)) return;
        if (getLocalIpsCached().contains(srcIp)) return;

        try {
            JSONObject obj = new JSONObject(rawJson);
            String remoteDevId = obj.optString("deviceId", "");
            if (!remoteDevId.isEmpty() && SecurityUtils.constantTimeEquals(selfDeviceId, remoteDevId)) return;
            int port = obj.optInt("port", 0);
            if (port < 1 || port > 65535) return;
            if (UDP_MAGIC.equals(obj.optString("magic"))) {
                hub.updateNearbyHost(
                        srcIp, port,
                        obj.optString("name", obj.optString("alias", "DirectDrop")),
                        obj.optString("os", ""),
                        obj.optBoolean("encrypted", false),
                        remoteDevId
                );
            }
        } catch (Exception ignored) {
        }
    }
}
