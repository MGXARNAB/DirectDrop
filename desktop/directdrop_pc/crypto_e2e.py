"""Wire-compatible dd-e2e-v1 E2E encryption matching DirectDrop Android (E2eCrypto.java).

Wire format:
  MAGIC = b"DDE1"
  frames: uint32_be(seq) | uint32_be(len(ct_and_tag)) | iv(12B) | ct_and_tag
  EOF:    uint32_be(0xFFFFFFFF) | uint32_be(16) | iv(12B) | gcm_tag(16B)
"""

from __future__ import annotations

import base64
import ctypes
import ctypes.util
import hashlib
import hmac
import os
import queue
import secrets
import struct
import sys
import threading
from typing import Callable, Optional, Tuple

PROTOCOL_ID = "dd-e2e-v1"
MAGIC = b"DDE1"
HKDF_INFO = b"DirectDrop-E2E-v1"
CHUNK_SIZE = 256 * 1024
MAX_CIPHER_FRAME = CHUNK_SIZE + 64
IV_LEN = 12
TAG_LEN = 16
EOF_SEQ = 0xFFFFFFFF
_PIPE_DEPTH = 3

# X.509 SPKI DER header for uncompressed secp256r1 public key (26B + 65B = 91B)
_P256_SPKI_PREFIX = bytes.fromhex("3059301306072a8648ce3d020106082a8648ce3d030107034200")

_P256_P = 0xFFFFFFFF00000001000000000000000000000000FFFFFFFFFFFFFFFFFFFFFFFF
_P256_A = (_P256_P - 3)
_P256_B = 0x5AC635D8AA3A93E7B3EBBD55769886BC651D06B0CC53B0F63BCE3C3E27D2604B
_P256_N = 0xFFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551
_P256_GX = 0x6B17D1F2E12C4247F8BCE6E563A440F277037D812DEB33A0F4A13945D898C296
_P256_GY = 0x4FE342E2FE1A7F9B8EE7EB4A7C0F9E162BCE33576B315ECECBB6406837BF51F5

try:
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM as _CryptoAESGCM
    _HAS_CRYPTOGRAPHY = True
except Exception:
    _CryptoAESGCM = None
    _HAS_CRYPTOGRAPHY = False

def _load_libcrypto():
    candidates = []
    if sys.platform == "win32":
        py_dir = os.path.dirname(sys.executable)
        dll_dir = os.path.join(py_dir, "DLLs")
        for base in (dll_dir, py_dir):
            for name in ("libcrypto-3-x64.dll", "libcrypto-3.dll", "libcrypto-1_1-x64.dll", "libcrypto-1_1.dll"):
                p = os.path.join(base, name)
                if os.path.isfile(p):
                    candidates.append(p)
        for name in ("libcrypto-3-x64.dll", "libcrypto-3.dll", "libcrypto-1_1-x64.dll"):
            candidates.append(name)
    elif sys.platform == "darwin":
        candidates.extend(["libcrypto.3.dylib", "libcrypto.1.1.dylib", "/opt/homebrew/opt/openssl@3/lib/libcrypto.dylib"])
    else:
        found = ctypes.util.find_library("crypto")
        if found:
            candidates.append(found)
        candidates.extend(["libcrypto.so.3", "libcrypto.so.1.1", "libcrypto.so"])

    for cand in candidates:
        try:
            lib = ctypes.CDLL(cand)
            lib.EVP_CIPHER_CTX_new.restype = ctypes.c_void_p
            lib.EVP_CIPHER_CTX_free.argtypes = [ctypes.c_void_p]
            lib.EVP_CIPHER_CTX_reset.argtypes = [ctypes.c_void_p]
            lib.EVP_aes_256_gcm.restype = ctypes.c_void_p
            lib.EVP_EncryptInit_ex.argtypes = [ctypes.c_void_p, ctypes.c_void_p, ctypes.c_void_p, ctypes.c_char_p, ctypes.c_char_p]
            lib.EVP_EncryptUpdate.argtypes = [ctypes.c_void_p, ctypes.c_char_p, ctypes.POINTER(ctypes.c_int), ctypes.c_char_p, ctypes.c_int]
            lib.EVP_EncryptFinal_ex.argtypes = [ctypes.c_void_p, ctypes.c_char_p, ctypes.POINTER(ctypes.c_int)]
            lib.EVP_DecryptInit_ex.argtypes = [ctypes.c_void_p, ctypes.c_void_p, ctypes.c_void_p, ctypes.c_char_p, ctypes.c_char_p]
            lib.EVP_DecryptUpdate.argtypes = [ctypes.c_void_p, ctypes.c_char_p, ctypes.POINTER(ctypes.c_int), ctypes.c_char_p, ctypes.c_int]
            lib.EVP_DecryptFinal_ex.argtypes = [ctypes.c_void_p, ctypes.c_char_p, ctypes.POINTER(ctypes.c_int)]
            lib.EVP_CIPHER_CTX_ctrl.argtypes = [ctypes.c_void_p, ctypes.c_int, ctypes.c_int, ctypes.c_void_p]
            return lib
        except Exception:
            continue
    return None

