/**
 * DirectDrop v3 — Authenticated Peer Discovery, Pairing Lifecycle & Opaque Signaling
 * - Supports both global WebRTC (Trystero v0.27 DTLS) and local Desktop LAN (TLS 1.3 + E2E)
 * - Persistent host-reload restoration (sessionStorage + localStorage) without duplicate peers
 * - Multi-layer No-Self-Join enforcement (same tab, cross-tab BroadcastChannel, LAN server, and crypto handshake)
 * - Pairing codes: 5-minute hard expiry, single-use consumption, 5-attempt lockout, 30s rotating QR nonces
 * - Idle peer timeout (5 minutes) & zero secrets/codes/filenames in console logs
 */

import { randomBytes, toB64Url } from './security.js?v=3.4';

const NORM_PATH = (location.pathname || '/').replace(/\/index\.html$/i, '').replace(/\/+$/, '') || '/';
const APP_NAMESPACE = `directdrop-v3:${(location.hostname || 'local').toLowerCase()}${NORM_PATH}`;
const PAIR_TTL_MS = 5 * 60 * 1000;      // 5-minute pairing expiry
const QR_REFRESH_MS = 30 * 1000;        // 30-second QR rotation
const WAIT_PAUSE_MS = 60 * 1000;        // 1-minute auto-pause if no device connects
const IDLE_TIMEOUT_MS = 5 * 60 * 1000;  // 5-minute idle peer timeout
const MAX_PAIR_ATTEMPTS = 5;
const MAX_PEERS = 4;

const HOST_REGISTRY_KEY = 'dd-v3-host-rooms';
const TAB_HOST_KEY = 'dd-v3-tab-host';

const CUSTOM_TURN_URL_KEY = 'dd-v3-turn-url';
const OPENRELAY_HOST = 'staticauth.openrelay.metered.ca';
const OPENRELAY_SECRET = 'openrelayprojectsecret';

const STUN_SERVERS = [
  { urls: 'stun:stun.l.google.com:19302' },
  { urls: 'stun:stun1.l.google.com:19302' },
  { urls: 'stun:stun.cloudflare.com:3478' },
  { urls: 'stun:stun.relay.metered.ca:80' },
];

let _cachedTurn = null;
let _cachedTurnExp = 0;

async function buildDefaultTurnServers() {
  if (!window.crypto || !window.crypto.subtle) return [];
  const enc = new TextEncoder();
  const expiry = Math.floor(Date.now() / 1000) + 43200; // 12h time-limited COTURN credential
  const username = `${expiry}:directdrop`;
  try {
    const key = await crypto.subtle.importKey(
      'raw',
      enc.encode(OPENRELAY_SECRET),
      { name: 'HMAC', hash: 'SHA-1' },
      false,
      ['sign']
    );
    const sig = new Uint8Array(await crypto.subtle.sign('HMAC', key, enc.encode(username)));
    let bin = '';
    for (let i = 0; i < sig.length; i++) bin += String.fromCharCode(sig[i]);
    const credential = btoa(bin);
    return [
      {
        urls: [
          `turn:${OPENRELAY_HOST}:80`,
          `turn:${OPENRELAY_HOST}:80?transport=tcp`,
          `turn:${OPENRELAY_HOST}:443`,
          `turn:${OPENRELAY_HOST}:443?transport=tcp`,
          `turns:${OPENRELAY_HOST}:443?transport=tcp`,
        ],
        username,
        credential,
      },
    ];
  } catch {
    return [];
  }
}

async function resolveTurnServers() {
  const now = Date.now();
  if (_cachedTurn && now < _cachedTurnExp) return _cachedTurn;

  let servers = [];
  // Optional user-configured custom TURN API endpoint (e.g. Metered / Cloudflare Worker)
  let customUrl = '';
  try { customUrl = (localStorage.getItem(CUSTOM_TURN_URL_KEY) || '').trim(); } catch {}
  if (/^https:\/\//i.test(customUrl)) {
    const ctrl = new AbortController();
    const t = setTimeout(() => ctrl.abort(), 3500);
    try {
      const res = await fetch(customUrl, { cache: 'no-store', signal: ctrl.signal });
      if (res.ok) {
        const data = await res.json();
        const list = Array.isArray(data) ? data : (Array.isArray(data?.iceServers) ? data.iceServers : []);
        const valid = list.filter((s) => s && s.urls && (String(s.urls).includes('turn:') || String(s.urls).includes('turns:')));
        if (valid.length) servers = valid;
      }
    } catch {}
    finally { clearTimeout(t); }
  }

  if (!servers.length) {
    servers = await buildDefaultTurnServers();
  }
  _cachedTurn = servers;
  _cachedTurnExp = now + 30 * 60 * 1000;
  return servers;
}

