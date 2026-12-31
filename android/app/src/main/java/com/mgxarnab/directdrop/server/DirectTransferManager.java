package com.mgxarnab.directdrop.server;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import com.mgxarnab.directdrop.util.E2eCrypto;
import com.mgxarnab.directdrop.util.PrefsStore;
import com.mgxarnab.directdrop.util.SecurityUtils;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class DirectTransferManager {

    public interface TransferListener {
        void onTransfersUpdated();
        void onIncomingOffer(TransferItem offer);
        void onOfferDismissed(String offerId);
        void onPinRequired(TransferItem item);
    }

    public interface ActiveTransferCallback {
        void onActiveTransfersChanged(boolean hasActive);
    }

    public static final class FileSpec {
        public final String name;
        public final long size;
        public final String mime;
        public final Uri sourceUri;     // content:// URI for user files
        public final File sourceFile;   // direct File for installed APKs
        public final String inlineText; // non-null for text/link push

        public FileSpec(String name, long size, String mime, Uri sourceUri) {
            this(name, size, mime, sourceUri, null, null);
        }

        public FileSpec(String name, long size, String mime, Uri sourceUri, File sourceFile, String inlineText) {
            this.name = name;
            this.size = size;
            this.mime = mime;
            this.sourceUri = sourceUri;
            this.sourceFile = sourceFile;
            this.inlineText = inlineText;
        }

        public boolean isTextMessage() {
            return inlineText != null;
        }
    }

    public static final class RemoteEntry {
        public final String name;
        public final String path;
        public final long size;
        public final String kind;
        public final String mime;

        public RemoteEntry(String name, String path, long size, String kind, String mime) {
            this.name = name; this.path = path; this.size = size; this.kind = kind; this.mime = mime;
        }
    }

    public static final class RemoteListing {
        public final String path;
        public final List<RemoteEntry> entries;
        public final String error;

        public RemoteListing(String path, List<RemoteEntry> entries, String error) {
            this.path = path; this.entries = entries; this.error = error;
        }
    }

    public static final class TransferItem {
        public enum Direction { OUTGOING, INCOMING }
        public enum State { PENDING_APPROVAL, TRANSFERRING, DONE, DECLINED, CANCELED, FAILED }

        public final String id;
        public final Direction direction;
        public final String peerName;
        public final String peerDeviceId;
        public final String peerBaseUrl;
        public final List<FileSpec> files;
        public final boolean isTextTransfer;
        public final AtomicBoolean canceled = new AtomicBoolean(false);

        public volatile long totalBytes;
        public volatile State state;
        public volatile long transferredBytes;
        public volatile long speedBps;
        public volatile int completedFiles;
        public volatile int expectedFileCount;
        public volatile String message;
        public volatile Uri lastSavedUri;
        public volatile String lastSavedName;
        public volatile String lastSavedMime;
        public volatile String receivedText;

        // Encrypted session fields
        public volatile String uploadToken;
        public volatile String senderPubKeyB64;
        public volatile String receiverPubKeyB64;
        public volatile byte[] sessionKey;
        public volatile String remoteOfferId;
        public volatile String suppliedPin;
        public volatile List<Integer> acceptedIndices;
        public volatile HttpURLConnection activeConn;
        public volatile Socket activeSocket;
        public final CountDownLatch decisionLatch = new CountDownLatch(1);

        public TransferItem(String id, Direction direction, String peerName, String peerDeviceId, String peerBaseUrl,
                            List<FileSpec> files, long totalBytes, boolean isTextTransfer, State state, String message) {
            this.id = id;
            this.direction = direction;
            this.peerName = peerName;
            this.peerDeviceId = peerDeviceId == null ? "" : peerDeviceId;
            this.peerBaseUrl = peerBaseUrl;
            this.files = files;
            this.totalBytes = totalBytes;
            this.isTextTransfer = isTextTransfer;
            this.expectedFileCount = files.size();
            this.state = state;
            this.message = message;
        }

        public String getDisplayTitle() {
            if (isTextTransfer) {
                String txt = receivedText != null ? receivedText : (!files.isEmpty() && files.get(0).inlineText != null ? files.get(0).inlineText : "Message");
                String single = txt.replace('\n', ' ').trim();
                return single.length() > 48 ? (single.substring(0, 48) + "…") : single;
            }
            if (files.isEmpty()) return "Transfer";
            if (files.size() == 1) return files.get(0).name;
            return files.get(0).name + " + " + (files.size() - 1) + " more";
        }

        public int getProgressThousand() {
            if (state == State.DONE) return 1000;
            if (totalBytes <= 0L) return 0;
            return (int) Math.min(1000L, (transferredBytes * 1000L) / totalBytes);
        }

        public int getPercent() { return getProgressThousand() / 10; }

        public boolean canCancel() {
            return state == State.PENDING_APPROVAL || state == State.TRANSFERRING;
        }

        public boolean canRetry() {
            return direction == Direction.OUTGOING && peerBaseUrl != null && !files.isEmpty()
                    && (state == State.FAILED || state == State.CANCELED || state == State.DECLINED);
        }
    }

    private final Context context;
    private final Object lock = new Object();
    private final Map<String, TransferItem> transfers = new LinkedHashMap<>();
    private final CopyOnWriteArrayList<TransferListener> listeners = new CopyOnWriteArrayList<>();
    private final ExecutorService ioPool = Executors.newCachedThreadPool();
    private volatile ActiveTransferCallback activeTransferCallback;
    private boolean lastHasActive = false;

    public DirectTransferManager(Context context) {
        this.context = context.getApplicationContext();
        loadSavedHistory();
    }

    public void addListener(TransferListener l) { listeners.addIfAbsent(l); }
    public void removeListener(TransferListener l) { listeners.remove(l); }
    public void setActiveTransferCallback(ActiveTransferCallback cb) { this.activeTransferCallback = cb; }
    public void shutdown() {
        ioPool.shutdownNow();
        ActiveTransferCallback cb = activeTransferCallback;
        if (cb != null) cb.onActiveTransfersChanged(false);
    }

    private void notifyTransfers() {
        boolean hasActive = getActiveCount() > 0;
        boolean changed;
        synchronized (lock) {
            changed = (hasActive != lastHasActive);
            lastHasActive = hasActive;
        }
        if (changed) {
            ActiveTransferCallback cb = activeTransferCallback;
            if (cb != null) cb.onActiveTransfersChanged(hasActive);
        }
        for (TransferListener l : listeners) l.onTransfersUpdated();
    }

    private void notifyOfferDismissed(String id) {
        for (TransferListener l : listeners) l.onOfferDismissed(id);
    }

    public TransferItem createIncomingBatchOffer(String senderName, String senderDeviceId, String senderIp,
                                                 String senderPubKeyB64, List<FileSpec> files, boolean isText) {
        String id = SecurityUtils.randomToken(12);
        String cleanPeer = SecurityUtils.sanitizeText(senderName, 36, senderIp);
        long total = 0L;
        for (FileSpec f : files) total += Math.max(0L, f.size);

        TransferItem item = new TransferItem(
                id, TransferItem.Direction.INCOMING, cleanPeer, senderDeviceId, null,
                files, total, isText, TransferItem.State.PENDING_APPROVAL, "Waiting for approval"
        );
        item.senderPubKeyB64 = senderPubKeyB64;
        if (isText && !files.isEmpty() && files.get(0).inlineText != null) {
            item.receivedText = files.get(0).inlineText;
        }

        synchronized (lock) { transfers.put(id, item); }

        String qsMode = PrefsStore.getQuickSaveMode(context);
        boolean autoAccept = PrefsStore.QUICK_SAVE_ALL.equals(qsMode)
                || (PrefsStore.QUICK_SAVE_TRUSTED.equals(qsMode) && PrefsStore.isDeviceTrusted(context, senderDeviceId));

        if (autoAccept) {
            respondToOffer(id, true, null);
        } else {
            notifyTransfers();
            for (TransferListener l : listeners) l.onIncomingOffer(item);
        }
        return item;
    }

    public void respondToOffer(String transferId, boolean accept) {
        respondToOffer(transferId, accept, null);
    }

    /** Supports selective file acceptance (cherry-picked from LocalSend): null selectedIndices = accept all. */
    public void respondToOffer(String transferId, boolean accept, List<Integer> selectedIndices) {
        TransferItem item;
        synchronized (lock) { item = transfers.get(transferId); }
        if (item == null || item.state != TransferItem.State.PENDING_APPROVAL) return;

        if (accept) {
            try {
                List<Integer> accepted = new ArrayList<>();
                long selectedBytes = 0L;
                if (selectedIndices != null && !selectedIndices.isEmpty()) {
                    Set<Integer> dedup = new HashSet<>();
                    for (Integer idx : selectedIndices) {
                        if (idx != null && idx >= 0 && idx < item.files.size() && dedup.add(idx)) {
                            accepted.add(idx);
                            selectedBytes += Math.max(0L, item.files.get(idx).size);
                        }
                    }
                    Collections.sort(accepted);
                }
                if (accepted.isEmpty()) {
                    for (int i = 0; i < item.files.size(); i++) {
                        accepted.add(i);
                        selectedBytes += Math.max(0L, item.files.get(i).size);
                    }
                }
                item.acceptedIndices = accepted;
                item.expectedFileCount = accepted.size();
                item.totalBytes = selectedBytes;

                KeyPair kp = E2eCrypto.generateEphemeralKeyPair();
                item.receiverPubKeyB64 = E2eCrypto.encodePublicKeyB64(kp.getPublic());
                if (item.senderPubKeyB64 != null && !item.senderPubKeyB64.isEmpty()) {
                    item.sessionKey = E2eCrypto.deriveSessionKey(kp, item.senderPubKeyB64, item.id);
                }
                item.uploadToken = SecurityUtils.randomToken(18);
                item.state = TransferItem.State.TRANSFERRING;
                item.message = "Encrypted · starting…";
            } catch (Exception e) {
                item.state = TransferItem.State.FAILED;
                item.message = "Encryption setup failed";
            }
        } else {
            item.state = TransferItem.State.DECLINED;
            item.message = "Declined";
        }
        item.decisionLatch.countDown();
        notifyOfferDismissed(transferId);
        notifyTransfers();
    }

    public JSONObject awaitOfferStatus(String transferId, long waitMs) {
        TransferItem item;
        synchronized (lock) { item = transfers.get(transferId); }
        JSONObject out = new JSONObject();
        if (item == null) {
            try { out.put("status", "not-found"); } catch (JSONException ignored) {}
            return out;
        }
        if (item.state == TransferItem.State.PENDING_APPROVAL && waitMs > 0L) {
            try { item.decisionLatch.await(waitMs, TimeUnit.MILLISECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        try {
            if (item.canceled.get() || item.state == TransferItem.State.CANCELED) {
                out.put("status", "canceled");
            } else if (item.state == TransferItem.State.PENDING_APPROVAL) {
                out.put("status", "pending");
            } else if (item.state == TransferItem.State.DECLINED) {
                out.put("status", "declined");
            } else if (item.uploadToken != null) {
                out.put("status", "approved")
                        .put("token", item.uploadToken)
                        .put("protocol", E2eCrypto.PROTOCOL_ID)
                        .put("receiverPubKey", item.receiverPubKeyB64 != null ? item.receiverPubKeyB64 : "");
                if (item.acceptedIndices != null) {
                    JSONArray idxArr = new JSONArray();
                    for (Integer idx : item.acceptedIndices) idxArr.put(idx.intValue());
                    out.put("acceptedIndices", idxArr);
                }
            } else {
                out.put("status", "failed");
            }
        } catch (JSONException ignored) {}
        return out;
    }

    public boolean receiveEncryptedFile(String transferId, int fileIndex, String token, InputStream in) {
        TransferItem item;
        synchronized (lock) { item = transfers.get(transferId); }
        if (item == null || item.canceled.get() || item.uploadToken == null
                || !SecurityUtils.constantTimeEquals(item.uploadToken, token)) {
            return false;
        }
        if (fileIndex < 0 || fileIndex >= item.files.size() || item.sessionKey == null) return false;
        if (item.acceptedIndices != null && !item.acceptedIndices.contains(fileIndex)) return false;

        FileSpec f = item.files.get(fileIndex);

        // Text / Link transfer: decrypt straight into memory (no clutter file in Downloads!)
        if (item.isTextTransfer) {
            try {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                long plainWritten = E2eCrypto.decryptStream(in, bos, item.sessionKey, item.id, fileIndex, item.canceled, null);
                item.receivedText = new String(bos.toByteArray(), StandardCharsets.UTF_8);
                item.transferredBytes = plainWritten;
                item.completedFiles = 1;
                item.uploadToken = null;
                zeroKey(item);
                item.state = TransferItem.State.DONE;
                item.message = "Message received";
                persistHistoryIfEnabled();
                notifyTransfers();
                return true;
            } catch (Exception e) {
                item.state = item.canceled.get() ? TransferItem.State.CANCELED : TransferItem.State.FAILED;
                item.message = item.canceled.get() ? "Canceled" : "Decryption error";
                notifyTransfers();
                return false;
            }
        }

        SaveTarget target = openDownloadTarget(f.name, f.mime);
        if (target == null) {
            item.state = TransferItem.State.FAILED;
            item.message = "Could not save to Downloads/DirectDrop";
            notifyTransfers();
            return false;
        }

        final long baseDone = item.transferredBytes;
        final long startNs = System.nanoTime();
        final long[] lastNs = new long[]{startNs};
        final long[] lastBytes = new long[]{0L};
        final double[] emaBps = new double[]{0.0};

        try (OutputStream out = new BufferedOutputStream(target.stream, 256 * 1024)) {
            long plainWritten = E2eCrypto.decryptStream(in, out, item.sessionKey, item.id, fileIndex, item.canceled, bytesDone -> {
                long nowNs = System.nanoTime();
                long dtNs = nowNs - lastNs[0];
                if (dtNs >= 180_000_000L) {
                    long deltaBytes = bytesDone - lastBytes[0];
                    lastNs[0] = nowNs;
                    lastBytes[0] = bytesDone;
                    double inst = deltaBytes / (dtNs / 1_000_000_000.0);
                    emaBps[0] = emaBps[0] <= 0.0 ? inst : (emaBps[0] * 0.65 + inst * 0.35);
                    item.transferredBytes = baseDone + bytesDone;
                    item.speedBps = (long) emaBps[0];
                    item.message = "Receiving " + (item.completedFiles + 1) + "/" + item.expectedFileCount + " · " + item.getPercent() + "%";
                    notifyTransfers();
                }
            });
            target.markComplete();
            item.transferredBytes = baseDone + plainWritten;
            item.completedFiles = item.completedFiles + 1;
            item.lastSavedUri = target.uri;
            item.lastSavedName = f.name;
            item.lastSavedMime = target.mime;
            if (item.completedFiles >= item.expectedFileCount) {
                item.uploadToken = null;
                zeroKey(item);
                item.state = TransferItem.State.DONE;
                item.message = target.savedLocationLabel;
                persistHistoryIfEnabled();
            } else {
                item.message = "Received " + item.completedFiles + "/" + item.expectedFileCount;
            }
            notifyTransfers();
            return true;
        } catch (Exception e) {
            target.deleteOnFailure();
            zeroKey(item);
            if (item.canceled.get()) {
                item.state = TransferItem.State.CANCELED;
                item.message = "Canceled";
            } else {
                item.state = TransferItem.State.FAILED;
                item.message = "Decryption or transfer interrupted";
            }
            notifyTransfers();
            return false;
        }
    }

    public void cancelTransfer(String transferId, boolean notifyRemote) {
        TransferItem item;
        synchronized (lock) { item = transfers.get(transferId); }
        if (item == null) return;
        item.canceled.set(true);
        item.uploadToken = null;
        if (item.state == TransferItem.State.PENDING_APPROVAL || item.state == TransferItem.State.TRANSFERRING) {
            item.state = TransferItem.State.CANCELED;
            item.message = "Canceled";
        }
        item.decisionLatch.countDown();
        notifyOfferDismissed(transferId);
        zeroKey(item);
        Socket sock = item.activeSocket;
        if (sock != null) {
            ioPool.execute(() -> { try { sock.close(); } catch (Exception ignored) {} });
        }
        HttpURLConnection conn = item.activeConn;
        if (conn != null) {
            ioPool.execute(() -> { try { conn.disconnect(); } catch (Exception ignored) {} });
        }
        if (notifyRemote && item.peerBaseUrl != null && item.remoteOfferId != null) {
            final String cancelUrl = item.peerBaseUrl + "/api/v1/cancel?id=" + urlEncode(item.remoteOfferId);
            ioPool.execute(() -> { try { postJson(cancelUrl, "{}"); } catch (Exception ignored) {} });
        }
        notifyTransfers();
    }

    public void sendUrisToPeer(final String rawBaseUrl, final String peerLabel, final List<Uri> uris) {
        if (uris == null || uris.isEmpty()) return;
        List<FileSpec> specs = new ArrayList<>(uris.size());
        long total = 0L;
        for (Uri u : uris) {
            FileSpec fs = queryUriSpec(u);
            specs.add(fs);
            total += Math.max(0L, fs.size);
        }
        startOutgoingBatch(normalizeBaseUrl(rawBaseUrl), peerLabel, specs, total, false);
    }

    public void sendApkFileToPeer(final String rawBaseUrl, final String peerLabel, final File apkFile, final String appDisplayName) {
        if (apkFile == null || !apkFile.isFile()) return;
        String cleanName = SecurityUtils.sanitizeFilename(appDisplayName + ".apk");
        FileSpec spec = new FileSpec(cleanName, apkFile.length(), "application/vnd.android.package-archive", null, apkFile, null);
        startOutgoingBatch(normalizeBaseUrl(rawBaseUrl), peerLabel, Collections.singletonList(spec), apkFile.length(), false);
    }

    public void sendTextToPeer(final String rawBaseUrl, final String peerLabel, final String text) {
        if (text == null || text.trim().isEmpty()) return;
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        FileSpec spec = new FileSpec("message.txt", bytes.length, "text/plain", null, null, text);
        startOutgoingBatch(normalizeBaseUrl(rawBaseUrl), peerLabel, Collections.singletonList(spec), bytes.length, true);
    }

    public void retryWithPin(String transferId, String pin) {
        TransferItem old;
        synchronized (lock) { old = transfers.get(transferId); }
        if (old == null || old.peerBaseUrl == null || old.files.isEmpty()) return;
        old.suppliedPin = pin == null ? "" : pin.trim();
        old.canceled.set(false);
        old.transferredBytes = 0L;
        old.completedFiles = 0;
        old.speedBps = 0L;
        old.remoteOfferId = null;
        old.activeSocket = null;
        old.state = TransferItem.State.TRANSFERRING;
        old.message = "Verifying PIN…";
        notifyTransfers();
        ioPool.execute(() -> runOutgoingEncryptedBatch(old));
    }

    private void loadSavedHistory() {
        if (!PrefsStore.isSaveHistoryEnabled(context)) return;
        try {
            JSONArray arr = new JSONArray(PrefsStore.getTransferHistoryJson(context));
            synchronized (lock) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    String id = o.optString("id", SecurityUtils.randomToken(8));
                    TransferItem.Direction dir = "OUTGOING".equals(o.optString("dir"))
                            ? TransferItem.Direction.OUTGOING : TransferItem.Direction.INCOMING;
                    String peer = o.optString("peer", "Device");
                    String fname = o.optString("name", "file");
                    long size = Math.max(0L, o.optLong("size", 0L));
                    boolean isText = o.optBoolean("isText", false);
                    String msg = o.optString("msg", "Completed");
                    FileSpec fs = new FileSpec(fname, size, o.optString("mime", "application/octet-stream"), null, null,
                            isText ? o.optString("text", "") : null);
                    TransferItem item = new TransferItem(id, dir, peer, "", null,
                            Collections.singletonList(fs), size, isText, TransferItem.State.DONE, msg);
                    item.transferredBytes = size;
                    item.completedFiles = 1;
                    String uriStr = o.optString("uri", "");
                    if (!uriStr.isEmpty()) item.lastSavedUri = Uri.parse(uriStr);
                    item.lastSavedName = fname;
                    item.lastSavedMime = fs.mime;
                    if (isText) item.receivedText = o.optString("text", "");
                    transfers.put(id, item);
                }
            }
        } catch (Exception ignored) {}
    }

    private void persistHistoryIfEnabled() {
        if (!PrefsStore.isSaveHistoryEnabled(context)) return;
        try {
            List<TransferItem> doneItems = new ArrayList<>();
            synchronized (lock) {
                for (TransferItem t : transfers.values()) {
                    if (t.state == TransferItem.State.DONE) doneItems.add(t);
                }
            }
            int start = Math.max(0, doneItems.size() - 80);
            JSONArray arr = new JSONArray();
            for (int i = start; i < doneItems.size(); i++) {
                TransferItem t = doneItems.get(i);
                JSONObject o = new JSONObject();
                o.put("id", t.id)
                        .put("dir", t.direction.name())
                        .put("peer", t.peerName)
                        .put("name", t.lastSavedName != null ? t.lastSavedName : t.getDisplayTitle())
                        .put("size", t.totalBytes)
                        .put("isText", t.isTextTransfer)
                        .put("msg", t.message != null ? t.message : "")
                        .put("mime", t.lastSavedMime != null ? t.lastSavedMime : "application/octet-stream");
                if (t.lastSavedUri != null) o.put("uri", t.lastSavedUri.toString());
                if (t.isTextTransfer && t.receivedText != null) o.put("text", t.receivedText);
                arr.put(o);
            }
            PrefsStore.saveTransferHistoryJson(context, arr.toString());
        } catch (Exception ignored) {}
    }

    public void retryTransfer(String transferId) {
        TransferItem old;
        synchronized (lock) { old = transfers.get(transferId); }
        if (old == null || !old.canRetry()) return;
        startOutgoingBatch(old.peerBaseUrl, old.peerName, new ArrayList<>(old.files), old.totalBytes, old.isTextTransfer);
    }

    private void startOutgoingBatch(final String baseUrl, final String peerLabel,
                                    final List<FileSpec> specs, final long totalBytes, final boolean isText) {
        final String tid = SecurityUtils.randomToken(10);
        final TransferItem item = new TransferItem(
                tid, TransferItem.Direction.OUTGOING, peerLabel, "", baseUrl,
                specs, totalBytes, isText, TransferItem.State.TRANSFERRING, "Connecting to " + peerLabel + "…"
        );
        synchronized (lock) { transfers.put(tid, item); }
        notifyTransfers();
        ioPool.execute(() -> runOutgoingEncryptedBatch(item));
    }

    private void runOutgoingEncryptedBatch(TransferItem item) {
        try {
            if (item.canceled.get()) return;

            URL parsedUrl = new URL(item.peerBaseUrl);
            String targetHost = SecurityUtils.normalizeIp(parsedUrl.getHost());
            int targetPort = parsedUrl.getPort() > 0 ? parsedUrl.getPort() : PrefsStore.DEFAULT_PORT;
            int selfPort = PrefsStore.getPort(context);
            if (NetworkMonitor.getAllLocalIpv4s().contains(targetHost) && targetPort == selfPort) {
                item.state = TransferItem.State.FAILED;
                item.message = "Cannot send to your own device";
                notifyTransfers();
                return;
            }

            KeyPair senderKp = E2eCrypto.generateEphemeralKeyPair();
            String senderPubB64 = E2eCrypto.encodePublicKeyB64(senderKp.getPublic());
            String selfDevId = PrefsStore.getDeviceId(context);
            String senderName = PrefsStore.getDeviceAlias(context);

            JSONArray filesArr = new JSONArray();
            for (FileSpec fs : item.files) {
                JSONObject fo = new JSONObject().put("name", fs.name).put("size", fs.size).put("mime", fs.mime);
                if (fs.inlineText != null) {
                    String preview = fs.inlineText.length() > 280 ? (fs.inlineText.substring(0, 280) + "…") : fs.inlineText;
                    fo.put("preview", preview);
                }
                filesArr.put(fo);
            }
            JSONObject offerBody = new JSONObject()
                    .put("protocol", E2eCrypto.PROTOCOL_ID)
                    .put("kind", item.isTextTransfer ? "text" : "files")
                    .put("senderName", senderName)
                    .put("senderDeviceId", selfDevId)
                    .put("senderPort", selfPort)
                    .put("senderPubKey", senderPubB64)
                    .put("files", filesArr);
            if (item.suppliedPin != null && !item.suppliedPin.isEmpty()) {
                offerBody.put("pin", item.suppliedPin);
            }

            HttpResult offerRes = postJson(item.peerBaseUrl + "/api/v1/offer", offerBody.toString());
            if (item.canceled.get()) return;

            if (offerRes.status == 401) {
                item.state = TransferItem.State.FAILED;
                item.message = "PIN required by " + item.peerName;
                notifyTransfers();
                for (TransferListener l : listeners) l.onPinRequired(item);
                return;
            }
            if (offerRes.status == 403) {
                item.state = TransferItem.State.FAILED;
                item.message = parseErrorMessage(offerRes.body, "Connection rejected");
                notifyTransfers();
                return;
            }
            if (offerRes.status != 200) {
                item.state = TransferItem.State.FAILED;
                item.message = parseErrorMessage(offerRes.body, "Device unreachable (HTTP " + offerRes.status + ")");
                notifyTransfers();
                return;
            }

            JSONObject offerJson = new JSONObject(offerRes.body);
            String remoteId = offerJson.optString("id", "");
            if (remoteId.isEmpty()) throw new IOException("Invalid response from receiver");
            item.remoteOfferId = remoteId;

            item.message = "Waiting for " + item.peerName + " to accept…";
            notifyTransfers();
            String uploadToken = null;
            String receiverPubB64 = null;
            List<Integer> acceptedIndices = null;

            for (int attempt = 0; attempt < 3 && !item.canceled.get(); attempt++) {
                HttpResult stRes = getJson(item.peerBaseUrl + "/api/v1/offer?id=" + urlEncode(remoteId), 22_000, item);
                if (item.canceled.get()) return;
                if (stRes.status != 200) break;
                JSONObject stObj = new JSONObject(stRes.body);
                String st = stObj.optString("status", "");
                if ("approved".equals(st)) {
                    uploadToken = stObj.optString("token", "");
                    receiverPubB64 = stObj.optString("receiverPubKey", "");
                    JSONArray accArr = stObj.optJSONArray("acceptedIndices");
                    if (accArr != null && accArr.length() > 0) {
                        acceptedIndices = new ArrayList<>();
                        for (int i = 0; i < accArr.length(); i++) acceptedIndices.add(accArr.optInt(i));
                    }
                    break;
                }
                if ("declined".equals(st)) {
                    item.state = TransferItem.State.DECLINED;
                    item.message = "Declined by " + item.peerName;
                    notifyTransfers();
                    return;
                }
                if ("canceled".equals(st)) {
                    item.state = TransferItem.State.CANCELED;
                    item.message = "Canceled by " + item.peerName;
                    notifyTransfers();
                    return;
                }
            }
            if (item.canceled.get()) return;
            if (uploadToken == null || uploadToken.isEmpty() || receiverPubB64 == null || receiverPubB64.isEmpty()) {
                item.state = TransferItem.State.FAILED;
                item.message = "Timed out waiting for " + item.peerName;
                notifyTransfers();
                return;
            }

            List<Integer> toSend = new ArrayList<>();
            long totalToSend = 0L;
            if (acceptedIndices != null && !acceptedIndices.isEmpty()) {
                for (Integer idx : acceptedIndices) {
                    if (idx >= 0 && idx < item.files.size()) {
                        toSend.add(idx);
                        totalToSend += Math.max(0L, item.files.get(idx).size);
                    }
                }
            } else {
                for (int i = 0; i < item.files.size(); i++) {
                    toSend.add(i);
                    totalToSend += Math.max(0L, item.files.get(i).size);
                }
            }
            item.totalBytes = totalToSend;
            item.expectedFileCount = toSend.size();

            byte[] aesKey = E2eCrypto.deriveSessionKey(senderKp, receiverPubB64, remoteId);
            long baseSent = 0L;

            for (int pos = 0; pos < toSend.size(); pos++) {
                if (item.canceled.get()) return;
                int fileIndex = toSend.get(pos);
                FileSpec fs = item.files.get(fileIndex);
                String uploadUrl = item.peerBaseUrl + "/api/v1/upload?id=" + urlEncode(remoteId)
                        + "&index=" + fileIndex + "&token=" + urlEncode(uploadToken);
                long sentThisFile = streamEncryptedSpec(uploadUrl, fs, aesKey, remoteId, fileIndex, pos, toSend.size(), baseSent, item);
                baseSent += sentThisFile;
                item.transferredBytes = baseSent;
                item.completedFiles = pos + 1;
                notifyTransfers();
            }

            if (item.canceled.get()) return;
            item.transferredBytes = Math.max(item.transferredBytes, item.totalBytes);
            item.state = TransferItem.State.DONE;
            item.message = item.isTextTransfer ? ("Message sent to " + item.peerName) : ("Sent to " + item.peerName);
            persistHistoryIfEnabled();
            notifyTransfers();
        } catch (Exception e) {
            if (item.canceled.get()) {
                item.state = TransferItem.State.CANCELED;
                item.message = "Canceled";
            } else {
                item.state = TransferItem.State.FAILED;
                item.message = friendlyError(e);
            }
            notifyTransfers();
        } finally {
            item.activeConn = null;
        }
    }

    private InputStream openSpecStream(FileSpec fs) throws IOException {
        if (fs.inlineText != null) return new ByteArrayInputStream(fs.inlineText.getBytes(StandardCharsets.UTF_8));
        if (fs.sourceFile != null) return new BufferedInputStream(new FileInputStream(fs.sourceFile), 256 * 1024);
        if (fs.sourceUri != null) {
            InputStream is = context.getContentResolver().openInputStream(fs.sourceUri);
            if (is != null) return new BufferedInputStream(is, 256 * 1024);
        }
        throw new IOException("Cannot open selected item");
    }

    private long streamEncryptedSpec(String targetUrl, FileSpec fs, byte[] aesKey, String remoteOfferId,
                                     int fileIndex, int pos, int totalFiles, long baseSent, TransferItem item) throws Exception {
        URL u = new URL(targetUrl);
        String host = u.getHost();
        int port = u.getPort() > 0 ? u.getPort() : 80;
        String reqPath = u.getFile();
        if (reqPath == null || reqPath.isEmpty()) reqPath = "/";

        Socket sock = new Socket();
        item.activeSocket = sock;
        try {
            sock.setTcpNoDelay(true);
            try { sock.setSendBufferSize(512 * 1024); } catch (IOException ignored) {}
            try { sock.setReceiveBufferSize(256 * 1024); } catch (IOException ignored) {}
            sock.connect(new InetSocketAddress(host, port), 10_000);
            sock.setSoTimeout(0);

            final BufferedOutputStream rawOut = new BufferedOutputStream(sock.getOutputStream(), 288 * 1024);
            String reqHdr = "POST " + reqPath + " HTTP/1.1\r\n"
                    + "Host: " + host + ":" + port + "\r\n"
                    + "Content-Type: application/octet-stream\r\n"
                    + "Transfer-Encoding: chunked\r\n"
                    + "User-Agent: DirectDrop-Android/2.2.0\r\n"
                    + "Connection: close\r\n\r\n";
            rawOut.write(reqHdr.getBytes(StandardCharsets.US_ASCII));

            final OutputStream chunkedOut = new OutputStream() {
                private final byte[] crlf = new byte[]{'\r', '\n'};
                @Override public void write(int b) throws IOException { write(new byte[]{(byte) b}, 0, 1); }
                @Override public void write(byte[] b, int off, int len) throws IOException {
                    if (len <= 0) return;
                    rawOut.write((Integer.toHexString(len) + "\r\n").getBytes(StandardCharsets.US_ASCII));
                    rawOut.write(b, off, len);
                    rawOut.write(crlf, 0, 2);
                }
                @Override public void flush() throws IOException { rawOut.flush(); }
            };

            final long startNs = System.nanoTime();
            final long[] lastNs = new long[]{startNs};
            final long[] lastBytes = new long[]{0L};
            final double[] emaBps = new double[]{0.0};
            long plainSent;

            try (InputStream plainIn = openSpecStream(fs)) {
                plainSent = E2eCrypto.encryptStream(plainIn, chunkedOut, aesKey, remoteOfferId, fileIndex, item.canceled, done -> {
                    long nowNs = System.nanoTime();
                    long dtNs = nowNs - lastNs[0];
                    if (dtNs >= 180_000_000L) {
                        long deltaBytes = done - lastBytes[0];
                        lastNs[0] = nowNs;
                        lastBytes[0] = done;
                        double inst = deltaBytes / (dtNs / 1_000_000_000.0);
                        emaBps[0] = emaBps[0] <= 0.0 ? inst : (emaBps[0] * 0.65 + inst * 0.35);
                        item.transferredBytes = baseSent + done;
                        item.speedBps = (long) emaBps[0];
                        item.message = "Sending " + (pos + 1) + "/" + totalFiles + " · " + item.getPercent() + "%";
                        notifyTransfers();
                    }
                });
            }

            rawOut.write("0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            rawOut.flush();
            sock.setSoTimeout(60_000);

            // Read HTTP/1.1 status line and optional error body
            BufferedInputStream respIn = new BufferedInputStream(sock.getInputStream(), 8 * 1024);
            String statusLine = readAsciiLine(respIn);
            int code = parseHttpStatusCode(statusLine);
            int contentLen = -1;
            String hdrLine;
            while ((hdrLine = readAsciiLine(respIn)) != null && !hdrLine.isEmpty()) {
                int colon = hdrLine.indexOf(':');
                if (colon > 0 && hdrLine.substring(0, colon).trim().equalsIgnoreCase("content-length")) {
                    try { contentLen = Integer.parseInt(hdrLine.substring(colon + 1).trim()); } catch (NumberFormatException ignored) {}
                }
            }
            if (code < 200 || code >= 300) {
                String errBody = readFixedOrAll(respIn, contentLen, 8192);
                throw new IOException(parseErrorMessage(errBody, "Upload failed (HTTP " + code + ")"));
            }
            return plainSent;
        } finally {
            item.activeSocket = null;
            try { sock.close(); } catch (IOException ignored) {}
        }
    }

    private static void zeroKey(TransferItem item) {
        byte[] k = item.sessionKey;
        item.sessionKey = null;
        if (k != null) Arrays.fill(k, (byte) 0);
    }

    private static String readAsciiLine(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(128);
        int prev = -1;
        while (true) {
            int b = in.read();
            if (b == -1) return bos.size() == 0 ? null : new String(bos.toByteArray(), StandardCharsets.ISO_8859_1);
            if (b == '\n') {
                byte[] arr = bos.toByteArray();
                int len = (prev == '\r' && arr.length > 0) ? arr.length - 1 : arr.length;
                return new String(arr, 0, len, StandardCharsets.ISO_8859_1);
            }
            if (bos.size() < 4096) bos.write(b);
            prev = b;
        }
    }

    private static int parseHttpStatusCode(String statusLine) {
        if (statusLine == null) return 0;
        String[] parts = statusLine.split(" ");
        if (parts.length < 2) return 0;
        try { return Integer.parseInt(parts[1].trim()); } catch (NumberFormatException e) { return 0; }
    }

    private static String readFixedOrAll(InputStream in, int contentLen, int maxBytes) {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int limit = contentLen >= 0 ? Math.min(contentLen, maxBytes) : maxBytes;
            int total = 0;
            while (total < limit) {
                int n = in.read(buf, 0, Math.min(buf.length, limit - total));
                if (n <= 0) break;
                bos.write(buf, 0, n);
                total += n;
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    public RemoteListing fetchRemoteFiles(String rawBaseUrl, String vpath) {
        return fetchRemoteFiles(rawBaseUrl, vpath, "");
    }

    public RemoteListing fetchRemoteFiles(String rawBaseUrl, String vpath, String password) {
        String baseUrl = normalizeBaseUrl(rawBaseUrl);
        try {
            String url = baseUrl + "/api/drive/files";
            if (vpath != null && !vpath.isEmpty()) url += "?path=" + urlEncode(vpath);
            HttpResult res = getJson(url, 10_000, null, buildBasicAuth(password));
            if (res.status == 401) return new RemoteListing("", Collections.emptyList(), "Device requires a shared folder password.");
            if (res.status == 403) return new RemoteListing("", Collections.emptyList(), parseErrorMessage(res.body, "Waiting for folder approval on that device."));
            if (res.status != 200) return new RemoteListing("", Collections.emptyList(), "Could not load files (HTTP " + res.status + ").");
            JSONObject obj = new JSONObject(res.body);
            JSONArray arr = obj.optJSONArray("entries");
            List<RemoteEntry> list = new ArrayList<>();
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject e = arr.optJSONObject(i);
                    if (e == null) continue;
                    list.add(new RemoteEntry(
                            e.optString("name", "file"), e.optString("path", ""),
                            e.optLong("size", 0L), e.optString("kind", "file"),
                            e.optString("mime", "application/octet-stream")
                    ));
                }
            }
            return new RemoteListing(obj.optString("path", ""), list, null);
        } catch (Exception e) {
            return new RemoteListing("", Collections.emptyList(), "Device unreachable on Wi-Fi.");
        }
    }

    public void downloadRemoteFile(final String rawBaseUrl, final String peerName, final RemoteEntry entry) {
        downloadRemoteFile(rawBaseUrl, peerName, entry, "");
    }

    public void downloadRemoteFile(final String rawBaseUrl, final String peerName, final RemoteEntry entry, final String password) {
        final String baseUrl = normalizeBaseUrl(rawBaseUrl);
        final String tid = SecurityUtils.randomToken(10);
        List<FileSpec> files = Collections.singletonList(new FileSpec(entry.name, entry.size, entry.mime, null));
        final TransferItem item = new TransferItem(
                tid, TransferItem.Direction.INCOMING, peerName, "", null,
                files, entry.size, false, TransferItem.State.TRANSFERRING, "Downloading from " + peerName + "…"
        );
        synchronized (lock) { transfers.put(tid, item); }
        notifyTransfers();

        ioPool.execute(() -> {
            SaveTarget target = openDownloadTarget(entry.name, entry.mime);
            if (target == null) {
                item.state = TransferItem.State.FAILED;
                item.message = "Could not save to Downloads/DirectDrop";
                notifyTransfers();
                return;
            }
            HttpURLConnection conn = null;
            try {
                String dlUrl = baseUrl + "/api/drive/download?path=" + urlEncode(entry.path);
                conn = (HttpURLConnection) new URL(dlUrl).openConnection();
                item.activeConn = conn;
                String authHdr = buildBasicAuth(password);
                if (authHdr != null) conn.setRequestProperty("Authorization", authHdr);
                conn.setConnectTimeout(10_000);
                conn.setReadTimeout(120_000);
                int code = conn.getResponseCode();
                if (code != 200) throw new IOException("HTTP " + code);

                long lastNs = System.nanoTime();
                long lastBytes = 0L;
                double emaBps = 0.0;
                long got = 0L;
                try (InputStream is = new BufferedInputStream(conn.getInputStream(), 256 * 1024);
                     OutputStream out = new BufferedOutputStream(target.stream, 256 * 1024)) {
                    byte[] buf = new byte[256 * 1024];
                    int n;
                    while (!item.canceled.get() && (n = is.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        got += n;
                        long nowNs = System.nanoTime();
                        long dtNs = nowNs - lastNs;
                        if (dtNs >= 180_000_000L) {
                            double inst = (got - lastBytes) / (dtNs / 1_000_000_000.0);
                            emaBps = emaBps <= 0.0 ? inst : (emaBps * 0.65 + inst * 0.35);
                            lastNs = nowNs;
                            lastBytes = got;
                            item.transferredBytes = got;
                            item.speedBps = (long) emaBps;
                            item.message = "Downloading · " + item.getPercent() + "%";
                            notifyTransfers();
                        }
                    }
                    if (item.canceled.get()) throw new IOException("Canceled");
                    out.flush();
                }
                target.markComplete();
                item.transferredBytes = got;
                item.completedFiles = 1;
                item.lastSavedUri = target.uri;
                item.lastSavedName = entry.name;
                item.lastSavedMime = target.mime;
                item.state = TransferItem.State.DONE;
                item.message = target.savedLocationLabel;
                persistHistoryIfEnabled();
                notifyTransfers();
            } catch (Exception e) {
                target.deleteOnFailure();
                item.state = item.canceled.get() ? TransferItem.State.CANCELED : TransferItem.State.FAILED;
                item.message = item.canceled.get() ? "Canceled" : "Download failed";
                notifyTransfers();
            } finally {
                item.activeConn = null;
                if (conn != null) conn.disconnect();
            }
        });
    }

    public List<TransferItem> getTransfersSnapshot() {
        List<TransferItem> list;
        synchronized (lock) { list = new ArrayList<>(transfers.values()); }
        Collections.reverse(list);
        return list;
    }

    public List<TransferItem> getPendingOffersSnapshot() {
        List<TransferItem> list = new ArrayList<>();
        synchronized (lock) {
            for (TransferItem t : transfers.values()) {
                if (t.state == TransferItem.State.PENDING_APPROVAL) list.add(t);
            }
        }
        return list;
    }

    public int getActiveCount() {
        int c = 0;
        synchronized (lock) {
            for (TransferItem t : transfers.values()) {
                if (t.state == TransferItem.State.PENDING_APPROVAL || t.state == TransferItem.State.TRANSFERRING) c++;
            }
        }
        return c;
    }

    public void clearCompleted() {
        synchronized (lock) {
            Iterator<Map.Entry<String, TransferItem>> it = transfers.entrySet().iterator();
            while (it.hasNext()) {
                TransferItem.State s = it.next().getValue().state;
                if (s == TransferItem.State.DONE || s == TransferItem.State.DECLINED
                        || s == TransferItem.State.CANCELED || s == TransferItem.State.FAILED) {
                    it.remove();
                }
            }
        }
        persistHistoryIfEnabled();
        notifyTransfers();
    }

    private FileSpec queryUriSpec(Uri uri) {
        String name = null;
        long size = 0L;
        ContentResolver cr = context.getContentResolver();
        if ("content".equals(uri.getScheme())) {
            try (Cursor c = cr.query(uri, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    if (!c.isNull(0)) name = c.getString(0);
                    if (!c.isNull(1)) size = Math.max(0L, c.getLong(1));
                }
            } catch (Exception ignored) {}
        }
        if (name == null || name.trim().isEmpty()) {
            String seg = uri.getLastPathSegment();
            name = (seg != null && seg.contains("/")) ? seg.substring(seg.lastIndexOf('/') + 1) : (seg != null ? seg : "file");
        }
        String cleanName = SecurityUtils.sanitizeFilename(name);
        String mime = cr.getType(uri);
        if (mime == null || mime.trim().isEmpty()) mime = SecurityUtils.classifyFileKind(cleanName, false, null)[1];
        return new FileSpec(cleanName, size, mime, uri);
    }

    private static final class SaveTarget {
        final OutputStream stream;
        final Uri uri;
        final String mime;
        final String savedLocationLabel;
        private final ContentResolver resolver;
        private final File legacyFile;
        private final boolean isMediaStore;

        SaveTarget(OutputStream stream, Uri uri, String mime, String savedLocationLabel,
                   ContentResolver resolver, File legacyFile, boolean isMediaStore) {
            this.stream = stream; this.uri = uri; this.mime = mime;
            this.savedLocationLabel = savedLocationLabel;
            this.resolver = resolver; this.legacyFile = legacyFile;
            this.isMediaStore = isMediaStore;
        }

        void markComplete() {
            if (isMediaStore && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && resolver != null && uri != null) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.MediaColumns.IS_PENDING, 0);
                try { resolver.update(uri, cv, null, null); } catch (Exception ignored) {}
            }
        }

        void deleteOnFailure() {
            if (resolver != null && uri != null) {
                try {
                    if (isMediaStore) resolver.delete(uri, null, null);
                    else DocumentsContract.deleteDocument(resolver, uri);
                } catch (Exception ignored) {}
            } else if (legacyFile != null) {
                legacyFile.delete();
            }
        }
    }

    private SaveTarget openDownloadTarget(String rawName, String mime) {
        String safeName = SecurityUtils.sanitizeFilename(rawName);
        String safeMime = (mime != null && !mime.trim().isEmpty()) ? mime : "application/octet-stream";
        ContentResolver cr = context.getContentResolver();

        // 1. Custom SAF save folder if configured in Settings
        Uri customTree = PrefsStore.getSaveFolderUri(context);
        if (customTree != null) {
            try {
                String docId = DocumentsContract.getTreeDocumentId(customTree);
                Uri parentDoc = DocumentsContract.buildDocumentUriUsingTree(customTree, docId);
                Uri created = DocumentsContract.createDocument(cr, parentDoc, safeMime, safeName);
                if (created != null) {
                    OutputStream os = cr.openOutputStream(created, "w");
                    if (os != null) {
                        String lbl = PrefsStore.getSaveFolderLabel(context);
                        return new SaveTarget(os, created, safeMime,
                                "Saved to " + (lbl != null ? lbl : "custom folder"), cr, null, false);
                    }
                    try { DocumentsContract.deleteDocument(cr, created); } catch (Exception ignored) {}
                }
            } catch (Exception ignored) {
                // Fall back to MediaStore Downloads if custom folder permission was revoked
            }
        }

        // 2. Android 10+ MediaStore (Gallery Pictures/Movies when enabled, otherwise Downloads/DirectDrop)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                String kind = SecurityUtils.classifyFileKind(safeName, false, safeMime)[0];
                boolean toGallery = PrefsStore.isSaveToGalleryEnabled(context);
                Uri collection;
                String relPath;
                String label;
                if (toGallery && "image".equals(kind)) {
                    collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
                    relPath = Environment.DIRECTORY_PICTURES + "/DirectDrop";
                    label = "Saved to Gallery (Pictures/DirectDrop)";
                } else if (toGallery && "video".equals(kind)) {
                    collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
                    relPath = Environment.DIRECTORY_MOVIES + "/DirectDrop";
                    label = "Saved to Gallery (Movies/DirectDrop)";
                } else {
                    collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
                    relPath = Environment.DIRECTORY_DOWNLOADS + "/DirectDrop";
                    label = "Saved to Downloads/DirectDrop";
                }
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.MediaColumns.DISPLAY_NAME, safeName);
                cv.put(MediaStore.MediaColumns.MIME_TYPE, safeMime);
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH, relPath);
                cv.put(MediaStore.MediaColumns.IS_PENDING, 1);
                Uri uri = cr.insert(collection, cv);
                if (uri == null) return null;
                OutputStream os = cr.openOutputStream(uri);
                if (os == null) { cr.delete(uri, null, null); return null; }
                return new SaveTarget(os, uri, safeMime, label, cr, null, true);
            } catch (Exception e) { return null; }
        }

        // 3. Legacy API 26-28 fallback
        try {
            File dir = new File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "DirectDrop");
            if (!dir.exists()) dir.mkdirs();
            File f = new File(dir, safeName);
            int idx = 1;
            int dot = safeName.lastIndexOf('.');
            String stem = dot > 0 ? safeName.substring(0, dot) : safeName;
            String ext = dot > 0 ? safeName.substring(dot) : "";
            while (f.exists() && idx < 999) { f = new File(dir, stem + " (" + idx + ")" + ext); idx++; }
            return new SaveTarget(new FileOutputStream(f), Uri.fromFile(f), safeMime,
                    "Saved to Downloads/DirectDrop", null, f, false);
        } catch (Exception e) { return null; }
    }

    private static final class HttpResult {
        final int status;
        final String body;
        HttpResult(int status, String body) { this.status = status; this.body = body; }
    }

    private static HttpResult postJson(String urlStr, String json) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(8_000);
        conn.setReadTimeout(15_000);
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        conn.setFixedLengthStreamingMode(bytes.length);
        try (OutputStream out = conn.getOutputStream()) { out.write(bytes); }
        int code = conn.getResponseCode();
        String resp = readStreamQuiet(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
        conn.disconnect();
        return new HttpResult(code, resp);
    }

    private static String buildBasicAuth(String password) {
        if (password == null || password.isEmpty()) return null;
        String raw = "directdrop:" + password;
        return "Basic " + Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private static HttpResult getJson(String urlStr, int readTimeoutMs, TransferItem track) throws IOException {
        return getJson(urlStr, readTimeoutMs, track, null);
    }

    private static HttpResult getJson(String urlStr, int readTimeoutMs, TransferItem track, String authHeader) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        if (track != null) track.activeConn = conn;
        conn.setRequestMethod("GET");
        if (authHeader != null) conn.setRequestProperty("Authorization", authHeader);
        conn.setConnectTimeout(8_000);
        conn.setReadTimeout(readTimeoutMs);
        try {
            int code = conn.getResponseCode();
            String resp = readStreamQuiet(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
            return new HttpResult(code, resp);
        } finally {
            if (track != null) track.activeConn = null;
            conn.disconnect();
        }
    }

    private static String readStreamQuiet(InputStream is) {
        if (is == null) return "";
        try (InputStream s = is) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = s.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) { return ""; }
    }

    private static String parseErrorMessage(String jsonBody, String fallback) {
        try {
            String msg = new JSONObject(jsonBody).optString("error", "");
            return msg.isEmpty() ? fallback : msg;
        } catch (Exception e) { return fallback; }
    }

    private static String friendlyError(Exception e) {
        if (e == null || e.getMessage() == null || e.getMessage().trim().isEmpty()) return "Connection failed";
        String m = e.getMessage();
        if (m.contains("ECONNREFUSED") || m.contains("failed to connect")) return "Device is offline or unreachable";
        if (m.contains("SocketTimeout") || m.contains("timed out")) return "Connection timed out";
        return m;
    }

    private static String urlEncode(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return s; }
    }

    public static String normalizeBaseUrl(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://" + s;
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        String hostPort = s.substring(s.indexOf("://") + 3);
        int slash = hostPort.indexOf('/');
        if (slash >= 0) {
            s = s.substring(0, s.indexOf("://") + 3 + slash);
            hostPort = hostPort.substring(0, slash);
        }
        if (!hostPort.matches(".*:\\d+$")) s = s + ":" + PrefsStore.DEFAULT_PORT;
        return s;
    }
}
