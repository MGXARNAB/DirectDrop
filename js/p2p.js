/**
 * DirectDrop — Local LAN Peer Session, Pairing Lifecycle & SSE Signaling
 * - Single-use 5-minute pairing codes, 30s rotating QR nonces, 5-attempt lockout
 * - 1-minute auto-pause when idle with zero peers + one-tap Resume
 * - Multi-layer No-Self-Join enforcement (same tab, cross-tab BroadcastChannel, LAN server)
 * - Persistent host-reload restoration without duplicate peers
 */

import { randomBytes, toB64Url } from './security.js?v=3.7';

const PAIR_TTL_MS = 5 * 60 * 1000;      // 5-minute pairing expiry
const QR_REFRESH_MS = 30 * 1000;        // 30-second QR rotation
const WAIT_PAUSE_MS = 60 * 1000;        // 1-minute auto-pause if no device connects
const IDLE_TIMEOUT_MS = 5 * 60 * 1000;  // 5-minute idle peer timeout
const MAX_PAIR_ATTEMPTS = 5;

const HOST_REGISTRY_KEY = 'dd-v3-host-rooms';
const TAB_HOST_KEY = 'dd-v3-tab-host';

function loadHostRegistry() {
  try {
    const raw = JSON.parse(localStorage.getItem(HOST_REGISTRY_KEY) || '{}');
    const now = Date.now();
    const cleaned = {};
    for (const [k, v] of Object.entries(raw)) {
      if (v && v.expiresAt > now) cleaned[k] = v;
    }
    return cleaned;
  } catch {
    return {};
  }
}

function saveHostRegistry(reg) {
  try { localStorage.setItem(HOST_REGISTRY_KEY, JSON.stringify(reg)); } catch {}
}

export function getTabHostState() {
  try {
    const raw = JSON.parse(sessionStorage.getItem(TAB_HOST_KEY) || 'null');
    if (raw && raw.expiresAt > Date.now()) return raw;
    sessionStorage.removeItem(TAB_HOST_KEY);
    return null;
  } catch {
    return null;
  }
}

export class PeerSession {
  constructor(env, identity, callbacks) {
    this.env = env;
    this.identity = identity;
    this.cb = callbacks || {};
    this.mode = 'lan-desktop';

    this.role = null;          // 'host' | 'joiner'
    this.code = null;
    this.passphrase = '';
    this.hasPassphrase = false;
    this.hostSessionId = null;
    this.selfId = toB64Url(randomBytes(9));

    this.createdAt = 0;
    this.expiresAt = 0;
    this.pairConsumed = false;
    this.everPaired = false;
    this.failedAttempts = 0;
    this.qrNonce = '';
    this.activeQrNonces = [];

    this.peers = new Map();
    this.eventSource = null;
    this.lanToken = null;
    this.paused = false;
    this.waitDeadline = 0;

    this._qrTimer = null;
    this._idleTimer = null;
    this._waitPauseTimer = null;
    this._lanReconnectTimer = null;
    this._lanEventHandlers = new Set();
    this._signalHandlers = new Set();
    this._joinSeq = 0;
    this._opChain = Promise.resolve();

    // Cross-tab same-device host detector (same browser profile, zero fingerprinting)
    this._bc = typeof BroadcastChannel !== 'undefined' ? new BroadcastChannel('directdrop-v3-tabs') : null;
    if (this._bc) {
      this._bc.addEventListener('message', (e) => {
        const msg = e.data;
        if (!msg || typeof msg !== 'object') return;
        if (msg.t === 'who-hosts' && this.role === 'host' && this.code && msg.code === this.code) {
          this._bc.postMessage({
            t: 'i-host',
            reqId: msg.reqId,
            code: this.code,
            hostDeviceId: this.identity.deviceId,
            hostSessionId: this.hostSessionId,
          });
        }
      });
    }
  }

  onLanEvent(fn) {
    this._lanEventHandlers.add(fn);
    return () => this._lanEventHandlers.delete(fn);
  }

  onSignal(fn) {
    this._signalHandlers.add(fn);
    return () => this._signalHandlers.delete(fn);
  }

  touchPeer(peerId) {
    const p = this.peers.get(peerId);
    if (p) p.lastActivity = Date.now();
  }