_LIBCRYPTO = None if _HAS_CRYPTOGRAPHY else _load_libcrypto()
_EVP_CTRL_GCM_SET_IVLEN = 0x9
_EVP_CTRL_GCM_GET_TAG = 0x10
_EVP_CTRL_GCM_SET_TAG = 0x11

class _OpenSslStreamCipher:
    """Reuses a single EVP_CIPHER_CTX and output buffer across all chunks in a stream."""

    def __init__(self, key: bytes, encrypt: bool):
        lib = _LIBCRYPTO
        if lib is None:
            raise RuntimeError("No AES-256-GCM backend available; install cryptography or OpenSSL")
        self._lib = lib
        self._key = key
        self._encrypt = encrypt
        self._cipher = lib.EVP_aes_256_gcm()
        self._ctx = lib.EVP_CIPHER_CTX_new()
        if not self._ctx:
            raise RuntimeError("EVP_CIPHER_CTX_new failed")
        self._buf = ctypes.create_string_buffer(MAX_CIPHER_FRAME + 32)
        self._fin = ctypes.create_string_buffer(16)
        self._tag = ctypes.create_string_buffer(TAG_LEN)
        self._out_len = ctypes.c_int(0)
        self._fin_len = ctypes.c_int(0)

    def close(self) -> None:
        if self._ctx:
            self._lib.EVP_CIPHER_CTX_free(self._ctx)
            self._ctx = None

    def encrypt(self, iv: bytes, plaintext: bytes, aad: bytes) -> bytes:
        lib = self._lib
        ctx = self._ctx
        lib.EVP_CIPHER_CTX_reset(ctx)
        if lib.EVP_EncryptInit_ex(ctx, self._cipher, None, None, None) != 1:
            raise RuntimeError("EVP_EncryptInit_ex failed")
        if lib.EVP_CIPHER_CTX_ctrl(ctx, _EVP_CTRL_GCM_SET_IVLEN, len(iv), None) != 1:
            raise RuntimeError("EVP_CTRL_GCM_SET_IVLEN failed")
        if lib.EVP_EncryptInit_ex(ctx, None, None, self._key, iv) != 1:
            raise RuntimeError("EVP_EncryptInit_ex key/iv failed")
        if aad:
            if lib.EVP_EncryptUpdate(ctx, None, ctypes.byref(self._out_len), aad, len(aad)) != 1:
                raise RuntimeError("EVP_EncryptUpdate AAD failed")
        ct_total = 0
        if plaintext:
            if len(plaintext) + 16 > len(self._buf):
                self._buf = ctypes.create_string_buffer(len(plaintext) + 32)
            if lib.EVP_EncryptUpdate(ctx, self._buf, ctypes.byref(self._out_len), plaintext, len(plaintext)) != 1:
                raise RuntimeError("EVP_EncryptUpdate plaintext failed")
            ct_total = self._out_len.value
        if lib.EVP_EncryptFinal_ex(ctx, self._fin, ctypes.byref(self._fin_len)) != 1:
            raise RuntimeError("EVP_EncryptFinal_ex failed")
        if lib.EVP_CIPHER_CTX_ctrl(ctx, _EVP_CTRL_GCM_GET_TAG, TAG_LEN, self._tag) != 1:
            raise RuntimeError("EVP_CTRL_GCM_GET_TAG failed")
        fin_n = self._fin_len.value
        if fin_n:
            return self._buf.raw[:ct_total] + self._fin.raw[:fin_n] + self._tag.raw
        return self._buf.raw[:ct_total] + self._tag.raw

    def decrypt(self, iv: bytes, ct_and_tag: bytes, aad: bytes) -> bytes:
        if len(ct_and_tag) < TAG_LEN:
            raise ValueError("Ciphertext too short")
        lib = self._lib
        ctx = self._ctx
        ct = ct_and_tag[:-TAG_LEN]
        tag = ct_and_tag[-TAG_LEN:]
        lib.EVP_CIPHER_CTX_reset(ctx)
        if lib.EVP_DecryptInit_ex(ctx, self._cipher, None, None, None) != 1:
            raise RuntimeError("EVP_DecryptInit_ex failed")
        if lib.EVP_CIPHER_CTX_ctrl(ctx, _EVP_CTRL_GCM_SET_IVLEN, len(iv), None) != 1:
            raise RuntimeError("EVP_CTRL_GCM_SET_IVLEN failed")
        if lib.EVP_DecryptInit_ex(ctx, None, None, self._key, iv) != 1:
            raise RuntimeError("EVP_DecryptInit_ex key/iv failed")
        if aad:
            if lib.EVP_DecryptUpdate(ctx, None, ctypes.byref(self._out_len), aad, len(aad)) != 1:
                raise RuntimeError("EVP_DecryptUpdate AAD failed")
        pt_total = 0
        if ct:
            if len(ct) + 16 > len(self._buf):
                self._buf = ctypes.create_string_buffer(len(ct) + 32)
            if lib.EVP_DecryptUpdate(ctx, self._buf, ctypes.byref(self._out_len), ct, len(ct)) != 1:
                raise RuntimeError("EVP_DecryptUpdate ct failed")
            pt_total = self._out_len.value
        ctypes.memmove(self._tag, tag, TAG_LEN)
        if lib.EVP_CIPHER_CTX_ctrl(ctx, _EVP_CTRL_GCM_SET_TAG, TAG_LEN, self._tag) != 1:
            raise RuntimeError("EVP_CTRL_GCM_SET_TAG failed")
        if lib.EVP_DecryptFinal_ex(ctx, self._fin, ctypes.byref(self._fin_len)) != 1:
            raise ValueError("AES-GCM authentication tag verification failed")
        fin_n = self._fin_len.value
        if fin_n:
            return self._buf.raw[:pt_total] + self._fin.raw[:fin_n]
        return self._buf.raw[:pt_total]

