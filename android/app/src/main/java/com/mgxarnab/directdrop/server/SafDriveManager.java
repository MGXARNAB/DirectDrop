package com.mgxarnab.directdrop.server;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import com.mgxarnab.directdrop.util.PrefsStore;
import com.mgxarnab.directdrop.util.SecurityUtils;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class SafDriveManager {
    private static final long CACHE_TTL_MS = 5_000L;

    public static final class SafItem {
        public final String name;
        public final Uri uri;
        public final long size;
        public final long mtimeMs;
        public final boolean isDirectory;
        public final String mimeType;

        public SafItem(String name, Uri uri, long size, long mtimeMs, boolean isDirectory, String mimeType) {
            this.name = name;
            this.uri = uri;
            this.size = size;
            this.mtimeMs = mtimeMs;
            this.isDirectory = isDirectory;
            this.mimeType = mimeType;
        }
    }

    public static final class ResolvedEntry {
        public final String rootName;
        public final Uri rootUri;
        public final Uri parentUri;
        public final SafItem item;
        public final String virtualPath;

        public ResolvedEntry(String rootName, Uri rootUri, Uri parentUri, SafItem item, String virtualPath) {
            this.rootName = rootName;
            this.rootUri = rootUri;
            this.parentUri = parentUri;
            this.item = item;
            this.virtualPath = virtualPath;
        }
    }

    public static final class ZipItem {
        public final String arcPath;
        public final Uri uri;

        public ZipItem(String arcPath, Uri uri) {
            this.arcPath = arcPath;
            this.uri = uri;
        }
    }

    public static final class UploadResult {
        public final String savedName;
        public final String error;

        public UploadResult(String savedName, String error) {
            this.savedName = savedName;
            this.error = error;
        }
    }

    public static final class DeleteResult {
        public final int deleted;
        public final List<String> errors;

        public DeleteResult(int deleted, List<String> errors) {
            this.deleted = deleted;
            this.errors = errors;
        }
    }

    private static final class CachedDir {
        final long atMs;
        final List<SafItem> items;
        final Map<String, SafItem> byName;

        CachedDir(long atMs, List<SafItem> items, Map<String, SafItem> byName) {
            this.atMs = atMs;
            this.items = items;
            this.byName = byName;
        }
    }

    private final Context context;
    private final ConcurrentHashMap<Uri, CachedDir> dirCache = new ConcurrentHashMap<>();

    public SafDriveManager(Context context) {
        this.context = context.getApplicationContext();
    }

    public void invalidateCache() {
        dirCache.clear();
    }

    public boolean isReadOnly() {
        return PrefsStore.isReadOnly(context);
    }

    public boolean hasRoots() {
        return !PrefsStore.getSharedFolders(context).isEmpty();
    }

    public boolean checkBasicAuth(String authHeader) {
        String storedHash = PrefsStore.getDrivePasswordHash(context);
        if (storedHash.isEmpty()) return true;
        if (authHeader == null || !authHeader.regionMatches(true, 0, "Basic ", 0, 6)) return false;
        try {
            String decoded = new String(Base64.getDecoder().decode(authHeader.substring(6).trim()), StandardCharsets.UTF_8);
            int colon = decoded.indexOf(':');
            String password = colon >= 0 ? decoded.substring(colon + 1) : decoded;
            return SecurityUtils.verifyPassword(storedHash, password);
        } catch (Exception e) {
            return false;
        }
    }

    public JSONObject listRootsJson(boolean isHost, boolean ipApprove) {
        List<PrefsStore.SharedFolderEntry> roots = PrefsStore.getSharedFolders(context);
        JSONArray arr = new JSONArray();
        for (PrefsStore.SharedFolderEntry r : roots) {
            try {
                arr.put(new JSONObject().put("name", r.name).put("count", listChildren(r.uri, false).size()));
            } catch (JSONException ignored) {
            }
        }
        JSONObject obj = new JSONObject();
        try {
            obj.put("roots", arr);
            obj.put("isHost", isHost);
            obj.put("canAddByPath", false);
            obj.put("readOnly", isReadOnly());
            obj.put("ipApprove", ipApprove);
        } catch (JSONException ignored) {
        }
        return obj;
    }

    public List<SafItem> listChildren(Uri dirUri, boolean forceFresh) {
        long now = SystemClock.elapsedRealtime();
        CachedDir cached = dirCache.get(dirUri);
        if (!forceFresh && cached != null && now - cached.atMs < CACHE_TTL_MS) {
            return cached.items;
        }
        List<SafItem> fresh = queryChildrenDirect(dirUri);
        Map<String, SafItem> byName = new HashMap<>(fresh.size() * 2 + 4);
        for (SafItem item : fresh) byName.put(item.name, item);
        dirCache.put(dirUri, new CachedDir(now, fresh, byName));
        return fresh;
    }

    private SafItem findChild(Uri dirUri, String name) {
        long now = SystemClock.elapsedRealtime();
        CachedDir cached = dirCache.get(dirUri);
        if (cached != null && now - cached.atMs < CACHE_TTL_MS) {
            SafItem hit = cached.byName.get(name);
            if (hit != null) return hit;
            if (now - cached.atMs < 1_000L) return null;
        }
        listChildren(dirUri, true);
        CachedDir refreshed = dirCache.get(dirUri);
        return refreshed != null ? refreshed.byName.get(name) : null;
    }

    private List<SafItem> queryChildrenDirect(Uri dirUri) {
        List<SafItem> out = new ArrayList<>();
        try {
            String parentDocId = DocumentsContract.isDocumentUri(context, dirUri)
                    ? DocumentsContract.getDocumentId(dirUri)
                    : DocumentsContract.getTreeDocumentId(dirUri);
            Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(dirUri, parentDocId);
            String[] projection = new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED
            };
            try (Cursor cursor = context.getContentResolver().query(childrenUri, projection, null, null, null)) {
                if (cursor == null) return out;
                int iId = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID);
                int iName = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
                int iMime = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE);
                int iSize = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE);
                int iMod = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED);
                while (cursor.moveToNext()) {
                    String docId = iId >= 0 ? cursor.getString(iId) : null;
                    String name = iName >= 0 ? cursor.getString(iName) : null;
                    if (docId == null || name == null || name.isEmpty() || name.startsWith(".")) continue;
                    String mime = iMime >= 0 ? cursor.getString(iMime) : null;
                    boolean isDir = DocumentsContract.Document.MIME_TYPE_DIR.equals(mime);
                    long size = (iSize >= 0 && !cursor.isNull(iSize)) ? cursor.getLong(iSize) : 0L;
                    long mod = (iMod >= 0 && !cursor.isNull(iMod)) ? cursor.getLong(iMod) : 0L;
                    Uri childUri = DocumentsContract.buildDocumentUriUsingTree(dirUri, docId);
                    out.add(new SafItem(name, childUri, isDir ? 0L : size, mod, isDir, mime));
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private Uri toDocumentUri(Uri treeOrDocUri) {
        if (DocumentsContract.isDocumentUri(context, treeOrDocUri)) return treeOrDocUri;
        return DocumentsContract.buildDocumentUriUsingTree(treeOrDocUri, DocumentsContract.getTreeDocumentId(treeOrDocUri));
    }

    public ResolvedEntry resolvePath(String rawVirtualPath) {
        if (rawVirtualPath == null) return null;
        String norm = trimSlashes(rawVirtualPath.replace('\\', '/'));
        List<PrefsStore.SharedFolderEntry> roots = PrefsStore.getSharedFolders(context);
        if (roots.isEmpty() || norm.isEmpty()) return null;

        String[] rawParts = norm.split("/");
        List<String> parts = new ArrayList<>();
        for (String p : rawParts) {
            if (p.isEmpty()) continue;
            if (".".equals(p) || "..".equals(p)) return null;
            parts.add(p);
        }
        if (parts.isEmpty()) return null;

        PrefsStore.SharedFolderEntry matchedRoot = null;
        for (PrefsStore.SharedFolderEntry r : roots) {
            if (r.name.equals(parts.get(0))) {
                matchedRoot = r;
                break;
            }
        }

        PrefsStore.SharedFolderEntry rootEntry;
        List<String> relParts;
        if (matchedRoot != null) {
            rootEntry = matchedRoot;
            relParts = parts.subList(1, parts.size());
        } else if (roots.size() == 1) {
            rootEntry = roots.get(0);
            relParts = parts;
        } else {
            return null;
        }

        if (relParts.isEmpty()) {
            SafItem rootItem = new SafItem(rootEntry.name, rootEntry.uri, 0L, 0L, true, DocumentsContract.Document.MIME_TYPE_DIR);
            return new ResolvedEntry(rootEntry.name, rootEntry.uri, rootEntry.uri, rootItem, rootEntry.name);
        }

        Uri currentDir = rootEntry.uri;
        StringBuilder vpath = new StringBuilder(rootEntry.name);
        for (int i = 0; i < relParts.size(); i++) {
            String seg = relParts.get(i);
            SafItem found = findChild(currentDir, seg);
            if (found == null) return null;
            vpath.append('/').append(seg);
            if (i == relParts.size() - 1) {
                return new ResolvedEntry(rootEntry.name, rootEntry.uri, currentDir, found, vpath.toString());
            }
            if (!found.isDirectory) return null;
            currentDir = found.uri;
        }
        return null;
    }

    public JSONObject listEntriesJson(String virtualPath, String query) {
        List<PrefsStore.SharedFolderEntry> roots = PrefsStore.getSharedFolders(context);
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (!q.isEmpty()) {
            List<JSONObject> hits = new ArrayList<>();
            for (PrefsStore.SharedFolderEntry r : roots) {
                walkSearch(r.name, r.uri, "", q, hits);
            }
            Collections.sort(hits, new Comparator<JSONObject>() {
                @Override
                public int compare(JSONObject a, JSONObject b) {
                    return a.optString("name").compareToIgnoreCase(b.optString("name"));
                }
            });
            JSONArray arr = new JSONArray();
            for (JSONObject o : hits) arr.put(o);
            JSONObject out = new JSONObject();
            try {
                out.put("path", "").put("query", query).put("entries", arr);
            } catch (JSONException ignored) {
            }
            return out;
        }

        String targetPath = trimSlashes(virtualPath == null ? "" : virtualPath);
        if (targetPath.isEmpty()) {
            if (roots.size() == 1) {
                targetPath = roots.get(0).name;
            } else {
                JSONArray arr = new JSONArray();
                for (PrefsStore.SharedFolderEntry r : roots) {
                    arr.put(entryJson(r.name, r.name, 0L, 0L, "folder", "inode/directory"));
                }
                JSONObject out = new JSONObject();
                try {
                    out.put("path", "").put("entries", arr);
                } catch (JSONException ignored) {
                }
                return out;
            }
        }

        ResolvedEntry res = resolvePath(targetPath);
        if (res == null || !res.item.isDirectory) return null;

        List<SafItem> children = listChildren(res.item.uri, false);
        List<SafItem> folders = new ArrayList<>();
        List<SafItem> files = new ArrayList<>();
        for (SafItem c : children) {
            if (c.isDirectory) folders.add(c);
            else files.add(c);
        }
        Comparator<SafItem> byName = new Comparator<SafItem>() {
            @Override
            public int compare(SafItem a, SafItem b) {
                return a.name.compareToIgnoreCase(b.name);
            }
        };
        Collections.sort(folders, byName);
        Collections.sort(files, byName);

        JSONArray arr = new JSONArray();
        for (SafItem c : folders) {
            arr.put(entryJson(c.name, res.virtualPath + "/" + c.name, 0L, c.mtimeMs, "folder", "inode/directory"));
        }
        for (SafItem c : files) {
            String[] km = SecurityUtils.classifyFileKind(c.name, false, c.mimeType);
            arr.put(entryJson(c.name, res.virtualPath + "/" + c.name, c.size, c.mtimeMs, km[0], km[1]));
        }
        JSONObject out = new JSONObject();
        try {
            out.put("path", res.virtualPath).put("entries", arr);
        } catch (JSONException ignored) {
        }
        return out;
    }

    private void walkSearch(String rootName, Uri dirUri, String prefix, String q, List<JSONObject> hits) {
        if (hits.size() >= 300) return;
        for (SafItem child : listChildren(dirUri, false)) {
            if (hits.size() >= 300) return;
            String vpath = rootName + "/" + prefix + child.name;
            if (child.isDirectory) {
                walkSearch(rootName, child.uri, prefix + child.name + "/", q, hits);
            } else if (child.name.toLowerCase(Locale.ROOT).contains(q)) {
                String[] km = SecurityUtils.classifyFileKind(child.name, false, child.mimeType);
                hits.add(entryJson(child.name, vpath, child.size, child.mtimeMs, km[0], km[1]));
            }
        }
    }

    public List<ZipItem> collectZipItems(List<String> paths, String folderPath) {
        List<ZipItem> out = new ArrayList<>();
        Set<Uri> seen = new HashSet<>();
        if (paths != null && !paths.isEmpty()) {
            int limit = Math.min(2000, paths.size());
            for (int i = 0; i < limit; i++) addZipRecursive(paths.get(i), seen, out);
        } else if (folderPath != null && !trimSlashes(folderPath).isEmpty()) {
            addZipRecursive(folderPath, seen, out);
        } else {
            for (PrefsStore.SharedFolderEntry r : PrefsStore.getSharedFolders(context)) {
                addZipRecursive(r.name, seen, out);
            }
        }
        return out;
    }

    private void addZipRecursive(String vpath, Set<Uri> seen, List<ZipItem> out) {
        ResolvedEntry res = resolvePath(vpath);
        if (res == null) return;
        if (!res.item.isDirectory) {
            if (seen.add(res.item.uri)) out.add(new ZipItem(res.virtualPath, res.item.uri));
            return;
        }
        walkZipDir(res.item.uri, res.virtualPath, seen, out);
    }

    private void walkZipDir(Uri dirUri, String prefix, Set<Uri> seen, List<ZipItem> out) {
        for (SafItem child : listChildren(dirUri, false)) {
            String vp = prefix + "/" + child.name;
            if (child.isDirectory) walkZipDir(child.uri, vp, seen, out);
            else if (seen.add(child.uri)) out.add(new ZipItem(vp, child.uri));
        }
    }

    public UploadResult uploadStream(String folderVirtualPath, String rawRelativeName, InputStream in,
                                     long expectedBytes, boolean overwrite) {
        if (isReadOnly()) return new UploadResult(null, "Shared drive is read-only.");
        List<PrefsStore.SharedFolderEntry> roots = PrefsStore.getSharedFolders(context);
        if (roots.isEmpty()) return new UploadResult(null, "No shared folder is configured.");

        String folderPath = trimSlashes(folderVirtualPath == null ? "" : folderVirtualPath);
        if (folderPath.isEmpty()) folderPath = roots.get(0).name;
        ResolvedEntry resolvedFolder = resolvePath(folderPath);
        if (resolvedFolder == null || !resolvedFolder.item.isDirectory) {
            return new UploadResult(null, "Shared folder not found.");
        }

        String[] rawParts = (rawRelativeName == null ? "upload" : rawRelativeName).replace('\\', '/').split("/");
        List<String> parts = new ArrayList<>();
        for (String p : rawParts) {
            if (p.isEmpty()) continue;
            if (".".equals(p) || "..".equals(p)) return new UploadResult(null, "Invalid filename.");
            parts.add(p);
        }
        if (parts.isEmpty()) return new UploadResult(null, "Invalid filename.");

        ContentResolver resolver = context.getContentResolver();
        Uri currentDirUri = resolvedFolder.item.uri;

        for (int i = 0; i < parts.size() - 1; i++) {
            String cleanDir = SecurityUtils.sanitizeFilename(parts.get(i));
            SafItem existing = findChild(currentDirUri, cleanDir);
            if (existing != null && existing.isDirectory) {
                currentDirUri = existing.uri;
            } else {
                try {
                    Uri createdDir = DocumentsContract.createDocument(
                            resolver, toDocumentUri(currentDirUri), DocumentsContract.Document.MIME_TYPE_DIR, cleanDir);
                    if (createdDir == null) return new UploadResult(null, "Cannot create subfolder.");
                    currentDirUri = createdDir;
                } catch (Exception e) {
                    return new UploadResult(null, "Cannot create subfolder.");
                }
            }
        }

        String cleanLeaf = SecurityUtils.sanitizeFilename(parts.get(parts.size() - 1));
        List<SafItem> siblings = listChildren(currentDirUri, true);
        Set<String> taken = new HashSet<>();
        for (SafItem s : siblings) taken.add(s.name);

        if (overwrite && taken.contains(cleanLeaf)) {
            for (SafItem s : siblings) {
                if (s.name.equals(cleanLeaf)) {
                    try { DocumentsContract.deleteDocument(resolver, s.uri); } catch (Exception ignored) {}
                    break;
                }
            }
            taken.remove(cleanLeaf);
        }

        String finalName = overwrite ? cleanLeaf : pickUniqueName(cleanLeaf, taken);
        Uri createdFile;
        try {
            createdFile = DocumentsContract.createDocument(
                    resolver, toDocumentUri(currentDirUri), "application/octet-stream", finalName);
        } catch (Exception e) {
            return new UploadResult(null, "Failed to create file in shared folder.");
        }
        if (createdFile == null) return new UploadResult(null, "Failed to create file in shared folder.");

        try (OutputStream rawOut = resolver.openOutputStream(createdFile)) {
            if (rawOut == null) throw new IllegalStateException("Cannot open output stream");
            BufferedOutputStream out = new BufferedOutputStream(rawOut, 256 * 1024);
            byte[] buf = new byte[256 * 1024];
            if (expectedBytes >= 0L) {
                long remaining = expectedBytes;
                while (remaining > 0L) {
                    int n = in.read(buf, 0, (int) Math.min(buf.length, remaining));
                    if (n <= 0) throw new IllegalStateException("Incomplete upload");
                    out.write(buf, 0, n);
                    remaining -= n;
                }
            } else {
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            out.flush();
            invalidateCache();
            return new UploadResult(finalName, null);
        } catch (Exception e) {
            try { DocumentsContract.deleteDocument(resolver, createdFile); } catch (Exception ignored) {}
            return new UploadResult(null, e.getMessage() != null ? e.getMessage() : "Upload interrupted.");
        }
    }

    public UploadResult savePastedText(String folderVirtualPath, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        return uploadStream(folderVirtualPath, "paste.txt", new ByteArrayInputStream(bytes), bytes.length, false);
    }

    public DeleteResult deletePaths(List<String> paths) {
        List<String> errors = new ArrayList<>();
        if (isReadOnly()) {
            errors.add("Shared drive is read-only.");
            return new DeleteResult(0, errors);
        }
        Set<String> rootNames = new HashSet<>();
        for (PrefsStore.SharedFolderEntry r : PrefsStore.getSharedFolders(context)) rootNames.add(r.name);
        ContentResolver resolver = context.getContentResolver();
        int deleted = 0;
        for (String raw : paths) {
            ResolvedEntry res = resolvePath(raw);
            if (res == null) {
                errors.add("Not found: " + raw);
                continue;
            }
            if (rootNames.contains(res.virtualPath)) {
                errors.add("Cannot delete a shared root folder.");
                continue;
            }
            try {
                if (DocumentsContract.deleteDocument(resolver, res.item.uri)) deleted++;
                else errors.add("Failed to delete " + res.item.name);
            } catch (Exception e) {
                errors.add("Failed to delete " + res.item.name);
            }
        }
        if (deleted > 0) invalidateCache();
        return new DeleteResult(deleted, errors);
    }

    private static String pickUniqueName(String cleanName, Set<String> taken) {
        if (!taken.contains(cleanName)) return cleanName;
        int dot = cleanName.lastIndexOf('.');
        String stem = dot > 0 ? cleanName.substring(0, dot) : cleanName;
        String ext = dot > 0 ? cleanName.substring(dot) : "";
        for (int i = 1; i <= 9999; i++) {
            String candidate = stem + " (" + i + ")" + ext;
            if (!taken.contains(candidate)) return candidate;
        }
        return stem + "_" + System.currentTimeMillis() + ext;
    }

    private static JSONObject entryJson(String name, String path, long size, long mtime, String kind, String mime) {
        JSONObject obj = new JSONObject();
        try {
            obj.put("name", name).put("path", path).put("size", size)
                    .put("mtime", mtime).put("kind", kind).put("mime", mime);
        } catch (JSONException ignored) {
        }
        return obj;
    }

    private static String trimSlashes(String s) {
        int start = 0, end = s.length();
        while (start < end && s.charAt(start) == '/') start++;
        while (end > start && s.charAt(end - 1) == '/') end--;
        return s.substring(start, end);
    }
}