  getSecuritySummary() {
    return this.env.lanEncrypted
      ? { encrypted: true, icon: 'lock', title: 'Local TLS 1.3 Enabled' }
      : { encrypted: false, icon: 'wifi', title: 'Local Wi-Fi · Direct Speed' };
  }

  async isLocalDeviceHosting(code) {
    if (this.role === 'host' && this.code === code) return true;
    const reg = loadHostRegistry();
    const rec = reg[code];
    if (rec && rec.hostDeviceId === this.identity.deviceId && rec.expiresAt > Date.now()) {
      return true;
    }
    if (!this._bc) return false;
    return new Promise((resolve) => {
      const reqId = toB64Url(randomBytes(6));
      let done = false;
      const onMsg = (e) => {
        const m = e.data;
        if (m && m.t === 'i-host' && m.reqId === reqId && m.hostDeviceId === this.identity.deviceId) {
          done = true;
          this._bc.removeEventListener('message', onMsg);
          resolve(true);
        }
      };
      this._bc.addEventListener('message', onMsg);
      this._bc.postMessage({ t: 'who-hosts', reqId, code });
      setTimeout(() => {
        if (!done) {
          this._bc.removeEventListener('message', onMsg);
          resolve(false);
        }
      }, 90);
    });
  }

  hostRoom(code, password = '', restoreState = null) {
    const seq = ++this._joinSeq;
    const task = this._opChain.then(async () => {
      await this._leaveInternal(false);
      if (seq !== this._joinSeq) return null;

      this.role = 'host';
      this.code = code;
      this.passphrase = password;
      this.hasPassphrase = Boolean(password || restoreState?.hasPassphrase);
      this.createdAt = restoreState?.createdAt || Date.now();
      this.expiresAt = restoreState?.expiresAt || (this.createdAt + PAIR_TTL_MS);
      this.hostSessionId = restoreState?.hostSessionId || toB64Url(randomBytes(16));
      this.pairConsumed = false;
      this.everPaired = false;
      this.failedAttempts = 0;
      this.paused = false;
      this.peers.clear();

      this._rotateQrNonce(false);
      this._persistHostState();
      this._startHostTimers();
      this._startWaitPauseTimer();

      return this._connectLan(code, password, seq);
    });
    this._opChain = task.catch(() => {});
    return task;
  }

  joinRoomAsPeer(code, password = '', qrNonce = '') {
    const seq = ++this._joinSeq;
    const task = this._opChain.then(async () => {
      if (await this.isLocalDeviceHosting(code)) {
        throw { code: 'self-join-forbidden', message: "You can't join your own room on this device." };
      }

      await this._leaveInternal(true);
      if (seq !== this._joinSeq) return null;

      this.role = 'joiner';
      this.code = code;
      this.passphrase = password;
      this.hasPassphrase = Boolean(password);
      this.qrNonce = qrNonce || '';
      this.createdAt = Date.now();
      this.expiresAt = this.createdAt + PAIR_TTL_MS;
      this.everPaired = false;
      this.paused = false;
      this.peers.clear();
      this._startIdleTimer();
      this._startWaitPauseTimer();

      return this._connectLan(code, password, seq);
    });
    this._opChain = task.catch(() => {});
    return task;
  }