def _make_cipher(key: bytes, encrypt: bool):
    if _HAS_CRYPTOGRAPHY and _CryptoAESGCM is not None:
        return _CryptoAESGCM(key), False
    return _OpenSslStreamCipher(key, encrypt), True

def aes_gcm_encrypt(key: bytes, iv: bytes, plaintext: bytes, aad: bytes) -> bytes:
    if _HAS_CRYPTOGRAPHY and _CryptoAESGCM is not None:
        return _CryptoAESGCM(key).encrypt(iv, plaintext, aad)
    c = _OpenSslStreamCipher(key, True)
    try:
        return c.encrypt(iv, plaintext, aad)
    finally:
        c.close()

def aes_gcm_decrypt(key: bytes, iv: bytes, ct_and_tag: bytes, aad: bytes) -> bytes:
    if _HAS_CRYPTOGRAPHY and _CryptoAESGCM is not None:
        return _CryptoAESGCM(key).decrypt(iv, ct_and_tag, aad)
    c = _OpenSslStreamCipher(key, False)
    try:
        return c.decrypt(iv, ct_and_tag, aad)
    finally:
        c.close()

def _point_add(p1: Optional[Tuple[int, int]], p2: Optional[Tuple[int, int]]) -> Optional[Tuple[int, int]]:
    if p1 is None:
        return p2
    if p2 is None:
        return p1
    x1, y1 = p1
    x2, y2 = p2
    if x1 == x2 and (y1 + y2) % _P256_P == 0:
        return None
    if p1 == p2:
        lam = (3 * x1 * x1 + _P256_A) * pow(2 * y1, -1, _P256_P) % _P256_P
    else:
        lam = (y2 - y1) * pow(x2 - x1, -1, _P256_P) % _P256_P
    x3 = (lam * lam - x1 - x2) % _P256_P
    y3 = (lam * (x1 - x3) - y1) % _P256_P
    return (x3, y3)

def _scalar_mult(k: int, point: Tuple[int, int]) -> Optional[Tuple[int, int]]:
    result = None
    addend: Optional[Tuple[int, int]] = point
    k = k % _P256_N
    while k:
        if k & 1:
            result = _point_add(result, addend)
        addend = _point_add(addend, addend)
        k >>= 1
    return result

def _is_on_p256(x: int, y: int) -> bool:
    if not (0 <= x < _P256_P and 0 <= y < _P256_P):
        return False
    return (y * y - (x * x * x + _P256_A * x + _P256_B)) % _P256_P == 0

