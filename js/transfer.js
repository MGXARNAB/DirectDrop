/**
 * DirectDrop Turbo Transfer Engine
 * - Local LAN Mode: Unencrypted raw streaming at full Wi-Fi/Ethernet speed (zero pre-buffering,
 *   zero JS crypto overhead, 1 MiB server pipe, native browser download for >256 MiB files)
 *   while keeping No-Self-Join, Revocation, and explicit receiver Accept/Decline prompts.
 * - Peer-to-Peer WebRTC Mode: Full E2E encryption (DTLS + fresh X25519 + Ed25519 mutual auth +
 *   per-chunk AES-256-GCM + SHA-256 integrity root) accelerated with 240 KiB chunks, 8 MiB
 *   SCTP pipelining, and 8x parallel WebCrypto batch encryption/decryption (zero 0%/100% stalls).
 */

import {
  toB64Url, fromB64Url, randomBytes, concatBytes, constantTimeEqual, sha256Bytes, toHex,
  signWithIdentity, verifyPeerSignature, computeDeviceId,
  generateEphemeralKeyPair, deriveSharedBits, computeHandshakeTranscript, deriveSessionKeys,
  encryptControlMsg, decryptControlMsg, encryptChunkFrame, decryptChunkFrame,
  sanitizeFilename, isDeviceRevoked, getDeviceRecord, upsertDeviceTrust,
} from './security.js?v=3.6-lan';

const FAST_CHANNEL_ID = 77;
const FAST_CHANNEL_LABEL = 'dd-v3-e2e-pipe';
const CHUNK_PLAIN_BYTES = 240 * 1024;    // 240 KiB plaintext -> fits inside 256 KiB SCTP maxMessageSize
const SAFE_PLAIN_BYTES = 60 * 1024;      // 60 KiB safe floor for 64 KiB SCTP peers
const HIGH_WATERMARK = 4 * 1024 * 1024;  // 4 MiB WebRTC SCTP pipeline window (fast + mobile-RAM friendly)
const LOW_WATERMARK = 1 * 1024 * 1024;   // 1 MiB refill trigger

function concatByteArray(arrays) {
  let total = 0;
  for (let i = 0; i < arrays.length; i++) total += arrays[i].byteLength;
  const out = new Uint8Array(total);
  let off = 0;
  for (let i = 0; i < arrays.length; i++) {
    out.set(arrays[i], off);
    off += arrays[i].byteLength;
  }
  return out;
}
export const MAX_FILE_BYTES = 2 * 1024 ** 3; // 2 GiB cap
const LAN_NATIVE_DL_THRESHOLD = 256 * 1024 * 1024; // >256 MiB on LAN streams natively to browser downloads

const enc = new TextEncoder();

export function formatBytes(bytes) {
  if (!Number.isFinite(bytes) || bytes < 0) return '0 B';
  if (bytes < 1024) return `${bytes} B`;
  const units = ['KB', 'MB', 'GB', 'TB'];
  let v = bytes, i = -1;
  do { v /= 1024; i++; } while (v >= 1024 && i < units.length - 1);
  return `${v.toFixed(v >= 100 ? 0 : 1)} ${units[i]}`;
}
export const formatSpeed = (bps) => (!Number.isFinite(bps) || bps <= 0 ? '0 KB/s' : `${formatBytes(bps)}/s`);
export function formatEta(seconds) {
  if (!Number.isFinite(seconds) || seconds <= 0) return '';
  if (seconds < 60) return `${Math.ceil(seconds)}s left`;
  return `${Math.floor(seconds / 60)}m ${Math.ceil(seconds % 60)}s left`;
}

export class TransferEngine {
  constructor(session, identity, env, callbacks) {
    this.session = session;
    this.identity = identity;
    this.env = env;
    this.cb = callbacks;
    this.saveDirHandle = null;

    this.channels = new Map();
    this.peerSec = new Map();         // peerId -> { mode: 'lan'|'e2e', ready, ... }
    this.pendingHandshake = new Map();
    this.currentIncoming = new Map();

    this.activeSends = new Map();
    this.canceledQueued = new Set();
    this.incoming = new Map();
    this.lanPendingStreams = new Map();
    this.objectUrls = new Map();
    this._sendChain = Promise.resolve();
    this._unsubSignal = null;
    this._unsubLan = null;
  }

  revokeTransferUrl(id) {
    const url = this.objectUrls.get(id);
    if (url) { URL.revokeObjectURL(url); this.objectUrls.delete(id); }
  }
  revokeAllUrls() {
    for (const url of this.objectUrls.values()) URL.revokeObjectURL(url);
    this.objectUrls.clear();
  }

  async _pickNonOverwritingName(safeName) {
    if (!this.saveDirHandle) return safeName;
    const dot = safeName.lastIndexOf('.');
    const stem = dot > 0 ? safeName.slice(0, dot) : safeName;
    const ext = dot > 0 ? safeName.slice(dot) : '';
    let candidate = safeName;
    for (let i = 1; i <= 500; i++) {
      try {
        await this.saveDirHandle.getFileHandle(candidate, { create: false });
        candidate = `${stem} (${i})${ext}`;
      } catch {
        return candidate;
      }
    }
    return `${stem}-${Date.now()}${ext}`;
  }

  async _openPartWriter(safeName) {
    if (!this.saveDirHandle) return null;
    try {
      const partName = `.ddpart-${Date.now()}-${toB64Url(randomBytes(6))}.tmp`;
      const partHandle = await this.saveDirHandle.getFileHandle(partName, { create: true });
      const writer = await partHandle.createWritable();
      return { partName, partHandle, writer, targetName: safeName };
    } catch { return null; }
  }

  async _commitPartWriter(disk) {
    if (!disk || !this.saveDirHandle) return null;
    await disk.writer.close();
    const finalName = await this._pickNonOverwritingName(disk.targetName);
    const finalHandle = await this.saveDirHandle.getFileHandle(finalName, { create: true });
    const dst = await finalHandle.createWritable();
    const srcFile = await disk.partHandle.getFile();
    await srcFile.stream().pipeTo(dst);
    try { await this.saveDirHandle.removeEntry(disk.partName); } catch {}
    return finalName;
  }

  async _deletePartWriter(disk) {
    if (!disk) return;
    try { await disk.writer.abort(); } catch {}
    if (this.saveDirHandle && disk.partName) {
      try { await this.saveDirHandle.removeEntry(disk.partName); } catch {}
    }
  }

