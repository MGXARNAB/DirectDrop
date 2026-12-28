"""Wire-compatible dd-e2e-v1 E2E encryption matching DirectDrop Android (E2eCrypto.java).

Protocol:
  - Ephemeral ECDH on NIST P-256 (secp256r1)
  - Public key encoded as URL-safe unpadded Base64 of X.509 SubjectPublicKeyInfo (91 bytes DER)
  - HKDF-SHA256(ikm=shared_secret, salt=offer_id.encode("utf-8"), info=b"DirectDrop-E2E-v1", len=32)
  - Framed stream:
      MAGIC = b"DDE1"
      repeat:
        uint32_be(seq) | uint32_be(len(ct_and_tag)) | iv(12B) | ct_and_tag(len)
        AES-256-GCM AAD = f"{offer_id}:{file_index}:{seq}".encode("utf-8")
      EOF frame:
        uint32_be(0xFFFFFFFF) | uint32_be(16) | iv(12B) | gcm_tag(16B)
        AES-256-GCM AAD = f"{offer_id}:{file_index}:EOF:{seq}".encode("utf-8")
"""

from __future__ import annotations

import base64
import ctypes
import ctypes.util
import hashlib
import hmac
import os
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

# X.509 SPKI DER prefix for uncompressed secp256r1 public key (26 bytes + 65-byte 0x04||X||Y = 91 bytes)
_P256_SPKI_PREFIX = bytes.fromhex("3059301306072a8648ce3d020106082a8648ce3d030107034200")

# NIST P-256 curve parameters for zero-dependency pure-Python ECDH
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


# ---- OpenSSL libcrypto ctypes fallback for fast AES-256-GCM with zero pip deps ----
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


def _openssl_aes_gcm_encrypt(key: bytes, iv: bytes, plaintext: bytes, aad: bytes) -> bytes:
    lib = _LIBCRYPTO
    if lib is None:
        raise RuntimeError("No AES-256-GCM backend available; install `cryptography` or OpenSSL")
    ctx = lib.EVP_CIPHER_CTX_new()
    if not ctx:
        raise RuntimeError("EVP_CIPHER_CTX_new failed")
    try:
        if lib.EVP_EncryptInit_ex(ctx, lib.EVP_aes_256_gcm(), None, None, None) != 1:
            raise RuntimeError("EVP_EncryptInit_ex failed")
        if lib.EVP_CIPHER_CTX_ctrl(ctx, _EVP_CTRL_GCM_SET_IVLEN, len(iv), None) != 1:
            raise RuntimeError("EVP_CTRL_GCM_SET_IVLEN failed")
        if lib.EVP_EncryptInit_ex(ctx, None, None, key, iv) != 1:
            raise RuntimeError("EVP_EncryptInit_ex key/iv failed")
        out_len = ctypes.c_int(0)
        if aad:
            if lib.EVP_EncryptUpdate(ctx, None, ctypes.byref(out_len), aad, len(aad)) != 1:
                raise RuntimeError("EVP_EncryptUpdate AAD failed")
        ct_buf = ctypes.create_string_buffer(len(plaintext) + 16)
        ct_total = 0
        if plaintext:
            if lib.EVP_EncryptUpdate(ctx, ct_buf, ctypes.byref(out_len), plaintext, len(plaintext)) != 1:
                raise RuntimeError("EVP_EncryptUpdate plaintext failed")
            ct_total = out_len.value
        fin_buf = ctypes.create_string_buffer(16)
        fin_len = ctypes.c_int(0)
        if lib.EVP_EncryptFinal_ex(ctx, fin_buf, ctypes.byref(fin_len)) != 1:
            raise RuntimeError("EVP_EncryptFinal_ex failed")
        tag_buf = ctypes.create_string_buffer(TAG_LEN)
        if lib.EVP_CIPHER_CTX_ctrl(ctx, _EVP_CTRL_GCM_GET_TAG, TAG_LEN, tag_buf) != 1:
            raise RuntimeError("EVP_CTRL_GCM_GET_TAG failed")
        return ct_buf.raw[:ct_total] + fin_buf.raw[: fin_len.value] + tag_buf.raw
    finally:
        lib.EVP_CIPHER_CTX_free(ctx)


