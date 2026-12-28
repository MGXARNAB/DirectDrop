package com.mgxarnab.directdrop.util;

import java.io.DataInputStream;
import java.io.DataOutputStream;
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
import java.util.concurrent.atomic.AtomicBoolean;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

public final class E2eCrypto {
    public static final String PROTOCOL_ID = "dd-e2e-v1";
    private static final byte[] MAGIC = new byte[]{'D', 'D', 'E', '1'};
    private static final byte[] HKDF_INFO = "DirectDrop-E2E-v1".getBytes(StandardCharsets.UTF_8);
    private static final int CHUNK_SIZE = 256 * 1024;
    private static final int MAX_CIPHER_FRAME = CHUNK_SIZE + 64;
    private static final int IV_LEN = 12;
    private static final int TAG_BITS = 128;
    private static final int EOF_SEQ = 0xFFFFFFFF;
    private static final SecureRandom RNG = new SecureRandom();

    public interface ProgressCallback {
        void onProgress(long bytesDone);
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

    public static long encryptStream(InputStream plainIn, OutputStream cipherOut, byte[] aesKey,
                                     String offerId, int fileIndex, AtomicBoolean canceled,
                                     ProgressCallback progress) throws IOException, GeneralSecurityException {
        SecretKeySpec keySpec = new SecretKeySpec(aesKey, "AES");
        DataOutputStream dos = new DataOutputStream(cipherOut);
        dos.write(MAGIC);

        byte[] plainBuf = new byte[CHUNK_SIZE];
        byte[] iv = new byte[IV_LEN];
        int seq = 0;
        long totalPlain = 0L;

        while (true) {
            if (canceled != null && canceled.get()) throw new IOException("Transfer canceled");
            int n = readUpTo(plainIn, plainBuf);
            if (n <= 0) break;

            RNG.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD((offerId + ":" + fileIndex + ":" + seq).getBytes(StandardCharsets.UTF_8));
            byte[] ct = cipher.doFinal(plainBuf, 0, n);

            dos.writeInt(seq);
            dos.writeInt(ct.length);
            dos.write(iv);
            dos.write(ct);

            seq++;
            totalPlain += n;
            if (progress != null) progress.onProgress(totalPlain);
        }

        if (canceled != null && canceled.get()) throw new IOException("Transfer canceled");
        RNG.nextBytes(iv);
        Cipher eofCipher = Cipher.getInstance("AES/GCM/NoPadding");
        eofCipher.init(Cipher.ENCRYPT_MODE, keySpec, new GCMParameterSpec(TAG_BITS, iv));
        eofCipher.updateAAD((offerId + ":" + fileIndex + ":EOF:" + seq).getBytes(StandardCharsets.UTF_8));
        byte[] eofTag = eofCipher.doFinal(new byte[0]);
        dos.writeInt(EOF_SEQ);
        dos.writeInt(eofTag.length);
        dos.write(iv);
        dos.write(eofTag);
        dos.flush();
        return totalPlain;
    }

    public static long decryptStream(InputStream cipherIn, OutputStream plainOut, byte[] aesKey,
                                     String offerId, int fileIndex, AtomicBoolean canceled,
                                     ProgressCallback progress) throws IOException, GeneralSecurityException {
        SecretKeySpec keySpec = new SecretKeySpec(aesKey, "AES");
        DataInputStream dis = new DataInputStream(cipherIn);

        byte[] magic = new byte[4];
        dis.readFully(magic);
        for (int i = 0; i < 4; i++) {
            if (magic[i] != MAGIC[i]) throw new IOException("Invalid encrypted stream header");
        }

        byte[] iv = new byte[IV_LEN];
        int expectedSeq = 0;
        long totalPlain = 0L;

        while (true) {
            if (canceled != null && canceled.get()) throw new IOException("Transfer canceled");
            int seq = dis.readInt();
            int ctLen = dis.readInt();
            if (ctLen < 16 || ctLen > MAX_CIPHER_FRAME) {
                throw new IOException("Invalid encrypted frame size");
            }
            dis.readFully(iv);
            byte[] ct = new byte[ctLen];
            dis.readFully(ct);

            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, keySpec, new GCMParameterSpec(TAG_BITS, iv));
            if (seq == EOF_SEQ) {
                cipher.updateAAD((offerId + ":" + fileIndex + ":EOF:" + expectedSeq).getBytes(StandardCharsets.UTF_8));
                cipher.doFinal(ct);
                plainOut.flush();
                return totalPlain;
            }
            if (seq != expectedSeq) {
                throw new IOException("Out-of-order encrypted frame");
            }
            cipher.updateAAD((offerId + ":" + fileIndex + ":" + seq).getBytes(StandardCharsets.UTF_8));
            byte[] pt = cipher.doFinal(ct);
            if (pt.length > 0) {
                plainOut.write(pt);
                totalPlain += pt.length;
                if (progress != null) progress.onProgress(totalPlain);
            }
            expectedSeq++;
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