class EphemeralKeyPair:
    def __init__(self, priv_scalar: int, pub_point: Tuple[int, int]):
        self.priv_scalar = priv_scalar
        self.pub_point = pub_point

    def public_spki_der(self) -> bytes:
        x, y = self.pub_point
        uncompressed = b"\x04" + x.to_bytes(32, "big") + y.to_bytes(32, "big")
        return _P256_SPKI_PREFIX + uncompressed

    def public_key_b64(self) -> str:
        return base64.urlsafe_b64encode(self.public_spki_der()).rstrip(b"=").decode("ascii")

def generate_ephemeral_keypair() -> EphemeralKeyPair:
    while True:
        d = secrets.randbelow(_P256_N - 1) + 1
        pub = _scalar_mult(d, (_P256_GX, _P256_GY))
        if pub is not None:
            return EphemeralKeyPair(d, pub)

def _parse_peer_spki(peer_spki_b64: str) -> Tuple[int, int]:
    pad = "=" * ((4 - len(peer_spki_b64) % 4) % 4)
    der = base64.urlsafe_b64decode(peer_spki_b64 + pad)
    if len(der) < 65 or der[-65] != 0x04:
        raise ValueError("Invalid peer EC public key format")
    x = int.from_bytes(der[-64:-32], "big")
    y = int.from_bytes(der[-32:], "big")
    if not _is_on_p256(x, y):
        raise ValueError("Peer EC public key is not on secp256r1")
    return (x, y)

def hkdf_sha256(ikm: bytes, salt: bytes, info: bytes, length: int = 32) -> bytes:
    prk = hmac.new(salt, ikm, hashlib.sha256).digest()
    out = bytearray()
    prev = b""
    counter = 1
    while len(out) < length:
        prev = hmac.new(prk, prev + info + bytes([counter]), hashlib.sha256).digest()
        out.extend(prev)
        counter += 1
    return bytes(out[:length])

def derive_session_key(own_keypair: EphemeralKeyPair, peer_spki_b64: str, offer_id: str) -> bytes:
    peer_pt = _parse_peer_spki(peer_spki_b64)
    shared_pt = _scalar_mult(own_keypair.priv_scalar, peer_pt)
    if shared_pt is None:
        raise ValueError("Invalid ECDH shared secret")
    shared_secret = shared_pt[0].to_bytes(32, "big")
    return hkdf_sha256(shared_secret, offer_id.encode("utf-8"), HKDF_INFO, 32)

def _read_exact(stream, n: int) -> bytes:
    buf = bytearray()
    while len(buf) < n:
        chunk = stream.read(n - len(buf))
        if not chunk:
            raise EOFError("Unexpected end of encrypted stream")
        buf.extend(chunk)
    return bytes(buf)

def encrypt_stream(
    plain_in,
    cipher_out,
    aes_key: bytes,
    offer_id: str,
    file_index: int,
    cancel_event: Optional[threading.Event] = None,
    progress_cb: Optional[Callable[[int], None]] = None,
) -> int:
    # Producer reads & encrypts into coalesced single-write frames while caller writes to socket.
    aad_prefix = f"{offer_id}:{file_index}:".encode("utf-8")
    eof_prefix = f"{offer_id}:{file_index}:EOF:".encode("utf-8")
    iv_prefix = secrets.token_bytes(8)

    ready_q: queue.Queue = queue.Queue(maxsize=_PIPE_DEPTH)
    aborted = threading.Event()
    worker_err: list = [None]

    def _put(item) -> bool:
        while not aborted.is_set():
            if cancel_event is not None and cancel_event.is_set():
                return False
            try:
                ready_q.put(item, timeout=0.08)
                return True
            except queue.Full:
                continue
        return False

    def _producer() -> None:
        cipher, need_close = _make_cipher(aes_key, True)
        try:
            seq = 0
            while not aborted.is_set():
                if cancel_event is not None and cancel_event.is_set():
                    worker_err[0] = IOError("Transfer canceled")
                    aborted.set()
                    return
                plain = plain_in.read(CHUNK_SIZE)
                if not plain:
                    break
                iv = iv_prefix + struct.pack(">I", seq)
                aad = aad_prefix + str(seq).encode("ascii")
                ct = cipher.encrypt(iv, plain, aad)
                frame = struct.pack(">II", seq, len(ct)) + iv + ct
                if not _put((frame, len(plain), False)):
                    return
                seq += 1

            if aborted.is_set():
                return
            if cancel_event is not None and cancel_event.is_set():
                worker_err[0] = IOError("Transfer canceled")
                aborted.set()
                return
            eof_iv = iv_prefix + struct.pack(">I", EOF_SEQ)
            eof_aad = eof_prefix + str(seq).encode("ascii")
            eof_tag = cipher.encrypt(eof_iv, b"", eof_aad)
            eof_frame = struct.pack(">II", EOF_SEQ, len(eof_tag)) + eof_iv + eof_tag
            _put((eof_frame, 0, True))
        except Exception as e:
            worker_err[0] = e
            aborted.set()
        finally:
            if need_close:
                cipher.close()

    t = threading.Thread(target=_producer, name="dd-enc-pipe", daemon=True)
    t.start()

    total_plain = 0
    first_frame = True
    try:
        while True:
            if cancel_event is not None and cancel_event.is_set():
                aborted.set()
                raise IOError("Transfer canceled")
            try:
                frame, plain_len, is_eof = ready_q.get(timeout=0.08)
            except queue.Empty:
                if aborted.is_set():
                    if worker_err[0] is not None:
                        raise worker_err[0]
                    raise IOError("Transfer canceled")
                continue

            if first_frame:
                cipher_out.write(MAGIC + frame)
                first_frame = False
            else:
                cipher_out.write(frame)

            if is_eof:
                break
            total_plain += plain_len
            if progress_cb is not None:
                progress_cb(total_plain)

        if hasattr(cipher_out, "flush"):
            cipher_out.flush()
        if worker_err[0] is not None:
            raise worker_err[0]
        return total_plain
    except Exception:
        aborted.set()
        raise
    finally:
        aborted.set()
        t.join(timeout=1.5)