def _openssl_aes_gcm_decrypt(key: bytes, iv: bytes, ct_and_tag: bytes, aad: bytes) -> bytes:
    lib = _LIBCRYPTO
    if lib is None:
        raise RuntimeError("No AES-256-GCM backend available; install `cryptography` or OpenSSL")
    if len(ct_and_tag) < TAG_LEN:
        raise ValueError("Ciphertext too short")
    ct = ct_and_tag[:-TAG_LEN]
    tag = ct_and_tag[-TAG_LEN:]
    ctx = lib.EVP_CIPHER_CTX_new()
    if not ctx:
        raise RuntimeError("EVP_CIPHER_CTX_new failed")
    try:
        if lib.EVP_DecryptInit_ex(ctx, lib.EVP_aes_256_gcm(), None, None, None) != 1:
            raise RuntimeError("EVP_DecryptInit_ex failed")
        if lib.EVP_CIPHER_CTX_ctrl(ctx, _EVP_CTRL_GCM_SET_IVLEN, len(iv), None) != 1:
            raise RuntimeError("EVP_CTRL_GCM_SET_IVLEN failed")
        if lib.EVP_DecryptInit_ex(ctx, None, None, key, iv) != 1:
            raise RuntimeError("EVP_DecryptInit_ex key/iv failed")
        out_len = ctypes.c_int(0)
        if aad:
            if lib.EVP_DecryptUpdate(ctx, None, ctypes.byref(out_len), aad, len(aad)) != 1:
                raise RuntimeError("EVP_DecryptUpdate AAD failed")
        pt_buf = ctypes.create_string_buffer(len(ct) + 16)
        pt_total = 0
        if ct:
            if lib.EVP_DecryptUpdate(ctx, pt_buf, ctypes.byref(out_len), ct, len(ct)) != 1:
                raise RuntimeError("EVP_DecryptUpdate ct failed")
            pt_total = out_len.value
        tag_buf = ctypes.create_string_buffer(tag, TAG_LEN)
        if lib.EVP_CIPHER_CTX_ctrl(ctx, _EVP_CTRL_GCM_SET_TAG, TAG_LEN, tag_buf) != 1:
            raise RuntimeError("EVP_CTRL_GCM_SET_TAG failed")
        fin_buf = ctypes.create_string_buffer(16)
        fin_len = ctypes.c_int(0)
        if lib.EVP_DecryptFinal_ex(ctx, fin_buf, ctypes.byref(fin_len)) != 1:
            raise ValueError("AES-GCM authentication tag verification failed")
        return pt_buf.raw[:pt_total] + fin_buf.raw[: fin_len.value]
    finally:
        lib.EVP_CIPHER_CTX_free(ctx)


def aes_gcm_encrypt(key: bytes, iv: bytes, plaintext: bytes, aad: bytes) -> bytes:
    if _HAS_CRYPTOGRAPHY and _CryptoAESGCM is not None:
        return _CryptoAESGCM(key).encrypt(iv, plaintext, aad)
    return _openssl_aes_gcm_encrypt(key, iv, plaintext, aad)


def aes_gcm_decrypt(key: bytes, iv: bytes, ct_and_tag: bytes, aad: bytes) -> bytes:
    if _HAS_CRYPTOGRAPHY and _CryptoAESGCM is not None:
        return _CryptoAESGCM(key).decrypt(iv, ct_and_tag, aad)
    return _openssl_aes_gcm_decrypt(key, iv, ct_and_tag, aad)


# ---- Pure-Python NIST P-256 (secp256r1) ECDH (zero dependencies, ~1ms per handshake) ----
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
    # Standard uncompressed P-256 SPKI ends with 0x04 || X(32) || Y(32)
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
    cipher_out.write(MAGIC)
    seq = 0
    total_plain = 0

    while True:
        if cancel_event is not None and cancel_event.is_set():
            raise IOError("Transfer canceled")
        plain = plain_in.read(CHUNK_SIZE)
        if not plain:
            break
        iv = secrets.token_bytes(IV_LEN)
        aad = f"{offer_id}:{file_index}:{seq}".encode("utf-8")
        ct = aes_gcm_encrypt(aes_key, iv, plain, aad)
        cipher_out.write(struct.pack(">II", seq, len(ct)))
        cipher_out.write(iv)
        cipher_out.write(ct)
        seq += 1
        total_plain += len(plain)
        if progress_cb is not None:
            progress_cb(total_plain)

    if cancel_event is not None and cancel_event.is_set():
        raise IOError("Transfer canceled")
    eof_iv = secrets.token_bytes(IV_LEN)
    eof_aad = f"{offer_id}:{file_index}:EOF:{seq}".encode("utf-8")
    eof_tag = aes_gcm_encrypt(aes_key, eof_iv, b"", eof_aad)
    cipher_out.write(struct.pack(">II", EOF_SEQ, len(eof_tag)))
    cipher_out.write(eof_iv)
    cipher_out.write(eof_tag)
    if hasattr(cipher_out, "flush"):
        cipher_out.flush()
    return total_plain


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

    expected_seq = 0
    total_plain = 0
    while True:
        if cancel_event is not None and cancel_event.is_set():
            raise IOError("Transfer canceled")
        seq, ct_len = struct.unpack(">II", _read_exact(cipher_in, 8))
        if ct_len < TAG_LEN or ct_len > MAX_CIPHER_FRAME:
            raise IOError(f"Invalid encrypted frame size: {ct_len}")
        iv = _read_exact(cipher_in, IV_LEN)
        ct = _read_exact(cipher_in, ct_len)

        if seq == EOF_SEQ:
            eof_aad = f"{offer_id}:{file_index}:EOF:{expected_seq}".encode("utf-8")
            aes_gcm_decrypt(aes_key, iv, ct, eof_aad)
            if hasattr(plain_out, "flush"):
                plain_out.flush()
            return total_plain

        if seq != expected_seq:
            raise IOError("Out-of-order encrypted frame")

        aad = f"{offer_id}:{file_index}:{seq}".encode("utf-8")
        pt = aes_gcm_decrypt(aes_key, iv, ct, aad)
        if pt:
            plain_out.write(pt)
            total_plain += len(pt)
            if progress_cb is not None:
                progress_cb(total_plain)
        expected_seq += 1