  async refreshPairingWindow() {
    if (this.role !== 'host' || !this.code) return;
    this.createdAt = Date.now();
    this.expiresAt = this.createdAt + PAIR_TTL_MS;
    this.pairConsumed = false;
    this.failedAttempts = 0;
    this._rotateQrNonce(false);
    this._persistHostState();
    if (this.lanToken) {
      await fetch(`/api/lan/rotate-code?room=${encodeURIComponent(this.code)}`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'X-Room-Token': this.lanToken },
        body: JSON.stringify({ qrNonce: this.qrNonce }),
      }).catch(() => {});
    }
    if (this.peers.size === 0 && !this.paused) this._startWaitPauseTimer();
    this.cb.onPairingUpdate?.(this.getPairingMeta());
  }

  getPairingMeta() {
    return {
      role: this.role,
      code: this.code,
      qrNonce: this.qrNonce,
      hasPassphrase: this.hasPassphrase,
      expiresAt: this.expiresAt,
      remainingMs: Math.max(0, this.expiresAt - Date.now()),
      expired: this.expiresAt > 0 && Date.now() > this.expiresAt,
      consumed: this.pairConsumed,
      locked: this.failedAttempts >= MAX_PAIR_ATTEMPTS,
      failedAttempts: this.failedAttempts,
      paused: this.paused,
      waitRemainingMs: this.waitDeadline > 0 ? Math.max(0, this.waitDeadline - Date.now()) : 0,
    };
  }

  _rotateQrNonce(notifyServer) {
    const fresh = toB64Url(randomBytes(12));
    this.activeQrNonces = this.qrNonce ? [fresh, this.qrNonce] : [fresh];
    this.qrNonce = fresh;
    if (notifyServer && this.lanToken && this.code) {
      fetch(`/api/lan/qr-nonce?room=${encodeURIComponent(this.code)}`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'X-Room-Token': this.lanToken },
        body: JSON.stringify({ qrNonce: fresh }),
      }).catch(() => {});
    }
    this.cb.onQrRotate?.(fresh);
  }

  _persistHostState() {
    if (this.role !== 'host' || !this.code) return;
    const reg = loadHostRegistry();
    reg[this.code] = {
      roomCode: this.code,
      hostDeviceId: this.identity.deviceId,
      hostSessionId: this.hostSessionId,
      createdAt: this.createdAt,
      expiresAt: this.expiresAt,
    };
    saveHostRegistry(reg);
    try {
      sessionStorage.setItem(TAB_HOST_KEY, JSON.stringify({
        roomCode: this.code,
        role: 'host',
        hostDeviceId: this.identity.deviceId,
        hostSessionId: this.hostSessionId,
        hasPassphrase: this.hasPassphrase,
        createdAt: this.createdAt,
        expiresAt: this.expiresAt,
      }));
    } catch {}
  }

  _clearHostState() {
    if (this.code) {
      const reg = loadHostRegistry();
      if (reg[this.code]?.hostDeviceId === this.identity.deviceId) {
        delete reg[this.code];
        saveHostRegistry(reg);
      }
    }
    try { sessionStorage.removeItem(TAB_HOST_KEY); } catch {}
  }

  _startHostTimers() {
    clearInterval(this._qrTimer);
    this._qrTimer = setInterval(() => {
      if (this.role !== 'host' || !this.code) return;
      if (Date.now() > this.expiresAt) {
        this.cb.onPairingUpdate?.(this.getPairingMeta());
        return;
      }
      if (!this.pairConsumed) {
        this._rotateQrNonce(true);
      }
      this.cb.onPairingUpdate?.(this.getPairingMeta());
    }, QR_REFRESH_MS);
    this._startIdleTimer();
  }

  _startIdleTimer() {
    clearInterval(this._idleTimer);
    this._idleTimer = setInterval(() => {
      const now = Date.now();
      for (const [peerId, entry] of [...this.peers.entries()]) {
        if (now - entry.lastActivity > IDLE_TIMEOUT_MS) {
          this.disconnectPeer(peerId, 'Idle timeout (5 minutes)');
        }
      }
    }, 15000);
  }

  _startWaitPauseTimer() {
    this._clearWaitPauseTimer();
    if (!this.code || this.paused || this.peers.size > 0) return;
    this.waitDeadline = Date.now() + WAIT_PAUSE_MS;
    this._waitPauseTimer = setTimeout(() => {
      if (!this.paused && this.code && this.peers.size === 0) {
        this.pauseWaiting('No device connected for 1 min');
      }
    }, WAIT_PAUSE_MS);
  }

  _clearWaitPauseTimer() {
    clearTimeout(this._waitPauseTimer);
    this._waitPauseTimer = null;
    this.waitDeadline = 0;
  }

  pauseWaiting(reason = 'No device connected for 1 min') {
    if (this.paused || !this.code || this.peers.size > 0) return Promise.resolve();
    const seq = ++this._joinSeq;
    const task = this._opChain.then(async () => {
      if (this.paused || !this.code || this.peers.size > 0) return;
      this.paused = true;
      this._clearWaitPauseTimer();
      clearTimeout(this._lanReconnectTimer); this._lanReconnectTimer = null;
      clearInterval(this._qrTimer); this._qrTimer = null;
      clearInterval(this._idleTimer); this._idleTimer = null;

      if (this.eventSource) { this.eventSource.close(); this.eventSource = null; }
      if (this.code && this.lanToken) {
        const tok = this.lanToken;
        this.lanToken = null;
        fetch(`/api/lan/leave?room=${encodeURIComponent(this.code)}`, {
          method: 'POST',
          headers: { 'X-Room-Token': tok },
          keepalive: true,
        }).catch(() => {});
      }
      if (seq === this._joinSeq) {
        this.cb.onPauseChange?.(true, reason);
      }
    });
    this._opChain = task.catch(() => {});
    return task;
  }

  resumeWaiting() {
    if (!this.paused || !this.code || !this.role) return Promise.resolve(null);
    const seq = ++this._joinSeq;
    const task = this._opChain.then(async () => {
      if (!this.paused || !this.code || !this.role || seq !== this._joinSeq) return null;
      this.paused = false;
      this.peers.clear();

      if (this.role === 'host') {
        this.createdAt = Date.now();
        this.expiresAt = this.createdAt + PAIR_TTL_MS;
        this.pairConsumed = false;
        this.failedAttempts = 0;
        this._rotateQrNonce(false);
        this._persistHostState();
        this._startHostTimers();
      } else {
        this.createdAt = Date.now();
        this.expiresAt = this.createdAt + PAIR_TTL_MS;
        this._startIdleTimer();
      }

      this._startWaitPauseTimer();
      this.cb.onPauseChange?.(false, '');
      return this._connectLan(this.code, this.passphrase, seq);
    });
    this._opChain = task.catch(() => {});
    return task;
  }

  disconnectPeer(peerId, reason = 'Disconnected') {
    if (!this.peers.has(peerId)) return;
    this.peers.delete(peerId);
    this.cb.onPeerLeave?.(peerId, reason);
    this.cb.onPeersChange?.(this.getPeerList());
    if (this.peers.size === 0 && !this.paused && this.code) this._startWaitPauseTimer();
  }

  async sendSignal(peerId, payload) {
    if (!this.code || !this.lanToken) return;
    const res = await fetch(`/api/lan/signal?room=${encodeURIComponent(this.code)}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Room-Token': this.lanToken },
      body: JSON.stringify({ to: peerId, payload }),
    });
    if (!res.ok) throw new Error(`Signal failed (${res.status})`);
  }

  async _connectLan(code, password, seq) {
    let authRes;
    try {
      authRes = await fetch('/api/lan/join', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          room: code,
          peer: this.selfId,
          role: this.role,
          deviceId: this.identity.deviceId,
          deviceName: this.env.deviceName,
          hostSessionId: this.hostSessionId || '',
          qrNonce: this.qrNonce || '',
          password: password || '',
        }),
      });
    } catch {
      throw { code: 'lan-unreachable', message: 'Cannot reach the DirectDrop LAN server. Make sure desktop/directdrop_lan.py is running.' };
    }
    if (seq !== this._joinSeq) return null;

    if (!authRes.ok) {
      let body = {};
      try { body = await authRes.json(); } catch {}
      throw {
        code: body.code || (authRes.status === 403 ? 'decrypt-failed' : authRes.status === 429 ? 'too-many-attempts' : 'lan-error'),
        message: body.error || `Could not join LAN room (${authRes.status}).`,
      };
    }

    const data = await authRes.json();
    this.lanToken = data.token;
    if (data.expiresAt) this.expiresAt = data.expiresAt * 1000;
    if (typeof data.hasPassphrase === 'boolean') {
      this.hasPassphrase = data.hasPassphrase;
      if (this.role === 'host') this._persistHostState();
    }
    this.cb.onRoomReady?.();
    this._openLanEventSource(code, password, data.token, seq);
    return { mode: 'lan-desktop' };
  }

  _openLanEventSource(code, password, token, seq) {
    if (this.eventSource) { this.eventSource.close(); this.eventSource = null; }
    const params = new URLSearchParams({ room: code, peer: this.selfId, token });
    const es = new EventSource(`/api/lan/events?${params.toString()}`);
    this.eventSource = es;

    es.addEventListener('peers', (e) => {
      let list;
      try { list = JSON.parse(e.data); } catch { return; }
      if (!Array.isArray(list)) return;
      const nextIds = new Set();
      for (const p of list) {
        if (!p || p.id === this.selfId) continue;
        nextIds.add(p.id);
        if (!this.peers.has(p.id)) {
          this.peers.set(p.id, {
            id: p.id,
            name: 'Connecting...',
            route: 'lan',
            lastActivity: Date.now(),
            verified: false,
            deviceId: null,
            fingerprint: '',
          });
          this._clearWaitPauseTimer();
          this.cb.onPeerJoin?.(p.id);
        }
      }
      for (const id of [...this.peers.keys()]) {
        if (!nextIds.has(id)) {
          this.peers.delete(id);
          this.cb.onPeerLeave?.(id, 'Peer left');
        }
      }
      if (this.peers.size === 0 && !this.paused) this._startWaitPauseTimer();
      this.cb.onPeersChange?.(this.getPeerList());
    });

    es.addEventListener('signal', (e) => {
      let msg;
      try { msg = JSON.parse(e.data); } catch { return; }
      if (msg && msg.from && msg.from !== this.selfId) {
        this.touchPeer(msg.from);
        for (const fn of this._signalHandlers) fn(msg.from, msg.payload);
      }
    });

    es.addEventListener('stream', (e) => {
      let msg;
      try { msg = JSON.parse(e.data); } catch { return; }
      if (msg && msg.from !== this.selfId) {
        this.touchPeer(msg.from);
        for (const fn of this._lanEventHandlers) fn('stream', msg);
      }
    });

    es.addEventListener('cancel', (e) => {
      let msg;
      try { msg = JSON.parse(e.data); } catch { return; }
      for (const fn of this._lanEventHandlers) fn('cancel', msg);
    });

    es.onerror = () => {
      if (seq !== this._joinSeq || this.eventSource !== es || this.paused) return;
      if (es.readyState === EventSource.CLOSED) {
        clearTimeout(this._lanReconnectTimer);
        this._lanReconnectTimer = setTimeout(() => {
          if (seq === this._joinSeq && !this.paused && (this.everPaired || Date.now() < this.expiresAt)) {
            this._connectLan(code, password, seq).catch((err) => this.cb.onError?.(err));
          }
        }, 1500);
      }
    };
  }

  markPeerVerified(peerId, info) {
    const p = this.peers.get(peerId);
    if (!p) return;
    p.verified = true;
    p.name = info.name || 'LAN Device';
    p.deviceId = info.deviceId;
    p.fingerprint = info.fingerprint;
    p.trusted = Boolean(info.trusted);
    p.lastActivity = Date.now();
    this.everPaired = true;
    if (this.role === 'host') this.pairConsumed = true;
    this.cb.onPeersChange?.(this.getPeerList());
  }

  getPeerList() { return [...this.peers.values()]; }
  getVerifiedPeers() { return [...this.peers.values()].filter((p) => p.verified); }
  getBestRoute() { return 'lan'; }

  leave(clearHostRegistry = true) {
    ++this._joinSeq;
    const task = this._opChain.then(() => this._leaveInternal(clearHostRegistry));
    this._opChain = task.catch(() => {});
    return task;
  }

  async _leaveInternal(clearHostRegistry = true) {
    clearTimeout(this._lanReconnectTimer); this._lanReconnectTimer = null;
    clearInterval(this._qrTimer); this._qrTimer = null;
    clearInterval(this._idleTimer); this._idleTimer = null;
    this._clearWaitPauseTimer();
    this.paused = false;

    if (this.eventSource) { this.eventSource.close(); this.eventSource = null; }
    if (this.code && this.lanToken) {
      const tok = this.lanToken;
      const roomCode = this.code;
      this.lanToken = null;
      fetch(`/api/lan/leave?room=${encodeURIComponent(roomCode)}`, {
        method: 'POST',
        headers: { 'X-Room-Token': tok },
        keepalive: true,
      }).catch(() => {});
    }
    if (clearHostRegistry && this.role === 'host') {
      this._clearHostState();
    }
    this.peers.clear();
    this.code = null;
    this.role = null;
    this.passphrase = '';
    this.hasPassphrase = false;
    this.everPaired = false;
    this.qrNonce = '';
    this.activeQrNonces = [];
  }
}
