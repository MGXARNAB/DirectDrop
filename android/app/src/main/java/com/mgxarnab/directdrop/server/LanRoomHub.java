package com.mgxarnab.directdrop.server;

import com.mgxarnab.directdrop.util.SecurityUtils;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Registry of nearby LAN DirectDrop peers discovered via UDP broadcast, multicast, or subnet probe. */
public final class LanRoomHub {
    private static final long PEER_TTL_MS = 25_000L;

    private static final class NearbyHost {
        final String ip;
        final int port;
        final String name;
        final String os;
        final boolean encrypted;
        final String deviceId;
        final long lastSeenMs;

        NearbyHost(String ip, int port, String name, String os, boolean encrypted, String deviceId, long lastSeenMs) {
            this.ip = ip;
            this.port = port;
            this.name = name;
            this.os = os;
            this.encrypted = encrypted;
            this.deviceId = deviceId == null ? "" : deviceId;
            this.lastSeenMs = lastSeenMs;
        }
    }

    public static final class NearbyHostInfo {
        public final String ip;
        public final int port;
        public final String name;
        public final String os;
        public final String url;
        public final boolean encrypted;
        public final String deviceId;

        public NearbyHostInfo(String ip, int port, String name, String os, String url, boolean encrypted, String deviceId) {
            this.ip = ip;
            this.port = port;
            this.name = name;
            this.os = os;
            this.url = url;
            this.encrypted = encrypted;
            this.deviceId = deviceId;
        }
    }

    private final Object lock = new Object();
    private final Map<String, NearbyHost> nearby = new HashMap<>();

    public LanRoomHub() {}

    public void updateNearbyHost(String ip, int port, String name, String os, boolean encrypted, String deviceId) {
        String key = (deviceId != null && !deviceId.isEmpty()) ? ("id:" + deviceId) : (ip + ":" + port);
        synchronized (lock) {
            nearby.put(key, new NearbyHost(
                    ip, port,
                    SecurityUtils.sanitizeText(name, 48, "DirectDrop"),
                    SecurityUtils.sanitizeText(os, 24, ""),
                    encrypted,
                    deviceId,
                    System.currentTimeMillis()
            ));
        }
    }

    public List<NearbyHostInfo> listNearbyHostsSnapshot(String selfDeviceId, Set<String> localIps) {
        long cutoff = System.currentTimeMillis() - PEER_TTL_MS;
        List<NearbyHostInfo> out = new ArrayList<>();
        synchronized (lock) {
            Iterator<Map.Entry<String, NearbyHost>> it = nearby.entrySet().iterator();
            while (it.hasNext()) {
                NearbyHost h = it.next().getValue();
                if (h.lastSeenMs < cutoff) {
                    it.remove();
                    continue;
                }
                if (SecurityUtils.isNonLanIp(h.ip)) continue;
                if (localIps != null && localIps.contains(h.ip)) continue;
                if (selfDeviceId != null && !selfDeviceId.isEmpty() && selfDeviceId.equals(h.deviceId)) continue;
                out.add(new NearbyHostInfo(h.ip, h.port, h.name, h.os, "http://" + h.ip + ":" + h.port, h.encrypted, h.deviceId));
            }
        }
        return out;
    }

    public void reapIdle() {
        long cutoff = System.currentTimeMillis() - PEER_TTL_MS;
        synchronized (lock) {
            Iterator<Map.Entry<String, NearbyHost>> it = nearby.entrySet().iterator();
            while (it.hasNext()) {
                if (it.next().getValue().lastSeenMs < cutoff) it.remove();
            }
        }
    }
}
