package com.mgxarnab.directdrop.server;

import com.mgxarnab.directdrop.util.SecurityUtils;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.regex.Pattern;

public final class LanRoomHub {
    public static final byte[] EOF_SENTINEL = new byte[0];
    private static final int MAX_ROOMS = 32;
    private static final int MAX_PEERS_PER_ROOM = 4;
    private static final int MAX_CONCURRENT_STREAMS = 8;
    private static final int MAX_PAIR_ATTEMPTS = 5;
    private static final Pattern ROOM_CODE_RE = Pattern.compile("^\\d{6}$");

    public static final class SseEvent {
        public final String event;
        public final String dataJson;

        public SseEvent(String event, String dataJson) {
            this.event = event;
            this.dataJson = dataJson;
        }
    }

    public static final class PeerEntry {
        public final String id;
        public final String role;
        public final String deviceId;
        public final String token;
        public long lastSeenMs;
        public final ArrayBlockingQueue<SseEvent> queue = new ArrayBlockingQueue<>(128);

        public PeerEntry(String id, String role, String deviceId, String token, long lastSeenMs) {
            this.id = id;
            this.role = role;
            this.deviceId = deviceId;
            this.token = token;
            this.lastSeenMs = lastSeenMs;
        }
    }

    private static final class RoomState {
        final String code;
        final String hostDeviceId;
        final String hostSessionId;
        String hostName;
        final String passHash;
        long expiresAtMs;
        boolean pairConsumed;
        int failedAttempts;
        final List<String> qrNonces = new ArrayList<>();
        final Map<String, PeerEntry> peers = new LinkedHashMap<>();

        RoomState(String code, String hostDeviceId, String hostSessionId, String hostName, String passHash, long expiresAtMs) {
            this.code = code;
            this.hostDeviceId = hostDeviceId;
            this.hostSessionId = hostSessionId;
            this.hostName = hostName;
            this.passHash = passHash;
            this.expiresAtMs = expiresAtMs;
        }
    }

    public static final class StreamSlot {
        public final String peerId;
        public final String ticket;
        public final ArrayBlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(16);
        public volatile boolean claimed;
        public volatile boolean done;
        public final CountDownLatch doneLatch = new CountDownLatch(1);

        public StreamSlot(String peerId, String ticket) {
            this.peerId = peerId;
            this.ticket = ticket;
        }
    }

    public static final class StreamState {
        public final String roomCode;
        public final String transferId;
        public final String senderId;
        public final String filename;
        public final long size;
        public final List<StreamSlot> slots;
        public final CountDownLatch allClaimedLatch;
        public volatile boolean canceled;

        public StreamState(String roomCode, String transferId, String senderId, String filename, long size, List<StreamSlot> slots) {
            this.roomCode = roomCode;
            this.transferId = transferId;
            this.senderId = senderId;
            this.filename = filename;
            this.size = size;
            this.slots = slots;
            this.allClaimedLatch = new CountDownLatch(slots.size());
        }
    }

    public static final class ClaimedStream {
        public final StreamState state;
        public final StreamSlot slot;

        public ClaimedStream(StreamState state, StreamSlot slot) {
            this.state = state;
            this.slot = slot;
        }
    }

    private static final class PresenceEntry {
        final String id;
        final String deviceId;
        String name;
        String deviceType;
        String os;
        String browser;
        long lastSeenMs;
        final ArrayBlockingQueue<SseEvent> queue = new ArrayBlockingQueue<>(64);

        PresenceEntry(String id, String deviceId, String name, String deviceType, String os, String browser, long lastSeenMs) {
            this.id = id;
            this.deviceId = deviceId;
            this.name = name;
            this.deviceType = deviceType;
            this.os = os;
            this.browser = browser;
            this.lastSeenMs = lastSeenMs;
        }
    }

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

    public static final class JoinResult {
        public final boolean ok;
        public final String token;
        public final long expiresAtSec;
        public final boolean hasPassphrase;
        public final String errorCode;
        public final String errorMessage;
        public final int statusCode;