def decrypt_stream(
    cipher_in,
    plain_out,
    aes_key: bytes,
    offer_id: str,
    file_index: int,
    cancel_event: Optional[threading.Event] = None,
    progress_cb: Optional[Callable[[int], None]] = None,
) -> int:
    magic = _read_exact(cipher_in, 4)
    if magic != MAGIC:
        raise IOError("Invalid encrypted stream header")

    aad_prefix = f"{offer_id}:{file_index}:".encode("utf-8")
    eof_prefix = f"{offer_id}:{file_index}:EOF:".encode("utf-8")

    # Background writer flushes plaintext blocks while socket reads & decrypts concurrently.
    write_q: queue.Queue = queue.Queue(maxsize=_PIPE_DEPTH)
    aborted = threading.Event()
    writer_err: list = [None]

    def _writer() -> None:
        try:
            while True:
                try:
                    blk = write_q.get(timeout=0.08)
                except queue.Empty:
                    if aborted.is_set():
                        return
                    continue
                if blk is None:
                    if hasattr(plain_out, "flush"):
                        plain_out.flush()
                    return
                plain_out.write(blk)
        except Exception as e:
            writer_err[0] = e
            aborted.set()

    wt = threading.Thread(target=_writer, name="dd-dec-pipe", daemon=True)
    wt.start()

    cipher, need_close = _make_cipher(aes_key, False)
    expected_seq = 0
    total_plain = 0
    try:
        while True:
            if cancel_event is not None and cancel_event.is_set():
                raise IOError("Transfer canceled")
            if aborted.is_set() and writer_err[0] is not None:
                raise writer_err[0]

            hdr = _read_exact(cipher_in, 20)
            seq, ct_len = struct.unpack(">II", hdr[:8])
            if ct_len < TAG_LEN or ct_len > MAX_CIPHER_FRAME:
                raise IOError(f"Invalid encrypted frame size: {ct_len}")
            iv = hdr[8:20]
            ct = _read_exact(cipher_in, ct_len)

            if seq == EOF_SEQ:
                eof_aad = eof_prefix + str(expected_seq).encode("ascii")
                cipher.decrypt(iv, ct, eof_aad)
                while not aborted.is_set():
                    try:
                        write_q.put(None, timeout=0.08)
                        break
                    except queue.Full:
                        continue
                break

            if seq != expected_seq:
                raise IOError("Out-of-order encrypted frame")

            aad = aad_prefix + str(seq).encode("ascii")
            pt = cipher.decrypt(iv, ct, aad)
            if pt:
                while not aborted.is_set():
                    if cancel_event is not None and cancel_event.is_set():
                        raise IOError("Transfer canceled")
                    try:
                        write_q.put(pt, timeout=0.08)
                        break
                    except queue.Full:
                        continue
                if aborted.is_set() and writer_err[0] is not None:
                    raise writer_err[0]
                total_plain += len(pt)
                if progress_cb is not None:
                    progress_cb(total_plain)
            expected_seq += 1

        wt.join()
        if writer_err[0] is not None:
            raise writer_err[0]
        return total_plain
    except Exception:
        aborted.set()
        raise
    finally:
        aborted.set()
        wt.join(timeout=1.5)
        if need_close:
            cipher.close()
