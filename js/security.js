/**
 * DirectDrop — Device Identity, Trusted Device Vault & Safe Filename Sanitizer
 * - Persistent device identity (IndexedDB ECDSA-P256 on secure contexts, localStorage 256-bit ID on plain HTTP LAN)
 * - Trusted / revoked device management in IndexedDB
 * - Strict cross-platform filename sanitization (Linux & Windows reserved names)
 */

const DB_NAME = 'DirectDropSecurityVault';
const DB_VERSION = 1;
const STORE_IDENTITY = 'identity';
const STORE_TRUSTED = 'trusted_devices';
const LAN_ID_STORAGE_KEY = 'dd-v3-lan-device-id';

export function hasWebCrypto() {
  return Boolean(window.crypto && window.crypto.subtle);
}

export function toB64Url(buf) {
  const bytes = buf instanceof Uint8Array ? buf : new Uint8Array(buf);
  let bin = '';
  for (let i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
  return btoa(bin).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

export function constantTimeEqual(a, b) {
  const sa = String(a || '');
  const sb = String(b || '');
  if (sa.length !== sb.length) return false;
  let diff = 0;
  for (let i = 0; i < sa.length; i++) diff |= sa.charCodeAt(i) ^ sb.charCodeAt(i);
  return diff === 0;
}

export function randomBytes(len) {
  const out = new Uint8Array(len);
  crypto.getRandomValues(out);
  return out;
}

export async function sha256Bytes(data) {
  const bytes = data instanceof Uint8Array ? data : new Uint8Array(data);
  return new Uint8Array(await crypto.subtle.digest('SHA-256', bytes));
}

function hexFromBytes(bytes) {
  return [...bytes].map((b) => b.toString(16).padStart(2, '0')).join('');
}

export function formatFingerprint(deviceIdBytes) {
  const hex = hexFromBytes(deviceIdBytes.slice(0, 8)).toUpperCase();
  return `${hex.slice(0, 4)}-${hex.slice(4, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}`;
}

// --- IndexedDB Vault (Identity + Trusted Devices) ---
let _dbPromise = null;
function openVaultDb() {
  if (_dbPromise) return _dbPromise;
  _dbPromise = new Promise((resolve, reject) => {
    if (!window.indexedDB) { reject(new Error('IndexedDB unavailable')); return; }
    const req = indexedDB.open(DB_NAME, DB_VERSION);
    req.onupgradeneeded = () => {
      const db = req.result;
      if (!db.objectStoreNames.contains(STORE_IDENTITY)) db.createObjectStore(STORE_IDENTITY);
      if (!db.objectStoreNames.contains(STORE_TRUSTED)) db.createObjectStore(STORE_TRUSTED, { keyPath: 'deviceId' });
    };
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error || new Error('IndexedDB open failed'));
  });
  return _dbPromise;
}

async function idbGet(store, key) {
  const db = await openVaultDb();
  return new Promise((resolve, reject) => {
    const tx = db.transaction(store, 'readonly');
    const req = tx.objectStore(store).get(key);
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  });
}

async function idbPut(store, value, key) {
  const db = await openVaultDb();
  return new Promise((resolve, reject) => {
    const tx = db.transaction(store, 'readwrite');
    const req = key !== undefined ? tx.objectStore(store).put(value, key) : tx.objectStore(store).put(value);
    req.onsuccess = () => resolve();
    req.onerror = () => reject(req.error);
  });
}

async function idbGetAll(store) {
  const db = await openVaultDb();
  return new Promise((resolve, reject) => {
    const tx = db.transaction(store, 'readonly');
    const req = tx.objectStore(store).getAll();
    req.onsuccess = () => resolve(req.result || []);
    req.onerror = () => reject(req.error);
  });
}

async function idbDelete(store, key) {
  const db = await openVaultDb();
  return new Promise((resolve, reject) => {
    const tx = db.transaction(store, 'readwrite');
    const req = tx.objectStore(store).delete(key);
    req.onsuccess = () => resolve();
    req.onerror = () => reject(req.error);
  });
}

// --- Persistent Device Identity ---
let _cachedIdentity = null;

async function generateIdentityKeyPair() {
  const pair = await crypto.subtle.generateKey({ name: 'ECDSA', namedCurve: 'P-256' }, false, ['sign', 'verify']);
  const pubRaw = new Uint8Array(await crypto.subtle.exportKey('raw', pair.publicKey));
  return { alg: 'ECDSA-P256', privateKey: pair.privateKey, publicKey: pair.publicKey, pubRaw };
}

export async function getDeviceIdentity() {
  if (_cachedIdentity) return _cachedIdentity;

  if (!hasWebCrypto()) {
    // Plain HTTP LAN origin (e.g. http://192.168.x.x:8765): persistent random 256-bit device ID
    let saved = null;
    try { saved = JSON.parse(localStorage.getItem(LAN_ID_STORAGE_KEY) || 'null'); } catch {}
    if (!saved || !saved.deviceId || !saved.fingerprint) {
      const raw = randomBytes(32);
      saved = {
        alg: 'LAN-DeviceID',
        privateKey: null,
        publicKey: null,
        pubRaw: null,
        pubB64: '',
        deviceId: toB64Url(raw),
        fingerprint: formatFingerprint(raw),
        createdAt: Date.now(),
      };
      try { localStorage.setItem(LAN_ID_STORAGE_KEY, JSON.stringify(saved)); } catch {}
    }
    _cachedIdentity = saved;
    return saved;
  }

  let record = null;
  try { record = await idbGet(STORE_IDENTITY, 'self'); } catch {}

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
    try { await idbPut(STORE_IDENTITY, record, 'self'); } catch {}
  }

  _cachedIdentity = record;
  return record;
}

// --- Safe Filename Sanitization (Linux + Windows) ---
const WIN_RESERVED = /^(con|prn|aux|nul|com[1-9]|lpt[1-9])(\.|$)/i;

export function sanitizeFilename(rawName) {
  let name = String(rawName || 'file').replace(/\\/g, '/').split('/').pop() || 'file';
  name = name.replace(/[\x00-\x1f\x7f"<>|:*?]/g, '_').trim().replace(/^\.+/, '').replace(/[. ]+$/, '');
  if (!name || name === '.' || name === '..') name = 'file';
  if (WIN_RESERVED.test(name)) name = `_${name}`;
  if (name.length > 180) {
    const dot = name.lastIndexOf('.');
    const ext = dot > 0 && name.length - dot <= 16 ? name.slice(dot) : '';
    name = name.slice(0, 180 - ext.length) + ext;
  }
  return name;
}

// --- Trusted Devices Store ---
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
  if (!deviceId) return;
  const existing = await getDeviceRecord(deviceId);
  const next = {
    deviceId,
    fingerprint: fingerprint || existing?.fingerprint || 'UNKNOWN',
    name: String(name || existing?.name || 'LAN Device').slice(0, 64),
    pubB64: pubB64 || existing?.pubB64 || '',
    alg: alg || existing?.alg || 'LAN-DeviceID',
    trusted: trusted !== undefined ? Boolean(trusted) : Boolean(existing?.trusted),
    revoked: revoked !== undefined ? Boolean(revoked) : Boolean(existing?.revoked),
    firstSeen: existing?.firstSeen || Date.now(),
    lastSeen: Date.now(),
  };
  await idbPut(STORE_TRUSTED, next);
}

export async function removeDeviceRecord(deviceId) {
  if (!deviceId) return;
  await idbDelete(STORE_TRUSTED, deviceId);
}
