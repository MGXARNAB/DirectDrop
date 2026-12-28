package com.mgxarnab.directdrop.server;

import com.mgxarnab.directdrop.util.SecurityUtils;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class ClientAccessManager {
    private static final long ACTIVE_WINDOW_MS = 60_000L;

    public interface PendingListener {
        void onPendingClient(ClientRecord record);
    }

    public static final class ClientRecord {
        public final String ip;
        public final String name;
        public final String status; // "allowed" | "pending" | "blocked"
        public final long lastSeenMs;

        public ClientRecord(String ip, String name, String status, long lastSeenMs) {
            this.ip = ip;
            this.name = name;
            this.status = status;
            this.lastSeenMs = lastSeenMs;
        }
    }

    public static final class CheckResult {
        public final boolean allowed;
        public final String state;

        public CheckResult(boolean allowed, String state) {
            this.allowed = allowed;
            this.state = state;
        }
    }

    private final Object lock = new Object();
    private final Map<String, ClientRecord> clients = new HashMap<>();
    private final ConcurrentHashMap<String, ArrayDeque<Long>> rateBuckets = new ConcurrentHashMap<>();
    private volatile boolean ipApproveEnabled;
    private volatile PendingListener pendingListener;

    public ClientAccessManager(boolean initialIpApprove) {
        this.ipApproveEnabled = initialIpApprove;
    }

    public void setPendingListener(PendingListener listener) {
        this.pendingListener = listener;
    }

    public boolean isIpApproveEnabled() {
        return ipApproveEnabled;
    }

    public void setIpApprove(boolean enabled) {
        synchronized (lock) {
            this.ipApproveEnabled = enabled;
        }
    }

    public boolean allowRate(String key, int maxPerMinute) {
        long now = System.currentTimeMillis();
        ArrayDeque<Long> dq = rateBuckets.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (dq) {
            while (!dq.isEmpty() && now - dq.peekFirst() > 60_000L) dq.removeFirst();
            if (dq.size() >= maxPerMinute) return false;
            dq.addLast(now);
            return true;
        }
    }

    public CheckResult checkAndTouch(String rawIp, String userAgent) {
        String ip = SecurityUtils.normalizeIp(rawIp);
        if (SecurityUtils.isLoopbackIp(ip)) return new CheckResult(true, "allowed");
        long now = System.currentTimeMillis();
        String uaName = SecurityUtils.friendlyUserAgentName(userAgent);
        ClientRecord notifyPending = null;
        CheckResult res;
        synchronized (lock) {
            ClientRecord prev = clients.get(ip);
            ClientRecord cur;
            if (prev == null) {
                String st = ipApproveEnabled ? "pending" : "allowed";
                cur = new ClientRecord(ip, uaName, st, now);
                clients.put(ip, cur);
                if ("pending".equals(st)) notifyPending = cur;
            } else {
                String nextName = (userAgent != null && !userAgent.trim().isEmpty()) ? uaName : prev.name;
                String nextStatus = prev.status;
                if (!"blocked".equals(prev.status) && ipApproveEnabled && !"allowed".equals(prev.status)) {
                    nextStatus = "pending";
                }
                cur = new ClientRecord(ip, nextName, nextStatus, now);
                clients.put(ip, cur);
                if ("pending".equals(nextStatus) && !"pending".equals(prev.status)) notifyPending = cur;
            }
            if ("blocked".equals(cur.status)) {
                res = new CheckResult(false, "blocked");
            } else if ("pending".equals(cur.status) && ipApproveEnabled) {
                res = new CheckResult(false, "pending");
            } else {
                res = new CheckResult(true, "allowed");
            }
        }
        PendingListener listener = this.pendingListener;
        if (notifyPending != null && listener != null) listener.onPendingClient(notifyPending);
        return res;
    }

    public boolean setClientStatus(String rawIp, String action) {
        String ip = SecurityUtils.normalizeIp(rawIp);
        if (ip.isEmpty() || SecurityUtils.isLoopbackIp(ip)) return false;
        String next;
        if ("allow".equals(action) || "unblock".equals(action)) next = "allowed";
        else if ("block".equals(action)) next = "blocked";
        else return false;

        long now = System.currentTimeMillis();
        synchronized (lock) {
            ClientRecord prev = clients.get(ip);
            String name = prev != null ? prev.name : "LAN device";
            clients.put(ip, new ClientRecord(ip, name, next, now));
            return true;
        }
    }

    public List<ClientRecord> listSnapshot() {
        long cutoff = System.currentTimeMillis() - ACTIVE_WINDOW_MS;
        List<ClientRecord> list;
        synchronized (lock) {
            Iterator<Map.Entry<String, ClientRecord>> it = clients.entrySet().iterator();
            while (it.hasNext()) {
                ClientRecord r = it.next().getValue();
                if (r.lastSeenMs < cutoff && "allowed".equals(r.status)) it.remove();
            }
            list = new ArrayList<>(clients.values());
        }
        Collections.sort(list, new Comparator<ClientRecord>() {
            @Override
            public int compare(ClientRecord a, ClientRecord b) {
                int pa = "pending".equals(a.status) ? 0 : 1;
                int pb = "pending".equals(b.status) ? 0 : 1;
                return pa != pb ? Integer.compare(pa, pb) : a.ip.compareTo(b.ip);
            }
        });
        return list;
    }

    public JSONObject toJson() {
        JSONArray arr = new JSONArray();
        for (ClientRecord c : listSnapshot()) {
            try {
                arr.put(new JSONObject().put("ip", c.ip).put("name", c.name).put("status", c.status));
            } catch (Exception ignored) {
            }
        }
        JSONObject obj = new JSONObject();
        try {
            obj.put("ipApprove", ipApproveEnabled);
            obj.put("clients", arr);
        } catch (Exception ignored) {
        }
        return obj;
    }
}
