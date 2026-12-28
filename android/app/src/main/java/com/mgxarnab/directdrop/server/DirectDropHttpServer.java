package com.mgxarnab.directdrop.server;

import android.content.Context;
import com.mgxarnab.directdrop.util.E2eCrypto;
import com.mgxarnab.directdrop.util.PrefsStore;
import com.mgxarnab.directdrop.util.SecurityUtils;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class DirectDropHttpServer {
    public interface IpProvider {
        String getLanIp();
    }

    private static final int MAX_JSON_BYTES = 64 * 1024;
    private static final long MAX_FILE_BYTES = 64L * 1024L * 1024L * 1024L;
    private static final int SOCKET_BUF_BYTES = 512 * 1024;
    private static final int STREAM_BUF_BYTES = 256 * 1024;

    private final Context appContext;
    private final SafDriveManager drive;
    private final ClientAccessManager access;
    private final DirectTransferManager directTransfers;
    private final IpProvider ipProvider;
    private final int port;
    private final Runnable onFoldersChanged;
    private final String selfDeviceId;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private ServerSocket serverSocket;
    private ExecutorService pool;
    private Thread acceptThread;

    public DirectDropHttpServer(Context appContext, SafDriveManager drive,
                                ClientAccessManager access, DirectTransferManager directTransfers,
                                IpProvider ipProvider, int port, Runnable onFoldersChanged) {
        this.appContext = appContext.getApplicationContext();
        this.drive = drive;
        this.access = access;
        this.directTransfers = directTransfers;
        this.ipProvider = ipProvider;
        this.port = port;
        this.onFoldersChanged = onFoldersChanged;
        this.selfDeviceId = PrefsStore.getDeviceId(this.appContext);
    }

    public void start() throws IOException {
        if (!running.compareAndSet(false, true)) return;
        serverSocket = new ServerSocket();
        serverSocket.setReuseAddress(true);
        try { serverSocket.setReceiveBufferSize(SOCKET_BUF_BYTES); } catch (IOException ignored) {}
        serverSocket.bind(new InetSocketAddress("0.0.0.0", port), 64);
        pool = Executors.newCachedThreadPool();
        acceptThread = new Thread(this::acceptLoop, "dd-http-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public void stop() {
        running.set(false);
        try { if (serverSocket != null) serverSocket.close(); } catch (IOException ignored) {}
        serverSocket = null;
        if (acceptThread != null) acceptThread.interrupt();
        acceptThread = null;
        if (pool != null) pool.shutdownNow();
        pool = null;
    }

    private void acceptLoop() {
        while (running.get()) {
            try {
                final Socket sock = serverSocket.accept();
                sock.setTcpNoDelay(true);
                try { sock.setReceiveBufferSize(SOCKET_BUF_BYTES); } catch (IOException ignored) {}
                try { sock.setSendBufferSize(SOCKET_BUF_BYTES); } catch (IOException ignored) {}
                sock.setSoTimeout(30_000);
                ExecutorService ex = pool;
                if (ex != null && !ex.isShutdown()) ex.execute(() -> handleSocket(sock));
                else try { sock.close(); } catch (IOException ignored) {}
            } catch (IOException e) {
                if (!running.get()) break;
            }
        }
    }

    private void handleSocket(Socket sock) {
        String remoteIp = sock.getInetAddress() != null ? SecurityUtils.normalizeIp(sock.getInetAddress().getHostAddress()) : "";
        try (Socket s = sock;
             BufferedInputStream in = new BufferedInputStream(s.getInputStream(), STREAM_BUF_BYTES);
             BufferedOutputStream out = new BufferedOutputStream(s.getOutputStream(), STREAM_BUF_BYTES)) {

            String reqLine = readLine(in);
            if (reqLine == null || reqLine.isEmpty()) return;
            String[] parts = reqLine.split(" ");
            if (parts.length < 2) {
                sendJson(out, 400, errJson("bad-request", "Malformed request"));
                return;
            }
            String method = parts[0].toUpperCase(Locale.ROOT);
            String rawTarget = parts[1];

            Map<String, String> headers = new HashMap<>();
            String line;
            int headerCount = 0;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                if (++headerCount > 100) {
                    sendJson(out, 431, errJson("headers-too-large", "Too many headers"));
                    return;
                }
                int colon = line.indexOf(':');
                if (colon > 0) {
                    headers.put(line.substring(0, colon).trim().toLowerCase(Locale.ROOT), line.substring(colon + 1).trim());
                }
            }

            String expect = headers.get("expect");
            if (expect != null && expect.toLowerCase(Locale.ROOT).contains("100-continue")) {
                out.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                out.flush();
            }

            String path = rawTarget;
            String queryStr = "";
            int qIdx = rawTarget.indexOf('?');
            if (qIdx >= 0) {
                path = rawTarget.substring(0, qIdx);
                queryStr = rawTarget.substring(qIdx + 1);
            }
            Map<String, String> qs = parseQuery(queryStr);

            if (!access.allowRate("g:" + remoteIp, 240)) {
                sendJson(out, 429, errJson("rate-limited", "Rate limit exceeded"));
                return;
            }

            // One-tap transfer routes (/api/v1/*) handle explicit user approval directly per batch,
            // so only block explicitly blocked IPs — never trigger a second separate "New device" popup!
            boolean isV1Route = path.startsWith("/api/v1/");
            ClientAccessManager.CheckResult accessRes = access.checkAndTouch(remoteIp, headers.get("user-agent"));
            if (!accessRes.allowed) {
                if (isV1Route && "pending".equals(accessRes.state)) {
                    // Allow /api/v1/offer through so receiver gets ONE single prompt (Accept/Decline files)
                } else {
                    String msg = "pending".equals(accessRes.state)
                            ? "Waiting for folder approval on this device."
                            : "Access blocked by host.";
                    sendJson(out, 403, errJson("ip-" + accessRes.state, msg));
                    return;
                }
            }

            if ("OPTIONS".equals(method)) {
                Map<String, String> h = new LinkedHashMap<>();
                h.put("Content-Length", "0");
                writeStatusAndHeaders(out, 204, "No Content", h);
                out.flush();
                return;
            }
            if ("GET".equals(method) || "HEAD".equals(method)) handleGet(s, out, path, qs, headers, remoteIp, "HEAD".equals(method));
            else if ("POST".equals(method)) handlePost(s, in, out, path, qs, headers, remoteIp);
            else if ("PUT".equals(method)) handlePut(in, out, path, headers);
            else if ("DELETE".equals(method)) handleDelete(out, path, headers);
            else sendJson(out, 405, errJson("method-not-allowed", "Method not allowed"));
        } catch (Exception ignored) {
        }
    }

    private void handleGet(Socket sock, OutputStream out, String path, Map<String, String> qs,
                           Map<String, String> headers, String remoteIp, boolean headOnly) throws IOException {
        // Native device info endpoint (no web UI!)
        if ("/".equals(path) || "/api/v1/info".equals(path)) {
            String ua = headers.get("user-agent");
            if ("/".equals(path) && ua != null && ua.toLowerCase(Locale.ROOT).contains("curl") && drive.hasRoots()) {
                if (!requireDriveAuth(out, headers)) return;
                JSONObject listing = drive.listEntriesJson("", "");
                JSONArray entries = listing != null ? listing.optJSONArray("entries") : null;
                StringBuilder sb = new StringBuilder();
                if (entries != null) {
                    for (int i = 0; i < entries.length(); i++) {
                        JSONObject e = entries.optJSONObject(i);
                        if (e == null) continue;
                        sb.append(e.optString("path"));
                        if ("folder".equals(e.optString("kind"))) sb.append('/');
                        sb.append('\n');
                    }
                }
                sendText(out, 200, sb.toString());
                return;
            }
            JSONObject info = new JSONObject();
            try {
                info.put("app", "DirectDrop")
                        .put("platform", "android")
                        .put("os", "Android")
                        .put("protocol", E2eCrypto.PROTOCOL_ID)
                        .put("deviceId", selfDeviceId)
                        .put("deviceName", PrefsStore.getDeviceAlias(appContext))
                        .put("port", port)
                        .put("driveEnabled", drive.hasRoots());
            } catch (JSONException ignored) {}
            sendJson(out, 200, info);
            return;
        }

        if ("/api/v1/offer".equals(path)) {
            String tid = getParam(qs, "id");
            sock.setSoTimeout(0);
            sendJson(out, 200, directTransfers.awaitOfferStatus(tid, 20_000L));
            return;
        }

        // --- Shared Folders API ---
        if ("/api/drive/roots".equals(path)) {
            if (!requireDriveAuth(out, headers)) return;
            sendJson(out, 200, drive.listRootsJson(SecurityUtils.isLoopbackIp(remoteIp), access.isIpApproveEnabled()));
            return;
        }
        if ("/api/drive/files".equals(path)) {
            if (!requireDriveAuth(out, headers)) return;
            JSONObject listing = drive.listEntriesJson(getParam(qs, "path"), getParam(qs, "q"));
            if (listing == null) { sendJson(out, 404, errJson("not-found", "Folder not found")); return; }
            byte[] raw = listing.toString().getBytes(StandardCharsets.UTF_8);
            String ae = headers.get("accept-encoding");
            boolean useGz = ae != null && ae.toLowerCase(Locale.ROOT).contains("gzip") && raw.length > 512;
            byte[] body = useGz ? gzipBytes(raw) : raw;
            Map<String, String> h = new LinkedHashMap<>();
            h.put("Content-Type", "application/json; charset=utf-8");
            h.put("Cache-Control", "no-cache");
            if (useGz) h.put("Content-Encoding", "gzip");
            h.put("Content-Length", String.valueOf(body.length));
            writeStatusAndHeaders(out, 200, "OK", h);
            out.write(body);
            out.flush();
            return;
        }
        if ("/api/drive/download".equals(path)) {
            if (!requireDriveAuth(out, headers)) return;
            SafDriveManager.ResolvedEntry res = drive.resolvePath(getParam(qs, "path"));
            if (res == null || res.item.isDirectory) { sendJson(out, 404, errJson("not-found", "File not found")); return; }
            serveSafFile(sock, out, res.item, headers, false, headOnly);
            return;
        }
        if ("/api/drive/stream".equals(path)) {
            if (!requireDriveAuth(out, headers)) return;
            SafDriveManager.ResolvedEntry res = drive.resolvePath(getParam(qs, "path"));
            if (res == null || res.item.isDirectory) { sendJson(out, 404, errJson("not-found", "Media not found")); return; }
            serveSafFile(sock, out, res.item, headers, true, headOnly);
            return;
        }
        if ("/api/drive/zip".equals(path)) {
            if (!requireDriveAuth(out, headers)) return;
            serveSafZip(sock, out, drive.collectZipItems(null, getParam(qs, "path")));
            return;
        }

        // Direct CLI curl file download
        if (!path.startsWith("/api/") && drive.hasRoots()) {
            if (!requireDriveAuth(out, headers)) return;
            String decoded = urlDecode(path.startsWith("/") ? path.substring(1) : path);
            SafDriveManager.ResolvedEntry res = drive.resolvePath(decoded);
            if (res != null && !res.item.isDirectory) {
                serveSafFile(sock, out, res.item, headers, false, headOnly);
                return;
            }
        }
        sendJson(out, 404, errJson("not-found", "Not found"));
    }

    private void handlePost(Socket sock, InputStream in, OutputStream out, String path, Map<String, String> qs,
                            Map<String, String> headers, String remoteIp) throws IOException {
        // --- Shared Encrypted One-Tap Protocol (dd-e2e-v1) ---
        if ("/api/v1/offer".equals(path)) {
            JSONObject body = readJsonBody(in, headers);
            if (body == null) { sendJson(out, 400, errJson("bad-request", "Invalid JSON")); return; }

            // Strict self-connection rejection in handshake!
            String senderDevId = body.optString("senderDeviceId", "");
            int senderPort = body.optInt("senderPort", 0);
            Set<String> localIps = NetworkMonitor.getAllLocalIpv4s();
            if ((!senderDevId.isEmpty() && SecurityUtils.constantTimeEquals(selfDeviceId, senderDevId))
                    || (localIps.contains(remoteIp) && (senderPort == 0 || senderPort == port))) {
                sendJson(out, 403, errJson("self-connection", "Cannot send files to your own device."));
                return;
            }

            // Receive PIN verification (optional user setting)
            if (PrefsStore.hasReceivePin(appContext)) {
                String providedPin = body.optString("pin", "");
                if (!PrefsStore.verifyReceivePin(appContext, providedPin)) {
                    sendJson(out, 401, errJson("pin-required", "Receiver requires a PIN."));
                    return;
                }
            }

            String senderPubKey = body.optString("senderPubKey", "");
            if (senderPubKey.isEmpty()) {
                sendJson(out, 400, errJson("encryption-required", "Encrypted handshake required (dd-e2e-v1)."));
                return;
            }

            boolean isTextOffer = "text".equals(body.optString("kind", "files"));
            JSONArray filesArr = body.optJSONArray("files");
            List<DirectTransferManager.FileSpec> files = new ArrayList<>();
            if (filesArr != null) {
                int limit = Math.min(200, filesArr.length());
                for (int i = 0; i < limit; i++) {
                    JSONObject fo = filesArr.optJSONObject(i);
                    if (fo == null) continue;
                    String preview = fo.has("preview") ? fo.optString("preview", null) : null;
                    files.add(new DirectTransferManager.FileSpec(
                            SecurityUtils.sanitizeFilename(fo.optString("name", "file")),
                            Math.max(0L, fo.optLong("size", 0L)),
                            fo.optString("mime", "application/octet-stream"),
                            null, null, preview
                    ));
                }
            }
            if (files.isEmpty()) {
                sendJson(out, 400, errJson("empty-offer", "No files specified"));
                return;
            }

            DirectTransferManager.TransferItem item = directTransfers.createIncomingBatchOffer(
                    body.optString("senderName", remoteIp), senderDevId, remoteIp, senderPubKey, files, isTextOffer
            );
            JSONObject resp = new JSONObject();
            try { resp.put("ok", true).put("id", item.id).put("protocol", E2eCrypto.PROTOCOL_ID); }
            catch (JSONException ignored) {}
            sendJson(out, 200, resp);
            return;
        }

        if ("/api/v1/upload".equals(path)) {
            String tid = getParam(qs, "id");
            String token = getParam(qs, "token");
            int idx = (int) parseLong(getParam(qs, "index"), 0L);
            sock.setSoTimeout(0);
            boolean ok = directTransfers.receiveEncryptedFile(tid, idx, token, bodyStream(in, headers));
            if (!ok) sendJson(out, 403, errJson("upload-rejected", "Transfer rejected or canceled"));
            else sendJson(out, 200, okJson());
            return;
        }

        if ("/api/v1/cancel".equals(path)) {
            String tid = getParam(qs, "id");
            if (!tid.isEmpty()) directTransfers.cancelTransfer(tid, false);
            sendJson(out, 200, okJson());
            return;
        }

        // --- Shared Folders POST API ---
        if ("/api/drive/upload".equals(path)) {
            if (!requireDriveAuth(out, headers)) return;
            boolean chunked = isChunked(headers);
            long contentLen = chunked ? -1L : parseLong(headers.get("content-length"), -1L);
            if ((!chunked && contentLen < 0L) || contentLen > MAX_FILE_BYTES) {
                sendJson(out, 413, errJson("payload-too-large", "Invalid Content-Length"));
                return;
            }
            sock.setSoTimeout(0);
            String folderPath = getParam(qs, "path");
            String name = getParam(qs, "name");
            if (name.isEmpty()) name = "upload";
            SafDriveManager.UploadResult r = drive.uploadStream(folderPath, name, bodyStream(in, headers), contentLen, false);
            if (r.savedName == null) sendJson(out, 400, errJson("upload-failed", r.error != null ? r.error : "Upload failed"));
            else {
                JSONObject obj = new JSONObject();
                try { obj.put("ok", true).put("name", r.savedName); } catch (JSONException ignored) {}
                sendJson(out, 200, obj);
            }
            return;
        }
        if ("/api/drive/paste".equals(path)) {
            if (!requireDriveAuth(out, headers)) return;
            JSONObject body = readJsonBody(in, headers);
            if (body == null) { sendJson(out, 400, errJson("bad-request", "Invalid JSON")); return; }
            String text = body.optString("text", "");
            if (text.isEmpty()) { sendJson(out, 400, errJson("bad-request", "Text is empty")); return; }
            SafDriveManager.UploadResult r = drive.savePastedText(body.optString("path", ""), text);
            if (r.savedName == null) sendJson(out, 400, errJson("paste-failed", r.error != null ? r.error : "Could not save text"));
            else {
                JSONObject obj = new JSONObject();
                try { obj.put("ok", true).put("name", r.savedName); } catch (JSONException ignored) {}
                sendJson(out, 200, obj);
            }
            return;
        }
        if ("/api/drive/delete".equals(path)) {
            if (!requireDriveAuth(out, headers)) return;
            JSONObject body = readJsonBody(in, headers);
            JSONArray arr = body != null ? body.optJSONArray("paths") : null;
            if (arr == null || arr.length() == 0) { sendJson(out, 400, errJson("bad-request", "No paths provided")); return; }
            List<String> paths = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) { String p = arr.optString(i, ""); if (!p.isEmpty()) paths.add(p); }
            SafDriveManager.DeleteResult r = drive.deletePaths(paths);
            if (r.deleted == 0 && !r.errors.isEmpty()) {
                JSONObject obj = new JSONObject();
                try { obj.put("error", r.errors.get(0)).put("deleted", 0); } catch (JSONException ignored) {}
                sendJson(out, 400, obj);
            } else {
                JSONObject obj = new JSONObject();
                try { obj.put("ok", true).put("deleted", r.deleted); } catch (JSONException ignored) {}
                sendJson(out, 200, obj);
            }
            return;
        }
        if ("/api/drive/zip".equals(path)) {
            if (!requireDriveAuth(out, headers)) return;
            JSONObject body = readJsonBody(in, headers);
            if (body == null) { sendJson(out, 400, errJson("bad-request", "Invalid JSON")); return; }
            JSONArray arr = body.optJSONArray("paths");
            List<String> paths = null;
            if (arr != null && arr.length() > 0) {
                paths = new ArrayList<>();
                for (int i = 0; i < arr.length(); i++) { String p = arr.optString(i, ""); if (!p.isEmpty()) paths.add(p); }
            }
            serveSafZip(sock, out, drive.collectZipItems(paths, body.optString("path", "")));
            return;
        }
        sendJson(out, 404, errJson("not-found", "Not found"));
    }

    private void handlePut(InputStream in, OutputStream out, String path, Map<String, String> headers) throws IOException {
        if (!requireDriveAuth(out, headers)) return;
        String rawRel = urlDecode(path.startsWith("/") ? path.substring(1) : path);
        if (rawRel.isEmpty() || rawRel.startsWith("api/")) { sendJson(out, 400, errJson("bad-request", "Invalid upload path")); return; }
        boolean chunked = isChunked(headers);
        long contentLen = chunked ? -1L : parseLong(headers.get("content-length"), -1L);
        if ((!chunked && contentLen < 0L) || contentLen > MAX_FILE_BYTES) { sendJson(out, 413, errJson("payload-too-large", "Invalid Content-Length")); return; }
        Set<String> rootNames = new HashSet<>();
        for (PrefsStore.SharedFolderEntry r : PrefsStore.getSharedFolders(appContext)) rootNames.add(r.name);
        String[] segs = rawRel.replace('\\', '/').split("/");
        List<String> parts = new ArrayList<>();
        for (String s : segs) if (!s.isEmpty()) parts.add(s);
        if (parts.isEmpty()) { sendJson(out, 400, errJson("bad-request", "Missing filename")); return; }
        String folderVp = "";
        String relFile = rawRel;
        if (parts.size() > 1 && rootNames.contains(parts.get(0))) {
            folderVp = parts.get(0);
            StringBuilder sb = new StringBuilder();
            for (int i = 1; i < parts.size(); i++) { if (i > 1) sb.append('/'); sb.append(parts.get(i)); }
            relFile = sb.toString();
        }
        SafDriveManager.UploadResult r = drive.uploadStream(folderVp, relFile, bodyStream(in, headers), contentLen, true);
        if (r.savedName == null) sendJson(out, 400, errJson("upload-failed", r.error != null ? r.error : "Upload failed"));
        else sendText(out, 201, "Uploaded " + r.savedName + "\n");
    }

    private void handleDelete(OutputStream out, String path, Map<String, String> headers) throws IOException {
        if (!requireDriveAuth(out, headers)) return;
        String rawRel = urlDecode(path.startsWith("/") ? path.substring(1) : path);
        if (rawRel.isEmpty() || rawRel.startsWith("api/")) { sendJson(out, 400, errJson("bad-request", "Invalid delete path")); return; }
        List<String> list = new ArrayList<>();
        list.add(rawRel);
        SafDriveManager.DeleteResult r = drive.deletePaths(list);
        if (r.deleted > 0) sendText(out, 200, "Deleted " + rawRel + "\n");
        else sendJson(out, 404, errJson("not-found", r.errors.isEmpty() ? "Delete failed" : r.errors.get(0)));
    }

    private void serveSafFile(Socket sock, OutputStream out, SafDriveManager.SafItem item,
                              Map<String, String> headers, boolean inline, boolean headOnly) throws IOException {
        long total = item.size;
        String ext = SecurityUtils.getExtension(item.name);
        boolean forceAttachment = !inline || SecurityUtils.ACTIVE_CONTENT_EXTS.contains(ext);
        String[] km = SecurityUtils.classifyFileKind(item.name, false, item.mimeType);
        String mime = (forceAttachment && SecurityUtils.ACTIVE_CONTENT_EXTS.contains(ext)) ? "application/octet-stream" : km[1];

        String rangeHdr = headers.get("range");
        long start = 0L;
        long end = total > 0L ? (total - 1L) : 0L;
        boolean partial = false;
        if (rangeHdr != null && rangeHdr.startsWith("bytes=") && total > 0L) {
            String spec = rangeHdr.substring(6);
            int comma = spec.indexOf(',');
            if (comma >= 0) spec = spec.substring(0, comma);
            spec = spec.trim();
            int dash = spec.indexOf('-');
            boolean okRange = false;
            if (dash >= 0) {
                String pStart = spec.substring(0, dash).trim();
                String pEnd = spec.substring(dash + 1).trim();
                try {
                    if (pStart.isEmpty()) {
                        long suffix = Long.parseLong(pEnd);
                        if (suffix > 0L) { start = Math.max(0L, total - suffix); okRange = true; }
                    } else {
                        start = Long.parseLong(pStart);
                        if (!pEnd.isEmpty()) end = Long.parseLong(pEnd);
                        okRange = (start >= 0L && start < total && end >= start);
                    }
                } catch (NumberFormatException ignored) {}
            }
            if (!okRange) {
                Map<String, String> h = new LinkedHashMap<>();
                h.put("Content-Range", "bytes */" + total);
                h.put("Content-Length", "0");
                writeStatusAndHeaders(out, 416, "Range Not Satisfiable", h);
                out.flush();
                return;
            }
            end = Math.min(end, total - 1L);
            partial = true;
        }

        InputStream fileIn;
        try { fileIn = appContext.getContentResolver().openInputStream(item.uri); }
        catch (Exception e) { fileIn = null; }
        if (fileIn == null) { sendJson(out, 500, errJson("io-error", "Cannot open file")); return; }

        sock.setSoTimeout(0);
        long respLen = total == 0L ? 0L : (total > 0L ? (end - start + 1L) : -1L);
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Content-Type", mime);
        h.put("Accept-Ranges", "bytes");
        if (respLen >= 0L) h.put("Content-Length", String.valueOf(respLen));
        h.put("Content-Disposition", contentDisposition(forceAttachment ? "attachment" : "inline", item.name));
        if (partial) h.put("Content-Range", "bytes " + start + "-" + end + "/" + total);
        h.put("Cache-Control", "no-store");
        writeStatusAndHeaders(out, partial ? 206 : 200, partial ? "Partial Content" : "OK", h);
        if (headOnly) {
            try { fileIn.close(); } catch (Exception ignored) {}
            out.flush();
            return;
        }

        try (InputStream is = fileIn) {
            if (respLen == 0L) { out.flush(); return; }
            long skipLeft = start;
            while (skipLeft > 0L) {
                long skipped = is.skip(skipLeft);
                if (skipped <= 0L) { if (is.read() == -1) break; skipLeft--; }
                else skipLeft -= skipped;
            }
            byte[] buf = new byte[256 * 1024];
            long remaining = respLen >= 0L ? respLen : Long.MAX_VALUE;
            while (remaining > 0L) {
                int n = is.read(buf, 0, (int) Math.min(buf.length, remaining));
                if (n <= 0) break;
                out.write(buf, 0, n);
                if (respLen >= 0L) remaining -= n;
            }
            out.flush();
        }
    }

    private void serveSafZip(Socket sock, OutputStream out, List<SafDriveManager.ZipItem> items) throws IOException {
        if (items.isEmpty()) { sendJson(out, 422, errJson("empty", "No files to zip")); return; }
        sock.setSoTimeout(0);
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Content-Type", "application/zip");
        h.put("Content-Disposition", contentDisposition("attachment", "directdrop_" + stamp + ".zip"));
        h.put("Transfer-Encoding", "chunked");
        h.put("Cache-Control", "no-store");
        writeStatusAndHeaders(out, 200, "OK", h);
        out.flush();

        ChunkedOutputStream chunked = new ChunkedOutputStream(out);
        try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(chunked, 256 * 1024))) {
            byte[] buf = new byte[256 * 1024];
            Set<String> used = new HashSet<>();
            for (SafDriveManager.ZipItem zi : items) {
                if (!used.add(zi.arcPath)) continue;
                String ext = SecurityUtils.getExtension(zi.arcPath);
                zos.setLevel(SecurityUtils.ALREADY_COMPRESSED_EXTS.contains(ext) ? Deflater.NO_COMPRESSION : Deflater.BEST_SPEED);
                try (InputStream is = appContext.getContentResolver().openInputStream(zi.uri)) {
                    if (is == null) continue;
                    zos.putNextEntry(new ZipEntry(zi.arcPath));
                    int n;
                    while ((n = is.read(buf)) > 0) zos.write(buf, 0, n);
                    zos.closeEntry();
                } catch (Exception ignored) {}
            }
            zos.finish();
        }
        chunked.finishChunked();
        out.flush();
    }

    private boolean requireDriveAuth(OutputStream out, Map<String, String> headers) throws IOException {
        if (drive.checkBasicAuth(headers.get("authorization"))) return true;
        Map<String, String> h = new LinkedHashMap<>();
        h.put("WWW-Authenticate", "Basic realm=\"DirectDrop Shared Drive\"");
        h.put("Content-Length", "0");
        writeStatusAndHeaders(out, 401, "Unauthorized", h);
        out.flush();
        return false;
    }

    private static void writeStatusAndHeaders(OutputStream out, int code, String reason, Map<String, String> extra) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n");
        sb.append("X-Content-Type-Options: nosniff\r\n");
        sb.append("X-Frame-Options: DENY\r\n");
        sb.append("Referrer-Policy: no-referrer\r\n");
        sb.append("Access-Control-Allow-Origin: *\r\n");
        sb.append("Access-Control-Allow-Methods: GET, POST, PUT, DELETE, OPTIONS, HEAD\r\n");
        sb.append("Access-Control-Allow-Headers: Content-Type, Authorization, Range\r\n");
        sb.append("Access-Control-Allow-Private-Network: true\r\n");
        for (Map.Entry<String, String> e : extra.entrySet()) {
            sb.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
        }
        sb.append("Connection: close\r\n\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.US_ASCII));
    }

    private static void sendJson(OutputStream out, int status, JSONObject obj) throws IOException {
        byte[] body = obj.toString().getBytes(StandardCharsets.UTF_8);
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Content-Type", "application/json; charset=utf-8");
        h.put("Cache-Control", "no-store");
        h.put("Content-Length", String.valueOf(body.length));
        writeStatusAndHeaders(out, status, statusReason(status), h);
        out.write(body);
        out.flush();
    }

    private static void sendText(OutputStream out, int status, String text) throws IOException {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Content-Type", "text/plain; charset=utf-8");
        h.put("Cache-Control", "no-store");
        h.put("Content-Length", String.valueOf(body.length));
        writeStatusAndHeaders(out, status, statusReason(status), h);
        out.write(body);
        out.flush();
    }

    private static JSONObject readJsonBody(InputStream in, Map<String, String> headers) {
        long len = parseLong(headers.get("content-length"), -1L);
        if (len <= 0L || len > MAX_JSON_BYTES) return null;
        try {
            byte[] buf = new byte[(int) len];
            int off = 0;
            while (off < buf.length) {
                int n = in.read(buf, off, buf.length - off);
                if (n <= 0) return null;
                off += n;
            }
            return new JSONObject(new String(buf, StandardCharsets.UTF_8));
        } catch (Exception e) { return null; }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(128);
        int prev = -1;
        while (true) {
            int b = in.read();
            if (b == -1) return bos.size() == 0 ? null : bos.toString("ISO-8859-1");
            if (b == '\n') {
                byte[] arr = bos.toByteArray();
                int len = (prev == '\r' && arr.length > 0) ? arr.length - 1 : arr.length;
                return new String(arr, 0, len, StandardCharsets.ISO_8859_1);
            }
            if (bos.size() > 8192) throw new IOException("Header line too long");
            bos.write(b);
            prev = b;
        }
    }

    private static Map<String, String> parseQuery(String q) {
        Map<String, String> map = new HashMap<>();
        if (q == null || q.isEmpty()) return map;
        for (String pair : q.split("&")) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            if (eq > 0) map.put(urlDecode(pair.substring(0, eq)), urlDecode(pair.substring(eq + 1)));
            else map.put(urlDecode(pair), "");
        }
        return map;
    }

    private static String getParam(Map<String, String> qs, String key) {
        String v = qs.get(key);
        return v == null ? "" : v;
    }

    private static String urlDecode(String s) {
        try { return URLDecoder.decode(s, "UTF-8"); } catch (Exception e) { return s; }
    }

    private static String contentDisposition(String disp, String rawName) {
        StringBuilder ascii = new StringBuilder();
        for (int i = 0; i < rawName.length(); i++) {
            char c = rawName.charAt(i);
            if (c >= 32 && c <= 126 && c != '"') ascii.append(c);
        }
        String safeAscii = ascii.length() > 0 ? ascii.toString() : "file";
        String utf8 = safeAscii;
        try { utf8 = URLEncoder.encode(rawName, "UTF-8").replace("+", "%20"); } catch (Exception ignored) {}
        return disp + "; filename=\"" + safeAscii + "\"; filename*=UTF-8''" + utf8;
    }

    private static byte[] gzipBytes(byte[] raw) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(bos)) { gz.write(raw); }
        return bos.toByteArray();
    }

    private static long parseLong(String s, long fallback) {
        if (s == null) return fallback;
        try { return Long.parseLong(s.trim()); } catch (NumberFormatException e) { return fallback; }
    }

    private static JSONObject okJson() {
        JSONObject o = new JSONObject();
        try { o.put("ok", true); } catch (JSONException ignored) {}
        return o;
    }

    private static JSONObject errJson(String code, String msg) {
        JSONObject o = new JSONObject();
        try { o.put("code", code).put("error", msg); } catch (JSONException ignored) {}
        return o;
    }

    private static String statusReason(int code) {
        switch (code) {
            case 200: return "OK"; case 201: return "Created"; case 206: return "Partial Content";
            case 400: return "Bad Request"; case 401: return "Unauthorized"; case 403: return "Forbidden";
            case 404: return "Not Found"; case 405: return "Method Not Allowed";
            case 413: return "Payload Too Large"; case 416: return "Range Not Satisfiable";
            case 422: return "Unprocessable Entity"; case 429: return "Too Many Requests";
            case 431: return "Request Header Fields Too Large"; default: return "Internal Server Error";
        }
    }

    private static boolean isChunked(Map<String, String> headers) {
        String te = headers.get("transfer-encoding");
        return te != null && te.toLowerCase(Locale.ROOT).contains("chunked");
    }

    private static InputStream bodyStream(InputStream rawIn, Map<String, String> headers) {
        return isChunked(headers) ? new ChunkedInputStream(rawIn) : rawIn;
    }

    private static final class ChunkedInputStream extends InputStream {
        private final InputStream src;
        private final byte[] oneByte = new byte[1];
        private final byte[] lineBuf = new byte[128];
        private long chunkRemaining = 0L;
        private boolean eof = false;

        ChunkedInputStream(InputStream src) { this.src = src; }

        private int readHeaderLineLen() throws IOException {
            int pos = 0;
            while (true) {
                int b = src.read();
                if (b == -1) return pos == 0 ? -1 : pos;
                if (b == '\n') {
                    if (pos > 0 && lineBuf[pos - 1] == '\r') pos--;
                    return pos;
                }
                if (pos < lineBuf.length) lineBuf[pos++] = (byte) b;
                else throw new IOException("Chunk header too long");
            }
        }

        private boolean ensureChunk() throws IOException {
            if (eof) return false;
            if (chunkRemaining > 0L) return true;
            int len;
            do {
                len = readHeaderLineLen();
                if (len < 0) { eof = true; return false; }
            } while (len == 0);

            long size = 0L;
            boolean sawHex = false;
            for (int i = 0; i < len; i++) {
                int ch = lineBuf[i] & 0xFF;
                if (ch == ';') break;
                if (ch == ' ' || ch == '\t') continue;
                int d;
                if (ch >= '0' && ch <= '9') d = ch - '0';
                else if (ch >= 'a' && ch <= 'f') d = 10 + (ch - 'a');
                else if (ch >= 'A' && ch <= 'F') d = 10 + (ch - 'A');
                else throw new IOException("Invalid chunk size");
                size = (size << 4) | d;
                sawHex = true;
            }
            if (!sawHex) throw new IOException("Invalid chunk size");
            if (size <= 0L) {
                while (readHeaderLineLen() > 0) {}
                eof = true;
                return false;
            }
            chunkRemaining = size;
            return true;
        }

        private void consumeCrLf() throws IOException {
            int b1 = src.read();
            if (b1 == '\r') src.read();
        }

        @Override public int read() throws IOException {
            int n = read(oneByte, 0, 1);
            return n <= 0 ? -1 : (oneByte[0] & 0xFF);
        }

        @Override public int read(byte[] b, int off, int len) throws IOException {
            if (len <= 0) return 0;
            if (!ensureChunk()) return -1;
            int n = src.read(b, off, (int) Math.min(len, chunkRemaining));
            if (n <= 0) { eof = true; return -1; }
            chunkRemaining -= n;
            if (chunkRemaining == 0L) consumeCrLf();
            return n;
        }
    }

    private static final class ChunkedOutputStream extends OutputStream {
        private final OutputStream dest;
        ChunkedOutputStream(OutputStream dest) { this.dest = dest; }
        @Override public void write(int b) throws IOException { write(new byte[]{(byte) b}, 0, 1); }
        @Override public void write(byte[] b, int off, int len) throws IOException {
            if (len <= 0) return;
            dest.write((Integer.toHexString(len) + "\r\n").getBytes(StandardCharsets.US_ASCII));
            dest.write(b, off, len);
            dest.write("\r\n".getBytes(StandardCharsets.US_ASCII));
        }
        @Override public void flush() throws IOException { dest.flush(); }
        void finishChunked() throws IOException {
            dest.write("0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            dest.flush();
        }
    }
}
