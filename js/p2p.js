import { randomBytes, toB64Url, sha256Bytes, toHex } from './security.js?v=4.2';

const NORM_PATH = (location.pathname || '/').replace(/\/index\.html$/i, '').replace(/\/+$/, '') || '/';
const APP_NAMESPACE = `directdrop-v4:${(location.hostname || 'local').toLowerCase()}${NORM_PATH}`;
const PAIR_TTL_MS = 5 * 60 * 1000;
const QR_REFRESH_MS = 30 * 1000;
const WAIT_PAUSE_MS = 60 * 1000;
const IDLE_TIMEOUT_MS = 5 * 60 * 1000;
const MAX_PAIR_ATTEMPTS = 5;
const MAX_PEERS = 4;

const HOST_REGISTRY_KEY = 'dd-v3-host-rooms';
const TAB_HOST_KEY = 'dd-v3-tab-host';

// STUN-only ICE config; avoids third-party TURN relays for local Wi-Fi transfers
const STUN_ONLY_ICE = {
  iceServers: [
    { urls: 'stun:stun.l.google.com:19302' },
    { urls: 'stun:stun1.l.google.com:19302' },
    { urls: 'stun:stun.cloudflare.com:3478' },
  ],
  iceCandidatePoolSize: 4,
};

let _trysteroPromise = null;
function loadTrystero() {
  if (!_trysteroPromise) {
    _trysteroPromise = import('https://esm.run/trystero@0.27').catch((err) => {
      _trysteroPromise = null;
      throw err;
    });
  }
  return _trysteroPromise;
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
    const localLan = local.candidateType === 'host' || isPrivateIp(local.address || local.ip);
    const remoteLan = remote.candidateType === 'host' || isPrivateIp(remote.address || remote.ip);
    return localLan && remoteLan ? 'lan' : 'internet';
  } catch {
    return 'direct';
  }
}

// Resolve router public IPv4 via ipify, falling back to STUN srflx candidates
async function detectPublicIpv4() {
  const fromHttpEcho = async (url, isJson) => {
    const ctrl = new AbortController();
    const timer = setTimeout(() => ctrl.abort(), 2800);
    try {
      const res = await fetch(url, { cache: 'no-store', signal: ctrl.signal });
      if (!res.ok) return '';
      const raw = isJson ? String((await res.json())?.ip || '') : (await res.text());
      const ip = raw.trim();
      return /^\d{1,3}(\.\d{1,3}){3}$/.test(ip) ? ip : '';
    } catch {
      return '';
    } finally {
      clearTimeout(timer);
    }
  };

  const fromStun = () => new Promise((resolve) => {
    if (typeof RTCPeerConnection === 'undefined') { resolve(''); return; }
    let done = false;
    const finish = (ip) => {
      if (done) return;
      done = true;
      clearTimeout(timer);
      try { pc.close(); } catch {}
      resolve(ip);
    };
    const pc = new RTCPeerConnection({
      iceServers: [{ urls: 'stun:stun.l.google.com:19302' }, { urls: 'stun:stun.cloudflare.com:3478' }],
    });
    const timer = setTimeout(() => finish(''), 3000);
    pc.onicecandidate = (e) => {
      const cand = e.candidate?.candidate || '';
      if (!cand.includes('typ srflx')) return;
      const m = cand.match(/\b(\d{1,3}(?:\.\d{1,3}){3})\b/);
      if (m && !isPrivateIp(m[1])) finish(m[1]);
    };
    try {
      pc.createDataChannel('dd-ip-probe');
      pc.createOffer().then((o) => pc.setLocalDescription(o)).catch(() => finish(''));
    } catch {
      finish('');
    }
  });

  const ip1 = await fromHttpEcho('https://api.ipify.org?format=json', true);
  if (ip1) return ip1;
  const ip2 = await fromHttpEcho('https://ipv4.icanhazip.com/', false);
  if (ip2) return ip2;
  return await fromStun();
}

export class WifiDiscovery {
  constructor(env, identity, callbacks) {
    this.env = env;
    this.identity = identity;
    this.cb = callbacks || {};
    this.selfPeerId = toB64Url(randomBytes(9));
    this.devices = new Map();

    this._started = false;
    this._es = null;
    this._reconnectTimer = null;
    this._lobbyRoom = null;
    this._helloAction = null;
    this._inviteAction = null;
    this._status = 'idle';
  }

  getDevices() {
    return [...this.devices.values()].filter((d) => d.deviceId !== this.identity.deviceId);
  }

  getStatus() { return this._status; }

  async start() {
    if (this._started) return;
    this._started = true;
    this._status = 'scanning';
    this.cb.onStatusChange?.('scanning');

    if (this.env.transportMode === 'lan-desktop') {
      await this._startLanPresence();
    } else {
      await this._startWebWifiLobby();
    }
  }

  async updateName(newName) {
    this.env.deviceName = newName;
    if (!this._started) return;
    if (this.env.transportMode === 'lan-desktop') {
      await this._postLanPresenceJoin().catch(() => {});
    } else if (this._helloAction) {
      this._helloAction.send(this._buildProfile()).catch(() => {});
    }
  }