  attachRoom() {
    this.detachRoom();
    this._unsubSignal = this.session.onSignal((peerId, msg) => {
      this._handleSignal(peerId, msg).catch(() => {});
    });
    if (this.session.mode === 'lan-desktop') {
      this._unsubLan = this.session.onLanEvent((type, msg) => {
        if (type === 'stream') this._onLanStreamAvailable(msg);
        if (type === 'cancel') this._handleRemoteCancel(msg.id);
      });
    }
  }

  detachRoom() {
    for (const entry of this.activeSends.values()) { try { entry.cancel(false); } catch {} }
    this.activeSends.clear();
    this.canceledQueued.clear();
    for (const st of this.incoming.values()) {
      if (st.disk) this._deletePartWriter(st.disk);
      if (st.abortController) st.abortController.abort();
      this.cb.onTransferError?.(st.id, 'Disconnected');
    }
    this.incoming.clear();
    this.lanPendingStreams.clear();
    this.currentIncoming.clear();
    this.peerSec.clear();
    for (const hs of this.pendingHandshake.values()) {
      if (hs?.retryTimers) hs.retryTimers.forEach((t) => clearTimeout(t));
    }
    this.pendingHandshake.clear();
    for (const ch of this.channels.values()) { try { ch.close(); } catch {} }
    this.channels.clear();
    if (this._unsubSignal) { this._unsubSignal(); this._unsubSignal = null; }
    if (this._unsubLan) { this._unsubLan(); this._unsubLan = null; }
  }

  registerPeer(peerId, pc) {
    if (this.session.mode === 'lan-desktop') {
      // Fast unencrypted LAN pairing handshake (still checks No-Self-Join & Revocation)
      this.session.sendSignal(peerId, {
        t: 'lan-hello',
        deviceId: this.identity.deviceId,
        fingerprint: this.identity.fingerprint,
        deviceName: this.env.deviceName,
        role: this.session.role,
      }).catch(() => {});
      return;
    }

    if (pc && !this.channels.has(peerId)) {
      try {
        const ch = pc.createDataChannel(FAST_CHANNEL_LABEL, { negotiated: true, id: FAST_CHANNEL_ID, ordered: true });
        ch.binaryType = 'arraybuffer';
        ch.bufferedAmountLowThreshold = LOW_WATERMARK;
        ch.onmessage = (ev) => {
          this.session.touchPeer(peerId);
          this._onWebRtcBinaryFrame(peerId, ev.data);
        };
        ch.onclose = () => this.channels.delete(peerId);
        ch.onerror = () => {};
        this.channels.set(peerId, ch);
      } catch {}
    }

    if (this.session.role === 'joiner') {
      this._startJoinerHandshake(peerId).catch(() => {});
    }
  }

  unregisterPeer(peerId) {
    const ch = this.channels.get(peerId);
    if (ch) { try { ch.close(); } catch {} this.channels.delete(peerId); }
    this.peerSec.delete(peerId);
    const _hs = this.pendingHandshake.get(peerId);
    if (_hs?.retryTimers) _hs.retryTimers.forEach((t) => clearTimeout(t));
    this.pendingHandshake.delete(peerId);
    this.currentIncoming.delete(peerId);
    for (const [id, entry] of [...this.activeSends.entries()]) {
      if (entry.peerId === peerId) {
        try { entry.cancel(false); } catch {}
        this.activeSends.delete(id);
        this.cb.onTransferError?.(id, 'Peer disconnected');
      }
    }
    for (const [id, st] of [...this.incoming.entries()]) {
      if (st.peerId === peerId) {
        if (st.disk) this._deletePartWriter(st.disk);
        if (st.abortController) st.abortController.abort();
        this.incoming.delete(id);
        this.cb.onTransferError?.(id, 'Peer disconnected');
      }
    }
  }

  // ==========================================================================
  // Peer Handshake: Fast Direct LAN vs Full E2E X25519 + Ed25519 WebRTC
  // ==========================================================================
  async _startJoinerHandshake(peerId) {
    const eph = await generateEphemeralKeyPair('X25519');
    const ephFallback = eph.alg === 'X25519' ? await generateEphemeralKeyPair('ECDH-P256') : null;
    const jNonce = randomBytes(32);
    const payload = {
      t: 'hs-init',
      v: 3,
      kexAlg: eph.alg,
      idAlg: this.identity.alg,
      devicePub: this.identity.pubB64,
      ephPub: eph.pubB64,
      ...(ephFallback ? { ecdhPub: ephFallback.pubB64 } : {}),
      nonce: toB64Url(jNonce),
      qrNonce: this.session.qrNonce || '',
      deviceName: this.env.deviceName,
    };
    const retryTimers = [2500, 6000].map((delay) => setTimeout(() => {
      if (this.pendingHandshake.has(peerId) && !this.peerSec.has(peerId)) {
        this.session.sendSignal(peerId, payload).catch(() => {});
      }
    }, delay));
    this.pendingHandshake.set(peerId, { role: 'joiner', eph, ephFallback, jNonce, retryTimers });
    await this.session.sendSignal(peerId, payload);
  }