function isPrivateIp(ip = '') {
  return (
    ip.endsWith('.local') || ip.startsWith('192.168.') || ip.startsWith('10.') ||
    /^172\.(1[6-9]|2\d|3[0-1])\./.test(ip) || ip.startsWith('fe80:') || ip.startsWith('fd') || ip.startsWith('fc')
  );
}

export async function inspectPeerRoute(pc) {
  if (!pc || typeof pc.getStats !== 'function') return 'direct';
  try {
    const stats = await pc.getStats();
    let selectedPair = null;
    const candidates = new Map();
    stats.forEach((report) => {
      if (report.type === 'local-candidate' || report.type === 'remote-candidate') candidates.set(report.id, report);
      if (report.type === 'transport' && report.selectedCandidatePairId) selectedPair = stats.get(report.selectedCandidatePairId);
      if (!selectedPair && report.type === 'candidate-pair' && report.state === 'succeeded' && report.nominated) selectedPair = report;
    });
    if (!selectedPair) return 'direct';
    const local = candidates.get(selectedPair.localCandidateId);
    const remote = candidates.get(selectedPair.remoteCandidateId);
    if (!local || !remote) return 'direct';
    if (local.candidateType === 'relay' || remote.candidateType === 'relay') return 'relay';
    const localLan = local.candidateType === 'host' || isPrivateIp(local.address || local.ip);
    const remoteLan = remote.candidateType === 'host' || isPrivateIp(remote.address || remote.ip);
    return localLan && remoteLan ? 'lan' : 'internet';
  } catch { return 'direct'; }
}