  async sendInvite(targetPeerId, roomCode, qrNonce = '') {
    if (this.env.transportMode === 'lan-desktop') {
      const res = await fetch('/api/lan/presence/invite', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          fromPeer: this.selfPeerId,
          toPeer: targetPeerId,
          roomCode,
          qrNonce,
        }),
      });
      if (!res.ok) throw new Error('Device is no longer online');
      return;
    }
    if (!this._inviteAction) throw new Error('Wi-Fi discovery is not active');
    await this._inviteAction.send({
      fromPeer: this.selfPeerId,
      fromDeviceId: this.identity.deviceId,
      fromName: this.env.deviceName,
      fromType: this.env.deviceType,
      roomCode,
      qrNonce,
    }, { target: targetPeerId });
  }

  stop() {
    this._started = false;
    clearTimeout(this._reconnectTimer);
    this._reconnectTimer = null;
    if (this._es) { this._es.close(); this._es = null; }
    if (this.env.transportMode === 'lan-desktop') {
      fetch(`/api/lan/presence/leave?peer=${encodeURIComponent(this.selfPeerId)}`, {
        method: 'POST',
        keepalive: true,
      }).catch(() => {});
    }
    if (this._lobbyRoom) {
      try { this._lobbyRoom.leave(); } catch {}
      this._lobbyRoom = null;
      this._helloAction = null;
      this._inviteAction = null;
    }
    this.devices.clear();
  }

  _buildProfile() {
    return {
      deviceId: this.identity.deviceId,
      name: this.env.deviceName,
      deviceType: this.env.deviceType,
      os: this.env.os,
      browser: this.env.browser,
    };
  }

  async _postLanPresenceJoin() {
    const res = await fetch('/api/lan/presence/join', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        peer: this.selfPeerId,
        ...this._buildProfile(),
      }),
    });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const data = await res.json();
    if (Array.isArray(data?.devices)) this._applyLanDeviceList(data.devices);
  }

  _applyLanDeviceList(list) {
    this.devices.clear();
    for (const d of list) {
      if (!d || d.id === this.selfPeerId || d.deviceId === this.identity.deviceId) continue;
      this.devices.set(d.id, d);
    }
    this.cb.onDevicesChange?.(this.getDevices());
  }

  async _startLanPresence() {
    try {
      await this._postLanPresenceJoin();
      if (!this._started) return;
      this._status = 'ready';
      this.cb.onStatusChange?.('ready');

      if (this._es) this._es.close();
      const es = new EventSource(`/api/lan/presence/events?peer=${encodeURIComponent(this.selfPeerId)}`);
      this._es = es;

      es.addEventListener('devices', (e) => {
        try {
          const list = JSON.parse(e.data);
          if (Array.isArray(list)) this._applyLanDeviceList(list);
        } catch {}
      });

      es.addEventListener('invite', (e) => {
        try {
          const inv = JSON.parse(e.data);
          if (inv && inv.roomCode && inv.fromDeviceId !== this.identity.deviceId) {
            this.cb.onInvite?.(inv);
          }
        } catch {}
      });

      es.onerror = () => {
        if (!this._started || this._es !== es) return;
        if (es.readyState === EventSource.CLOSED) {
          clearTimeout(this._reconnectTimer);
          this._reconnectTimer = setTimeout(() => {
            if (this._started) this._startLanPresence();
          }, 2000);
        }
      };
    } catch {
      if (!this._started) return;
      this._status = 'unavailable';
      this.cb.onStatusChange?.('unavailable');
      clearTimeout(this._reconnectTimer);
      this._reconnectTimer = setTimeout(() => {
        if (this._started) this._startLanPresence();
      }, 3000);
    }
  }

  async _startWebWifiLobby() {
    try {
      const [publicIp, trystero] = await Promise.all([detectPublicIpv4(), loadTrystero()]);
      if (!this._started) return;
      if (!publicIp || !window.crypto?.subtle) {
        this._status = 'unavailable';
        this.cb.onStatusChange?.('unavailable');
        return;
      }

      const enc = new TextEncoder();
      const hashHex = toHex(await sha256Bytes(enc.encode(`directdrop-wifi-lobby-v4:${publicIp}`))).slice(0, 24);
      const room = trystero.joinRoom({
        appId: `${APP_NAMESPACE}:lobby`,
        identity: 'none',
        rtcConfig: STUN_ONLY_ICE,
      }, `wifi-${hashHex}`);

      this._lobbyRoom = room;
      this._helloAction = room.makeAction('dd-v4-hello');
      this._inviteAction = room.makeAction('dd-v4-invite');

      this._helloAction.onMessage((profile, { peerId }) => {
        if (!profile || !profile.deviceId || profile.deviceId === this.identity.deviceId) return;
        this.devices.set(peerId, {
          id: peerId,
          deviceId: String(profile.deviceId),
          name: String(profile.name || 'Nearby Device').replace(/[\x00-\x1f]/g, '').slice(0, 36),
          deviceType: profile.deviceType === 'mobile' ? 'mobile' : 'desktop',
          os: String(profile.os || '').slice(0, 24),
          browser: String(profile.browser || '').slice(0, 24),
        });
        this.cb.onDevicesChange?.(this.getDevices());
      });

      this._inviteAction.onMessage((inv) => {
        if (inv && inv.roomCode && inv.fromDeviceId !== this.identity.deviceId) {
          this.cb.onInvite?.(inv);
        }
      });

      room.onPeerJoin(({ peerId }) => {
        this._helloAction?.send(this._buildProfile(), { target: peerId }).catch(() => {});
      }, { replay: true });

      room.onPeerLeave(({ peerId }) => {
        if (this.devices.delete(peerId)) {
          this.cb.onDevicesChange?.(this.getDevices());
        }
      });

      this._status = 'ready';
      this.cb.onStatusChange?.('ready');
    } catch {
      if (!this._started) return;
      this._status = 'unavailable';
      this.cb.onStatusChange?.('unavailable');
    }
  }
}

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
    this.mode = env.transportMode;

    this.role = null;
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
    this.room = null;
    this.sigAction = null;
    this.eventSource = null;
    this.lanToken = null;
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
    if (this.mode === 'lan-desktop') {
      return this.env.lanEncrypted
        ? { encrypted: true, icon: 'lock', title: 'Local TLS 1.3 Enabled' }
        : { encrypted: false, icon: 'wifi', title: 'Local Wi-Fi · Direct Speed' };
    }
    return { encrypted: true, icon: 'verified_user', title: 'Same-Wi-Fi Direct E2EE · Free' };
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

      if (this.mode === 'lan-desktop') {
        return this._connectLan(code, password, seq);
      }
      return this._connectWebRTC(code, password, seq);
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
      clearInterval(this._routeTimer); this._routeTimer = null;
      clearInterval(this._qrTimer); this._qrTimer = null;
      clearInterval(this._idleTimer); this._idleTimer = null;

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
      const res = await fetch(`/api/lan/signal?room=${encodeURIComponent(this.code)}`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'X-Room-Token': this.lanToken },
        body: JSON.stringify({ to: peerId, payload }),
      });
      if (!res.ok) throw new Error(`Signal failed (${res.status})`);
      return;
    }
    if (this.sigAction) {
      await this.sigAction.send(payload, { target: peerId });
    }
  }

  async _connectWebRTC(code, password, seq) {
    const trystero = await loadTrystero();
    if (seq !== this._joinSeq) return null;

    const config = {
      appId: APP_NAMESPACE,
      identity: 'none',
      rtcConfig: STUN_ONLY_ICE,
      maxReceiveBytes: 2 * 1024 ** 3,
    };
    if (password) config.password = password;

    this.room = trystero.joinRoom(config, code);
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
    return { mode: 'wifi-p2p', room: this.room };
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
      throw { code: 'lan-unreachable', message: 'Cannot reach the local LAN server.' };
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
    return { mode: 'lan-desktop', room: null };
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
    p.name = info.name || 'Peer Device';
    p.deviceId = info.deviceId;
    p.fingerprint = info.fingerprint;
    p.safetyNumber = info.safetyNumber || '';
    p.trusted = Boolean(info.trusted);
    p.lastActivity = Date.now();
    this.everPaired = true;
    if (this.mode === 'lan-desktop' && this.role === 'host') this.pairConsumed = true;
    this.cb.onPeersChange?.(this.getPeerList());
  }

  getPeerList() { return [...this.peers.values()]; }
  getVerifiedPeers() { return [...this.peers.values()].filter((p) => p.verified); }

  getBestRoute() {
    const list = this.getVerifiedPeers();
    if (this.mode === 'lan-desktop') return 'lan';
    if (list.some((p) => p.route === 'lan')) return 'lan';
    if (list.some((p) => p.route === 'internet')) return 'internet';
    return 'direct';
  }

  leave(clearHostRegistry = true) {
    ++this._joinSeq;
    const task = this._opChain.then(() => this._leaveInternal(clearHostRegistry));
    this._opChain = task.catch(() => {});
    return task;
  }

  async _leaveInternal(clearHostRegistry = true) {
    clearTimeout(this._lanReconnectTimer); this._lanReconnectTimer = null;
    clearInterval(this._routeTimer); this._routeTimer = null;
    clearInterval(this._qrTimer); this._qrTimer = null;
    clearInterval(this._idleTimer); this._idleTimer = null;
    this._clearWaitPauseTimer();
    this.paused = false;

    if (this.eventSource) { this.eventSource.close(); this.eventSource = null; }
    if (this.mode === 'lan-desktop' && this.code && this.lanToken) {
      const tok = this.lanToken;
      const roomCode = this.code;
      this.lanToken = null;
      fetch(`/api/lan/leave?room=${encodeURIComponent(roomCode)}`, {
        method: 'POST',
        headers: { 'X-Room-Token': tok },
        keepalive: true,
      }).catch(() => {});
    }
    if (this.room) { try { await this.room.leave(); } catch {} this.room = null; }
    if (clearHostRegistry && this.role === 'host') {
      this._clearHostState();
    }
    this.sigAction = null;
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