  async _handleSignal(peerId, msg) {
    if (!msg || typeof msg !== 'object') return;

    // --- Fast LAN Mode (No encryption overhead, keeps No-Self-Join & Revocation) ---
    if (this.session.mode === 'lan-desktop') {
      if (msg.t === 'lan-hello') {
        const remoteDevId = String(msg.deviceId || '');
        if (remoteDevId && constantTimeEqual(remoteDevId, this.identity.deviceId)) {
          await this.session.sendSignal(peerId, {
            t: 'hs-reject',
            code: 'self-join-forbidden',
            message: "You can't join your own room on this device.",
          }).catch(() => {});
          this.session.disconnectPeer(peerId, "You can't join your own room on this device.");
          return;
        }
        if (remoteDevId && await isDeviceRevoked(remoteDevId)) {
          await this.session.sendSignal(peerId, {
            t: 'hs-reject',
            code: 'device-revoked',
            message: 'This device was revoked.',
          }).catch(() => {});
          this.session.disconnectPeer(peerId, 'Revoked device rejected');
          return;
        }
        const already = this.peerSec.get(peerId);
        const remoteName = String(msg.deviceName || 'LAN Device').replace(/[\x00-\x1f]/g, '').slice(0, 48);
        const remoteFp = String(msg.fingerprint || 'LOCAL').slice(0, 24);
        const existingTrust = remoteDevId ? await getDeviceRecord(remoteDevId) : null;
        if (remoteDevId) {
          await upsertDeviceTrust({
            deviceId: remoteDevId,
            fingerprint: remoteFp,
            name: remoteName,
            alg: 'LAN-DeviceID',
            trusted: Boolean(existingTrust?.trusted),
            revoked: false,
          }).catch(() => {});
        }
        const peerInfo = {
          mode: 'lan',
          ready: true,
          deviceId: remoteDevId,
          fingerprint: remoteFp,
          name: remoteName,
          safetyNumber: '',
          trusted: Boolean(existingTrust?.trusted),
        };
        this.peerSec.set(peerId, peerInfo);
        this.session.markPeerVerified(peerId, peerInfo);
        if (!already) {
          // Echo back so peer also marks us ready (handles host reload seamlessly)
          await this.session.sendSignal(peerId, {
            t: 'lan-hello',
            deviceId: this.identity.deviceId,
            fingerprint: this.identity.fingerprint,
            deviceName: this.env.deviceName,
            role: this.session.role,
          }).catch(() => {});
          this.cb.onPeerAuthenticated?.(peerId, peerInfo);
        }
        return;
      }

      if (msg.t === 'hs-reject') {
        this.peerSec.delete(peerId);
        this.cb.onAuthError?.({ code: msg.code || 'handshake-failed', message: msg.message || 'Pairing rejected.' });
        return;
      }

      if (msg.t === 'lan-ctrl') {
        const peer = this.peerSec.get(peerId);
        if (!peer || !peer.ready) return;
        await this._handleControlMessage(peerId, msg.payload);
        return;
      }
      return;
    }

    // --- Peer-to-Peer WebRTC E2E Handshake (X25519 + Ed25519 + HKDF-SHA256) ---
    if (msg.t === 'hs-init' && this.session.role === 'host') {
      const pairCheck = this.session.validatePairingAttempt(msg.qrNonce || '');
      if (!pairCheck.ok) {
        await this.session.sendSignal(peerId, { t: 'hs-reject', code: pairCheck.code, message: pairCheck.message }).catch(() => {});
        this.session.disconnectPeer(peerId, pairCheck.message);
        return;
      }
      const jPubRaw = fromB64Url(msg.devicePub);
      const { deviceId: jDeviceId, fingerprint: jFp } = await computeDeviceId(jPubRaw);
      if (constantTimeEqual(jDeviceId, this.identity.deviceId)) {
        await this.session.sendSignal(peerId, { t: 'hs-reject', code: 'self-join-forbidden', message: "You can't join your own room on this device." }).catch(() => {});
        this.session.disconnectPeer(peerId, "You can't join your own room on this device.");
        return;
      }
      if (await isDeviceRevoked(jDeviceId)) {
        await this.session.sendSignal(peerId, { t: 'hs-reject', code: 'device-revoked', message: 'This device was revoked by the host.' }).catch(() => {});
        this.session.disconnectPeer(peerId, 'Revoked device rejected');
        return;
      }
      const requestedAlg = msg.kexAlg === 'X25519' ? 'X25519' : 'ECDH-P256';
      let hEph = await generateEphemeralKeyPair(requestedAlg);
      let jEphRaw = fromB64Url(msg.ephPub);
      if (hEph.alg !== requestedAlg) {
        if (hEph.alg === 'ECDH-P256' && msg.ecdhPub) {
          jEphRaw = fromB64Url(msg.ecdhPub);
        } else {
          await this.session.sendSignal(peerId, { t: 'hs-reject', code: 'kex-unsupported', message: 'Key exchange mismatch.' }).catch(() => {});
          return;
        }
      }
      const hNonce = randomBytes(32);
      const jNonce = fromB64Url(msg.nonce);
      const transcript = await computeHandshakeTranscript({
        roomCode: this.session.code,
        hostPubRaw: this.identity.pubRaw,
        hostEphRaw: hEph.pubRaw,
        hostNonce: hNonce,
        joinerPubRaw: jPubRaw,
        joinerEphRaw: jEphRaw,
        joinerNonce: jNonce,
        qrNonce: msg.qrNonce || '',
        passphrase: this.session.passphrase,
      });
      const hostSig = await signWithIdentity(this.identity, transcript);
      this.pendingHandshake.set(peerId, {
        role: 'host', hEph, hNonce, jPubRaw, jPubB64: msg.devicePub, jIdAlg: msg.idAlg,
        jDeviceId, jFp, jName: String(msg.deviceName || 'Peer Device').replace(/[\x00-\x1f]/g, '').slice(0, 48),
        jEphRaw, transcript,
      });
      await this.session.sendSignal(peerId, {
        t: 'hs-resp', v: 3, kexAlg: hEph.alg, idAlg: this.identity.alg,
        devicePub: this.identity.pubB64, ephPub: hEph.pubB64,
        nonce: toB64Url(hNonce), sig: toB64Url(hostSig), deviceName: this.env.deviceName,
      });
      return;
    }

    if (msg.t === 'hs-resp' && this.session.role === 'joiner') {
      const hs = this.pendingHandshake.get(peerId);
      if (!hs || hs.role !== 'joiner') return;
      if (hs.retryTimers) hs.retryTimers.forEach((t) => clearTimeout(t));
      const hPubRaw = fromB64Url(msg.devicePub);
      const { deviceId: hDeviceId, fingerprint: hFp } = await computeDeviceId(hPubRaw);
      if (constantTimeEqual(hDeviceId, this.identity.deviceId)) {
        this.pendingHandshake.delete(peerId);
        this.cb.onAuthError?.({ code: 'self-join-forbidden', message: "You can't join your own room on this device." });
        return;
      }
      if (await isDeviceRevoked(hDeviceId)) {
        this.pendingHandshake.delete(peerId);
        this.cb.onAuthError?.({ code: 'device-revoked', message: 'Host device is in your revoked list.' });
        return;
      }
      const chosenEph = (msg.kexAlg === 'ECDH-P256' && hs.eph.alg !== 'ECDH-P256' && hs.ephFallback) ? hs.ephFallback : hs.eph;
      const hEphRaw = fromB64Url(msg.ephPub);
      const hNonce = fromB64Url(msg.nonce);
      const hSig = fromB64Url(msg.sig);
      const transcript = await computeHandshakeTranscript({
        roomCode: this.session.code,
        hostPubRaw: hPubRaw, hostEphRaw: hEphRaw, hostNonce: hNonce,
        joinerPubRaw: this.identity.pubRaw, joinerEphRaw: chosenEph.pubRaw, joinerNonce: hs.jNonce,
        qrNonce: this.session.qrNonce || '', passphrase: this.session.passphrase,
      });
      const validHost = await verifyPeerSignature(msg.idAlg, hPubRaw, hSig, transcript);
      if (!validHost) {
        this.pendingHandshake.delete(peerId);
        this.cb.onAuthError?.({ code: 'impersonation-detected', message: 'Host signature verification failed.' });
        return;
      }
      const shared = await deriveSharedBits(chosenEph.alg, chosenEph.privateKey, hEphRaw);
      const secState = await deriveSessionKeys(shared, transcript, 'joiner');
      const joinerProveMsg = await sha256Bytes(concatBytes(enc.encode('DirectDrop-Joiner-v3|'), transcript));
      const joinerSig = await signWithIdentity(this.identity, joinerProveMsg);
      const existingTrust = await getDeviceRecord(hDeviceId);
      const hostName = String(msg.deviceName || 'Host Device').replace(/[\x00-\x1f]/g, '').slice(0, 48);
      await upsertDeviceTrust({
        deviceId: hDeviceId, fingerprint: hFp, name: hostName, pubB64: msg.devicePub, alg: msg.idAlg,
        trusted: Boolean(existingTrust?.trusted), revoked: false,
      });
      this.peerSec.set(peerId, {
        mode: 'e2e', ...secState, ready: false, deviceId: hDeviceId, fingerprint: hFp,
        name: hostName, trusted: Boolean(existingTrust?.trusted),
      });
      this.pendingHandshake.delete(peerId);
      await this.session.sendSignal(peerId, { t: 'hs-fin', sig: toB64Url(joinerSig) });
      return;
    }

    if (msg.t === 'hs-fin' && this.session.role === 'host') {
      const hs = this.pendingHandshake.get(peerId);
      if (!hs || hs.role !== 'host') return;
      this.pendingHandshake.delete(peerId);
      const joinerProveMsg = await sha256Bytes(concatBytes(enc.encode('DirectDrop-Joiner-v3|'), hs.transcript));
      const validJoiner = await verifyPeerSignature(hs.jIdAlg, hs.jPubRaw, fromB64Url(msg.sig), joinerProveMsg);
      if (!validJoiner) {
        this.session.recordFailedPairing();
        await this.session.sendSignal(peerId, { t: 'hs-reject', code: 'impersonation-detected', message: 'Device identity proof failed.' }).catch(() => {});
        this.session.disconnectPeer(peerId, 'Invalid peer signature');
        return;
      }
      const shared = await deriveSharedBits(hs.hEph.alg, hs.hEph.privateKey, hs.jEphRaw);
      const secState = await deriveSessionKeys(shared, hs.transcript, 'host');
      this.session.consumePairingCode();
      const existingTrust = await getDeviceRecord(hs.jDeviceId);
      await upsertDeviceTrust({
        deviceId: hs.jDeviceId, fingerprint: hs.jFp, name: hs.jName, pubB64: hs.jPubB64, alg: hs.jIdAlg,
        trusted: Boolean(existingTrust?.trusted), revoked: false,
      });
      const peerInfo = {
        mode: 'e2e', ...secState, ready: true, deviceId: hs.jDeviceId, fingerprint: hs.jFp,
        name: hs.jName, trusted: Boolean(existingTrust?.trusted),
      };
      this.peerSec.set(peerId, peerInfo);
      this.session.markPeerVerified(peerId, peerInfo);
      const okEnv = await encryptControlMsg(peerInfo, { t: 'hs-ok' });
      await this.session.sendSignal(peerId, okEnv);
      this.cb.onPeerAuthenticated?.(peerId, peerInfo);
      return;
    }

    if (msg.t === 'hs-reject') {
      const _r = this.pendingHandshake.get(peerId);
      if (_r?.retryTimers) _r.retryTimers.forEach((t) => clearTimeout(t));
      this.pendingHandshake.delete(peerId);
      this.peerSec.delete(peerId);
      this.cb.onAuthError?.({ code: msg.code || 'handshake-failed', message: msg.message || 'Pairing rejected.' });
      return;
    }

    if (msg.t === 'enc-ctrl') {
      const sec = this.peerSec.get(peerId);
      if (!sec || sec.mode !== 'e2e') return;
      let ctrl;
      try { ctrl = await decryptControlMsg(sec, msg); }
      catch {
        this.cb.onAuthError?.({ code: 'tamper-detected', message: 'Tampered or replayed control message rejected.' });
        return;
      }
      if (ctrl.t === 'hs-ok' && !sec.ready) {
        sec.ready = true;
        this.session.markPeerVerified(peerId, sec);
        this.cb.onPeerAuthenticated?.(peerId, sec);
        return;
      }
      if (!sec.ready) return;
      await this._handleControlMessage(peerId, ctrl);
    }
  }