// ==========================================================================
// Same-Device Host Registry (LocalStorage + SessionStorage + BroadcastChannel)
// ==========================================================================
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
    this.cb = callbacks;
    this.mode = env.transportMode;

    this.code = null;
    this.role = null;          // 'host' | 'joiner'
    this.passphrase = '';
    this.qrNonce = '';
    this.activeQrNonces = [];  // [currentNonce, prevNonce] for 30s rotation + scan grace
    this.createdAt = 0;
    this.expiresAt = 0;
    this.pairConsumed = false;
    this.failedAttempts = 0;
    this.hostSessionId = null;

    this.room = null;
    this.sigAction = null;
    this.lanToken = null;
    this.eventSource = null;
    this.selfId = `${toB64Url(randomBytes(9))}`;
    this.peers = new Map();    // peerId -> { id, name, connection, route, lastActivity, verified, deviceId, fingerprint, safetyNumber }

    this._trysteroMod = null;
    this.paused = false;
    this.waitDeadline = 0;
    this._routeTimer = null;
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
      this._bc.onmessage = (ev) => {
        const msg = ev.data;
        if (!msg || typeof msg !== 'object') return;
        if (msg.t === 'who-hosts' && this.role === 'host' && this.code === msg.code) {
          this._bc.postMessage({
            t: 'i-host',
            reqId: msg.reqId,
            code: this.code,
            hostDeviceId: this.identity.deviceId,
          });
        }
      };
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
    if (this.mode === 'lan-desktop') {
      return {
        encrypted: Boolean(this.env.lanEncrypted),
        icon: 'wifi',
        title: this.env.lanEncrypted ? 'Local Network (TLS 1.3)' : 'Local Network · Direct Speed',
      };
    }
    return { encrypted: true, icon: 'verified_user', title: 'Encryption Enabled' };
  }

  // Check if THIS browser profile/device is currently hosting `code`
  async isLocalDeviceHosting(code) {
    if (this.role === 'host' && this.code === code) return true;
    const reg = loadHostRegistry();
    const rec = reg[code];
    if (rec && rec.hostDeviceId === this.identity.deviceId && rec.expiresAt > Date.now()) {
      return true;
    }
    if (!this._bc) return false;
    return new Promise((resolve) => {
      const reqId = toB64Url(randomBytes(8));
      let done = false;
      const onMsg = (ev) => {
        const m = ev.data;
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
      this.createdAt = restoreState?.createdAt || Date.now();
      this.expiresAt = restoreState?.expiresAt || (this.createdAt + PAIR_TTL_MS);
      this.hostSessionId = restoreState?.hostSessionId || toB64Url(randomBytes(16));
      this.pairConsumed = false;
      this.failedAttempts = 0;
      this.peers.clear();

      this.paused = false;
      this._rotateQrNonce(false);
      this._persistHostState();
      this._startHostTimers();
      this._startWaitPauseTimer();

      if (this.mode === 'lan-desktop') {
        return this._connectLan(code, password, seq);
      }
      return this._connectWebRTC(code, password, seq);
    });
    this._opChain = task.catch(() => {});
    return task;
  }

  joinRoomAsPeer(code, password = '', qrNonce = '') {
    const seq = ++this._joinSeq;
    const task = this._opChain.then(async () => {
      // Layer 1: Same-tab / cross-tab same-device block before touching network
      if (await this.isLocalDeviceHosting(code)) {
        throw { code: 'self-join-forbidden', message: "You can't join your own room on this device." };
      }

      await this._leaveInternal(true);
      if (seq !== this._joinSeq) return null;

      this.role = 'joiner';
      this.code = code;
      this.passphrase = password;
      this.qrNonce = qrNonce || '';
      this.createdAt = Date.now();
      this.expiresAt = this.createdAt + PAIR_TTL_MS;
      this.paused = false;
      this.peers.clear();
      this._startIdleTimer();
      this._startWaitPauseTimer();

      if (this.mode === 'lan-desktop') {
        return this._connectLan(code, password, seq);
      }
      return this._connectWebRTC(code, password, seq);
    });
    this._opChain = task.catch(() => {});
    return task;
  }

  // Host rotates pairing token (fresh single-use 5-min window + fresh QR)
  async refreshPairingWindow() {
    if (this.role !== 'host' || !this.code) return;
    this.createdAt = Date.now();
    this.expiresAt = this.createdAt + PAIR_TTL_MS;
    this.pairConsumed = false;
    this.failedAttempts = 0;
    this._rotateQrNonce(false);
    this._persistHostState();
    if (this.mode === 'lan-desktop' && this.lanToken) {
      await fetch(`/api/lan/rotate-code?room=${encodeURIComponent(this.code)}`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'X-Room-Token': this.lanToken },
        body: JSON.stringify({ qrNonce: this.qrNonce }),
      }).catch(() => {});
    }
    if (this.peers.size === 0 && !this.paused) this._startWaitPauseTimer();
    this.cb.onPairingUpdate?.(this.getPairingMeta());
  }

  validatePairingAttempt(providedQrNonce) {
    if (this.role !== 'host') return { ok: false, code: 'not-host', message: 'Peer is not a room host.' };
    if (Date.now() > this.expiresAt) {
      return { ok: false, code: 'code-expired', message: 'Pairing code expired (5-minute limit). Ask host for a new code.' };
    }
    if (this.failedAttempts >= MAX_PAIR_ATTEMPTS) {
      return { ok: false, code: 'too-many-attempts', message: 'Too many failed pairing attempts. Code locked.' };
    }
    if (this.pairConsumed) {
      return { ok: false, code: 'code-used', message: 'This single-use pairing code was already used.' };
    }
    if (this.peers.size >= MAX_PEERS) {
      return { ok: false, code: 'room-full', message: 'Room reached maximum peer capacity.' };
    }
    if (providedQrNonce && !this.activeQrNonces.includes(providedQrNonce)) {
      this.failedAttempts++;
      return { ok: false, code: 'qr-expired', message: 'QR code expired (refreshes every 30s). Scan the latest QR.' };
    }
    return { ok: true };
  }

  recordFailedPairing() {
    this.failedAttempts++;
    this.cb.onPairingUpdate?.(this.getPairingMeta());
  }

  consumePairingCode() {
    this.pairConsumed = true;
    this.cb.onPairingUpdate?.(this.getPairingMeta());
  }

  getPairingMeta() {
    return {
      role: this.role,
      code: this.code,
      qrNonce: this.qrNonce,
      hasPassphrase: Boolean(this.passphrase),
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
    if (notifyServer && this.mode === 'lan-desktop' && this.lanToken && this.code) {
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
        hasPassphrase: Boolean(this.passphrase),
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
      clearInterval(this._routeTimer); this._routeTimer = null;
      clearInterval(this._qrTimer); this._qrTimer = null;
      clearInterval(this._idleTimer); this._idleTimer = null;
    this._clearWaitPauseTimer();
    this.paused = false;

      if (this.eventSource) { this.eventSource.close(); this.eventSource = null; }
      if (this.mode === 'lan-desktop' && this.code && this.lanToken) {
        const tok = this.lanToken;
        this.lanToken = null;
        fetch(`/api/lan/leave?room=${encodeURIComponent(this.code)}`, {
          method: 'POST',
          headers: { 'X-Room-Token': tok },
          keepalive: true,
        }).catch(() => {});
      }
      if (this.room) { try { await this.room.leave(); } catch {} this.room = null; }
      this.sigAction = null;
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

      if (this.mode === 'lan-desktop') {
        return this._connectLan(this.code, this.passphrase, seq);
      }
      return this._connectWebRTC(this.code, this.passphrase, seq);
    });
    this._opChain = task.catch(() => {});
    return task;
  }


  disconnectPeer(peerId, reason = 'Disconnected') {
    const entry = this.peers.get(peerId);
    if (!entry) return;
    try { entry.connection?.close?.(); } catch {}
    this.peers.delete(peerId);
    this.cb.onPeerLeave?.(peerId, reason);
    this.cb.onPeersChange?.(this.getPeerList());
    if (this.peers.size === 0 && !this.paused && this.code) this._startWaitPauseTimer();
  }

  async sendSignal(peerId, payload) {
    if (this.mode === 'lan-desktop') {
      if (!this.code || !this.lanToken) return;
      await fetch(`/api/lan/signal?room=${encodeURIComponent(this.code)}`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'X-Room-Token': this.lanToken },
        body: JSON.stringify({ to: peerId, payload }),
      });
      return;
    }
    if (this.sigAction) {
      await this.sigAction.send(payload, { target: peerId });
    }
  }

  async _connectWebRTC(code, password, seq) {
    const [trysteroMod, turnServers] = await Promise.all([
      this._trysteroMod ? Promise.resolve(this._trysteroMod) : import('https://esm.run/trystero@0.27'),
      resolveTurnServers(),
    ]);
    this._trysteroMod = trysteroMod;
    if (seq !== this._joinSeq) return null;

    const config = {
      appId: APP_NAMESPACE,
      identity: 'none',
      rtcConfig: {
        iceServers: STUN_SERVERS,
        iceCandidatePoolSize: 4,
      },
      ...(turnServers.length ? { turnConfig: turnServers } : {}),
      maxReceiveBytes: 2 * 1024 ** 3,
    };
    if (password) config.password = password;

    this.room = this._trysteroMod.joinRoom(config, code);
    this.sigAction = this.room.makeAction('dd-v3-sig');
    this.sigAction.onMessage((payload, { peerId }) => {
      this.touchPeer(peerId);
      for (const fn of this._signalHandlers) fn(peerId, payload);
    });

    this.cb.onRoomReady?.();

    if (typeof this.room.onError === 'function') {
      this.room.onError((err) => {
        if (this.getVerifiedPeers().length > 0 && (err?.code === 'relay-failed' || err?.code === 'ice-failed')) return;
        this.cb.onError?.(err);
      });
    }

    this.room.onPeerJoin(({ peerId }) => {
      if (this.peers.size >= MAX_PEERS) return;
      const peerMap = this.room.getPeers();
      const entry = peerMap[peerId];
      const pc = entry?.connection || (entry instanceof RTCPeerConnection ? entry : null);
      this.peers.set(peerId, {
        id: peerId,
        name: 'Verifying peer...',
        connection: pc,
        route: 'direct',
        lastActivity: Date.now(),
        verified: false,
        deviceId: null,
        fingerprint: '',
        safetyNumber: '',
      });
      this._clearWaitPauseTimer();
      this.cb.onPeerJoin?.(peerId, pc);
      this.cb.onPeersChange?.(this.getPeerList());
      this._refreshRoutes();
    }, { replay: true });

    this.room.onPeerLeave(({ peerId }) => {
      this.peers.delete(peerId);
      this.cb.onPeerLeave?.(peerId, 'Peer left');
      this.cb.onPeersChange?.(this.getPeerList());
      if (this.peers.size === 0 && !this.paused) this._startWaitPauseTimer();
    });

    this._routeTimer = setInterval(() => this._refreshRoutes(), 2500);
    return { mode: 'webrtc-global', room: this.room };
  }

  async _refreshRoutes() {
    if (!this.room || this.peers.size === 0) return;
    let changed = false;
    const peerMap = this.room.getPeers();
    for (const [peerId, entry] of this.peers.entries()) {
      const raw = peerMap[peerId];
      const pc = raw?.connection || (raw instanceof RTCPeerConnection ? raw : entry.connection);
      entry.connection = pc;
      if (pc) {
        const route = await inspectPeerRoute(pc);
        if (route !== entry.route) { entry.route = route; changed = true; }
      }
    }
    if (changed) this.cb.onPeersChange?.(this.getPeerList());
  }

  async _connectLan(code, password, seq) {
    const authRes = await fetch('/api/lan/join', {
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
    if (seq !== this._joinSeq) return null;

    if (!authRes.ok) {
      let body = {};
      try { body = await authRes.json(); } catch {}
      throw {
        code: body.code || (authRes.status === 403 ? 'decrypt-failed' : authRes.status === 429 ? 'too-many-attempts' : 'lan-error'),
        message: body.error || `Could not join LAN room (${authRes.status}).`,
      };
    }

    const { token, expiresAt } = await authRes.json();
    this.lanToken = token;
    if (expiresAt) this.expiresAt = expiresAt * 1000;
    this.cb.onRoomReady?.();
    this._openLanEventSource(code, password, token, seq);
    return { mode: 'lan-desktop', room: null };
  }

  _openLanEventSource(code, password, token, seq) {
    if (this.eventSource) { this.eventSource.close(); this.eventSource = null; }
    const params = new URLSearchParams({ room: code, peer: this.selfId, token });
    const es = new EventSource(`/api/lan/events?${params.toString()}`);
    this.eventSource = es;

    es.addEventListener('peers', (e) => {
      const list = JSON.parse(e.data);
      const nextIds = new Set();
      for (const p of list) {
        if (p.id === this.selfId) continue;
        nextIds.add(p.id);
        if (!this.peers.has(p.id)) {
          this.peers.set(p.id, {
            id: p.id,
            name: 'Verifying peer...',
            connection: null,
            route: 'lan',
            lastActivity: Date.now(),
            verified: false,
            deviceId: null,
            fingerprint: '',
            safetyNumber: '',
          });
          this._clearWaitPauseTimer();
          this.cb.onPeerJoin?.(p.id, null);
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
      const msg = JSON.parse(e.data);
      if (msg && msg.from && msg.from !== this.selfId) {
        this.touchPeer(msg.from);
        for (const fn of this._signalHandlers) fn(msg.from, msg.payload);
      }
    });

    es.addEventListener('stream', (e) => {
      const msg = JSON.parse(e.data);
      if (msg && msg.from !== this.selfId) {
        this.touchPeer(msg.from);
        for (const fn of this._lanEventHandlers) fn('stream', msg);
      }
    });

    es.addEventListener('cancel', (e) => {
      const msg = JSON.parse(e.data);
      for (const fn of this._lanEventHandlers) fn('cancel', msg);
    });

    es.onerror = () => {
      if (seq !== this._joinSeq || this.eventSource !== es) return;
      if (es.readyState === EventSource.CLOSED) {
        clearTimeout(this._lanReconnectTimer);
        this._lanReconnectTimer = setTimeout(() => {
          if (seq === this._joinSeq && Date.now() < this.expiresAt) {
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
    p.name = info.name || 'Peer Device';
    p.deviceId = info.deviceId;
    p.fingerprint = info.fingerprint;
    p.safetyNumber = info.safetyNumber;
    p.trusted = Boolean(info.trusted);
    p.lastActivity = Date.now();
    this.cb.onPeersChange?.(this.getPeerList());
  }

  getPeerList() { return [...this.peers.values()]; }
  getVerifiedPeers() { return [...this.peers.values()].filter((p) => p.verified); }

  getBestRoute() {
    const list = this.getVerifiedPeers();
    if (this.mode === 'lan-desktop') return 'lan';
    if (list.some((p) => p.route === 'lan')) return 'lan';
    if (list.some((p) => p.route === 'internet')) return 'internet';
    if (list.some((p) => p.route === 'relay')) return 'relay';
    return 'direct';
  }

  leave(clearHostRegistry = true) {
    ++this._joinSeq;
    const task = this._opChain.then(() => this._leaveInternal(clearHostRegistry));
    this._opChain = task.catch(() => {});
    return task;
  }

  async _leaveInternal(clearHostRegistry = true) {
    clearTimeout(this._lanReconnectTimer);
    this._lanReconnectTimer = null;
    clearInterval(this._routeTimer); this._routeTimer = null;
    clearInterval(this._qrTimer); this._qrTimer = null;
    clearInterval(this._idleTimer); this._idleTimer = null;

    if (this.eventSource) { this.eventSource.close(); this.eventSource = null; }
    if (this.mode === 'lan-desktop' && this.code && this.lanToken) {
      fetch(`/api/lan/leave?room=${encodeURIComponent(this.code)}`, {
        method: 'POST',
        headers: { 'X-Room-Token': this.lanToken },
        keepalive: true,
      }).catch(() => {});
    }
    if (this.room) { try { await this.room.leave(); } catch {} this.room = null; }
    if (clearHostRegistry && this.role === 'host') {
      this._clearHostState();
    }
    this.sigAction = null;
    this.lanToken = null;
    this.peers.clear();
    this.code = null;
    this.role = null;
    this.passphrase = '';
    this.qrNonce = '';
    this.activeQrNonces = [];
  }
}