        private JoinResult(boolean ok, String token, long expiresAtSec, boolean hasPassphrase,
                           String errorCode, String errorMessage, int statusCode) {
            this.ok = ok;
            this.token = token;
            this.expiresAtSec = expiresAtSec;
            this.hasPassphrase = hasPassphrase;
            this.errorCode = errorCode;
            this.errorMessage = errorMessage;
            this.statusCode = statusCode;
        }

        public static JoinResult success(String token, long expiresAtSec, boolean hasPassphrase) {
            return new JoinResult(true, token, expiresAtSec, hasPassphrase, "", "", 200);
        }

        public static JoinResult fail(String code, String msg, int status) {
            return new JoinResult(false, "", 0L, false, code, msg, status);
        }
    }

    private final long pairTtlMs;
    private final long idleTimeoutMs;
    private final Object lock = new Object();
    private final Map<String, RoomState> rooms = new HashMap<>();
    private final Map<String, StreamState> streams = new HashMap<>();
    private final Map<String, PresenceEntry> presence = new HashMap<>();
    private final Map<String, NearbyHost> nearby = new HashMap<>();

    public LanRoomHub() {
        this(300_000L, 300_000L);
    }

    public LanRoomHub(long pairTtlMs, long idleTimeoutMs) {
        this.pairTtlMs = pairTtlMs;
        this.idleTimeoutMs = idleTimeoutMs;
    }

    public JoinResult authenticateJoin(String roomCode, String peerId, String role, String deviceId,
                                       String hostSessionId, String qrNonce, String password, String deviceName) {
        if (roomCode == null || !ROOM_CODE_RE.matcher(roomCode).matches()) {
            return JoinResult.fail("bad-code", "Invalid 6-digit room code.", 400);
        }
        String cleanPeer = SecurityUtils.sanitizeId(peerId, 32);
        String cleanDev = SecurityUtils.sanitizeId(deviceId, 64);
        if (cleanPeer.isEmpty() || cleanDev.length() < 8) {
            return JoinResult.fail("bad-identity", "Invalid device identity.", 400);
        }
        String cleanName = SecurityUtils.sanitizeText(deviceName, 48, "LAN Device");
        String safePass = password == null ? "" : password;
        String safeNonce = qrNonce == null ? "" : qrNonce.trim();
        long now = System.currentTimeMillis();

        synchronized (lock) {
            RoomState room = rooms.get(roomCode);
            if ("host".equals(role)) {
                if (room != null) {
                    if (!SecurityUtils.constantTimeEquals(room.hostDeviceId, cleanDev)) {
                        return JoinResult.fail("room-taken", "Room code already in use.", 409);
                    }
                    removeDevicePeersLocked(room, cleanDev);
                    room.hostName = cleanName;
                    if (!safeNonce.isEmpty()) pushQrNonceLocked(room, safeNonce);
                } else {
                    if (rooms.size() >= MAX_ROOMS) {
                        return JoinResult.fail("server-busy", "Too many active rooms.", 503);
                    }
                    String hash = safePass.isEmpty() ? "" : SecurityUtils.hashPassword(safePass);
                    String safeHostSess = hostSessionId == null ? "" : hostSessionId.substring(0, Math.min(64, hostSessionId.length()));
                    room = new RoomState(roomCode, cleanDev, safeHostSess, cleanName, hash, now + pairTtlMs);
                    if (!safeNonce.isEmpty()) pushQrNonceLocked(room, safeNonce);
                    rooms.put(roomCode, room);
                }
                String token = SecurityUtils.randomToken(24);
                room.peers.put(cleanPeer, new PeerEntry(cleanPeer, "host", cleanDev, token, now));
                broadcastPeersLocked(room);
                return JoinResult.success(token, room.expiresAtMs / 1000L, !room.passHash.isEmpty());
            }

            if (room == null) {
                return JoinResult.fail("room-not-found", "Room not found. Check the 6-digit code.", 404);
            }
            if (SecurityUtils.constantTimeEquals(room.hostDeviceId, cleanDev)) {
                return JoinResult.fail("self-join-forbidden", "You can't join your own room on this device.", 403);
            }
            if (now > room.expiresAtMs) {
                return JoinResult.fail("code-expired", "Pairing code expired. Ask host for a new code.", 403);
            }
            if (room.failedAttempts >= MAX_PAIR_ATTEMPTS) {
                return JoinResult.fail("too-many-attempts", "Too many failed attempts. Code locked.", 429);
            }
            boolean alreadyInRoom = hasDevicePeerLocked(room, cleanDev);
            if (room.pairConsumed && !alreadyInRoom) {
                return JoinResult.fail("code-used", "This single-use pairing code was already used.", 403);
            }
            if (room.peers.size() >= MAX_PEERS_PER_ROOM && !alreadyInRoom) {
                return JoinResult.fail("room-full", "Room is full.", 403);
            }
            if (!room.passHash.isEmpty() && !SecurityUtils.verifyPassword(room.passHash, safePass)) {
                room.failedAttempts++;
                return JoinResult.fail("decrypt-failed", "Incorrect room passphrase.", 403);
            }
            if (!safeNonce.isEmpty() && !room.qrNonces.isEmpty() && !room.qrNonces.contains(safeNonce)) {
                room.failedAttempts++;
                return JoinResult.fail("qr-expired", "QR code expired. Scan the latest QR.", 403);
            }

            removeDevicePeersLocked(room, cleanDev);
            String token = SecurityUtils.randomToken(24);
            room.peers.put(cleanPeer, new PeerEntry(cleanPeer, "joiner", cleanDev, token, now));
            room.pairConsumed = true;
            broadcastPeersLocked(room);
            return JoinResult.success(token, room.expiresAtMs / 1000L, !room.passHash.isEmpty());
        }
    }

