/**
 * DirectDrop v3 — Standard WebCrypto Security Engine (Zero Custom Crypto)
 * - Persistent non-extractable Ed25519 (or ECDSA P-256 fallback) identity key in IndexedDB
 * - Fresh ephemeral X25519 (or ECDH P-256 fallback) keypair per session
 * - Mutual transcript-bound challenge-response authentication + 12-digit Safety Number
 * - Directional HKDF-SHA256 keys + AES-256-GCM per chunk with monotonic uint64 nonces
 * - Anti-replay, anti-reorder, anti-truncation AAD binding + SHA-256 file verification
 * - Trusted Devices store with instant revocation
 */

const DB_NAME = 'DirectDropSecurityVault';
const DB_VERSION = 1;
const STORE_IDENTITY = 'identity';
const STORE_TRUSTED = 'trusted_devices';

const enc = new TextEncoder();
const dec = new TextDecoder();

export function hasWebCrypto() {
  return Boolean(window.crypto && window.crypto.subtle);
}

export function toB64Url(buf) {
  const bytes = buf instanceof Uint8Array ? buf : new Uint8Array(buf);
  let bin = '';
  for (let i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
  return btoa(bin).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

export function fromB64Url(str) {
  const norm = String(str || '').replace(/-/g, '+').replace(/_/g, '/');
  const pad = norm.length % 4 ? '='.repeat(4 - (norm.length % 4)) : '';
  const bin = atob(norm + pad);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

export function concatBytes(...parts) {
  const arrays = parts.map((p) => (p instanceof Uint8Array ? p : new Uint8Array(p)));
  const total = arrays.reduce((acc, a) => acc + a.byteLength, 0);
  const out = new Uint8Array(total);
  let off = 0;
  for (const a of arrays) {
    out.set(a, off);
    off += a.byteLength;
  }
  return out;
}

export function constantTimeEqual(a, b) {
  const x = a instanceof Uint8Array ? a : enc.encode(String(a || ''));
  const y = b instanceof Uint8Array ? b : enc.encode(String(b || ''));
  if (x.length !== y.length) return false;
  let diff = 0;
  for (let i = 0; i < x.length; i++) diff |= x[i] ^ y[i];
  return diff === 0;
}

export function randomBytes(len) {
  const out = new Uint8Array(len);
  crypto.getRandomValues(out);
  return out;
}

export async function sha256Bytes(data) {
  const buf = data instanceof Uint8Array ? data : new Uint8Array(data);
  return new Uint8Array(await crypto.subtle.digest('SHA-256', buf));
}

export function toHex(bytes) {
  return [...bytes].map((b) => b.toString(16).padStart(2, '0')).join('');
}

export function formatFingerprint(deviceIdBytes) {
  const hex = toHex(deviceIdBytes.slice(0, 8)).toUpperCase();
  return `${hex.slice(0, 4)}-${hex.slice(4, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}`;
}

function openVaultDB() {
  return new Promise((resolve, reject) => {
    if (!window.indexedDB) { reject(new Error('IndexedDB unavailable')); return; }
    const req = indexedDB.open(DB_NAME, DB_VERSION);
    req.onupgradeneeded = () => {
      const db = req.result;
      if (!db.objectStoreNames.contains(STORE_IDENTITY)) db.createObjectStore(STORE_IDENTITY);
      if (!db.objectStoreNames.contains(STORE_TRUSTED)) db.createObjectStore(STORE_TRUSTED, { keyPath: 'deviceId' });
    };
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  });
}

async function idbGet(store, key) {
  const db = await openVaultDB();
  return new Promise((resolve, reject) => {
    const tx = db.transaction(store, 'readonly');
    const req = tx.objectStore(store).get(key);
    req.onsuccess = () => { db.close(); resolve(req.result); };
    req.onerror = () => { db.close(); reject(req.error); };
  });
}

async function idbPut(store, value, key) {
  const db = await openVaultDB();
  return new Promise((resolve, reject) => {
    const tx = db.transaction(store, 'readwrite');
    const os = tx.objectStore(store);
    const req = key !== undefined ? os.put(value, key) : os.put(value);
    req.onsuccess = () => { db.close(); resolve(); };
    req.onerror = () => { db.close(); reject(req.error); };
  });
}

async function idbGetAll(store) {
  const db = await openVaultDB();
  return new Promise((resolve, reject) => {
    const tx = db.transaction(store, 'readonly');
    const req = tx.objectStore(store).getAll();
    req.onsuccess = () => { db.close(); resolve(req.result || []); };
    req.onerror = () => { db.close(); reject(req.error); };
  });
}

async function idbDelete(store, key) {
  const db = await openVaultDB();
  return new Promise((resolve, reject) => {
    const tx = db.transaction(store, 'readwrite');
    const req = tx.objectStore(store).delete(key);
    req.onsuccess = () => { db.close(); resolve(); };
    req.onerror = () => { db.close(); reject(req.error); };
  });
}

let _cachedIdentity = null;

async function generateIdentityKeyPair() {
  try {
    const pair = await crypto.subtle.generateKey({ name: 'Ed25519' }, false, ['sign', 'verify']);
    const pubRaw = new Uint8Array(await crypto.subtle.exportKey('raw', pair.publicKey));
    return { alg: 'Ed25519', privateKey: pair.privateKey, publicKey: pair.publicKey, pubRaw };
  } catch {
    const pair = await crypto.subtle.generateKey({ name: 'ECDSA', namedCurve: 'P-256' }, false, ['sign', 'verify']);
    const pubRaw = new Uint8Array(await crypto.subtle.exportKey('raw', pair.publicKey));
    return { alg: 'ECDSA-P256', privateKey: pair.privateKey, publicKey: pair.publicKey, pubRaw };
  }
}

const LAN_ID_STORAGE_KEY = 'dd-v3-lan-device-id';

function hexFromBytes(bytes) {
  return [...bytes].map((b) => b.toString(16).padStart(2, '0')).join('');
}

export async function getDeviceIdentity(requireWebCrypto = true) {
  if (_cachedIdentity && (!requireWebCrypto || _cachedIdentity.privateKey)) return _cachedIdentity;

  if (!hasWebCrypto()) {
    if (requireWebCrypto) {
      throw new Error('WebCrypto requires HTTPS (Secure Context) for encrypted peer-to-peer transfers.');
    }
    // Plain HTTP LAN mode: persistent random 256-bit device ID (no custom crypto, preserves No-Self-Join)
    let saved = null;
    try { saved = JSON.parse(localStorage.getItem(LAN_ID_STORAGE_KEY) || 'null'); } catch {}
    if (!saved || !saved.deviceId || !saved.fingerprint) {
      const raw = randomBytes(32);
      const hex = hexFromBytes(raw.slice(0, 8)).toUpperCase();
      saved = {
        alg: 'LAN-DeviceID',
        privateKey: null,
        publicKey: null,
        pubRaw: null,
        pubB64: '',
        deviceId: toB64Url(raw),
        fingerprint: `${hex.slice(0, 4)}-${hex.slice(4, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}`,
        createdAt: Date.now(),
      };
      try { localStorage.setItem(LAN_ID_STORAGE_KEY, JSON.stringify(saved)); } catch {}
    }
    _cachedIdentity = saved;
    return saved;
  }

  let record = null;
  try {
    record = await idbGet(STORE_IDENTITY, 'self');
  } catch {}

  if (!record || !record.privateKey || !record.pubRaw) {
    const gen = await generateIdentityKeyPair();
    const idBytes = await sha256Bytes(gen.pubRaw);
    record = {
      alg: gen.alg,
      privateKey: gen.privateKey,
      publicKey: gen.publicKey,
      pubRaw: gen.pubRaw,
      pubB64: toB64Url(gen.pubRaw),
      deviceId: toB64Url(idBytes),
      fingerprint: formatFingerprint(idBytes),
      createdAt: Date.now(),
    };
    try {
      await idbPut(STORE_IDENTITY, record, 'self');
    } catch {}
  }

  _cachedIdentity = record;
  return record;
}

export async function signWithIdentity(identity, dataBytes) {
  const algo = identity.alg === 'Ed25519'
    ? { name: 'Ed25519' }
    : { name: 'ECDSA', hash: 'SHA-256' };
  const sig = await crypto.subtle.sign(algo, identity.privateKey, dataBytes);
  return new Uint8Array(sig);
}

export async function verifyPeerSignature(alg, pubRawBytes, sigBytes, dataBytes) {
  try {
    if (alg === 'Ed25519') {
      const key = await crypto.subtle.importKey('raw', pubRawBytes, { name: 'Ed25519' }, false, ['verify']);
      return await crypto.subtle.verify({ name: 'Ed25519' }, key, sigBytes, dataBytes);
    }
    if (alg === 'ECDSA-P256') {
      const key = await crypto.subtle.importKey('raw', pubRawBytes, { name: 'ECDSA', namedCurve: 'P-256' }, false, ['verify']);
      return await crypto.subtle.verify({ name: 'ECDSA', hash: 'SHA-256' }, key, sigBytes, dataBytes);
    }
    return false;
  } catch {
    return false;
  }
}

export async function computeDeviceId(pubRawBytes) {
  const idBytes = await sha256Bytes(pubRawBytes);
  return { deviceId: toB64Url(idBytes), fingerprint: formatFingerprint(idBytes) };
}

export async function generateEphemeralKeyPair(preferredAlg = 'X25519') {
  if (preferredAlg === 'X25519') {
    try {
      const pair = await crypto.subtle.generateKey({ name: 'X25519' }, true, ['deriveBits']);
      const pubRaw = new Uint8Array(await crypto.subtle.exportKey('raw', pair.publicKey));
      return { alg: 'X25519', privateKey: pair.privateKey, pubRaw, pubB64: toB64Url(pubRaw) };
    } catch {}
  }
  const pair = await crypto.subtle.generateKey({ name: 'ECDH', namedCurve: 'P-256' }, true, ['deriveBits']);
  const pubRaw = new Uint8Array(await crypto.subtle.exportKey('raw', pair.publicKey));
  return { alg: 'ECDH-P256', privateKey: pair.privateKey, pubRaw, pubB64: toB64Url(pubRaw) };
}

export async function deriveSharedBits(alg, localPrivKey, remotePubRaw) {
  if (alg === 'X25519') {
    const remoteKey = await crypto.subtle.importKey('raw', remotePubRaw, { name: 'X25519' }, false, []);
    const bits = await crypto.subtle.deriveBits({ name: 'X25519', public: remoteKey }, localPrivKey, 256);
    const arr = new Uint8Array(bits);
    let nonZero = 0;
    for (let i = 0; i < arr.length; i++) nonZero |= arr[i];
    if (nonZero === 0) throw new Error('Invalid low-order X25519 public key');
    return arr;
  }
  if (alg === 'ECDH-P256') {
    const remoteKey = await crypto.subtle.importKey('raw', remotePubRaw, { name: 'ECDH', namedCurve: 'P-256' }, false, []);
    const bits = await crypto.subtle.deriveBits({ name: 'ECDH', public: remoteKey }, localPrivKey, 256);
    return new Uint8Array(bits);
  }
  throw new Error('Unsupported key exchange algorithm');
}

export async function computeHandshakeTranscript({
  roomCode,
  hostPubRaw,
  hostEphRaw,
  hostNonce,
  joinerPubRaw,
  joinerEphRaw,
  joinerNonce,
  qrNonce,
  passphrase,
}) {
  const passDigest = passphrase ? await sha256Bytes(enc.encode(`dd-pass:${roomCode}:${passphrase}`)) : new Uint8Array(0);
  return sha256Bytes(
    concatBytes(
      enc.encode('DirectDrop-E2E-v3|'),
      enc.encode(roomCode),
      hostPubRaw,
      hostEphRaw,
      hostNonce,
      joinerPubRaw,
      joinerEphRaw,
      joinerNonce,
      enc.encode(qrNonce || ''),
      passDigest
    )
  );
}

export async function deriveSessionKeys(sharedSecret, transcript, role) {
  const hkdfBase = await crypto.subtle.importKey('raw', sharedSecret, 'HKDF', false, ['deriveKey', 'deriveBits']);

  const deriveAesKey = (label) =>
    crypto.subtle.deriveKey(
      { name: 'HKDF', hash: 'SHA-256', salt: transcript, info: enc.encode(label) },
      hkdfBase,
      { name: 'AES-GCM', length: 256 },
      false,
      ['encrypt', 'decrypt']
    );

  const h2jKey = await deriveAesKey('dd-v3-h2j-aes256gcm');
  const j2hKey = await deriveAesKey('dd-v3-j2h-aes256gcm');

  const safetyRaw = new Uint8Array(
    await crypto.subtle.deriveBits(
      { name: 'HKDF', hash: 'SHA-256', salt: transcript, info: enc.encode('dd-v3-safety-number') },
      hkdfBase,
      64
    )
  );
  const dv = new DataView(safetyRaw.buffer);
  const n1 = String(dv.getUint32(0, false) % 10000).padStart(4, '0');
  const n2 = String(dv.getUint32(4, false) % 10000).padStart(4, '0');
  const n3 = String(((dv.getUint16(0, false) ^ dv.getUint16(6, false)) * 7919) % 10000).padStart(4, '0');
  const safetyNumber = `${n1} ${n2} ${n3}`;

  return {
    sendKey: role === 'host' ? h2jKey : j2hKey,
    recvKey: role === 'host' ? j2hKey : h2jKey,
    safetyNumber,
    ctrlSendSalt: randomBytes(4),
    ctrlSendSeq: 0,
    ctrlRecvSeq: 0,
  };
}

export function buildNonce(salt4, seq) {
  if (!(salt4 instanceof Uint8Array) || salt4.length !== 4) throw new Error('Invalid 4-byte nonce salt');
  if (!Number.isSafeInteger(seq) || seq < 0) throw new Error('Invalid sequence number');
  const nonce = new Uint8Array(12);
  nonce.set(salt4, 0);
  const dv = new DataView(nonce.buffer);
  dv.setUint32(4, Math.floor(seq / 0x100000000), false);
  dv.setUint32(8, seq >>> 0, false);
  return nonce;
}

export async function encryptControlMsg(secState, payloadObj) {
  const seq = secState.ctrlSendSeq++;
  const nonce = buildNonce(secState.ctrlSendSalt, seq);
  const aad = enc.encode(`dd-v3-ctrl:${seq}`);
  const plain = enc.encode(JSON.stringify(payloadObj));
  const ct = new Uint8Array(
    await crypto.subtle.encrypt({ name: 'AES-GCM', iv: nonce, additionalData: aad, tagLength: 128 }, secState.sendKey, plain)
  );
  return { t: 'enc-ctrl', seq, n: toB64Url(nonce), c: toB64Url(ct) };
}

export async function decryptControlMsg(secState, envelope) {
  if (!envelope || envelope.t !== 'enc-ctrl') throw new Error('Malformed encrypted control frame');
  const seq = Number(envelope.seq);
  if (!Number.isSafeInteger(seq) || seq !== secState.ctrlRecvSeq) {
    throw new Error('Replayed or out-of-order control frame');
  }
  const nonce = fromB64Url(envelope.n);
  const ct = fromB64Url(envelope.c);
  if (nonce.length !== 12 || ct.length < 16) throw new Error('Invalid control frame lengths');
  const aad = enc.encode(`dd-v3-ctrl:${seq}`);
  const plain = await crypto.subtle.decrypt(
    { name: 'AES-GCM', iv: nonce, additionalData: aad, tagLength: 128 },
    secState.recvKey,
    ct
  );
  secState.ctrlRecvSeq++;
  return JSON.parse(dec.decode(plain));
}

export async function encryptChunkFrame(sendKey, transferId, salt4, seq, totalChunks, isFinal, plainChunk) {
  const nonce = buildNonce(salt4, seq);
  const aad = enc.encode(`dd-v3-chunk:${transferId}:${seq}:${totalChunks}:${isFinal ? 1 : 0}`);
  const ct = new Uint8Array(
    await crypto.subtle.encrypt({ name: 'AES-GCM', iv: nonce, additionalData: aad, tagLength: 128 }, sendKey, plainChunk)
  );
  const out = new Uint8Array(4 + 8 + 1 + 12 + ct.byteLength);
  out[0] = 0x44; out[1] = 0x44; out[2] = 0x43; out[3] = 0x33;
  const dv = new DataView(out.buffer);
  dv.setUint32(4, Math.floor(seq / 0x100000000), false);
  dv.setUint32(8, seq >>> 0, false);
  out[12] = isFinal ? 1 : 0;
  out.set(nonce, 13);
  out.set(ct, 25);
  return out;
}

export async function decryptChunkFrame(recvKey, transferId, expectedSeq, totalChunks, frameBytes) {
  const buf = frameBytes instanceof Uint8Array ? frameBytes : new Uint8Array(frameBytes);
  if (buf.byteLength < 25 + 16) throw new Error('Truncated encrypted chunk');
  if (buf[0] !== 0x44 || buf[1] !== 0x44 || buf[2] !== 0x43 || buf[3] !== 0x33) {
    throw new Error('Invalid chunk header');
  }
  const dv = new DataView(buf.buffer, buf.byteOffset, buf.byteLength);
  const seq = dv.getUint32(4, false) * 0x100000000 + dv.getUint32(8, false);
  if (seq !== expectedSeq) {
    throw new Error(`Chunk replay or reorder detected (got ${seq}, expected ${expectedSeq})`);
  }
  const isFinal = buf[12] === 1;
  const nonce = buf.subarray(13, 25);
  const ct = buf.subarray(25);
  const aad = enc.encode(`dd-v3-chunk:${transferId}:${seq}:${totalChunks}:${isFinal ? 1 : 0}`);
  const plain = await crypto.subtle.decrypt(
    { name: 'AES-GCM', iv: nonce, additionalData: aad, tagLength: 128 },
    recvKey,
    ct
  );
  return { seq, isFinal, plaintext: new Uint8Array(plain) };
}

const WIN_RESERVED = /^(con|prn|aux|nul|com[1-9]|lpt[1-9])(\.|$)/i;

export function sanitizeFilename(rawName) {
  const s = String(rawName || 'file');
  const base = s.split(/[\\/]/).pop() || 'file';
  let clean = base
    .replace(/[\x00-\x1f\x7f<>:"/\\|?*]/g, '_')
    .replace(/^\.+/, '')
    .replace(/\.+$/, '')
    .trim();
  if (!clean || clean === '.' || clean === '..') clean = 'file';
  if (WIN_RESERVED.test(clean)) clean = `_${clean}`;
  return clean.slice(0, 160);
}

export async function listTrustedDevices() {
  try {
    const list = await idbGetAll(STORE_TRUSTED);
    return list.sort((a, b) => (b.lastSeen || 0) - (a.lastSeen || 0));
  } catch {
    return [];
  }
}

export async function getDeviceRecord(deviceId) {
  try {
    return (await idbGet(STORE_TRUSTED, deviceId)) || null;
  } catch {
    return null;
  }
}

export async function isDeviceRevoked(deviceId) {
  const rec = await getDeviceRecord(deviceId);
  return Boolean(rec && rec.revoked);
}

export async function upsertDeviceTrust({ deviceId, fingerprint, name, pubB64, alg, trusted, revoked }) {
  const existing = await getDeviceRecord(deviceId);
  const now = Date.now();
  const next = {
    deviceId,
    fingerprint: fingerprint || existing?.fingerprint || '',
    name: String(name || existing?.name || 'Peer Device').slice(0, 48),
    pubB64: pubB64 || existing?.pubB64 || '',
    alg: alg || existing?.alg || 'Ed25519',
    trusted: typeof trusted === 'boolean' ? trusted : Boolean(existing?.trusted),
    revoked: typeof revoked === 'boolean' ? revoked : Boolean(existing?.revoked),
    firstSeen: existing?.firstSeen || now,
    lastSeen: now,
  };
  await idbPut(STORE_TRUSTED, next);
  return next;
}

export async function removeDeviceRecord(deviceId) {
  await idbDelete(STORE_TRUSTED, deviceId);
}
