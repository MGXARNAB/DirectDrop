package com.mgxarnab.directdrop.util;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.DocumentsContract;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class PrefsStore {
    public static final String PREFS_NAME = "directdrop_prefs";
    public static final String KEY_PORT = "server_port";
    public static final String KEY_DEVICE_ID = "device_id";
    public static final String KEY_DEVICE_ALIAS = "device_alias";
    public static final String KEY_DRIVE_PASSWORD_HASH = "drive_password_hash";
    public static final String KEY_READ_ONLY = "drive_read_only";
    public static final String KEY_IP_APPROVE = "ip_approve_enabled";
    public static final String KEY_QUICK_SAVE_MODE = "quick_save_mode";
    public static final String KEY_TRUSTED_DEVICES = "trusted_device_ids";
    public static final String QUICK_SAVE_OFF = "off";
    public static final String QUICK_SAVE_TRUSTED = "trusted";
    public static final String QUICK_SAVE_ALL = "all";
    public static final String KEY_SHARED_FOLDERS = "shared_folder_uris";
    public static final String KEY_ANIMATIONS = "animations_enabled";
    public static final String KEY_SAVE_FOLDER_URI = "save_folder_uri";
    public static final String KEY_SAVE_GALLERY = "save_media_gallery";
    public static final String KEY_SAVE_HISTORY = "save_transfer_history";
    public static final String KEY_HISTORY_JSON = "transfer_history_json";
    public static final String KEY_RECENT_PEERS = "recent_peers_json";
    public static final String KEY_RECEIVE_PIN_HASH = "receive_pin_hash";
    public static final String KEY_ADVANCED_ENABLED = "advanced_settings_enabled";
    public static final String KEY_IP_FILTER = "ip_network_filter";
    public static final String KEY_DISCOVERY_TIMEOUT = "discovery_timeout_ms";
    public static final String KEY_MULTICAST_GROUP = "multicast_group";
    public static final int DEFAULT_PORT = 8765;
    public static final int DEFAULT_DISCOVERY_TIMEOUT_MS = 500;
    public static final String DEFAULT_MULTICAST_GROUP = "224.0.0.167";

    public static final class SharedFolderEntry {
        public final Uri uri;
        public final String name;
        public final String displayPath;

        public SharedFolderEntry(Uri uri, String name, String displayPath) {
            this.uri = uri;
            this.name = name;
            this.displayPath = displayPath;
        }
    }

    private PrefsStore() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static synchronized String getDeviceId(Context ctx) {
        String id = prefs(ctx).getString(KEY_DEVICE_ID, null);
        if (id != null && id.length() >= 16) return id;
        byte[] raw = new byte[16];
        new java.security.SecureRandom().nextBytes(raw);
        StringBuilder sb = new StringBuilder(32);
        for (byte b : raw) sb.append(String.format(java.util.Locale.ROOT, "%02x", b));
        id = sb.toString();
        prefs(ctx).edit().putString(KEY_DEVICE_ID, id).apply();
        return id;
    }

    public static String getDeviceAlias(Context ctx) {
        String saved = prefs(ctx).getString(KEY_DEVICE_ALIAS, null);
        if (saved != null && !saved.trim().isEmpty()) return SecurityUtils.sanitizeText(saved, 36, "Android");
        String model = Build.MODEL;
        return (model != null && !model.trim().isEmpty()) ? SecurityUtils.sanitizeText(model, 36, "Android") : "Android";
    }

    public static void setDeviceAlias(Context ctx, String alias) {
        String clean = SecurityUtils.sanitizeText(alias, 36, "");
        SharedPreferences.Editor ed = prefs(ctx).edit();
        if (clean.isEmpty()) ed.remove(KEY_DEVICE_ALIAS);
        else ed.putString(KEY_DEVICE_ALIAS, clean);
        ed.apply();
    }

    public static int getPort(Context ctx) {
        return prefs(ctx).getInt(KEY_PORT, DEFAULT_PORT);
    }

    public static void setPort(Context ctx, int port) {
        int clamped = Math.max(1024, Math.min(65535, port));
        prefs(ctx).edit().putInt(KEY_PORT, clamped).apply();
    }

    public static String getDrivePasswordHash(Context ctx) {
        String v = prefs(ctx).getString(KEY_DRIVE_PASSWORD_HASH, "");
        return v == null ? "" : v;
    }

    public static boolean hasDrivePassword(Context ctx) {
        return !getDrivePasswordHash(ctx).trim().isEmpty();
    }

    public static void setDrivePassword(Context ctx, String rawPassword) {
        SharedPreferences.Editor ed = prefs(ctx).edit();
        if (rawPassword == null || rawPassword.isEmpty()) {
            ed.remove(KEY_DRIVE_PASSWORD_HASH);
        } else {
            ed.putString(KEY_DRIVE_PASSWORD_HASH, SecurityUtils.hashPassword(rawPassword));
        }
        ed.apply();
    }

    public static boolean isAnimationsEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_ANIMATIONS, true);
    }

    public static void setAnimationsEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_ANIMATIONS, enabled).apply();
    }

    public static Uri getSaveFolderUri(Context ctx) {
        String raw = prefs(ctx).getString(KEY_SAVE_FOLDER_URI, null);
        if (raw == null || raw.trim().isEmpty()) return null;
        try { return Uri.parse(raw); } catch (Exception e) { return null; }
    }

    public static String getSaveFolderLabel(Context ctx) {
        Uri uri = getSaveFolderUri(ctx);
        if (uri == null) return null;
        return formatTreePath(uri);
    }

    public static boolean setSaveFolderUri(Context ctx, Uri uri) {
        if (uri == null) {
            prefs(ctx).edit().remove(KEY_SAVE_FOLDER_URI).apply();
            return true;
        }
        int rwFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
        try {
            ctx.getContentResolver().takePersistableUriPermission(uri, rwFlags);
        } catch (Exception e) {
            return false;
        }
        prefs(ctx).edit().putString(KEY_SAVE_FOLDER_URI, uri.toString()).apply();
        return true;
    }

    public static boolean isSaveToGalleryEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_SAVE_GALLERY, false);
    }

    public static void setSaveToGalleryEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_SAVE_GALLERY, enabled).apply();
    }

    public static boolean isSaveHistoryEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_SAVE_HISTORY, true);
    }

    public static void setSaveHistoryEnabled(Context ctx, boolean enabled) {
        SharedPreferences.Editor ed = prefs(ctx).edit().putBoolean(KEY_SAVE_HISTORY, enabled);
        if (!enabled) ed.remove(KEY_HISTORY_JSON);
        ed.apply();
    }

    public static String getTransferHistoryJson(Context ctx) {
        return prefs(ctx).getString(KEY_HISTORY_JSON, "[]");
    }

    public static void saveTransferHistoryJson(Context ctx, String json) {
        if (!isSaveHistoryEnabled(ctx)) return;
        prefs(ctx).edit().putString(KEY_HISTORY_JSON, json == null ? "[]" : json).apply();
    }

    public static boolean hasReceivePin(Context ctx) {
        String h = prefs(ctx).getString(KEY_RECEIVE_PIN_HASH, "");
        return h != null && !h.trim().isEmpty();
    }

    public static void setReceivePin(Context ctx, String rawPin) {
        SharedPreferences.Editor ed = prefs(ctx).edit();
        if (rawPin == null || rawPin.trim().isEmpty()) {
            ed.remove(KEY_RECEIVE_PIN_HASH);
        } else {
            ed.putString(KEY_RECEIVE_PIN_HASH, SecurityUtils.hashPassword(rawPin.trim()));
        }
        ed.apply();
    }

    public static boolean verifyReceivePin(Context ctx, String candidatePin) {
        String stored = prefs(ctx).getString(KEY_RECEIVE_PIN_HASH, "");
        if (stored == null || stored.trim().isEmpty()) return true;
        if (candidatePin == null || candidatePin.trim().isEmpty()) return false;
        return SecurityUtils.verifyPassword(candidatePin.trim(), stored);
    }

    public static boolean isAdvancedEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_ADVANCED_ENABLED, false);
    }

    public static void setAdvancedEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_ADVANCED_ENABLED, enabled).apply();
    }

    public static String getIpFilter(Context ctx) {
        if (!isAdvancedEnabled(ctx)) return "";
        String v = prefs(ctx).getString(KEY_IP_FILTER, "");
        return v == null ? "" : v.trim();
    }

    public static String getRawIpFilter(Context ctx) {
        String v = prefs(ctx).getString(KEY_IP_FILTER, "");
        return v == null ? "" : v.trim();
    }

    public static void setIpFilter(Context ctx, String filter) {
        String clean = filter == null ? "" : filter.trim();
        prefs(ctx).edit().putString(KEY_IP_FILTER, clean).apply();
    }

    public static boolean matchesIpFilter(String filterSpec, String ip) {
        if (filterSpec == null || filterSpec.trim().isEmpty()) return true;
        if (ip == null || ip.isEmpty()) return false;
        for (String rawPat : filterSpec.split(",")) {
            String pat = rawPat.trim();
            if (pat.isEmpty()) continue;
            if (matchWildcardIp(pat, ip)) return true;
        }
        return false;
    }

    private static boolean matchWildcardIp(String pattern, String ip) {
        String regex = "^" + pattern.replace(".", "\\.").replace("*", "[^.]+") + "$";
        try { return ip.matches(regex); } catch (Exception e) { return pattern.equals(ip); }
    }

    public static int getDiscoveryTimeoutMs(Context ctx) {
        int val = prefs(ctx).getInt(KEY_DISCOVERY_TIMEOUT, DEFAULT_DISCOVERY_TIMEOUT_MS);
        return Math.max(200, Math.min(3000, val));
    }

    public static void setDiscoveryTimeoutMs(Context ctx, int ms) {
        prefs(ctx).edit().putInt(KEY_DISCOVERY_TIMEOUT, Math.max(200, Math.min(3000, ms))).apply();
    }

    public static String getMulticastGroup(Context ctx) {
        String v = prefs(ctx).getString(KEY_MULTICAST_GROUP, DEFAULT_MULTICAST_GROUP);
        return isValidMulticastIpv4(v) ? v.trim() : DEFAULT_MULTICAST_GROUP;
    }

    public static boolean setMulticastGroup(Context ctx, String addr) {
        if (!isValidMulticastIpv4(addr)) return false;
        prefs(ctx).edit().putString(KEY_MULTICAST_GROUP, addr.trim()).apply();
        return true;
    }

    public static boolean isValidMulticastIpv4(String addr) {
        if (addr == null) return false;
        String[] parts = addr.trim().split("\\.");
        if (parts.length != 4) return false;
        try {
            int p0 = Integer.parseInt(parts[0]);
            if (p0 < 224 || p0 > 239) return false;
            for (int i = 1; i < 4; i++) {
                int v = Integer.parseInt(parts[i]);
                if (v < 0 || v > 255) return false;
            }
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    public static boolean isReadOnly(Context ctx) {
        return prefs(ctx).getBoolean(KEY_READ_ONLY, false);
    }

    public static void setReadOnly(Context ctx, boolean readOnly) {
        prefs(ctx).edit().putBoolean(KEY_READ_ONLY, readOnly).apply();
    }

    public static String getQuickSaveMode(Context ctx) {
        String v = prefs(ctx).getString(KEY_QUICK_SAVE_MODE, QUICK_SAVE_OFF);
        if (QUICK_SAVE_TRUSTED.equals(v) || QUICK_SAVE_ALL.equals(v)) return v;
        return QUICK_SAVE_OFF;
    }

    public static void setQuickSaveMode(Context ctx, String mode) {
        String safe = (QUICK_SAVE_TRUSTED.equals(mode) || QUICK_SAVE_ALL.equals(mode)) ? mode : QUICK_SAVE_OFF;
        prefs(ctx).edit().putString(KEY_QUICK_SAVE_MODE, safe).apply();
    }

    public static Set<String> getTrustedDeviceIds(Context ctx) {
        Set<String> out = new LinkedHashSet<>();
        String raw = prefs(ctx).getString(KEY_TRUSTED_DEVICES, null);
        if (raw != null && !raw.trim().isEmpty()) {
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    String s = arr.optString(i, "").trim();
                    if (!s.isEmpty()) out.add(s);
                }
            } catch (Exception ignored) {}
        }
        return out;
    }

    public static boolean isDeviceTrusted(Context ctx, String deviceId) {
        return deviceId != null && !deviceId.isEmpty() && getTrustedDeviceIds(ctx).contains(deviceId);
    }

    public static boolean toggleTrustedDevice(Context ctx, String deviceId) {
        if (deviceId == null || deviceId.trim().isEmpty()) return false;
        Set<String> set = getTrustedDeviceIds(ctx);
        boolean nowTrusted;
        if (set.contains(deviceId)) {
            set.remove(deviceId);
            nowTrusted = false;
        } else {
            set.add(deviceId);
            nowTrusted = true;
        }
        JSONArray arr = new JSONArray();
        for (String s : set) arr.put(s);
        prefs(ctx).edit().putString(KEY_TRUSTED_DEVICES, arr.toString()).apply();
        return nowTrusted;
    }

    public static boolean isIpApproveEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_IP_APPROVE, false);
    }

    public static void setIpApproveEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_IP_APPROVE, enabled).apply();
    }

    public static List<SharedFolderEntry> getSharedFolders(Context ctx) {
        List<Uri> uris = rawFolderUris(ctx);
        List<SharedFolderEntry> out = new ArrayList<>();
        Map<String, Integer> used = new HashMap<>();
        for (Uri uri : uris) {
            String displayName = queryTreeName(ctx, uri);
            if (displayName == null) continue;
            String base = SecurityUtils.sanitizeFilename(displayName);
            int count = (used.containsKey(base) ? used.get(base) : 0) + 1;
            used.put(base, count);
            String unique = (count == 1) ? base : (base + " (" + count + ")");
            out.add(new SharedFolderEntry(uri, unique, formatTreePath(uri)));
        }
        return out;
    }

    public static boolean addSharedFolder(Context ctx, Uri uri) {
        int rwFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
        try {
            ctx.getContentResolver().takePersistableUriPermission(uri, rwFlags);
        } catch (Exception e) {
            try {
                ctx.getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {
                return false;
            }
        }
        List<Uri> current = rawFolderUris(ctx);
        if (current.contains(uri)) return false;
        current.add(uri);
        saveFolderUris(ctx, current);
        return true;
    }

    public static boolean removeSharedFolder(Context ctx, Uri uri) {
        List<Uri> current = rawFolderUris(ctx);
        if (!current.remove(uri)) return false;
        saveFolderUris(ctx, current);
        try {
            int rwFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
            ctx.getContentResolver().releasePersistableUriPermission(uri, rwFlags);
        } catch (Exception ignored) {
        }
        return true;
    }

    public static boolean removeSharedFolderByName(Context ctx, String name) {
        for (SharedFolderEntry e : getSharedFolders(ctx)) {
            if (e.name.equals(name)) return removeSharedFolder(ctx, e.uri);
        }
        return false;
    }

    private static String queryTreeName(Context ctx, Uri treeUri) {
        try {
            String docId = DocumentsContract.getTreeDocumentId(treeUri);
            Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
            String[] proj = new String[]{
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE
            };
            try (Cursor c = ctx.getContentResolver().query(docUri, proj, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    String name = c.getString(0);
                    String mime = c.getString(1);
                    if (mime != null && !DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) return null;
                    if (name != null && !name.trim().isEmpty()) return name;
                }
            }
            // Fallback: derive folder name from tree document ID if provider omitted display name
            String fallback = docId;
            int idx = Math.max(fallback.lastIndexOf('/'), fallback.lastIndexOf(':'));
            if (idx >= 0 && idx < fallback.length() - 1) fallback = fallback.substring(idx + 1);
            return fallback.isEmpty() ? "Shared" : fallback;
        } catch (Exception e) {
            return null;
        }
    }

    private static List<Uri> rawFolderUris(Context ctx) {
        String raw = prefs(ctx).getString(KEY_SHARED_FOLDERS, null);
        Set<Uri> set = new LinkedHashSet<>();
        if (raw != null && !raw.trim().isEmpty()) {
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    String s = arr.optString(i, "");
                    if (!s.trim().isEmpty()) set.add(Uri.parse(s));
                }
            } catch (Exception ignored) {
            }
        }
        return new ArrayList<>(set);
    }

    private static void saveFolderUris(Context ctx, List<Uri> uris) {
        JSONArray arr = new JSONArray();
        for (Uri u : uris) arr.put(u.toString());
        prefs(ctx).edit().putString(KEY_SHARED_FOLDERS, arr.toString()).apply();
    }

    private static String formatTreePath(Uri uri) {
        String seg = Uri.decode(uri.getLastPathSegment() != null ? uri.getLastPathSegment() : uri.toString());
        if (seg.startsWith("primary:")) return "Internal storage/" + seg.substring("primary:".length());
        return seg;
    }

    public static final class RecentPeer {
        public final String name;
        public final String url;

        public RecentPeer(String name, String url) {
            this.name = name;
            this.url = url;
        }
    }

    public static List<RecentPeer> getRecentPeers(Context ctx) {
        List<RecentPeer> out = new ArrayList<>();
        String raw = prefs(ctx).getString(KEY_RECENT_PEERS, "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String url = o.optString("url", "").trim();
                String name = o.optString("name", "").trim();
                if (!url.isEmpty()) out.add(new RecentPeer(name.isEmpty() ? url : name, url));
            }
        } catch (Exception ignored) {}
        return out;
    }

    public static void recordRecentPeer(Context ctx, String name, String baseUrl) {
        if (baseUrl == null || baseUrl.trim().isEmpty()) return;
        String cleanUrl = baseUrl.trim();
        String cleanName = (name != null && !name.trim().isEmpty()) ? name.trim() : cleanUrl;
        List<RecentPeer> list = getRecentPeers(ctx);
        List<RecentPeer> updated = new ArrayList<>();
        updated.add(new RecentPeer(cleanName, cleanUrl));
        for (RecentPeer p : list) {
            if (!p.url.equalsIgnoreCase(cleanUrl) && updated.size() < 6) {
                updated.add(p);
            }
        }
        try {
            JSONArray arr = new JSONArray();
            for (RecentPeer p : updated) {
                arr.put(new JSONObject().put("name", p.name).put("url", p.url));
            }
            prefs(ctx).edit().putString(KEY_RECENT_PEERS, arr.toString()).apply();
        } catch (Exception ignored) {}
    }
}
