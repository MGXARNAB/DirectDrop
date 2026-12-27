/**
 * DirectDrop — Local LAN Streaming Transfer Engine
 * - Raw zero-copy HTTP streaming over local Wi-Fi/Ethernet (1 MiB pipe, 4 MiB TCP buffers)
 * - Targeted per-peer streaming (?to=<peerId>) for zero stalls in multi-device rooms
 * - Explicit receiver approval (Accept / Decline), exact byte-length verification, non-overwriting disk saves
 * - Native browser download manager fallback for >256 MiB files without File System Access
 */

import {
  toB64Url, randomBytes, constantTimeEqual,
  sanitizeFilename, getDeviceRecord, isDeviceRevoked, upsertDeviceTrust,
} from './security.js?v=3.7';

export const MAX_FILE_BYTES = 2 * 1024 ** 3; // 2 GiB hard cap
const LAN_NATIVE_DL_THRESHOLD = 256 * 1024 * 1024; // >256 MiB without File System Access -> native browser download

export function formatBytes(bytes) {
  if (!Number.isFinite(bytes) || bytes < 0) return '0 B';
  if (bytes < 1024) return `${bytes} B`;
  const units = ['B', 'KiB', 'MiB', 'GiB'];
  let i = 0, v = bytes;
  do { v /= 1024; i++; } while (v >= 1024 && i < units.length - 1);
  return `${v.toFixed(v >= 100 ? 0 : 1)} ${units[i]}`;
}