  async _sendControl(peerId, obj) {
    const sec = this.peerSec.get(peerId);
    if (!sec || !sec.ready) throw new Error('Peer not connected');
    if (sec.mode === 'lan') {
      await this.session.sendSignal(peerId, { t: 'lan-ctrl', payload: obj });
      return;
    }
    const env = await encryptControlMsg(sec, obj);
    await this.session.sendSignal(peerId, env);
  }

  // ==========================================================================
  // Outgoing File Transfers (Raw Streaming on LAN | Parallel E2E on WebRTC)
  // ==========================================================================
  sendFiles(files) {
    const list = [...files].filter((f) => f && Number.isFinite(f.size) && f.size >= 0);
    if (!list.length) return Promise.resolve();

    const jobs = [];
    for (const file of list) {
      const id = toB64Url(randomBytes(12));
      const cleanName = sanitizeFilename(file.name);
      if (file.size > MAX_FILE_BYTES) {
        this.cb.onTransferStart?.({ id, name: cleanName, size: file.size, direction: 'send', statusText: 'Rejected' });
        this.cb.onTransferError?.(id, `Exceeds ${formatBytes(MAX_FILE_BYTES)} size limit`);
        continue;
      }
      this.cb.onTransferStart?.({ id, name: cleanName, size: file.size, direction: 'send', statusText: 'Waiting for receiver' });
      jobs.push({ id, file, cleanName });
    }

    const run = this._sendChain.then(async () => {
      for (const { id, file, cleanName } of jobs) {
        if (this.canceledQueued.delete(id)) continue;
        const verifiedPeers = this.session.getVerifiedPeers();
        if (!verifiedPeers.length) {
          this.cb.onTransferError?.(id, 'No peer connected');
          continue;
        }
        await this._sendSingleFile(id, file, cleanName, verifiedPeers[0]);
      }
    });
    this._sendChain = run.catch(() => {});
    return run;
  }

