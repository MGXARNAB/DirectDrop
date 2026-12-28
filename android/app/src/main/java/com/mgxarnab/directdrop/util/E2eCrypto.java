package com.mgxarnab.directdrop.util;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

public final class E2eCrypto {
    public static final String PROTOCOL_ID = "dd-e2e-v1";
    private static final byte[] MAGIC = new byte[]{'D', 'D', 'E', '1'};
    private static final byte[] HKDF_INFO = "DirectDrop-E2E-v1".getBytes(StandardCharsets.UTF_8);
    public static final int CHUNK_SIZE = 256 * 1024;
    private static final int FRAME_HEADER_LEN = 20; // seq(4) + ctLen(4) + iv(12)
    private static final int MAX_CIPHER_FRAME = CHUNK_SIZE + 64;
    private static final int IV_LEN = 12;
    private static final int TAG_BITS = 128;
    private static final int EOF_SEQ = 0xFFFFFFFF;
    private static final int PIPE_DEPTH = 3;
    private static final SecureRandom RNG = new SecureRandom();

    private static final ExecutorService PIPE_POOL = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "dd-crypto-pipe");
        t.setDaemon(true);
        return t;
    });

    public interface ProgressCallback {
        void onProgress(long bytesDone);
    }

    private static final class PipeBlock {
        final byte[] buf;
        int len;
        int plainLen;
        boolean eof;

        PipeBlock(int cap) {
            this.buf = new byte[cap];
        }
    }

    private E2eCrypto() {}

    public static KeyPair generateEphemeralKeyPair() throws GeneralSecurityException {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"), RNG);
        return kpg.generateKeyPair();
    }

    public static String encodePublicKeyB64(PublicKey pub) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(pub.getEncoded());
    }

    public static byte[] deriveSessionKey(KeyPair ownKeyPair, String peerSpkiB64, String offerId)
            throws GeneralSecurityException {
        byte[] peerSpki = Base64.getUrlDecoder().decode(peerSpkiB64);
        PublicKey peerPub = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(peerSpki));
        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(ownKeyPair.getPrivate());
        ka.doPhase(peerPub, true);
        byte[] sharedSecret = ka.generateSecret();
        return hkdfSha256(sharedSecret, offerId.getBytes(StandardCharsets.UTF_8), HKDF_INFO, 32);
    }

    public static byte[] hkdfSha256(byte[] ikm, byte[] salt, byte[] info, int len) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(salt, "HmacSHA256"));
        byte[] prk = mac.doFinal(ikm);

        byte[] out = new byte[len];
        byte[] prev = new byte[0];
        int offset = 0;
        int counter = 1;
        while (offset < len) {
            mac.init(new SecretKeySpec(prk, "HmacSHA256"));
            mac.update(prev);
            mac.update(info);
            mac.update((byte) counter);
            prev = mac.doFinal();
            int copyLen = Math.min(prev.length, len - offset);
            System.arraycopy(prev, 0, out, offset, copyLen);
            offset += copyLen;
            counter++;
        }
        return out;
    }

    /**
     * Pipelined DDE1 encryption: worker reads and encrypts into pooled buffers
     * while the caller writes contiguous frames to the socket concurrently.
     */
    public static long encryptStream(final InputStream plainIn, final OutputStream cipherOut, final byte[] aesKey,
                                     final String offerId, final int fileIndex, final AtomicBoolean canceled,
                                     final ProgressCallback progress) throws IOException, GeneralSecurityException {
        final SecretKeySpec keySpec = new SecretKeySpec(aesKey, "AES");
        final byte[] aadPrefix = (offerId + ":" + fileIndex + ":").getBytes(StandardCharsets.UTF_8);
        final byte[] eofPrefix = (offerId + ":" + fileIndex + ":EOF:").getBytes(StandardCharsets.UTF_8);

        final ArrayBlockingQueue<PipeBlock> freeQ = new ArrayBlockingQueue<>(PIPE_DEPTH);
        final ArrayBlockingQueue<PipeBlock> readyQ = new ArrayBlockingQueue<>(PIPE_DEPTH);
        for (int i = 0; i < PIPE_DEPTH; i++) {
            freeQ.add(new PipeBlock(FRAME_HEADER_LEN + MAX_CIPHER_FRAME));
        }

        final AtomicBoolean aborted = new AtomicBoolean(false);
        final AtomicReference<Throwable> workerErr = new AtomicReference<>(null);

        Future<?> producer = PIPE_POOL.submit(() -> {
            try {
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                byte[] plainBuf = new byte[CHUNK_SIZE];
                byte[] iv = new byte[IV_LEN];
                // 8-byte random stream prefix + 4-byte counter guarantees unique 96-bit nonces
                byte[] prefix = new byte[8];
                RNG.nextBytes(prefix);
                System.arraycopy(prefix, 0, iv, 0, 8);
                int seq = 0;

                while (!aborted.get()) {
                    if (canceled != null && canceled.get()) {
                        workerErr.compareAndSet(null, new IOException("Transfer canceled"));
                        aborted.set(true);
                        return;
                    }
                    int n = readUpTo(plainIn, plainBuf);
                    if (n <= 0) break;

                    PipeBlock blk = takeBlock(freeQ, aborted, canceled);
                    if (blk == null) return;

                    putIntBE(iv, 8, seq);
                    cipher.init(Cipher.ENCRYPT_MODE, keySpec, new GCMParameterSpec(TAG_BITS, iv));
                    cipher.updateAAD(aadPrefix);
                    cipher.updateAAD(Integer.toString(seq).getBytes(StandardCharsets.US_ASCII));
                    int ctLen = cipher.doFinal(plainBuf, 0, n, blk.buf, FRAME_HEADER_LEN);

                    putIntBE(blk.buf, 0, seq);
                    putIntBE(blk.buf, 4, ctLen);
                    System.arraycopy(iv, 0, blk.buf, 8, IV_LEN);
                    blk.len = FRAME_HEADER_LEN + ctLen;
                    blk.plainLen = n;
                    blk.eof = false;

                    if (!offerBlock(readyQ, blk, aborted, canceled)) return;
                    seq++;
                }

                if (aborted.get()) return;
                if (canceled != null && canceled.get()) {
                    workerErr.compareAndSet(null, new IOException("Transfer canceled"));
                    aborted.set(true);
                    return;
                }

                PipeBlock eofBlk = takeBlock(freeQ, aborted, canceled);
                if (eofBlk == null) return;
                putIntBE(iv, 8, EOF_SEQ);
                cipher.init(Cipher.ENCRYPT_MODE, keySpec, new GCMParameterSpec(TAG_BITS, iv));
                cipher.updateAAD(eofPrefix);
                cipher.updateAAD(Integer.toString(seq).getBytes(StandardCharsets.US_ASCII));
                int tagLen = cipher.doFinal(new byte[0], 0, 0, eofBlk.buf, FRAME_HEADER_LEN);

                putIntBE(eofBlk.buf, 0, EOF_SEQ);
                putIntBE(eofBlk.buf, 4, tagLen);
                System.arraycopy(iv, 0, eofBlk.buf, 8, IV_LEN);
                eofBlk.len = FRAME_HEADER_LEN + tagLen;
                eofBlk.plainLen = 0;
                eofBlk.eof = true;
                offerBlock(readyQ, eofBlk, aborted, canceled);
            } catch (Throwable t) {
                workerErr.compareAndSet(null, t);
                aborted.set(true);
            }
        });

        long totalPlain = 0L;
        try {
            cipherOut.write(MAGIC, 0, MAGIC.length);
            while (true) {
                if (canceled != null && canceled.get()) throw new IOException("Transfer canceled");
                PipeBlock blk = readyQ.poll(80L, TimeUnit.MILLISECONDS);
                if (blk == null) {
                    if (aborted.get()) {
                        rethrowWorkerError(workerErr.get());
                        throw new IOException("Transfer canceled");
                    }
                    continue;
                }
                cipherOut.write(blk.buf, 0, blk.len);
                boolean isEof = blk.eof;
                int plainLen = blk.plainLen;
                freeQ.offer(blk);

                if (isEof) break;
                totalPlain += plainLen;
                if (progress != null) progress.onProgress(totalPlain);
            }
            cipherOut.flush();
            rethrowWorkerError(workerErr.get());
            return totalPlain;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            aborted.set(true);
            throw new IOException("Transfer interrupted");
        } catch (IOException | GeneralSecurityException e) {
            aborted.set(true);
            throw e;
        } finally {
            aborted.set(true);
            producer.cancel(true);
            try { producer.get(1L, TimeUnit.SECONDS); } catch (Exception ignored) {}
        }
    }

    /**
     * Pipelined DDE1 decryption: caller reads and decrypts frames from the socket
     * while a background writer flushes plaintext blocks to storage concurrently.
     */
    public static long decryptStream(final InputStream cipherIn, final OutputStream plainOut, final byte[] aesKey,
                                     final String offerId, final int fileIndex, final AtomicBoolean canceled,
                                     final ProgressCallback progress) throws IOException, GeneralSecurityException {
        final SecretKeySpec keySpec = new SecretKeySpec(aesKey, "AES");
        final byte[] aadPrefix = (offerId + ":" + fileIndex + ":").getBytes(StandardCharsets.UTF_8);
        final byte[] eofPrefix = (offerId + ":" + fileIndex + ":EOF:").getBytes(StandardCharsets.UTF_8);

        byte[] magic = new byte[4];
        readFully(cipherIn, magic, 0, 4);
        for (int i = 0; i < 4; i++) {
            if (magic[i] != MAGIC[i]) throw new IOException("Invalid encrypted stream header");
        }

        final ArrayBlockingQueue<PipeBlock> freeQ = new ArrayBlockingQueue<>(PIPE_DEPTH);
        final ArrayBlockingQueue<PipeBlock> writeQ = new ArrayBlockingQueue<>(PIPE_DEPTH);
        for (int i = 0; i < PIPE_DEPTH; i++) {
            freeQ.add(new PipeBlock(CHUNK_SIZE + 32));
        }

        final AtomicBoolean aborted = new AtomicBoolean(false);
        final AtomicReference<Throwable> writerErr = new AtomicReference<>(null);

        Future<?> writer = PIPE_POOL.submit(() -> {
            try {
                while (true) {
                    PipeBlock blk = writeQ.poll(80L, TimeUnit.MILLISECONDS);
                    if (blk == null) {
                        if (aborted.get()) return;
                        continue;
                    }
                    if (blk.eof) {
                        plainOut.flush();
                        freeQ.offer(blk);
                        return;
                    }
                    if (blk.len > 0) {
                        plainOut.write(blk.buf, 0, blk.len);
                    }
                    freeQ.offer(blk);
                }
            } catch (Throwable t) {
                writerErr.compareAndSet(null, t);
                aborted.set(true);
            }
        });

        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            byte[] hdr = new byte[FRAME_HEADER_LEN];
            byte[] iv = new byte[IV_LEN];
            byte[] ctBuf = new byte[MAX_CIPHER_FRAME];
            int expectedSeq = 0;
            long totalPlain = 0L;

            while (true) {
                if (canceled != null && canceled.get()) throw new IOException("Transfer canceled");
                if (aborted.get()) rethrowWorkerError(writerErr.get());

                readFully(cipherIn, hdr, 0, FRAME_HEADER_LEN);
                int seq = getIntBE(hdr, 0);
                int ctLen = getIntBE(hdr, 4);
                if (ctLen < 16 || ctLen > MAX_CIPHER_FRAME) {
                    throw new IOException("Invalid encrypted frame size");
                }
                System.arraycopy(hdr, 8, iv, 0, IV_LEN);
                readFully(cipherIn, ctBuf, 0, ctLen);

                cipher.init(Cipher.DECRYPT_MODE, keySpec, new GCMParameterSpec(TAG_BITS, iv));
                if (seq == EOF_SEQ) {
                    cipher.updateAAD(eofPrefix);
                    cipher.updateAAD(Integer.toString(expectedSeq).getBytes(StandardCharsets.US_ASCII));
                    cipher.doFinal(ctBuf, 0, ctLen);

                    PipeBlock eofBlk = takeBlock(freeQ, aborted, canceled);
                    if (eofBlk == null) {
                        rethrowWorkerError(writerErr.get());
                        throw new IOException("Transfer canceled");
                    }
                    eofBlk.len = 0;
                    eofBlk.eof = true;
                    if (!offerBlock(writeQ, eofBlk, aborted, canceled)) {
                        rethrowWorkerError(writerErr.get());
                        throw new IOException("Transfer canceled");
                    }
                    break;
                }
                if (seq != expectedSeq) {
                    throw new IOException("Out-of-order encrypted frame");
                }
                cipher.updateAAD(aadPrefix);
                cipher.updateAAD(Integer.toString(seq).getBytes(StandardCharsets.US_ASCII));

                PipeBlock ptBlk = takeBlock(freeQ, aborted, canceled);
                if (ptBlk == null) {
                    rethrowWorkerError(writerErr.get());
                    throw new IOException("Transfer canceled");
                }
                int ptLen = cipher.doFinal(ctBuf, 0, ctLen, ptBlk.buf, 0);
                ptBlk.len = ptLen;
                ptBlk.eof = false;
                if (!offerBlock(writeQ, ptBlk, aborted, canceled)) {
                    rethrowWorkerError(writerErr.get());
                    throw new IOException("Transfer canceled");
                }

                totalPlain += ptLen;
                expectedSeq++;
                if (progress != null) progress.onProgress(totalPlain);
            }

            try {
                writer.get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Transfer interrupted");
            } catch (Exception e) {
                throw new IOException("Disk write failed", e);
            }
            rethrowWorkerError(writerErr.get());
            return totalPlain;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            aborted.set(true);
            writer.cancel(true);
            throw new IOException("Transfer interrupted");
        } catch (IOException | GeneralSecurityException e) {
            aborted.set(true);
            writer.cancel(true);
            throw e;
        } finally {
            aborted.set(true);
            try { writer.get(1L, TimeUnit.SECONDS); } catch (Exception ignored) {}
        }
    }

    private static PipeBlock takeBlock(ArrayBlockingQueue<PipeBlock> q, AtomicBoolean aborted, AtomicBoolean canceled)
            throws InterruptedException {
        while (!aborted.get()) {
            if (canceled != null && canceled.get()) return null;
            PipeBlock b = q.poll(80L, TimeUnit.MILLISECONDS);
            if (b != null) return b;
        }
        return null;
    }

    private static boolean offerBlock(ArrayBlockingQueue<PipeBlock> q, PipeBlock blk,
                                      AtomicBoolean aborted, AtomicBoolean canceled) throws InterruptedException {
        while (!aborted.get()) {
            if (canceled != null && canceled.get()) return false;
            if (q.offer(blk, 80L, TimeUnit.MILLISECONDS)) return true;
        }
        return false;
    }

    private static void rethrowWorkerError(Throwable t) throws IOException, GeneralSecurityException {
        if (t == null) return;
        if (t instanceof IOException) throw (IOException) t;
        if (t instanceof GeneralSecurityException) throw (GeneralSecurityException) t;
        throw new IOException(t.getMessage() != null ? t.getMessage() : "Transfer I/O error", t);
    }

    private static void putIntBE(byte[] b, int off, int v) {
        b[off] = (byte) (v >>> 24);
        b[off + 1] = (byte) (v >>> 16);
        b[off + 2] = (byte) (v >>> 8);
        b[off + 3] = (byte) v;
    }

    private static int getIntBE(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24)
                | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8)
                | (b[off + 3] & 0xFF);
    }

    private static void readFully(InputStream in, byte[] buf, int off, int len) throws IOException {
        int pos = off;
        int end = off + len;
        while (pos < end) {
            int n = in.read(buf, pos, end - pos);
            if (n < 0) throw new EOFException("Unexpected end of encrypted stream");
            pos += n;
        }
    }

    private static int readUpTo(InputStream in, byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n <= 0) break;
            off += n;
        }
        return off;
    }
}