export function formatSpeed(bps) { return `${formatBytes(bps)}/s`; }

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
    this.cb = callbacks || {};

    this.peerSec = new Map();
    this.incoming = new Map();
    this.activeSends = new Map();
    this.canceledQueued = new Set();
    this.lanPendingStreams = new Map();
    this.objectUrls = new Map();

    this.saveDirHandle = null;
    this._unsubSignal = null;
    this._unsubLan = null;
    this._sendChain = Promise.resolve();
  }

  setSaveDirectory(dirHandle) { this.saveDirHandle = dirHandle || null; }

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
    for (let i = 1; i < 1000; i++) {
      try {
        await this.saveDirHandle.getFileHandle(candidate, { create: false });
        candidate = `${stem} (${i})${ext}`;
      } catch {
        return candidate;
      }
    }
    return `${stem} (${Date.now()})${ext}`;
  }

  async _openPartWriter(safeName) {
    if (!this.saveDirHandle) return null;
    try {
      const partName = `.ddpart-${Date.now()}-${toB64Url(randomBytes(6))}.tmp`;
      const handle = await this.saveDirHandle.getFileHandle(partName, { create: true });
      const writer = await handle.createWritable();
      return { partName, handle, writer, targetName: safeName };
    } catch {
      return null;
    }
  }

  async _commitPartWriter(disk) {
    if (!disk) return null;
    await disk.writer.close();
    const finalName = await this._pickNonOverwritingName(disk.targetName);
    if (typeof disk.handle.move === 'function') {
      await disk.handle.move(finalName);
      return finalName;
    }
    const file = await disk.handle.getFile();
    const finalHandle = await this.saveDirHandle.getFileHandle(finalName, { create: true });
    const out = await finalHandle.createWritable();
    await file.stream().pipeTo(out);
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
    this._unsubLan = this.session.onLanEvent((ev, msg) => {
      if (ev === 'stream') this._onLanStreamAvailable(msg);
      else if (ev === 'cancel' && msg?.id) this._handleRemoteCancel(msg.id);
    });
  }

  detachRoom() {
    if (this._unsubSignal) { this._unsubSignal(); this._unsubSignal = null; }
    if (this._unsubLan) { this._unsubLan(); this._unsubLan = null; }
    for (const [id, active] of this.activeSends.entries()) {
      active.cancel(false);
      this.cb.onTransferCanceled?.(id, 'Disconnected');
    }
    this.activeSends.clear();
    for (const [, state] of this.incoming.entries()) {
      state.canceled = true;
      state.chunks = [];
      if (state.abortController) state.abortController.abort();
      if (state.disk) this._deletePartWriter(state.disk);
    }
    this.incoming.clear();
    this.peerSec.clear();
    this.lanPendingStreams.clear();
  }

  registerPeer(peerId) {
    this.session.sendSignal(peerId, {
      t: 'lan-hello',
      deviceId: this.identity.deviceId,
      fingerprint: this.identity.fingerprint,
      deviceName: this.env.deviceName,
      role: this.session.role,
    }).catch(() => {});
  }

  unregisterPeer(peerId) {
    this.peerSec.delete(peerId);
    for (const [id, active] of [...this.activeSends.entries()]) {
      if (active.peerId === peerId) {
        active.cancel(false);
        this.activeSends.delete(id);
        this.cb.onTransferError?.(id, 'Peer disconnected');
      }
    }
    for (const [id, state] of [...this.incoming.entries()]) {
      if (state.peerId === peerId) {
        state.canceled = true;
        state.chunks = [];
        if (state.abortController) state.abortController.abort();
        if (state.disk) this._deletePartWriter(state.disk);
        this.incoming.delete(id);
        this.cb.onTransferError?.(id, 'Peer disconnected — partial data deleted');
      }
    }
  }

  async _handleSignal(peerId, msg) {
    if (!msg || typeof msg !== 'object') return;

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
        ready: true,
        deviceId: remoteDevId,
        fingerprint: remoteFp,
        name: remoteName,
        trusted: Boolean(existingTrust?.trusted),
      };
      this.peerSec.set(peerId, peerInfo);
      this.session.markPeerVerified(peerId, peerInfo);
      if (!already) {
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
    }
  }

  async _sendControl(peerId, obj) {
    const peer = this.peerSec.get(peerId);
    if (!peer || !peer.ready) throw new Error('Peer not connected');
    await this.session.sendSignal(peerId, { t: 'lan-ctrl', payload: obj });
  }

  // --- Outgoing File Transfers ---
  sendFiles(files) {
    const list = [...files].filter((f) => f && Number.isFinite(f.size) && f.size >= 0);
    if (!list.length) return Promise.resolve();

    const verifiedPeers = this.session.getVerifiedPeers();
    const targetPeers = verifiedPeers.length ? verifiedPeers : [null];
    const multiPeer = targetPeers.length > 1;
    const jobs = [];

    for (const file of list) {
      const cleanName = sanitizeFilename(file.name);
      for (const peer of targetPeers) {
        const id = toB64Url(randomBytes(12));
        const displayName = multiPeer && peer ? `${cleanName} -> ${peer.name}` : cleanName;
        if (file.size > MAX_FILE_BYTES) {
          this.cb.onTransferStart?.({ id, name: displayName, size: file.size, direction: 'send', statusText: 'Rejected' });
          this.cb.onTransferError?.(id, `Exceeds ${formatBytes(MAX_FILE_BYTES)} size limit`);
          continue;
        }
        this.cb.onTransferStart?.({ id, name: displayName, size: file.size, direction: 'send', statusText: 'Waiting for receiver' });
        jobs.push({ id, file, cleanName, peerId: peer?.id || null });
      }
    }

    const run = this._sendChain.then(async () => {
      for (const job of jobs) {
        if (this.canceledQueued.delete(job.id)) continue;
        const currentPeers = this.session.getVerifiedPeers();
        const target = job.peerId ? currentPeers.find((p) => p.id === job.peerId) : currentPeers[0];
        if (!target) {
          this.cb.onTransferError?.(job.id, 'No peer connected');
          continue;
        }
        await this._sendSingleFile(job.id, job.file, job.cleanName, target);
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

      await this._streamRawLan(id, peerId, file, cleanName, startedAt);
      if (canceled) return;
      this.activeSends.delete(id);
      this.cb.onTransferDone?.(id, { elapsedMs: performance.now() - startedAt, size: file.size });
    } catch (err) {
      this.activeSends.delete(id);
      if (!canceled) this.cb.onTransferError?.(id, err?.message || 'Transfer interrupted');
    }
  }

  _streamRawLan(id, peerId, file, cleanName, startedAt) {
    return new Promise((resolve, reject) => {
      const xhr = new XMLHttpRequest();
      const params = new URLSearchParams({ room: this.session.code, id, name: cleanName, to: peerId });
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

  // --- Incoming File Transfers ---
  async _handleControlMessage(peerId, msg) {
    const peer = this.peerSec.get(peerId);
    if (!peer || !msg) return;

    if (msg.t === 'offer') {
      const id = String(msg.id || '');
      const cleanName = sanitizeFilename(msg.name);
      const size = Math.max(0, Number(msg.size) || 0);
      if (!id || size > MAX_FILE_BYTES) {
        await this._sendControl(peerId, { t: 'decline', id }).catch(() => {});
        return;
      }

      const state = {
        id,
        peerId,
        name: cleanName,
        size,
        accepted: false,
        canceled: false,
        receivedBytes: 0,
        chunks: [],
        disk: null,
        abortController: null,
        startedAt: 0,
        lastUiTs: 0,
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
    this.cb.onTransferAccepted?.(id);
    await this._sendControl(state.peerId, { t: 'accept', id });

    const pendingLan = this.lanPendingStreams.get(id);
    if (pendingLan) {
      this.lanPendingStreams.delete(id);
      this._drainRawLanStream(state, pendingLan.url);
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

  async _drainRawLanStream(state, url) {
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
        });
      }
    } catch (err) {
      if (!state.canceled) {
        await this._failIncoming(state, err?.message || 'LAN transfer interrupted');
      }
    }
  }

  async _failIncoming(state, reason) {
    state.canceled = true;
    state.chunks = [];
    if (state.abortController) state.abortController.abort();
    if (state.disk) await this._deletePartWriter(state.disk);
    this.incoming.delete(state.id);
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
      fetch(`/api/lan/cancel?room=${encodeURIComponent(this.session.code)}&id=${encodeURIComponent(id)}`, {
        method: 'POST', headers: { 'X-Room-Token': this.session.lanToken || '' },
      }).catch(() => {});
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