  async _sendSingleFile(id, file, cleanName, peer) {
    const peerId = peer.id;
    const sec = this.peerSec.get(peerId);
    if (!sec || !sec.ready) {
      this.cb.onTransferError?.(id, 'Peer not ready');
      return;
    }

    const isLan = sec.mode === 'lan';
    const chunkSize = isLan
      ? 1024 * 1024
      : Math.min(CHUNK_PLAIN_BYTES, peer.connection?.sctp?.maxMessageSize ? Math.max(16384, peer.connection.sctp.maxMessageSize - 1024) : SAFE_PLAIN_BYTES);
    const totalChunks = file.size === 0 ? 1 : Math.ceil(file.size / chunkSize);
    const transferSalt = isLan ? null : randomBytes(4);

    let canceled = false;
    let approvalResolver = null;
    const approvalPromise = new Promise((resolve) => { approvalResolver = resolve; });

    this.activeSends.set(id, {
      peerId,
      resolveApproval: (accepted) => approvalResolver?.(accepted),
      cancel: (notify) => {
        canceled = true;
        approvalResolver?.(false);
        if (notify) this._sendControl(peerId, { t: 'cancel', id }).catch(() => {});
      },
    });

    try {
      await this._sendControl(peerId, {
        t: 'offer',
        id,
        name: cleanName,
        size: file.size,
        totalChunks,
        mode: isLan ? 'lan-raw' : 'e2e-v3',
        hashMode: isLan ? 'none' : 'sha256-root',
      });

      const accepted = await Promise.race([
        approvalPromise,
        new Promise((res) => setTimeout(() => res('timeout'), 120000)),
      ]);
      if (canceled) return;
      if (accepted !== true) {
        this.activeSends.delete(id);
        this.cb.onTransferCanceled?.(id, accepted === 'timeout' ? 'Offer timed out' : 'Declined by receiver');
        return;
      }

      const startedAt = performance.now();
      this.cb.onSendAccepted?.(id);

      if (isLan) {
        await this._streamRawLan(id, peerId, file, cleanName, startedAt);
        if (canceled) return;
        this.activeSends.delete(id);
        this.cb.onTransferDone?.(id, { elapsedMs: performance.now() - startedAt, size: file.size, verifiedHash: '' });
      } else {
        const ch = await this._waitForChannel(peerId, 4000);
        if (!ch) throw new Error('Direct data channel unavailable');
        const rootHash = await this._streamPipelinedWebRTC(id, peerId, file, ch, sec.sendKey, transferSalt, chunkSize, totalChunks, startedAt, () => canceled);
        if (canceled) return;
        await this._sendControl(peerId, {
          t: 'done',
          id,
          totalChunks,
          totalBytes: file.size,
          sha256: rootHash,
          hashMode: 'sha256-root',
        });
        this.activeSends.delete(id);
        this.cb.onTransferDone?.(id, { elapsedMs: performance.now() - startedAt, size: file.size, verifiedHash: rootHash.slice(0, 12) });
      }
    } catch (err) {
      this.activeSends.delete(id);
      if (!canceled) this.cb.onTransferError?.(id, err?.message || 'Transfer interrupted');
    }
  }

  // Raw Zero-Copy LAN Stream (No JS encryption, No pre-buffering, Full Wi-Fi/Gigabit Speed!)
  _streamRawLan(id, peerId, file, cleanName, startedAt) {
    return new Promise((resolve, reject) => {
      const xhr = new XMLHttpRequest();
      const params = new URLSearchParams({ room: this.session.code, id, name: cleanName });
      xhr.open('POST', `/api/lan/stream?${params.toString()}`);
      xhr.setRequestHeader('Content-Type', 'application/octet-stream');
      xhr.setRequestHeader('X-Room-Token', this.session.lanToken || '');

      const active = this.activeSends.get(id);
      if (active) {
        const origCancel = active.cancel;
        active.cancel = (notify) => {
          xhr.abort();
          origCancel(notify);
          if (notify) {
            fetch(`/api/lan/cancel?room=${encodeURIComponent(this.session.code)}&id=${encodeURIComponent(id)}`, {
              method: 'POST', headers: { 'X-Room-Token': this.session.lanToken || '' },
            }).catch(() => {});
          }
        };
      }

      let lastUi = 0;
      let lastTouch = 0;
      xhr.upload.onprogress = (e) => {
        if (!e.lengthComputable) return;
        const now = performance.now();
        if (now - lastTouch >= 5000) {
          lastTouch = now;
          this.session.touchPeer(peerId);
        }
        if (now - lastUi >= 60 || e.loaded >= e.total) {
          lastUi = now;
          // Hold at 99% while the local server finishes flushing the last buffered bytes to the receiver
          const capped = e.total > 0 && e.loaded >= e.total ? Math.max(0, e.total - 1) : e.loaded;
          this._emitProgress(id, capped, e.total, startedAt, e.loaded >= e.total);
        }
      };
      xhr.onload = () => {
        this.session.touchPeer(peerId);
        if (xhr.status >= 200 && xhr.status < 300) resolve();
        else reject(new Error(`LAN stream failed (${xhr.status})`));
      };
      xhr.onerror = () => reject(new Error('LAN connection lost'));
      xhr.onabort = () => resolve();
      xhr.send(file);
    });
  }