    private static boolean hasDevicePeerLocked(RoomState room, String devId) {
        for (PeerEntry p : room.peers.values()) {
            if (p.deviceId.equals(devId)) return true;
        }
        return false;
    }

    private static void removeDevicePeersLocked(RoomState room, String devId) {
        Iterator<Map.Entry<String, PeerEntry>> it = room.peers.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().deviceId.equals(devId)) it.remove();
        }
    }

    private static void pushQrNonceLocked(RoomState room, String nonce) {
        String clean = nonce.length() > 64 ? nonce.substring(0, 64) : nonce;
        room.qrNonces.remove(clean);
        room.qrNonces.add(0, clean);
        while (room.qrNonces.size() > 2) room.qrNonces.remove(room.qrNonces.size() - 1);
    }

    public String validateToken(String token, String roomCode) {
        if (token == null || token.trim().isEmpty() || roomCode == null) return null;
        synchronized (lock) {
            RoomState room = rooms.get(roomCode);
            if (room == null) return null;
            for (PeerEntry p : room.peers.values()) {
                if (SecurityUtils.constantTimeEquals(p.token, token)) {
                    p.lastSeenMs = System.currentTimeMillis();
                    return p.id;
                }
            }
            return null;
        }
    }

    public boolean updateQrNonce(String roomCode, String peerId, String nonce) {
        if (nonce == null || nonce.trim().isEmpty()) return false;
        synchronized (lock) {
            RoomState room = rooms.get(roomCode);
            if (room == null) return false;
            PeerEntry p = room.peers.get(peerId);
            if (p == null || !"host".equals(p.role)) return false;
            pushQrNonceLocked(room, nonce.trim());
            return true;
        }
    }

    public Long rotatePairing(String roomCode, String peerId, String nonce) {
        synchronized (lock) {
            RoomState room = rooms.get(roomCode);
            if (room == null) return null;
            PeerEntry p = room.peers.get(peerId);
            if (p == null || !"host".equals(p.role)) return null;
            room.expiresAtMs = System.currentTimeMillis() + pairTtlMs;
            room.pairConsumed = false;
            room.failedAttempts = 0;
            if (nonce != null && !nonce.trim().isEmpty()) pushQrNonceLocked(room, nonce.trim());
            return room.expiresAtMs / 1000L;
        }
    }

    public ArrayBlockingQueue<SseEvent> attachRoomSse(String roomCode, String peerId, String token) {
        synchronized (lock) {
            RoomState room = rooms.get(roomCode);
            if (room == null) return null;
            PeerEntry p = room.peers.get(peerId);
            if (p == null || !SecurityUtils.constantTimeEquals(p.token, token)) return null;
            p.lastSeenMs = System.currentTimeMillis();
            p.queue.offer(new SseEvent("peers", peersSnapshotJsonLocked(room)));
            return p.queue;
        }
    }

    public void leaveRoom(String roomCode, String peerId) {
        synchronized (lock) {
            RoomState room = rooms.get(roomCode);
            if (room == null) return;
            room.peers.remove(peerId);
            if (room.peers.isEmpty()) rooms.remove(roomCode);
            else broadcastPeersLocked(room);
        }
    }

    public void touchPeer(String roomCode, String peerId) {
        synchronized (lock) {
            RoomState room = rooms.get(roomCode);
            if (room != null) {
                PeerEntry p = room.peers.get(peerId);
                if (p != null) p.lastSeenMs = System.currentTimeMillis();
            }
        }
    }

    public boolean relaySignal(String roomCode, String fromPeer, String toPeer, Object payload) {
        if (payload == null) return false;
        String msg;
        try {
            msg = new JSONObject().put("from", fromPeer).put("payload", payload).toString();
        } catch (JSONException e) {
            return false;
        }
        synchronized (lock) {
            RoomState room = rooms.get(roomCode);
            if (room == null) return false;
            PeerEntry sender = room.peers.get(fromPeer);
            if (sender != null) sender.lastSeenMs = System.currentTimeMillis();
            boolean delivered = false;
            if (toPeer != null && !toPeer.trim().isEmpty()) {
                PeerEntry target = room.peers.get(toPeer);
                if (target != null) {
                    target.queue.offer(new SseEvent("signal", msg));
                    delivered = true;
                }
            } else {
                for (PeerEntry p : room.peers.values()) {
                    if (!p.id.equals(fromPeer)) {
                        p.queue.offer(new SseEvent("signal", msg));
                        delivered = true;
                    }
                }
            }
            return delivered;
        }
    }

    public StreamState createStream(String roomCode, String transferId, String senderId,
                                    long size, String filename, String targetPeerId) {
        synchronized (lock) {
            if (streams.size() >= MAX_CONCURRENT_STREAMS) return null;
            RoomState room = rooms.get(roomCode);
            if (room == null) return null;
            List<String> receivers = new ArrayList<>();
            if (targetPeerId != null && !targetPeerId.isEmpty()) {
                if (!targetPeerId.equals(senderId) && room.peers.containsKey(targetPeerId)) {
                    receivers.add(targetPeerId);
                }
            } else {
                for (String pid : room.peers.keySet()) {
                    if (!pid.equals(senderId)) receivers.add(pid);
                }
            }
            if (receivers.isEmpty()) return null;

            List<StreamSlot> slots = new ArrayList<>(receivers.size());
            for (String pid : receivers) slots.add(new StreamSlot(pid, SecurityUtils.randomToken(18)));
            StreamState st = new StreamState(roomCode, transferId, senderId, SecurityUtils.sanitizeFilename(filename), size, slots);
            streams.put(roomCode + ":" + transferId, st);

            for (StreamSlot slot : slots) {
                try {
                    String payload = new JSONObject()
                            .put("from", senderId)
                            .put("id", transferId)
                            .put("size", size)
                            .put("ticket", slot.ticket)
                            .toString();
                    PeerEntry target = room.peers.get(slot.peerId);
                    if (target != null) target.queue.offer(new SseEvent("stream", payload));
                } catch (JSONException ignored) {
                }
            }
            return st;
        }
    }

    public ClaimedStream claimStreamSlot(String roomCode, String transferId, String ticket) {
        synchronized (lock) {
            StreamState st = streams.get(roomCode + ":" + transferId);
            if (st == null || st.canceled) return null;
            for (StreamSlot slot : st.slots) {
                if (!slot.claimed && SecurityUtils.constantTimeEquals(slot.ticket, ticket)) {
                    slot.claimed = true;
                    st.allClaimedLatch.countDown();
                    return new ClaimedStream(st, slot);
                }
            }
            return null;
        }
    }

    public void cancelStream(String roomCode, String transferId) {
        synchronized (lock) {
            StreamState st = streams.remove(roomCode + ":" + transferId);
            if (st != null) {
                st.canceled = true;
                for (StreamSlot slot : st.slots) {
                    slot.done = true;
                    slot.queue.clear();
                    slot.queue.offer(EOF_SENTINEL);
                    slot.doneLatch.countDown();
                }
                while (st.allClaimedLatch.getCount() > 0) st.allClaimedLatch.countDown();
            }
            RoomState room = rooms.get(roomCode);
            if (room != null) {
                try {
                    String cancelJson = new JSONObject().put("id", transferId).toString();
                    for (PeerEntry p : room.peers.values()) p.queue.offer(new SseEvent("cancel", cancelJson));
                } catch (JSONException ignored) {
                }
            }
        }
    }

    public void removeStream(String roomCode, String transferId) {
        synchronized (lock) {
            streams.remove(roomCode + ":" + transferId);
        }
    }

    public String listOpenRoomsJson() {
        long now = System.currentTimeMillis();
        JSONArray arr = new JSONArray();
        synchronized (lock) {
            for (RoomState r : rooms.values()) {
                if (now < r.expiresAtMs && !r.pairConsumed && r.failedAttempts < MAX_PAIR_ATTEMPTS && !r.peers.isEmpty()) {
                    try {
                        arr.put(new JSONObject()
                                .put("code", r.code)
                                .put("hostName", r.hostName)
                                .put("hostDeviceId", r.hostDeviceId)
                                .put("locked", !r.passHash.isEmpty())
                                .put("qrNonce", r.qrNonces.isEmpty() ? "" : r.qrNonces.get(0)));
                    } catch (JSONException ignored) {
                    }
                }
            }
        }
        return arr.toString();
    }

    public boolean registerPresence(String peerId, String deviceId, String name, String deviceType, String os, String browser) {
        String cleanPeer = SecurityUtils.sanitizeId(peerId, 32);
        String cleanDev = SecurityUtils.sanitizeId(deviceId, 64);
        if (cleanPeer.isEmpty() || cleanDev.length() < 8) return false;
        String safeType = ("mobile".equals(deviceType) || "desktop".equals(deviceType)) ? deviceType : "desktop";
        String safeName = SecurityUtils.sanitizeText(name, 48, "LAN Device");
        String safeOs = SecurityUtils.sanitizeText(os, 24, "");
        String safeBr = SecurityUtils.sanitizeText(browser, 24, "");
        long now = System.currentTimeMillis();
        synchronized (lock) {
            PresenceEntry existing = presence.get(cleanPeer);
            if (existing != null) {
                existing.name = safeName;
                existing.deviceType = safeType;
                existing.os = safeOs;
                existing.browser = safeBr;
                existing.lastSeenMs = now;
            } else {
                presence.put(cleanPeer, new PresenceEntry(cleanPeer, cleanDev, safeName, safeType, safeOs, safeBr, now));
            }
            broadcastPresenceLocked();
            return true;
        }
    }

    public ArrayBlockingQueue<SseEvent> attachPresenceSse(String peerId) {
        String cleanPeer = SecurityUtils.sanitizeId(peerId, 32);
        synchronized (lock) {
            PresenceEntry e = presence.get(cleanPeer);
            if (e == null) return null;
            e.lastSeenMs = System.currentTimeMillis();
            e.queue.offer(new SseEvent("devices", presenceSnapshotJsonLocked()));
            return e.queue;
        }
    }

    public void touchPresence(String peerId) {
        synchronized (lock) {
            PresenceEntry e = presence.get(peerId);
            if (e != null) e.lastSeenMs = System.currentTimeMillis();
        }
    }

    public void removePresence(String peerId) {
        String cleanPeer = SecurityUtils.sanitizeId(peerId, 32);
        synchronized (lock) {
            if (presence.remove(cleanPeer) != null) broadcastPresenceLocked();
        }
    }

    public boolean sendPresenceInvite(String fromPeer, String toPeer, String roomCode, String qrNonce) {
        if (roomCode == null || !ROOM_CODE_RE.matcher(roomCode).matches()) return false;
        synchronized (lock) {
            PresenceEntry sender = presence.get(fromPeer);
            PresenceEntry target = presence.get(toPeer);
            if (sender == null || target == null) return false;
            sender.lastSeenMs = System.currentTimeMillis();
            String safeNonce = qrNonce == null ? "" : (qrNonce.length() > 64 ? qrNonce.substring(0, 64) : qrNonce);
            try {
                String payload = new JSONObject()
                        .put("fromPeer", sender.id)
                        .put("fromDeviceId", sender.deviceId)
                        .put("fromName", sender.name)
                        .put("fromType", sender.deviceType)
                        .put("roomCode", roomCode)
                        .put("qrNonce", safeNonce)
                        .toString();
                return target.queue.offer(new SseEvent("invite", payload));
            } catch (JSONException e) {
                return false;
            }
        }
    }

    public String listPresenceJson() {
        synchronized (lock) {
            return presenceSnapshotJsonLocked();
        }
    }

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

    public List<NearbyHostInfo> listNearbyHostsSnapshot(String selfDeviceId, java.util.Set<String> localIps) {
        long cutoff = System.currentTimeMillis() - 12_000L;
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

    public String listNearbyHostsJson(String selfIp, int selfPort) {
        long cutoff = System.currentTimeMillis() - 12_000L;
        JSONArray arr = new JSONArray();
        synchronized (lock) {
            Iterator<Map.Entry<String, NearbyHost>> it = nearby.entrySet().iterator();
            while (it.hasNext()) {
                NearbyHost h = it.next().getValue();
                if (h.lastSeenMs < cutoff) {
                    it.remove();
                    continue;
                }
                if (h.ip.equals(selfIp) && h.port == selfPort) continue;
                String proto = h.encrypted ? "https" : "http";
                try {
                    arr.put(new JSONObject()
                            .put("name", h.name)
                            .put("os", h.os)
                            .put("ip", h.ip)
                            .put("port", h.port)
                            .put("url", proto + "://" + h.ip + ":" + h.port)
                            .put("encrypted", h.encrypted));
                } catch (JSONException ignored) {
                }
            }
        }
        return arr.toString();
    }

    public void reapIdle() {
        long now = System.currentTimeMillis();
        synchronized (lock) {
            Iterator<Map.Entry<String, RoomState>> rIt = rooms.entrySet().iterator();
            while (rIt.hasNext()) {
                RoomState room = rIt.next().getValue();
                boolean changed = false;
                Iterator<Map.Entry<String, PeerEntry>> pIt = room.peers.entrySet().iterator();
                while (pIt.hasNext()) {
                    if (now - pIt.next().getValue().lastSeenMs > idleTimeoutMs) {
                        pIt.remove();
                        changed = true;
                    }
                }
                if (room.peers.isEmpty()) rIt.remove();
                else if (changed) broadcastPeersLocked(room);
            }
            boolean pChanged = false;
            Iterator<Map.Entry<String, PresenceEntry>> prIt = presence.entrySet().iterator();
            while (prIt.hasNext()) {
                if (now - prIt.next().getValue().lastSeenMs > 60_000L) {
                    prIt.remove();
                    pChanged = true;
                }
            }
            if (pChanged) broadcastPresenceLocked();
        }
    }

    private String peersSnapshotJsonLocked(RoomState room) {
        JSONArray arr = new JSONArray();
        for (PeerEntry p : room.peers.values()) {
            try {
                arr.put(new JSONObject().put("id", p.id).put("role", p.role));
            } catch (JSONException ignored) {
            }
        }
        return arr.toString();
    }

    private void broadcastPeersLocked(RoomState room) {
        String snap = peersSnapshotJsonLocked(room);
        for (PeerEntry p : room.peers.values()) p.queue.offer(new SseEvent("peers", snap));
    }

    private String presenceSnapshotJsonLocked() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, PresenceEntry>> it = presence.entrySet().iterator();
        while (it.hasNext()) {
            if (now - it.next().getValue().lastSeenMs > 60_000L) it.remove();
        }
        JSONArray arr = new JSONArray();
        for (PresenceEntry p : presence.values()) {
            try {
                arr.put(new JSONObject()
                        .put("id", p.id)
                        .put("deviceId", p.deviceId)
                        .put("name", p.name)
                        .put("deviceType", p.deviceType)
                        .put("os", p.os)
                        .put("browser", p.browser));
            } catch (JSONException ignored) {
            }
        }
        return arr.toString();
    }

    private void broadcastPresenceLocked() {
        String snap = presenceSnapshotJsonLocked();
        for (PresenceEntry p : presence.values()) p.queue.offer(new SseEvent("devices", snap));
    }
}