  // Pipelined Parallel WebCrypto AES-256-GCM + SHA-256 Root Sender (Zero Freeze, True Drain Progress!)
  async _streamPipelinedWebRTC(id, peerId, file, ch, sendKey, salt4, chunkSize, totalChunks, startedAt, isCanceled) {
    const batchSize = this.env.isDesktop ? 6 : 4;
    const chunkDigests = new Array(totalChunks);
    let seq = 0, sentBytes = 0, lastUiTs = 0, lastTouchTs = 0;

    while (seq < totalChunks) {
      if (isCanceled()) return '';
      if (ch.readyState !== 'open') throw new Error('Peer disconnected');

      const batchEnd = Math.min(seq + batchSize, totalChunks);
      const batchPromises = [];

      // Read, hash, and AES-256-GCM encrypt chunks concurrently
      for (let s = seq; s < batchEnd; s++) {
        const start = s * chunkSize;
        const end = Math.min(start + chunkSize, file.size);
        const isFinal = s === totalChunks - 1;
        batchPromises.push(
          (async () => {
            const plain = file.size === 0 ? new Uint8Array(0) : new Uint8Array(await file.slice(start, end).arrayBuffer());
            const [frame, digest] = await Promise.all([
              encryptChunkFrame(sendKey, id, salt4, s, totalChunks, isFinal, plain),
              sha256Bytes(plain),
            ]);
            return { s, frame, digest, plainLen: plain.byteLength };
          })()
        );
      }

      const results = await Promise.all(batchPromises);
      if (isCanceled()) return '';

      // Push encrypted frames in strict sequence order with SCTP backpressure
      for (const item of results) {
        if (isCanceled()) return '';
        if (ch.readyState !== 'open') throw new Error('Peer disconnected');
        if (ch.bufferedAmount >= HIGH_WATERMARK) {
          await this._waitBufferedLow(ch);
          if (isCanceled()) return '';
        }
        if (ch.readyState !== 'open') throw new Error('Peer disconnected');
        ch.send(item.frame);
        chunkDigests[item.s] = item.digest;
        sentBytes += item.plainLen;
      }

      seq = batchEnd;
      const now = performance.now();
      if (now - lastTouchTs >= 5000) {
        lastTouchTs = now;
        this.session.touchPeer(peerId);
      }
      if (now - lastUiTs >= 60 || seq === totalChunks) {
        lastUiTs = now;
        // Reflect true bytes flushed onto the wire (never jump to 100% while MiBs remain buffered)
        const wireBytes = file.size === 0 ? 0 : Math.max(0, Math.min(file.size - 1, sentBytes - ch.bufferedAmount));
        this._emitProgress(id, wireBytes, file.size, startedAt, seq === totalChunks && ch.bufferedAmount > 0);
      }
    }

    // Properly drain the remaining SCTP buffer using macrotask yields (NEVER spin synchronously!)
    await this._waitChannelDrain(ch, id, peerId, file.size, startedAt, isCanceled);
    if (isCanceled()) return '';

    // Root SHA-256 over all chunk digests (array-based, zero spread call-stack overflow)
    return toHex(await sha256Bytes(concatByteArray(chunkDigests)));
  }

  // ==========================================================================
  // Incoming Transfers (Explicit Approval -> Raw LAN or Parallel E2E WebRTC)
  // ==========================================================================
  async _handleControlMessage(peerId, msg) {
    const peer = this.peerSec.get(peerId);
    if (!peer || !msg) return;

    if (msg.t === 'offer') {
      const id = String(msg.id || '');
      const cleanName = sanitizeFilename(msg.name);
      const size = Math.max(0, Number(msg.size) || 0);
      const totalChunks = Math.max(1, Number(msg.totalChunks) || 1);
      if (!id || size > MAX_FILE_BYTES) {
        await this._sendControl(peerId, { t: 'decline', id }).catch(() => {});
        return;
      }

      const state = {
        id,
        peerId,
        mode: msg.mode === 'lan-raw' ? 'lan-raw' : 'e2e-v3',
        name: cleanName,
        size,
        totalChunks,
        accepted: false,
        canceled: false,
        nextFrameSeq: 0,
        completedSeq: 0,
        receivedBytes: 0,
        sawFinalChunk: false,
        chunks: [],
        chunkDigests: new Array(totalChunks),
        commitChain: Promise.resolve(),
        disk: null,
        abortController: null,
        startedAt: 0,
        lastUiTs: 0,
        doneMsg: null,
      };
      this.incoming.set(id, state);

      this.cb.onIncomingOffer?.({
        id,
        name: cleanName,
        size,
        senderName: peer.name,
        senderFingerprint: peer.fingerprint,
        senderTrusted: peer.trusted,
      });
      return;
    }

    if (msg.t === 'accept') {
      this.activeSends.get(msg.id)?.resolveApproval?.(true);
      return;
    }
    if (msg.t === 'decline') {
      this.activeSends.get(msg.id)?.resolveApproval?.(false);
      return;
    }
    if (msg.t === 'cancel') {
      this._handleRemoteCancel(msg.id);
      return;
    }
    if (msg.t === 'done') {
      const state = this.incoming.get(msg.id);
      if (!state || state.canceled || !state.accepted) return;
      state.doneMsg = msg;
      await state.commitChain;
      await this._tryCompleteWebRtc(state);
    }
  }

  async acceptIncoming(id) {
    const state = this.incoming.get(id);
    if (!state || state.accepted || state.canceled) return;
    state.accepted = true;
    state.startedAt = performance.now();
    if (this.saveDirHandle) {
      state.disk = await this._openPartWriter(state.name);
    }
    if (state.mode === 'e2e-v3') {
      this.currentIncoming.set(state.peerId, id);
    }
    this.cb.onTransferAccepted?.(id);
    await this._sendControl(state.peerId, { t: 'accept', id });

    if (state.mode === 'lan-raw') {
      const pendingLan = this.lanPendingStreams.get(id);
      if (pendingLan) {
        this.lanPendingStreams.delete(id);
        this._drainRawLanStream(state, pendingLan.url);
      }
    }
  }

  async declineIncoming(id) {
    const state = this.incoming.get(id);
    if (!state) return;
    state.canceled = true;
    this.incoming.delete(id);
    this.lanPendingStreams.delete(id);
    await this._sendControl(state.peerId, { t: 'decline', id }).catch(() => {});
    this.cb.onTransferCanceled?.(id, 'Declined');
  }

  _onLanStreamAvailable(msg) {
    const url = `/api/lan/stream?room=${encodeURIComponent(this.session.code)}&id=${encodeURIComponent(msg.id)}&ticket=${encodeURIComponent(msg.ticket || '')}`;
    const state = this.incoming.get(msg.id);
    if (state && state.accepted && !state.canceled) {
      this._drainRawLanStream(state, url);
    } else {
      this.lanPendingStreams.set(msg.id, { url, from: msg.from });
    }
  }

  // Raw Zero-Copy LAN Receiver (No concatBytes copies, No JS decryption!)
  async _drainRawLanStream(state, url) {
    // For huge files (>256 MiB) without File System Access, delegate to native browser download manager (0 JS RAM!)
    if (state.size > LAN_NATIVE_DL_THRESHOLD && !state.disk) {
      this.incoming.delete(state.id);
      const a = document.createElement('a');
      a.href = url;
      a.download = state.name;
      document.body.appendChild(a);
      a.click();
      a.remove();
      this.cb.onTransferDone?.(state.id, {
        elapsedMs: 0,
        size: state.size,
        savedToDisk: true,
        nativeDownload: true,
        filename: state.name,
        verifiedHash: '',
      });
      return;
    }

    const controller = new AbortController();
    state.abortController = controller;

    try {
      const res = await fetch(url, { signal: controller.signal });
      if (!res.ok || !res.body) throw new Error(`HTTP ${res.status}`);
      const reader = res.body.getReader();

      while (true) {
        const { done, value } = await reader.read();
        if (done) break;
        if (state.canceled) return;
        state.receivedBytes += value.byteLength;
        if (state.receivedBytes > state.size) throw new Error('Oversized stream rejected');

        if (state.disk) {
          await state.disk.writer.write(value);
        } else {
          state.chunks.push(value);
        }

        const now = performance.now();
        if (now - state.lastUiTs >= 60 || state.receivedBytes >= state.size) {
          state.lastUiTs = now;
          this.session.touchPeer(state.peerId);
          this._emitProgress(state.id, state.receivedBytes, state.size, state.startedAt);
        }
      }

      if (state.receivedBytes !== state.size) {
        throw new Error('Truncated LAN transfer');
      }

      this.incoming.delete(state.id);
      if (state.disk) {
        const finalName = await this._commitPartWriter(state.disk);
        this.cb.onTransferDone?.(state.id, {
          elapsedMs: performance.now() - state.startedAt,
          size: state.size,
          savedToDisk: true,
          filename: finalName || state.name,
          verifiedHash: '',
        });
      } else {
        const blob = new Blob(state.chunks, { type: 'application/octet-stream' });
        state.chunks = [];
        this.revokeTransferUrl(state.id);
        const dlUrl = URL.createObjectURL(blob);
        this.objectUrls.set(state.id, dlUrl);
        this.cb.onTransferDone?.(state.id, {
          elapsedMs: performance.now() - state.startedAt,
          size: state.size,
          savedToDisk: false,
          downloadUrl: dlUrl,
          filename: state.name,
          verifiedHash: '',
        });
      }
    } catch (err) {
      if (!state.canceled) {
        await this._failIncoming(state, err?.message || 'LAN transfer interrupted');
      }
    }
  }

  // Pipelined Parallel Decryption for WebRTC E2E Frames
  _onWebRtcBinaryFrame(peerId, data) {
    const tid = this.currentIncoming.get(peerId);
    if (!tid) return;
    const state = this.incoming.get(tid);
    const sec = this.peerSec.get(peerId);
    if (!state || !sec || sec.mode !== 'e2e' || !state.accepted || state.canceled) return;

    // Assign strict expected sequence number immediately on arrival, then decrypt + hash in parallel!
    const expectedSeq = state.nextFrameSeq++;
    const decryptJob = (async () => {
      try {
        const { isFinal, plaintext } = await decryptChunkFrame(sec.recvKey, state.id, expectedSeq, state.totalChunks, data);
        const digest = await sha256Bytes(plaintext);
        return { ok: true, expectedSeq, isFinal, plaintext, digest };
      } catch (err) {
        return { ok: false, err };
      }
    })();

    // Commit decrypted plaintext in strict order while subsequent frames decrypt concurrently
    state.commitChain = state.commitChain.then(async () => {
      if (state.canceled) return;
      try {
        const res = await decryptJob;
        if (!res.ok) throw res.err;
        const { expectedSeq: seq, isFinal, plaintext, digest } = res;
        if (state.canceled) return;
        if (state.receivedBytes + plaintext.byteLength > state.size) {
          throw new Error('Oversized transfer data rejected');
        }
        state.completedSeq++;
        state.receivedBytes += plaintext.byteLength;
        state.chunkDigests[seq] = digest;
        if (isFinal) state.sawFinalChunk = true;

        if (state.disk) {
          await state.disk.writer.write(plaintext);
        } else {
          state.chunks.push(plaintext);
        }

        const now = performance.now();
        if (now - state.lastUiTs >= 60 || state.receivedBytes >= state.size) {
          state.lastUiTs = now;
          this._emitProgress(state.id, state.receivedBytes, state.size, state.startedAt);
        }

        if (state.completedSeq === state.totalChunks && state.doneMsg) {
          await this._tryCompleteWebRtc(state);
        }
      } catch (err) {
        if (!state.canceled) {
          await this._failIncoming(state, err?.message || 'Tampered or reordered chunk rejected');
        }
      }
    });
  }

  async _tryCompleteWebRtc(state) {
    if (!state.doneMsg || state.completedSeq < state.totalChunks) return;
    if (this.incoming.get(state.id) !== state) return;

    if (!state.sawFinalChunk || state.completedSeq !== state.doneMsg.totalChunks || state.receivedBytes !== state.doneMsg.totalBytes) {
      await this._failIncoming(state, 'Truncated transfer rejected');
      return;
    }

    const actualRoot = toHex(await sha256Bytes(concatByteArray(state.chunkDigests)));
    if (!constantTimeEqual(actualRoot, String(state.doneMsg.sha256 || ''))) {
      await this._failIncoming(state, 'SHA-256 verification failed — corrupt file deleted');
      return;
    }

    this.incoming.delete(state.id);
    if (this.currentIncoming.get(state.peerId) === state.id) {
      this.currentIncoming.delete(state.peerId);
    }

    if (state.disk) {
      const finalName = await this._commitPartWriter(state.disk);
      this.cb.onTransferDone?.(state.id, {
        elapsedMs: performance.now() - state.startedAt,
        size: state.size,
        savedToDisk: true,
        filename: finalName || state.name,
        verifiedHash: actualRoot.slice(0, 12),
      });
    } else {
      const blob = new Blob(state.chunks, { type: 'application/octet-stream' });
      state.chunks = [];
      this.revokeTransferUrl(state.id);
      const url = URL.createObjectURL(blob);
      this.objectUrls.set(state.id, url);
      this.cb.onTransferDone?.(state.id, {
        elapsedMs: performance.now() - state.startedAt,
        size: state.size,
        savedToDisk: false,
        downloadUrl: url,
        filename: state.name,
        verifiedHash: actualRoot.slice(0, 12),
      });
    }
  }

  async _failIncoming(state, reason) {
    state.canceled = true;
    state.chunks = [];
    if (state.abortController) state.abortController.abort();
    if (state.disk) await this._deletePartWriter(state.disk);
    this.incoming.delete(state.id);
    if (this.currentIncoming.get(state.peerId) === state.id) this.currentIncoming.delete(state.peerId);
    this.cb.onTransferError?.(state.id, reason);
  }

  cancelTransfer(id) {
    const active = this.activeSends.get(id);
    if (active) {
      active.cancel(true);
      this.activeSends.delete(id);
      this.cb.onTransferCanceled?.(id, 'Canceled');
      return;
    }
    const incoming = this.incoming.get(id);
    if (incoming) {
      incoming.canceled = true;
      incoming.chunks = [];
      if (incoming.disk) this._deletePartWriter(incoming.disk);
      if (incoming.abortController) incoming.abortController.abort();
      this._sendControl(incoming.peerId, { t: 'cancel', id }).catch(() => {});
      if (this.session.mode === 'lan-desktop') {
        fetch(`/api/lan/cancel?room=${encodeURIComponent(this.session.code)}&id=${encodeURIComponent(id)}`, {
          method: 'POST', headers: { 'X-Room-Token': this.session.lanToken || '' },
        }).catch(() => {});
      }
      this.incoming.delete(id);
      this.lanPendingStreams.delete(id);
      this.cb.onTransferCanceled?.(id, 'Canceled — partial data deleted');
      return;
    }
    this.canceledQueued.add(id);
    this.cb.onTransferCanceled?.(id, 'Canceled');
  }

  _handleRemoteCancel(id) {
    const state = this.incoming.get(id);
    if (state) {
      state.canceled = true;
      state.chunks = [];
      if (state.disk) this._deletePartWriter(state.disk);
      if (state.abortController) state.abortController.abort();
      this.incoming.delete(id);
      this.lanPendingStreams.delete(id);
      this.cb.onTransferCanceled?.(id, 'Canceled by sender — partial data deleted');
    }
    const active = this.activeSends.get(id);
    if (active) { active.cancel(false); this.activeSends.delete(id); this.cb.onTransferCanceled?.(id, 'Canceled by receiver'); }
  }

  async _waitForChannel(peerId, timeoutMs) {
    const ch = this.channels.get(peerId);
    if (!ch || ch.readyState === 'closed' || ch.readyState === 'closing') return null;
    if (ch.readyState === 'open') return ch;
    return new Promise((resolve) => {
      const timer = setTimeout(() => { cleanup(); resolve(ch.readyState === 'open' ? ch : null); }, timeoutMs);
      const onOpen = () => { cleanup(); resolve(ch); };
      const onClose = () => { cleanup(); resolve(null); };
      const cleanup = () => { clearTimeout(timer); ch.removeEventListener('open', onOpen); ch.removeEventListener('close', onClose); };
      ch.addEventListener('open', onOpen); ch.addEventListener('close', onClose);
    });
  }

  _waitBufferedLow(ch, fallbackMs = 120) {
    return new Promise((resolve) => {
      if (ch.bufferedAmount <= LOW_WATERMARK || ch.readyState !== 'open') {
        setTimeout(resolve, 0);
        return;
      }
      let settled = false;
      const done = () => {
        if (settled) return; settled = true; clearTimeout(timer);
        ch.removeEventListener('bufferedamountlow', done);
        ch.removeEventListener('close', done);
        ch.removeEventListener('error', done);
        resolve();
      };
      const timer = setTimeout(done, fallbackMs);
      ch.addEventListener('bufferedamountlow', done);
      ch.addEventListener('close', done);
      ch.addEventListener('error', done);
    });
  }

  async _waitChannelDrain(ch, id, peerId, totalSize, startedAt, isCanceled) {
    let lastAmt = ch.bufferedAmount;
    let lastProgressAt = performance.now();
    let lastUiAt = 0;

    while (ch.bufferedAmount > 0 && ch.readyState === 'open' && !isCanceled()) {
      await new Promise((resolve) => {
        let settled = false;
        const done = () => {
          if (settled) return; settled = true; clearTimeout(timer);
          ch.removeEventListener('close', done);
          ch.removeEventListener('error', done);
          resolve();
        };
        const timer = setTimeout(done, 25);
        ch.addEventListener('close', done);
        ch.addEventListener('error', done);
      });

      if (isCanceled()) return;
      if (ch.readyState !== 'open') throw new Error('Peer disconnected');

      const now = performance.now();
      const curAmt = ch.bufferedAmount;
      if (curAmt < lastAmt) {
        lastAmt = curAmt;
        lastProgressAt = now;
        this.session.touchPeer(peerId);
      } else if (now - lastProgressAt > 30000) {
        throw new Error('Transfer stalled — peer stopped receiving');
      }

      if (now - lastUiAt >= 80) {
        lastUiAt = now;
        const wireBytes = totalSize === 0 ? 0 : Math.max(0, Math.min(totalSize - 1, totalSize - curAmt));
        this._emitProgress(id, wireBytes, totalSize, startedAt, true);
      }
    }
  }

  _emitProgress(id, transferred, total, startedAt, finishing = false) {
    const progress = total > 0 ? Math.min(finishing ? 0.99 : 1, transferred / total) : 1;
    const elapsedSec = Math.max(0.05, (performance.now() - startedAt) / 1000);
    const speed = transferred / elapsedSec;
    this.cb.onTransferProgress?.(id, progress, {
      transferred,
      total,
      speed,
      eta: speed > 0 ? Math.max(0, (total - transferred) / speed) : 0,
      finishing,
    });
  }
}
