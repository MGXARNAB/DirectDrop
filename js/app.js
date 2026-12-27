import { detectEnvironment, getWindowSizeClass, setSavedDeviceAlias } from './env.js?v=5.0';
import {
  getDeviceIdentity, listTrustedDevices, upsertDeviceTrust, removeDeviceRecord,
} from './security.js?v=5.0';
import { PeerSession, WifiDiscovery, getTabHostState } from './p2p.js?v=5.0';
import { TransferEngine, formatBytes, formatSpeed, formatEta } from './transfer.js?v=5.0';
import { SPRINGS, springReveal } from './motion.js?v=5.0';

let _qrModPromise = null;
function loadQrMod() {
  if (!_qrModPromise) _qrModPromise = import('./qr.js?v=5.0');
  return _qrModPromise;
}

const $ = (id) => document.getElementById(id);
const SVG_NS = 'http://www.w3.org/2000/svg';
function makeIcon(name, extraCls = '') {
  const svg = document.createElementNS(SVG_NS, 'svg');
  svg.setAttribute('class', extraCls ? `md-icon ${extraCls}` : 'md-icon');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('aria-hidden', 'true');
  const use = document.createElementNS(SVG_NS, 'use');
  use.setAttribute('href', `#i-${name}`);
  svg.appendChild(use);
  return svg;
}
function setIcon(svgEl, name) {
  if (!svgEl) return;
  const use = svgEl.querySelector('use');
  if (use) use.setAttribute('href', `#i-${name}`);
}


const els = {
  workspace: $('workspace'),
  navButtons: [...document.querySelectorAll('[data-nav]')],
  navTransferBadge: $('navTransferBadge'),
  routeChipTop: $('routeChipTop'),
  routeChipTopIcon: $('routeChipTopIcon'),
  routeChipTopText: $('routeChipTopText'),
  routeChipMobile: $('routeChipMobile'),
  routeChipMobileIcon: $('routeChipMobileIcon'),
  routeChipMobileText: $('routeChipMobileText'),
  drawerEnvTitle: $('drawerEnvTitle'),
  drawerEnvMeta: $('drawerEnvMeta'),
  railQuickBtn: $('railQuickBtn'),
  contextFab: $('contextFab'),

  trustBtn: $('trustBtn'),
  themeBtn: $('themeBtn'),
  infoBtn: $('infoBtn'),
  trustBackdrop: $('trustBackdrop'),
  trustDialog: $('trustDialog'),
  trustCloseBtn: $('trustCloseBtn'),
  selfFingerprintText: $('selfFingerprintText'),
  selfKeyAlgText: $('selfKeyAlgText'),
  trustedList: $('trustedList'),
  trustedEmpty: $('trustedEmpty'),

  themeBackdrop: $('themeBackdrop'),
  themeDialog: $('themeDialog'),
  themeCloseBtn: $('themeCloseBtn'),
  infoBackdrop: $('infoBackdrop'),
  infoDialog: $('infoDialog'),
  infoCloseBtn: $('infoCloseBtn'),
  infoEnvKv: $('infoEnvKv'),
  devAvatarImg: $('devAvatarImg'),
  devAvatarFallback: $('devAvatarFallback'),
  snackbar: $('snackbar'),

  sharePane: $('sharePane'),
  joinPane: $('joinPane'),
  transfersPane: $('transfersPane'),

  shareIdle: $('shareIdle'),
  selfDeviceIcon: $('selfDeviceIcon'),
  selfAliasDisplay: $('selfAliasDisplay'),
  editAliasBtn: $('editAliasBtn'),
  aliasEditForm: $('aliasEditForm'),
  aliasInput: $('aliasInput'),
  cancelAliasBtn: $('cancelAliasBtn'),
  inviteCard: $('inviteCard'),
  inviteTitle: $('inviteTitle'),
  inviteMeta: $('inviteMeta'),
  acceptInviteBtn: $('acceptInviteBtn'),
  declineInviteBtn: $('declineInviteBtn'),
  liveEmptySpinner: $('liveEmptySpinner'),
  liveEmptyText: $('liveEmptyText'),
  liveDevicesEmpty: $('liveDevicesEmpty'),
  liveDevicesList: $('liveDevicesList'),
  createRoomBtn: $('createRoomBtn'),
  createPassInput: $('createPassInput'),
  toggleCreatePassBtn: $('toggleCreatePassBtn'),
  createPassField: $('createPassField'),
  securityStrip: $('securityStrip'),
  securityStripIcon: $('securityStripIcon'),
  securityStripTitle: $('securityStripTitle'),
  nearbyRoomsSection: $('nearbyRoomsSection'),
  nearbyRoomsList: $('nearbyRoomsList'),
  nearbyDesktopSection: $('nearbyDesktopSection'),
  nearbyDesktopList: $('nearbyDesktopList'),

  roomActive: $('roomActive'),
  copyCodeTapBtn: $('copyCodeTapBtn'),
  roomCodeDisplay: $('roomCodeDisplay'),
  copyLinkBtn: $('copyLinkBtn'),
  copyLinkIcon: $('copyLinkIcon'),
  copyLinkLabel: $('copyLinkLabel'),
  toggleQrBtn: $('toggleQrBtn'),
  newCodeBtn: $('newCodeBtn'),
  leaveRoomBtn: $('leaveRoomBtn'),
  pairMetaRow: $('pairMetaRow'),
  pairExpiryText: $('pairExpiryText'),
  qrRefreshText: $('qrRefreshText'),
  peerBanner: $('peerBanner'),
  peerLoader: $('peerLoader'),
  peerStatusIcon: $('peerStatusIcon'),
  peerStatusTitle: $('peerStatusTitle'),
  peerStatusMeta: $('peerStatusMeta'),
  resumeConnBtn: $('resumeConnBtn'),


  safetyCard: $('safetyCard'),
  safetyNumberValue: $('safetyNumberValue'),
  safetyPeerFp: $('safetyPeerFp'),
  safetyTrustBtn: $('safetyTrustBtn'),
  safetyRevokeBtn: $('safetyRevokeBtn'),
  qrStage: $('qrStage'),
  qrCanvas: $('qrCanvas'),
  qrUrlText: $('qrUrlText'),

  dropZone: $('dropZone'),
  fileInput: $('fileInput'),
  folderInput: $('folderInput'),
  sendFilesBtn: $('sendFilesBtn'),
  splitMenuToggle: $('splitMenuToggle'),
  splitMenu: $('splitMenu'),
  menuSendFolder: $('menuSendFolder'),
  menuPasteClip: $('menuPasteClip'),
  menuDiskToggle: $('menuDiskToggle'),
  menuDiskMeta: $('menuDiskMeta'),

  joinNearbyRoomsSection: $('joinNearbyRoomsSection'),
  joinNearbyRoomsList: $('joinNearbyRoomsList'),
  joinForm: $('joinForm'),
  joinCodeInput: $('joinCodeInput'),
  toggleJoinPassBtn: $('toggleJoinPassBtn'),
  joinPassField: $('joinPassField'),
  joinPassInput: $('joinPassInput'),
  joinBtn: $('joinBtn'),
  joinErrorBox: $('joinErrorBox'),
  joinErrorText: $('joinErrorText'),
  scanQrBtn: $('scanQrBtn'),
  qrScannerBox: $('qrScannerBox'),
  cameraHint: $('cameraHint'),

  transferEmpty: $('transferEmpty'),
  transferList: $('transferList'),
  clearDoneBtn: $('clearDoneBtn'),
  navDriveBtn: $('navDriveBtn'),
  drivePane: $('drivePane'),
  driveHostBar: $('driveHostBar'),
  driveHostForm: $('driveHostForm'),
  driveHostPathInput: $('driveHostPathInput'),
  driveRootsStrip: $('driveRootsStrip'),
  driveBreadcrumbs: $('driveBreadcrumbs'),
  driveControlsRow: $('driveControlsRow'),
  driveSearchInput: $('driveSearchInput'),
  driveSortBtn: $('driveSortBtn'),
  driveSortLabel: $('driveSortLabel'),
  driveToolbar: $('driveToolbar'),
  driveSelectAll: $('driveSelectAll'),
  driveUploadBtn: $('driveUploadBtn'),
  driveUploadFolderBtn: $('driveUploadFolderBtn'),
  driveUploadInput: $('driveUploadInput'),
  driveFolderInput: $('driveFolderInput'),
  driveUploadProgress: $('driveUploadProgress'),
  driveUploadText: $('driveUploadText'),
  driveUploadBar: $('driveUploadBar'),
  drivePasteBtn: $('drivePasteBtn'),
  driveZipBtn: $('driveZipBtn'),
  driveZipBtnLabel: $('driveZipBtnLabel'),
  driveDeleteSelBtn: $('driveDeleteSelBtn'),
  driveQrBtn: $('driveQrBtn'),
  driveCopyLinkBtn: $('driveCopyLinkBtn'),
  driveRefreshBtn: $('driveRefreshBtn'),
  driveEmpty: $('driveEmpty'),
  driveEmptyText: $('driveEmptyText'),
  driveList: $('driveList'),
  lanClientsSection: $('lanClientsSection'),
  ipApproveToggle: $('ipApproveToggle'),
  lanClientsEmpty: $('lanClientsEmpty'),
  lanClientsList: $('lanClientsList'),
  mediaBackdrop: $('mediaBackdrop'),
  mediaDialog: $('mediaDialog'),
  mediaDialogTitle: $('mediaDialogTitle'),
  mediaCloseBtn: $('mediaCloseBtn'),
  mediaStage: $('mediaStage'),
  mediaPrevBtn: $('mediaPrevBtn'),
  mediaNextBtn: $('mediaNextBtn'),
  mediaCounter: $('mediaCounter'),
  mediaDownloadLink: $('mediaDownloadLink'),
  folderQrBackdrop: $('folderQrBackdrop'),
  folderQrDialog: $('folderQrDialog'),
  folderQrTitle: $('folderQrTitle'),
  folderQrCloseBtn: $('folderQrCloseBtn'),
  folderQrCanvas: $('folderQrCanvas'),
  folderQrUrl: $('folderQrUrl'),
  folderQrCopyBtn: $('folderQrCopyBtn'),
};

let env = null, identity = null, session = null, engine = null, discovery = null, driveCtrl = null;
let activeView = 'share', activeCode = null, qrVisible = true;
let activeVerifiedPeer = null, pendingInvite = null;
let qrVideoStream = null, qrScanRaf = 0, snackbarTimer = null, countdownTimer = null;
let lastQrRotateAt = 0;
let openDialogEl = null, lastDialogTrigger = null;
let pendingIdleFiles = [];
const transfers = new Map();

const systemDarkQuery = window.matchMedia('(prefers-color-scheme: dark)');

function ensureDynamicUiNodes() {
  // Backfill symbols/nodes if the browser serves a stale cached index.html
  const sprite = document.querySelector('svg.svg-sprite, svg.sr-only');
  if (sprite) {
    const extraSymbols = {
      pause_circle: 'M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm-2 14c-.55 0-1-.45-1-1V9c0-.55.45-1 1-1s1 .45 1 1v6c0 .55-.45 1-1 1zm4 0c-.55 0-1-.45-1-1V9c0-.55.45-1 1-1s1 .45 1 1v6c0 .55-.45 1-1 1z',
      play_arrow: 'M8 6.82v10.36c0 .79.87 1.27 1.54.84l8.14-5.18a1 1 0 0 0 0-1.69L9.54 5.98A.998.998 0 0 0 8 6.82z',
    };
    for (const [name, d] of Object.entries(extraSymbols)) {
      if (!document.getElementById(`i-${name}`)) {
        const sym = document.createElementNS(SVG_NS, 'symbol');
        sym.setAttribute('id', `i-${name}`);
        sym.setAttribute('viewBox', '0 0 24 24');
        const path = document.createElementNS(SVG_NS, 'path');
        path.setAttribute('d', d);
        sym.appendChild(path);
        sprite.appendChild(sym);
      }
    }
  }

  if (!els.resumeConnBtn && els.peerBanner) {
    const btn = document.createElement('button');
    btn.id = 'resumeConnBtn';
    btn.type = 'button';
    btn.className = 'md-btn md-btn--filled hidden';
    const lbl = document.createElement('span');
    lbl.textContent = 'Resume';
    btn.append(makeIcon('play_arrow'), lbl);
    els.peerBanner.appendChild(btn);
    els.resumeConnBtn = btn;
  }
}

function applyAppearance() {
  const themePref = localStorage.getItem('dd-theme') || 'system';
  const schemePref = localStorage.getItem('dd-scheme') || 'ocean';
  const resolved = themePref === 'system' ? (systemDarkQuery.matches ? 'dark' : 'light') : themePref;
  document.documentElement.dataset.theme = resolved;
  document.documentElement.dataset.scheme = schemePref;
  document.querySelectorAll('[data-theme-opt]').forEach((b) => b.setAttribute('aria-pressed', String(b.dataset.themeOpt === themePref)));
  document.querySelectorAll('[data-scheme-opt]').forEach((b) => b.setAttribute('aria-pressed', String(b.dataset.schemeOpt === schemePref)));
}
systemDarkQuery.addEventListener('change', applyAppearance);

function syncContextFab() {
  const connected = Boolean(activeCode && session && session.getVerifiedPeers().length > 0);
  els.contextFab.classList.toggle('hidden', !(connected && activeView === 'transfers' && getWindowSizeClass() !== 'expanded'));
}

function setView(view) {
  const isExpanded = getWindowSizeClass() === 'expanded';
  if (isExpanded && view === 'transfers') view = 'share';
  activeView = view;
  if (view !== 'join') stopQrScanner();
  const isDrive = view === 'drive';
  els.workspace.classList.toggle('is-desktop-split', isExpanded && !isDrive);
  els.workspace.classList.toggle('is-drive-full', isDrive);
  if (isExpanded) {
    els.sharePane.classList.toggle('hidden', view !== 'share');
    els.joinPane.classList.toggle('hidden', view !== 'join');
    els.drivePane.classList.toggle('hidden', !isDrive);
    els.transfersPane.classList.toggle('hidden', isDrive);
  } else {
    els.sharePane.classList.toggle('hidden', view !== 'share');
    els.joinPane.classList.toggle('hidden', view !== 'join');
    els.transfersPane.classList.toggle('hidden', view !== 'transfers');
    els.drivePane.classList.toggle('hidden', !isDrive);
  }
  if (isDrive && driveCtrl) driveCtrl.refresh();
  els.navButtons.forEach((btn) => {
    const isActive = btn.dataset.nav === view;
    if (isActive) btn.setAttribute('aria-current', 'page');
    else btn.removeAttribute('aria-current');
  });
  syncContextFab();
}
let lastWindowClass = getWindowSizeClass();
window.addEventListener('resize', () => {
  const nextClass = getWindowSizeClass();
  if (nextClass !== lastWindowClass) {
    lastWindowClass = nextClass;
    setView(activeView);
  }
});

function showSnackbar(message) {
  els.snackbar.textContent = message;
  springReveal(els.snackbar, true, SPRINGS.spatialFast);
  clearTimeout(snackbarTimer);
  snackbarTimer = setTimeout(() => springReveal(els.snackbar, false, SPRINGS.effectsDefault), 2800);
}

function getFocusable(container) {
  return [...container.querySelectorAll('button:not(:disabled), [href], input:not(:disabled), [tabindex]:not([tabindex="-1"])')]
    .filter((el) => !el.classList.contains('hidden') && el.offsetParent !== null);
}

function setDialog(backdrop, dialog, open, triggerEl = null) {
  if (open) {
    lastDialogTrigger = triggerEl || document.activeElement;
    openDialogEl = dialog;
    backdrop.classList.remove('hidden');
    springReveal(dialog, true, SPRINGS.spatialDefault);
    getFocusable(dialog)[0]?.focus();
  } else {
    if (openDialogEl === dialog) openDialogEl = null;
    springReveal(dialog, false, SPRINGS.effectsFast, (isOpen) => {
      if (!isOpen) backdrop.classList.add('hidden');
    });
    if (lastDialogTrigger && typeof lastDialogTrigger.focus === 'function') {
      lastDialogTrigger.focus();
      lastDialogTrigger = null;
    }
  }
}

function toggleSplitMenu(force) {
  const expanded = els.splitMenuToggle.getAttribute('aria-expanded') === 'true';
  const next = typeof force === 'boolean' ? force : !expanded;
  if (next === expanded) return;
  els.splitMenuToggle.setAttribute('aria-expanded', String(next));
  springReveal(els.splitMenu, next, SPRINGS.spatialFast);
}

function setRouteChips(cls, icon, text) {
  if (!text) {
    els.routeChipTop.classList.add('hidden');
    els.routeChipMobile.classList.add('hidden');
    return;
  }
  els.routeChipTop.className = `md-chip top-bar__chip ${cls}`.trim();
  setIcon(els.routeChipTopIcon, icon);
  els.routeChipTopText.textContent = text;
  els.routeChipMobile.className = `md-chip pane-mobile-chip ${cls}`.trim();
  setIcon(els.routeChipMobileIcon, icon);
  els.routeChipMobileText.textContent = text;
}

function generateSixDigitCode() {
  const arr = new Uint32Array(1);
  const limit = 4294000000; // rejection-sampling bound to avoid modulo bias
  let v;
  do {
    crypto.getRandomValues(arr);
    v = arr[0];
  } while (v >= limit);
  return String(v % 1000000).padStart(6, '0');
}
const formatCodeDisplay = (code) => `${code.slice(0, 3)} ${code.slice(3)}`;

function buildShareUrl(code, qrNonce = '', hasPass = false) {
  const base = env?.lanServer?.lanUrl ? `${env.lanServer.lanUrl}/` : `${location.origin}${location.pathname}`;
  const parts = [code];
  if (qrNonce) parts.push(`t=${encodeURIComponent(qrNonce)}`);
  if (hasPass) parts.push('lock=1');
  return `${base}#${parts.join('&')}`;
}

function parseRoomHash(hashStr) {
  const clean = String(hashStr || '').replace(/^#/, '');
  const m = clean.match(/^(\d{6})(?:&(.*))?$/);
  if (!m) return null;
  const params = new URLSearchParams(m[2] || '');
  return { code: m[1], qrNonce: params.get('t') || '', locked: params.get('lock') === '1' };
}

function renderRoomQr() {
  if (!activeCode || !session || session.role !== 'host') return;
  const meta = session.getPairingMeta();
  const shareUrl = buildShareUrl(activeCode, meta.qrNonce, meta.hasPassphrase);
  els.qrUrlText.textContent = buildShareUrl(activeCode, '', meta.hasPassphrase);
  loadQrMod().then(({ renderQRToCanvas }) => {
    try {
      const styles = getComputedStyle(document.documentElement);
      renderQRToCanvas(els.qrCanvas, shareUrl, {
        size: 196,
        dark: styles.getPropertyValue('--md-sys-qr-ink').trim(),
        light: styles.getPropertyValue('--md-sys-qr-surface').trim(),
      });
      const frame = els.qrCanvas.parentElement;
      if (frame) {
        frame.classList.remove('is-rotating');
        void frame.offsetWidth;
        frame.classList.add('is-rotating');
      }
    } catch {}
  }).catch(() => {});
}

function updatePairingCountdownUI() {
  if (!session || !activeCode) {
    els.pairMetaRow.classList.add('hidden');
    els.newCodeBtn.classList.add('hidden');
    return;
  }
  const hasConnectedPeer = session.getVerifiedPeers().length > 0;
  const meta = session.getPairingMeta();

  if (session.role !== 'host') {
    els.newCodeBtn.classList.add('hidden');
    if (hasConnectedPeer) {
      els.pairMetaRow.classList.add('hidden');
    } else if (meta.paused) {
      els.pairMetaRow.classList.remove('hidden');
      els.pairExpiryText.textContent = 'Connection paused';
      els.qrRefreshText.textContent = 'Tap Resume to try again';
    } else if (meta.waitRemainingMs > 0) {
      els.pairMetaRow.classList.remove('hidden');
      const wSec = Math.ceil(meta.waitRemainingMs / 1000);
      els.pairExpiryText.textContent = 'Waiting for host';
      els.qrRefreshText.textContent = `Pauses in ${wSec}s`;
    } else {
      els.pairMetaRow.classList.add('hidden');
    }
    return;
  }

  if (hasConnectedPeer) {
    els.pairMetaRow.classList.add('hidden');
    els.newCodeBtn.classList.remove('hidden');
    els.qrStage.classList.toggle('hidden', !qrVisible);
    return;
  }
  els.pairMetaRow.classList.remove('hidden');
  const showNewCode = meta.expired || meta.consumed || meta.locked || meta.paused;
  els.newCodeBtn.classList.toggle('hidden', !showNewCode);

  if (meta.paused) {
    els.pairExpiryText.textContent = 'Paused after 1 min idle';
    els.qrRefreshText.textContent = 'Tap Resume to listen again';
    els.qrStage.classList.add('hidden');
  } else if (meta.locked) {
    els.pairExpiryText.textContent = 'Code locked (max attempts reached)';
    els.qrRefreshText.textContent = 'Generate a new code';
    els.qrStage.classList.add('hidden');
  } else if (meta.consumed) {
    els.pairExpiryText.textContent = 'Single-use code consumed';
    els.qrRefreshText.textContent = 'Tap New Code to pair another device';
    els.qrStage.classList.add('hidden');
  } else if (meta.expired) {
    els.pairExpiryText.textContent = 'Pairing code expired (5 min)';
    els.qrRefreshText.textContent = 'Tap New Code to refresh';
    els.qrStage.classList.add('hidden');
  } else {
    const wSec = Math.ceil(meta.waitRemainingMs / 1000);
    const lockTag = meta.hasPassphrase ? 'Passphrase locked · ' : '';
    els.pairExpiryText.textContent = wSec > 0 ? `${lockTag}Auto-pause in ${wSec}s` : `${lockTag}Single-use code`;
    const qrLeft = Math.max(1, 30 - Math.floor((Date.now() - lastQrRotateAt) / 1000));
    els.qrRefreshText.textContent = `QR rotates in ${qrLeft}s`;
    els.qrStage.classList.toggle('hidden', !qrVisible);
  }
}

function updatePeerUI() {
  const verified = session ? session.getVerifiedPeers() : [];
  const rawPeers = session ? session.getPeerList() : [];
  const connected = verified.length > 0;
  const isLan = env?.transportMode === 'lan-desktop';

  els.dropZone.classList.toggle('is-disabled', !connected);
  els.sendFilesBtn.disabled = !connected;
  els.splitMenuToggle.disabled = !connected;
  els.peerBanner.classList.remove('peer-status-row--error', 'peer-status-row--connected', 'peer-status-row--paused');
  els.resumeConnBtn?.classList.add('hidden');
  const railLbl = els.railQuickBtn.querySelector('.nav-rail-fab__label');
  if (railLbl) railLbl.textContent = connected ? 'Send Files' : 'Quick Share';
  syncContextFab();
  updatePairingCountdownUI();

  if (!activeCode) {
    activeVerifiedPeer = null;
    els.safetyCard?.classList.add('hidden');
    setRouteChips('', '', '');
    return;
  }

  if (connected) {
    const p = verified[0];
    activeVerifiedPeer = p;
    els.peerLoader.classList.add('hidden');
    els.peerStatusIcon.classList.remove('hidden');
    els.peerBanner.classList.add('peer-status-row--connected');
    setIcon(els.peerStatusIcon, isLan ? (env?.lanEncrypted ? 'lock' : 'wifi') : 'verified_user');

    const names = verified.map((x) => x.name).join(', ');
    els.peerStatusTitle.textContent = `${verified.length} device${verified.length > 1 ? 's' : ''} connected`;
    els.peerStatusMeta.textContent = names;

    if (p.safetyNumber && els.safetyCard) {
      els.safetyCard.classList.remove('hidden');
      els.safetyNumberValue.textContent = p.safetyNumber;
      els.safetyPeerFp.textContent = `${p.name} · Key ${p.fingerprint}${p.trusted ? ' · Trusted' : ' · Unverified'}`;
      els.safetyTrustBtn.textContent = p.trusted ? 'Trusted' : 'Trust Device';
      els.safetyTrustBtn.disabled = Boolean(p.trusted);
    } else {
      els.safetyCard?.classList.add('hidden');
    }

    setRouteChips(
      'md-chip--connected',
      isLan ? (env?.lanEncrypted ? 'lock' : 'verified') : 'lock',
      'Connected'
    );
  } else if (session?.paused) {
    activeVerifiedPeer = null;
    els.safetyCard?.classList.add('hidden');
    els.peerLoader.classList.add('hidden');
    els.peerStatusIcon.classList.remove('hidden');
    setIcon(els.peerStatusIcon, 'pause_circle');
    els.peerBanner.classList.add('peer-status-row--paused');
    els.resumeConnBtn?.classList.remove('hidden');
    els.peerStatusTitle.textContent = 'Connection paused';
    els.peerStatusMeta.textContent = 'No device connected for 1 min · tap Resume to listen again';
    setRouteChips('', 'pause_circle', 'Paused');
  } else {
    activeVerifiedPeer = null;
    els.safetyCard?.classList.add('hidden');
    els.peerLoader.classList.remove('hidden');
    els.peerStatusIcon.classList.add('hidden');
    els.peerStatusTitle.textContent = rawPeers.length > 0 ? 'Connecting to device...' : (session?.role === 'host' ? 'Waiting for peer' : 'Connecting to host...');
    els.peerStatusMeta.textContent = session?.role === 'host'
      ? 'Scan the rotating QR or enter the 6-digit code on another device'
      : 'Connecting...';
    setRouteChips('', 'sync', `Room ${formatCodeDisplay(activeCode)}`);
  }
}

function showConnectionError(err) {
  els.peerLoader.classList.add('hidden');
  els.peerStatusIcon.classList.remove('hidden');
  setIcon(els.peerStatusIcon, 'error');
  els.peerBanner.classList.add('peer-status-row--error');

  const code = err?.code || '';
  if (code === 'self-join-forbidden') {
    els.peerStatusTitle.textContent = "You can't join your own room on this device.";
    els.peerStatusMeta.textContent = 'Open DirectDrop on a second device to pair with this room.';
  } else if (code === 'decrypt-failed' || code === 'wrong-password') {
    els.peerStatusTitle.textContent = 'Passphrase mismatch';
    els.peerStatusMeta.textContent = 'Leave and rejoin using the exact passphrase set by the sender.';
  } else if (code === 'code-expired' || code === 'qr-expired') {
    els.peerStatusTitle.textContent = 'Pairing code expired';
    els.peerStatusMeta.textContent = err.message || 'Ask the host to generate a fresh code.';
  } else if (code === 'code-used') {
    els.peerStatusTitle.textContent = 'Single-use code already used';
    els.peerStatusMeta.textContent = 'Ask the host to tap New Code to pair another device.';
  } else if (code === 'too-many-attempts') {
    els.peerStatusTitle.textContent = 'Too many failed attempts';
    els.peerStatusMeta.textContent = 'Pairing is locked for security. Ask the host for a new code.';
  } else if (code === 'impersonation-detected' || code === 'tamper-detected' || code === 'device-revoked') {
    els.peerStatusTitle.textContent = 'Security verification failed';
    els.peerStatusMeta.textContent = err.message || 'Peer could not be verified.';
  } else if (code === 'lan-unreachable' || code === 'relay-failed') {
    els.peerStatusTitle.textContent = 'LAN server unreachable';
    els.peerStatusMeta.textContent = 'Run python3 desktop/directdrop_lan.py and ensure both devices are on the same Wi-Fi.';
  } else {
    const rawMsg = String(err?.message || '');
    const isIceFail = /after exchanging SDP|TURN|ice/i.test(rawMsg);
    els.peerStatusTitle.textContent = 'Connection failed';
    if (env?.isInAppBrowser) {
      els.peerStatusMeta.textContent = 'Open this local Wi-Fi link in Chrome, Firefox, or Safari.';
    } else if (isIceFail) {
      els.peerStatusMeta.textContent = 'Direct connection blocked. Make sure both devices are on the same Wi-Fi (disable VPN) or run desktop/directdrop_lan.py.';
    } else {
      els.peerStatusMeta.textContent = rawMsg || 'Check that both devices are on the same Wi-Fi / hotspot and port 8765 is open.';
    }
  }
  setRouteChips('md-chip--error', 'warning', 'Connection issue');
}

async function startHostRoom(code, password = '', restoreState = null) {
  stopQrScanner();
  hideJoinError();
  activeCode = code;
  lastQrRotateAt = Date.now();
  const baseHash = `#${code}`;
  if (location.hash !== baseHash) history.replaceState(null, '', baseHash);

  els.shareIdle.classList.add('hidden');
  els.roomActive.classList.remove('hidden');
  els.roomCodeDisplay.textContent = formatCodeDisplay(code);
  els.toggleQrBtn.classList.remove('hidden');
  qrVisible = true;
  els.toggleQrBtn.setAttribute('aria-pressed', 'true');

  setView('share');
  engine.detachRoom();

  clearInterval(countdownTimer);
  countdownTimer = setInterval(() => { if (!document.hidden) updatePairingCountdownUI(); }, 1000);

  try {
    const joined = await session.hostRoom(code, password, restoreState);
    if (!joined) return;
    renderRoomQr();
    updatePeerUI();
  } catch (err) {
    showConnectionError(err);
  }
}

async function startJoinRoom(code, password = '', qrNonce = '') {
  stopQrScanner();
  hideJoinError();

  if (await session.isLocalDeviceHosting(code)) {
    showJoinError("You can't join your own room on this device.");
    setView('join');
    return;
  }

  activeCode = code;
  const baseHash = `#${code}`;
  if (location.hash !== baseHash) history.replaceState(null, '', baseHash);

  els.shareIdle.classList.add('hidden');
  els.roomActive.classList.remove('hidden');
  els.roomCodeDisplay.textContent = formatCodeDisplay(code);
  els.qrStage.classList.add('hidden');
  els.toggleQrBtn.classList.add('hidden');

  setView('share');
  updatePeerUI();
  engine.detachRoom();
  clearInterval(countdownTimer);
  countdownTimer = setInterval(() => { if (!document.hidden) updatePairingCountdownUI(); }, 1000);

  try {
    const joined = await session.joinRoomAsPeer(code, password, qrNonce);
    if (!joined) return;
    updatePeerUI();
  } catch (err) {
    const c = err?.code || '';
    if (c === 'self-join-forbidden' || c === 'room-not-found' || c === 'code-expired' || c === 'qr-expired' || c === 'code-used' || c === 'too-many-attempts' || c === 'decrypt-failed') {
      await leaveRoom(false);
      setView('join');
      els.joinCodeInput.value = formatCodeDisplay(code);
      if (c === 'decrypt-failed') {
        els.joinPassField.classList.remove('hidden');
        els.toggleJoinPassBtn.setAttribute('aria-expanded', 'true');
        els.joinPassInput.focus();
      } else {
        els.joinCodeInput.focus();
        els.joinCodeInput.select();
      }
      showJoinError(err?.message || 'Could not connect with that code.');
      return;
    }
    showConnectionError(err);
  }
}

async function leaveRoom(notify = true) {
  clearInterval(countdownTimer);
  countdownTimer = null;
  toggleSplitMenu(false);
  if (engine) { engine.detachRoom(); engine.revokeAllUrls(); }
  if (session) await session.leave(true);
  activeCode = null;
  activeVerifiedPeer = null;
  pendingIdleFiles = [];
  if (/^#\d{6}/.test(location.hash)) history.replaceState(null, '', location.pathname);
  els.createPassInput.value = '';
  els.joinPassInput.value = '';
  els.createPassField.classList.add('hidden');
  els.toggleCreatePassBtn.setAttribute('aria-expanded', 'false');
  els.joinPassField.classList.add('hidden');
  els.toggleJoinPassBtn?.setAttribute('aria-expanded', 'false');
  els.joinCodeInput.value = '';
  els.roomActive.classList.add('hidden');
  els.shareIdle.classList.remove('hidden');
  updatePeerUI();
  if (notify) showSnackbar('Left room');
}


async function refreshTrustedDialog() {
  if (identity) {
    els.selfFingerprintText.textContent = identity.fingerprint;
    els.selfKeyAlgText.textContent = identity.alg === 'LAN-DeviceID' ? 'Local device identity (No-Self-Join active)' : `${identity.alg} non-extractable key in browser IndexedDB`;
  } else {
    els.selfFingerprintText.textContent = 'Initializing...';
    els.selfKeyAlgText.textContent = 'Loading browser device identity';
  }
  const devices = await listTrustedDevices();
  els.trustedList.replaceChildren();
  els.trustedEmpty.classList.toggle('hidden', devices.length > 0);

  for (const dev of devices) {
    const row = document.createElement('div');
    row.className = 'trusted-row';
    const info = document.createElement('div');
    info.className = 'trusted-row__info';
    const nm = document.createElement('span');
    nm.className = 'trusted-row__name';
    const stateLabel = dev.revoked ? ' (Revoked)' : dev.trusted ? ' (Trusted)' : '';
    nm.textContent = `${dev.name}${stateLabel}`;
    const fp = document.createElement('span');
    fp.className = 'trusted-row__fp';
    fp.textContent = `${dev.fingerprint} · ${dev.alg}`;
    info.append(nm, fp);

    const actions = document.createElement('div');
    actions.className = 'transfer-row__actions';

    if (!dev.revoked) {
      const revBtn = document.createElement('button');
      revBtn.type = 'button';
      revBtn.className = 'md-btn md-btn--text';
      revBtn.textContent = 'Revoke';
      revBtn.addEventListener('click', async () => {
        await upsertDeviceTrust({ ...dev, trusted: false, revoked: true });
        for (const p of session.getPeerList()) {
          if (p.deviceId === dev.deviceId) session.disconnectPeer(p.id, 'Device revoked');
        }
        updatePeerUI();
        await refreshTrustedDialog();
        showSnackbar('Device revoked');
      });
      actions.appendChild(revBtn);
    } else {
      const delBtn = document.createElement('button');
      delBtn.type = 'button';
      delBtn.className = 'md-btn md-btn--text';
      delBtn.textContent = 'Unblock';
      delBtn.addEventListener('click', async () => {
        await removeDeviceRecord(dev.deviceId);
        await refreshTrustedDialog();
        showSnackbar('Device unblocked');
      });
      actions.appendChild(delBtn);
    }

    row.append(info, actions);
    els.trustedList.appendChild(row);
  }
  if (driveCtrl) await driveCtrl.refreshClients();
}

function updateTransferCountBadge() {
  let activeCount = 0;
  let finishedCount = 0;
  for (const t of transfers.values()) {
    if (t.status === 'active' || t.status === 'pending') activeCount++;
    else finishedCount++;
  }
  els.navTransferBadge.textContent = String(activeCount);
  els.navTransferBadge.classList.toggle('hidden', activeCount === 0);
  els.transferEmpty.classList.toggle('hidden', transfers.size > 0);
  els.clearDoneBtn.classList.toggle('hidden', finishedCount === 0);
}

function createTransferRowBase(info) {
  const row = document.createElement('div');
  row.className = 'transfer-row';
  const top = document.createElement('div');
  top.className = 'transfer-row__top';

  const dir = document.createElement('div');
  dir.className = 'transfer-row__dir';
  dir.setAttribute('aria-hidden', 'true');
  dir.appendChild(makeIcon(info.direction === 'send' ? 'north_east' : 'south_west'));

  const meta = document.createElement('div');
  meta.className = 'transfer-row__meta';
  const nameEl = document.createElement('div');
  nameEl.className = 'transfer-row__name';
  nameEl.textContent = info.name;
  const statsEl = document.createElement('div');
  statsEl.className = 'transfer-row__stats';
  statsEl.textContent = `${formatBytes(info.size)} · ${info.statusText || 'Starting'}`;
  meta.append(nameEl, statsEl);

  const actionsEl = document.createElement('div');
  actionsEl.className = 'transfer-row__actions';

  top.append(dir, meta, actionsEl);
  const progressEl = document.createElement('div');
  progressEl.className = 'md-progress';
  const barEl = document.createElement('div');
  barEl.className = 'md-progress__bar';
  progressEl.appendChild(barEl);

  const approvalEl = document.createElement('div');
  approvalEl.className = 'approval-actions hidden';

  row.append(top, approvalEl, progressEl);
  els.transferList.prepend(row);
  return { row, dir, statsEl, actionsEl, progressEl, barEl, approvalEl };
}

function upsertTransferRow(info) {
  let item = transfers.get(info.id);
  if (!item) {
    const dom = createTransferRowBase(info);
    const cancelBtn = document.createElement('button');
    cancelBtn.type = 'button';
    cancelBtn.className = 'md-icon-btn md-icon-btn--danger';
    cancelBtn.setAttribute('aria-label', 'Cancel transfer');
    cancelBtn.appendChild(makeIcon('close'));
    cancelBtn.addEventListener('click', () => engine.cancelTransfer(info.id));
    dom.actionsEl.appendChild(cancelBtn);

    item = { ...info, status: 'active', ...dom };
    transfers.set(info.id, item);
  }
  updateTransferCountBadge();
  return item;
}

function onIncomingOffer(offer) {
  const trustTag = offer.senderTrusted ? 'Trusted' : 'Unverified';
  const dom = createTransferRowBase({
    id: offer.id,
    name: offer.name,
    size: offer.size,
    direction: 'receive',
    statusText: `From ${offer.senderName} (${trustTag} · ${offer.senderFingerprint})`,
  });
  dom.progressEl.classList.add('hidden');
  dom.approvalEl.classList.remove('hidden');

  const acceptBtn = document.createElement('button');
  acceptBtn.type = 'button';
  acceptBtn.className = 'md-btn md-btn--filled';
  acceptBtn.textContent = 'Accept';
  acceptBtn.addEventListener('click', () => engine.acceptIncoming(offer.id));

  const declineBtn = document.createElement('button');
  declineBtn.type = 'button';
  declineBtn.className = 'md-btn md-btn--tonal';
  declineBtn.textContent = 'Decline';
  declineBtn.addEventListener('click', () => engine.declineIncoming(offer.id));

  dom.approvalEl.append(acceptBtn, declineBtn);
  const item = { ...offer, direction: 'receive', status: 'pending', ...dom };
  transfers.set(offer.id, item);
  updateTransferCountBadge();
  showSnackbar('Incoming file transfer — review and accept in Transfers');
  if (getWindowSizeClass() !== 'expanded') setView('transfers');
}

function onSendAccepted(id) {
  const item = transfers.get(id);
  if (!item) return;
  item.statsEl.textContent = `${formatBytes(item.size)} · Sending...`;
}

function onTransferAccepted(id) {
  const item = transfers.get(id);
  if (!item) return;
  item.status = 'active';
  item.approvalEl.classList.add('hidden');
  item.approvalEl.replaceChildren();
  item.progressEl.classList.remove('hidden');
  item.statsEl.textContent = `${formatBytes(item.size)} · Receiving...`;

  const cancelBtn = document.createElement('button');
  cancelBtn.type = 'button';
  cancelBtn.className = 'md-icon-btn md-icon-btn--danger';
  cancelBtn.setAttribute('aria-label', 'Cancel transfer');
  cancelBtn.appendChild(makeIcon('close'));
  cancelBtn.addEventListener('click', () => engine.cancelTransfer(id));
  item.actionsEl.replaceChildren(cancelBtn);
  updateTransferCountBadge();
}

function onTransferProgress(id, progress, metrics) {
  const item = transfers.get(id);
  if (!item) return;
  const pct = Math.min(100, Math.round(progress * 100));
  item.barEl.style.setProperty('--p', String(Math.max(0, Math.min(1, progress))));
  if (metrics) {
    if (metrics.finishing && pct >= 99) {
      item.statsEl.textContent = `99% · Finishing transfer · ${formatSpeed(metrics.speed)}`;
    } else {
      const eta = formatEta(metrics.eta);
      item.statsEl.textContent = `${pct}% · ${formatBytes(metrics.transferred)} / ${formatBytes(metrics.total)} · ${formatSpeed(metrics.speed)}${eta ? ` · ${eta}` : ''}`;
    }
  } else {
    item.statsEl.textContent = `${pct}% · ${formatBytes(item.size)}`;
  }
}

function onTransferDone(id, details) {
  const item = transfers.get(id);
  if (!item) return;
  item.status = 'done';
  item.barEl.style.setProperty('--p', '1');
  item.dir?.classList.add('transfer-row__dir--done');
  item.progressEl.classList.add('md-progress--done');
  item.approvalEl.classList.add('hidden');

  const sec = Math.max(0.05, (details.elapsedMs || 50) / 1000);
  const avgSpeed = formatSpeed((details.size ?? item.size) / sec);
  const hashBadge = details.verifiedHash ? ` · SHA-256 ok` : '';
  item.statsEl.textContent = item.direction === 'send'
    ? `Sent · ${formatBytes(item.size)} · avg ${avgSpeed}${hashBadge}`
    : details.nativeDownload
      ? `Downloading in browser (${details.filename || item.name}) · ${formatBytes(item.size)}`
      : details.savedToDisk
        ? `Saved (${details.filename || item.name}) · ${formatBytes(item.size)} · avg ${avgSpeed}${hashBadge}`
        : `${details.verifiedHash ? 'Verified' : 'Received'} · ${formatBytes(item.size)} · avg ${avgSpeed}${hashBadge}`;

  item.actionsEl.replaceChildren();
  if (details.downloadUrl) {
    const link = document.createElement('a');
    link.href = details.downloadUrl;
    link.download = details.filename || item.name;
    link.className = 'md-btn md-btn--tonal';
    const lbl = document.createElement('span');
    lbl.textContent = 'Save';
    link.append(makeIcon('download'), lbl);
    item.actionsEl.appendChild(link);
    try { link.click(); } catch {}
  } else {
    const doneIcon = makeIcon('verified');
    doneIcon.setAttribute('aria-label', 'SHA-256 verified');
    item.actionsEl.appendChild(doneIcon);
  }
  updateTransferCountBadge();
}

function onTransferEnded(id, reason, isError) {
  const item = transfers.get(id);
  if (!item) return;
  item.status = isError ? 'error' : 'canceled';
  item.approvalEl.classList.add('hidden');
  item.progressEl.classList.remove('hidden');
  item.progressEl.classList.add('md-progress--error');
  item.dir?.classList.add('transfer-row__dir--error');
  item.statsEl.textContent = `${formatBytes(item.size)} · ${reason}`;
  item.actionsEl.replaceChildren();
  updateTransferCountBadge();
}

const showJoinError = (text) => { els.joinErrorText.textContent = text; els.joinErrorBox.classList.remove('hidden'); };
const hideJoinError = () => els.joinErrorBox.classList.add('hidden');

async function stopQrScanner() {
  if (qrScanRaf) { cancelAnimationFrame(qrScanRaf); qrScanRaf = 0; }
  if (qrVideoStream) {
    qrVideoStream.getTracks().forEach((t) => { try { t.stop(); } catch {} });
    qrVideoStream = null;
  }
  els.qrScannerBox.replaceChildren();
  els.qrScannerBox.classList.add('hidden');
  els.scanQrBtn.querySelector('span:last-child').textContent = 'Scan QR Code';
}

async function toggleQrScanner() {
  if (qrVideoStream) { await stopQrScanner(); return; }
  hideJoinError();
  if (!env.supportsCameraQr) {
    showJoinError(
      window.isSecureContext
        ? 'In-browser QR scanning is not supported on this browser. Use your phone camera app or enter the 6-digit code.'
        : 'In-browser camera scanning requires HTTPS (--tls). Scan with your phone camera app or enter the 6-digit code.'
    );
    return;
  }
  els.scanQrBtn.querySelector('span:last-child').textContent = 'Starting camera...';
  try {
    const detector = new window.BarcodeDetector({ formats: ['qr_code'] });
    qrVideoStream = await navigator.mediaDevices.getUserMedia({ video: { facingMode: 'environment' }, audio: false });
    const video = document.createElement('video');
    video.srcObject = qrVideoStream;
    video.setAttribute('playsinline', '');
    video.muted = true;
    els.qrScannerBox.replaceChildren(video);
    els.qrScannerBox.classList.remove('hidden');
    els.scanQrBtn.querySelector('span:last-child').textContent = 'Stop Camera';
    await video.play();

    let lastScan = 0;
    const scanLoop = async (ts) => {
      if (!qrVideoStream) return;
      if (ts - lastScan >= 120 && video.readyState >= 2) {
        lastScan = ts;
        try {
          const codes = await detector.detect(video);
          if (codes && codes.length) {
            const decoded = String(codes[0].rawValue || '');
            const hashIdx = decoded.indexOf('#');
            const parsed = parseRoomHash(hashIdx >= 0 ? decoded.slice(hashIdx) : decoded);
            if (parsed) {
              await stopQrScanner();
              if (parsed.locked && !els.joinPassInput.value.trim()) {
                els.joinCodeInput.value = formatCodeDisplay(parsed.code);
                els.joinCodeInput.dataset.pendingQrNonce = parsed.qrNonce;
                els.joinPassField.classList.remove('hidden');
                els.toggleJoinPassBtn.setAttribute('aria-expanded', 'true');
                showJoinError('This room is locked. Enter the passphrase to connect.');
                els.joinPassInput.focus();
              } else {
                startJoinRoom(parsed.code, els.joinPassInput.value.trim(), parsed.qrNonce);
              }
              return;
            }
          }
        } catch {}
      }
      qrScanRaf = requestAnimationFrame(scanLoop);
    };
    qrScanRaf = requestAnimationFrame(scanLoop);
  } catch {
    await stopQrScanner();
    showJoinError('Camera permission was denied or no camera was detected.');
  }
}



function renderLiveDevices(devices) {
  if (!els.liveDevicesList || !els.liveDevicesEmpty) return;
  const list = Array.isArray(devices) ? devices : [];
  if (list.length === 0) {
    els.liveDevicesList.classList.add('hidden');
    els.liveDevicesEmpty.classList.remove('hidden');
    els.liveDevicesList.replaceChildren();
    return;
  }
  els.liveDevicesEmpty.classList.add('hidden');
  els.liveDevicesList.classList.remove('hidden');
  els.liveDevicesList.replaceChildren();

  for (const dev of list) {
    const row = document.createElement('div');
    row.className = 'nearby-row';

    const info = document.createElement('div');
    info.className = 'nearby-row__info';
    info.appendChild(makeIcon(dev.deviceType === 'mobile' ? 'smartphone' : 'computer'));

    const txt = document.createElement('div');
    const nm = document.createElement('div');
    nm.className = 'nearby-row__name';
    nm.textContent = dev.name || 'Nearby Device';
    const meta = document.createElement('div');
    meta.className = 'nearby-row__meta';
    const subParts = [dev.os, dev.browser].filter(Boolean);
    meta.textContent = subParts.length ? subParts.join(' · ') : 'Nearby device';
    txt.append(nm, meta);
    info.append(txt);

    const btn = document.createElement('button');
    btn.type = 'button';
    btn.className = 'md-btn md-btn--filled';
    btn.textContent = 'Connect';
    btn.addEventListener('click', async () => {
      if (!discovery) return;
      btn.disabled = true;
      try {
        const code = generateSixDigitCode();
        await startHostRoom(code, '');
        const metaObj = session.getPairingMeta();
        await discovery.sendInvite(dev.id, code, metaObj.qrNonce || '');
        showSnackbar(`Invited ${dev.name} — waiting for them to accept`);
      } catch (err) {
        showSnackbar(err?.message || 'Could not reach device');
      } finally {
        btn.disabled = false;
      }
    });

    row.append(info, btn);
    els.liveDevicesList.appendChild(row);
  }
}

function showIncomingInvite(inv) {
  if (!inv || !inv.roomCode || activeCode) return;
  pendingInvite = inv;
  els.inviteTitle.textContent = `${inv.fromName || 'Nearby Device'} wants to connect`;
  els.inviteMeta.textContent = `Room ${formatCodeDisplay(inv.roomCode)}`;
  els.inviteCard.classList.remove('hidden');
  setView('share');
  showSnackbar(`${inv.fromName || 'A nearby device'} wants to share files`);
}

function hideIncomingInvite() {
  pendingInvite = null;
  els.inviteCard?.classList.add('hidden');
}

async function pollOpenLanRooms() {
  if (!env?.lanAvailable || !identity || document.hidden || activeCode) return;
  try {
    const res = await fetch('/api/lan/rooms', { cache: 'no-store' });
    if (!res.ok) return;
    const rooms = await res.json();
    const joinable = Array.isArray(rooms)
      ? rooms.filter((r) => r.hostDeviceId !== identity.deviceId && r.code !== activeCode)
      : [];

    const targets = [
      { sec: els.nearbyRoomsSection, list: els.nearbyRoomsList },
      { sec: els.joinNearbyRoomsSection, list: els.joinNearbyRoomsList },
    ];

    for (const { sec, list } of targets) {
      sec.classList.toggle('hidden', joinable.length === 0);
      list.replaceChildren();
      for (const r of joinable) {
        const row = document.createElement('div');
        row.className = 'nearby-row';

        const info = document.createElement('div');
        info.className = 'nearby-row__info';
        const ic = makeIcon(r.locked ? 'lock' : 'wifi');

        const txt = document.createElement('div');
        const nm = document.createElement('div');
        nm.className = 'nearby-row__name';
        nm.textContent = r.hostName;
        const meta = document.createElement('div');
        meta.className = 'nearby-row__meta';
        meta.textContent = r.locked ? `Room ${formatCodeDisplay(r.code)} · Passphrase` : `Room ${formatCodeDisplay(r.code)}`;
        txt.append(nm, meta);
        info.append(ic, txt);

        const btn = document.createElement('button');
        btn.type = 'button';
        btn.className = 'md-btn md-btn--filled';
        btn.textContent = 'Connect';
        btn.addEventListener('click', () => {
          if (r.locked) {
            setView('join');
            els.joinCodeInput.value = formatCodeDisplay(r.code);
            els.joinCodeInput.dataset.pendingQrNonce = r.qrNonce || '';
            els.joinPassField.classList.remove('hidden');
            els.toggleJoinPassBtn.setAttribute('aria-expanded', 'true');
            els.joinPassInput.focus();
            showJoinError('Enter the passphrase to connect.');
          } else {
            startJoinRoom(r.code, '', r.qrNonce || '');
          }
        });

        row.append(info, btn);
        list.appendChild(row);
      }
    }
  } catch {}
}

async function pollNearbyDesktops() {
  if (!env?.lanAvailable || document.hidden || activeCode) return;
  try {
    const res = await fetch('/api/lan/peers', { cache: 'no-store' });
    if (!res.ok) return;
    const peers = await res.json();
    if (!Array.isArray(peers) || peers.length === 0) { els.nearbyDesktopSection.classList.add('hidden'); return; }
    els.nearbyDesktopSection.classList.remove('hidden');
    els.nearbyDesktopList.replaceChildren();
    for (const p of peers) {
      const row = document.createElement('div');
      row.className = 'nearby-row';
      const info = document.createElement('div');
      info.className = 'nearby-row__info';
      const ic = makeIcon('computer');
      const txt = document.createElement('div');
      const nm = document.createElement('div');
      nm.className = 'nearby-row__name';
      nm.textContent = p.name;
      const meta = document.createElement('div');
      meta.className = 'nearby-row__meta';
      meta.textContent = `${p.os} · ${p.ip}:${p.port}`;
      txt.append(nm, meta);
      info.append(ic, txt);
      const link = document.createElement('a');
      link.className = 'md-btn md-btn--tonal';
      link.textContent = 'Open';
      link.href = `${p.encrypted ? 'https' : 'http'}://${p.ip}:${p.port}`;
      row.append(info, link);
      els.nearbyDesktopList.appendChild(row);
    }
  } catch {}
}

function appendKvRow(dl, label, value) {
  const dt = document.createElement('dt'); dt.textContent = label;
  const dd = document.createElement('dd'); dd.textContent = value;
  dl.append(dt, dd);
}

async function init() {
  ensureDynamicUiNodes();
  applyAppearance();
  setView('share');
  updateTransferCountBadge();

  els.navButtons.forEach((btn) => btn.addEventListener('click', () => setView(btn.dataset.nav)));
  els.trustBtn.addEventListener('click', async () => {
    await refreshTrustedDialog();
    setDialog(els.trustBackdrop, els.trustDialog, true, els.trustBtn);
  });
  els.trustCloseBtn.addEventListener('click', () => setDialog(els.trustBackdrop, els.trustDialog, false));
  els.trustBackdrop.addEventListener('click', (e) => { if (e.target === els.trustBackdrop) setDialog(els.trustBackdrop, els.trustDialog, false); });
  els.toggleCreatePassBtn.addEventListener('click', () => {
    const isNowHidden = els.createPassField.classList.toggle('hidden');
    els.toggleCreatePassBtn.setAttribute('aria-expanded', String(!isNowHidden));
    if (!isNowHidden) els.createPassInput.focus();
  });
  els.toggleJoinPassBtn?.addEventListener('click', () => {
    const isNowHidden = els.joinPassField.classList.toggle('hidden');
    els.toggleJoinPassBtn.setAttribute('aria-expanded', String(!isNowHidden));
    if (!isNowHidden) els.joinPassInput.focus();
  });
  els.createPassInput.addEventListener('keydown', (e) => {
    if (e.key === 'Enter' && session && !activeCode) {
      e.preventDefault();
      startHostRoom(generateSixDigitCode(), els.createPassInput.value.trim());
    }
  });
  els.themeBtn.addEventListener('click', () => setDialog(els.themeBackdrop, els.themeDialog, true, els.themeBtn));
  els.themeCloseBtn.addEventListener('click', () => setDialog(els.themeBackdrop, els.themeDialog, false));
  els.themeBackdrop.addEventListener('click', (e) => { if (e.target === els.themeBackdrop) setDialog(els.themeBackdrop, els.themeDialog, false); });
  els.infoBtn.addEventListener('click', () => {
    if (!els.devAvatarImg.src && els.devAvatarImg.dataset.src) {
      els.devAvatarImg.src = els.devAvatarImg.dataset.src;
    }
    setDialog(els.infoBackdrop, els.infoDialog, true, els.infoBtn);
  });
  els.infoCloseBtn.addEventListener('click', () => setDialog(els.infoBackdrop, els.infoDialog, false));
  els.infoBackdrop.addEventListener('click', (e) => { if (e.target === els.infoBackdrop) setDialog(els.infoBackdrop, els.infoDialog, false); });
  document.querySelectorAll('[data-theme-opt]').forEach((b) => b.addEventListener('click', () => { localStorage.setItem('dd-theme', b.dataset.themeOpt); applyAppearance(); }));
  document.querySelectorAll('[data-scheme-opt]').forEach((b) => b.addEventListener('click', () => { localStorage.setItem('dd-scheme', b.dataset.schemeOpt); applyAppearance(); }));

  env = await detectEnvironment();
  const isLanMode = env.transportMode === 'lan-desktop';

  if (!isLanMode && !env.supportsWebCrypto) {
    els.securityStrip.classList.remove('hidden');
    els.securityStrip.classList.add('security-strip--warn');
    setIcon(els.securityStripIcon, 'gpp_bad');
    els.securityStripTitle.textContent = 'HTTPS Required for Browser Mode';
    els.createRoomBtn.disabled = true;
    els.joinBtn.disabled = true;
    return;
  }

  identity = await getDeviceIdentity(!isLanMode);

  setIcon(els.selfDeviceIcon, env.deviceType === 'mobile' ? 'smartphone' : 'computer');
  els.selfAliasDisplay.textContent = env.deviceName;

  session = new PeerSession(env, identity, {
    onRoomReady: () => engine.attachRoom(),
    onQrRotate: () => { lastQrRotateAt = Date.now(); renderRoomQr(); updatePairingCountdownUI(); },
    onPairingUpdate: () => updatePairingCountdownUI(),
    onPeerJoin: (peerId, pc) => { engine.registerPeer(peerId, pc); updatePeerUI(); },
    onPeerLeave: (peerId, reason) => { engine.unregisterPeer(peerId); updatePeerUI(); showSnackbar(reason || 'Peer disconnected'); },
    onPeersChange: () => updatePeerUI(),
    onPauseChange: (isPaused) => {
      updatePeerUI();
      if (isPaused) showSnackbar('Connection paused after 1 min idle');
    },
    onError: (err) => showConnectionError(err),
  });

  engine = new TransferEngine(session, identity, env, {
    onPeerAuthenticated: () => {
      hideIncomingInvite();
      qrVisible = false;
      els.toggleQrBtn.setAttribute('aria-pressed', 'false');
      updatePeerUI();
      showSnackbar('Connected');
      if (pendingIdleFiles.length > 0) {
        const queued = pendingIdleFiles.splice(0);
        engine.sendFiles(queued);
      }
    },
    onAuthError: async (err) => {
      if (err?.code === 'self-join-forbidden') {
        await leaveRoom(false);
        setView('join');
        showJoinError("You can't join your own room on this device.");
        return;
      }
      showConnectionError(err);
    },
    onTransferStart: (info) => upsertTransferRow(info),
    onIncomingOffer,
    onSendAccepted,
    onTransferAccepted,
    onTransferProgress,
    onTransferDone,
    onTransferCanceled: (id, reason) => onTransferEnded(id, reason, false),
    onTransferError: (id, reason) => onTransferEnded(id, reason, true),
  });

  try {
    discovery = new WifiDiscovery(env, identity, {
      onDevicesChange: (list) => renderLiveDevices(list),
      onInvite: (inv) => showIncomingInvite(inv),
      onStatusChange: (st) => {
        if (st === 'unavailable') {
          els.liveEmptySpinner?.classList.add('hidden');
          if (els.liveEmptyText) els.liveEmptyText.textContent = 'Auto-discovery unavailable. Use Create Room or a 6-digit code.';
        } else {
          els.liveEmptySpinner?.classList.remove('hidden');
          if (els.liveEmptyText) els.liveEmptyText.textContent = 'Open DirectDrop on another device on the same network.';
        }
      },
    });
    discovery.start().catch(() => {});
    window.addEventListener('beforeunload', () => discovery?.stop());
  } catch {
    els.liveEmptySpinner?.classList.add('hidden');
    if (els.liveEmptyText) els.liveEmptyText.textContent = 'Auto-discovery unavailable. Use Create Room or a 6-digit code.';
  }

  els.editAliasBtn?.addEventListener('click', () => {
    els.aliasInput.value = env.deviceName;
    els.aliasEditForm.classList.remove('hidden');
    els.aliasInput.focus();
    els.aliasInput.select();
  });
  els.cancelAliasBtn?.addEventListener('click', () => {
    els.aliasEditForm.classList.add('hidden');
  });
  els.aliasEditForm?.addEventListener('submit', async (e) => {
    e.preventDefault();
    const updated = setSavedDeviceAlias(els.aliasInput.value);
    if (!updated) return;
    env.deviceName = updated;
    els.selfAliasDisplay.textContent = updated;
    els.aliasEditForm.classList.add('hidden');
    await discovery?.updateName(updated);
    showSnackbar(`Device renamed to "${updated}"`);
  });

  els.acceptInviteBtn?.addEventListener('click', async () => {
    const inv = pendingInvite;
    hideIncomingInvite();
    if (!inv || !inv.roomCode) return;
    await startJoinRoom(inv.roomCode, '', inv.qrNonce || '');
  });
  els.declineInviteBtn?.addEventListener('click', () => {
    hideIncomingInvite();
    showSnackbar('Connection request declined');
  });

  els.safetyTrustBtn?.addEventListener('click', async () => {
    if (!activeVerifiedPeer) return;
    await upsertDeviceTrust({
      deviceId: activeVerifiedPeer.deviceId,
      fingerprint: activeVerifiedPeer.fingerprint,
      name: activeVerifiedPeer.name,
      trusted: true,
      revoked: false,
    });
    activeVerifiedPeer.trusted = true;
    updatePeerUI();
    showSnackbar('Device marked as trusted');
  });
  els.safetyRevokeBtn?.addEventListener('click', async () => {
    if (!activeVerifiedPeer) return;
    await upsertDeviceTrust({
      deviceId: activeVerifiedPeer.deviceId,
      fingerprint: activeVerifiedPeer.fingerprint,
      name: activeVerifiedPeer.name,
      trusted: false,
      revoked: true,
    });
    session.disconnectPeer(activeVerifiedPeer.id, 'Device revoked');
    showSnackbar('Device revoked and disconnected');
  });

  els.securityStrip.classList.add('hidden');
  els.securityStrip.classList.remove('security-strip--warn');

  const modeText = isLanMode
    ? (env.lanEncrypted ? 'Local Server (TLS 1.3)' : 'Local Server (HTTP)')
    : 'Browser Direct (WebRTC)';
  els.drawerEnvTitle.textContent = env.deviceName;
  els.drawerEnvMeta.textContent = env.lanServer ? `LAN ${env.lanServer.lanIp}:${env.lanServer.port}` : `${env.os} · ${modeText}`;

  els.infoEnvKv.replaceChildren();
  appendKvRow(els.infoEnvKv, 'Device Name', env.deviceName);
  appendKvRow(els.infoEnvKv, 'Mode', modeText);
  appendKvRow(els.infoEnvKv, 'Encryption', isLanMode ? (env.lanEncrypted ? 'Local TLS 1.3 HTTPS' : 'Direct Local HTTP (Max Speed)') : 'WebRTC DTLS + X25519 + AES-256-GCM');
  appendKvRow(els.infoEnvKv, 'Device Identity', `${identity.alg} (${identity.fingerprint})`);
  appendKvRow(els.infoEnvKv, 'Live Discovery', isLanMode ? 'Local Server SSE + UDP Multicast (224.0.0.167)' : 'Same-Wi-Fi Lobby (Zero Paid Relays)');
  appendKvRow(els.infoEnvKv, 'Environment', `${env.isDesktop ? 'Desktop' : 'Mobile'} (${env.os} · ${env.browser})`);
  appendKvRow(els.infoEnvKv, 'Direct to Disk', env.supportsFileSystemAccess ? 'Supported (Non-Overwriting)' : 'Auto-Download + Save Button');
  if (env.lanServer) appendKvRow(els.infoEnvKv, 'Local Address', env.lanServer.lanUrl);

  els.devAvatarImg.addEventListener('error', () => {
    els.devAvatarImg.classList.add('hidden');
    els.devAvatarFallback.classList.remove('hidden');
  });

  if (!env.supportsFileSystemAccess) {
    els.menuDiskToggle.disabled = true;
    els.menuDiskMeta.textContent = 'Desktop Chromium';
  }
  if (!env.supportsCameraQr) {
    els.cameraHint.textContent = 'Tip: Point your phone camera directly at the QR code, or tap a nearby device in Share.';
  }

  els.railQuickBtn.addEventListener('click', () => {
    if (!activeCode) startHostRoom(generateSixDigitCode(), els.createPassInput.value.trim());
    else if (session.getVerifiedPeers().length > 0) els.fileInput.click();
    else setView('share');
  });
  els.contextFab.addEventListener('click', () => els.fileInput.click());

  els.createRoomBtn.addEventListener('click', () => startHostRoom(generateSixDigitCode(), els.createPassInput.value.trim()));

  if (typeof navigator.share === 'function' && !env.isDesktop) {
    setIcon(els.copyLinkIcon, 'share');
    els.copyLinkLabel.textContent = 'Share';
  }

  els.copyCodeTapBtn?.addEventListener('click', async () => {
    if (!activeCode) return;
    try { await navigator.clipboard.writeText(activeCode); showSnackbar('Room code copied'); }
    catch { showSnackbar(`Code: ${formatCodeDisplay(activeCode)}`); }
  });

  els.copyLinkBtn.addEventListener('click', async () => {
    if (!activeCode) return;
    const meta = session.getPairingMeta();
    const url = buildShareUrl(activeCode, meta.qrNonce, meta.hasPassphrase);
    if (typeof navigator.share === 'function' && !env.isDesktop) {
      try {
        await navigator.share({ title: 'DirectDrop Room', text: `Connect to my DirectDrop room (${formatCodeDisplay(activeCode)})`, url });
        return;
      } catch (e) {
        if (e?.name === 'AbortError') return;
      }
    }
    try { await navigator.clipboard.writeText(url); showSnackbar('Link copied — send to connect'); }
    catch { showSnackbar('Could not access clipboard'); }
  });
  els.toggleQrBtn.addEventListener('click', () => {
    qrVisible = !qrVisible;
    els.toggleQrBtn.setAttribute('aria-pressed', String(qrVisible));
    updatePairingCountdownUI();
  });
  els.newCodeBtn.addEventListener('click', async () => {
    if (session.getVerifiedPeers().length === 0) {
      const pass = session.passphrase || '';
      await startHostRoom(generateSixDigitCode(), pass);
      showSnackbar('New pairing code generated');
      return;
    }
    await session.refreshPairingWindow();
    lastQrRotateAt = Date.now();
    qrVisible = true;
    els.toggleQrBtn.setAttribute('aria-pressed', 'true');
    renderRoomQr();
    updatePairingCountdownUI();
    showSnackbar('Pairing window refreshed for another device');
  });
  els.leaveRoomBtn.addEventListener('click', () => leaveRoom(true));
  els.resumeConnBtn?.addEventListener('click', async () => {
    if (!session || !session.paused) return;
    if (els.resumeConnBtn) els.resumeConnBtn.disabled = true;
    try {
      lastQrRotateAt = Date.now();
      qrVisible = true;
      els.toggleQrBtn.setAttribute('aria-pressed', 'true');
      const resumed = await session.resumeWaiting();
      if (resumed && session.role === 'host') renderRoomQr();
      updatePeerUI();
      showSnackbar('Connection resumed');
    } catch (err) {
      showConnectionError(err);
    } finally {
      if (els.resumeConnBtn) els.resumeConnBtn.disabled = false;
    }
  });


  els.sendFilesBtn.addEventListener('click', () => els.fileInput.click());
  els.splitMenuToggle.addEventListener('click', (e) => { e.stopPropagation(); toggleSplitMenu(); });
  els.menuSendFolder.addEventListener('click', () => { toggleSplitMenu(false); els.folderInput.click(); });
  els.menuPasteClip.addEventListener('click', async () => {
    toggleSplitMenu(false);
    if (!navigator.clipboard?.read) { showSnackbar('Press Ctrl+V to paste a file'); return; }
    try {
      const items = await navigator.clipboard.read();
      const files = [];
      for (const item of items) {
        for (const type of item.types) {
          if (type.startsWith('image/') || type === 'text/plain') {
            const blob = await item.getType(type);
            files.push(new File([blob], `clipboard-${Date.now()}.${type.split('/')[1] || 'bin'}`, { type }));
            break;
          }
        }
      }
      if (files.length) engine.sendFiles(files); else showSnackbar('No file in clipboard');
    } catch { showSnackbar('Press Ctrl+V to paste a file'); }
  });
  els.menuDiskToggle.addEventListener('click', async () => {
    if (!env.supportsFileSystemAccess) return;
    toggleSplitMenu(false);
    if (engine.saveDirHandle) {
      engine.saveDirHandle = null; els.menuDiskMeta.textContent = 'Off';
      showSnackbar('Verified save buttons restored'); return;
    }
    try {
      const dirHandle = await window.showDirectoryPicker({ mode: 'readwrite' });
      engine.saveDirHandle = dirHandle; els.menuDiskMeta.textContent = dirHandle.name;
      showSnackbar(`Non-overwriting disk saves enabled (${dirHandle.name})`);
    } catch {}
  });

  els.fileInput.addEventListener('change', (e) => { if (e.target.files?.length) engine.sendFiles(e.target.files); e.target.value = ''; });
  els.folderInput.addEventListener('change', (e) => { if (e.target.files?.length) engine.sendFiles(e.target.files); e.target.value = ''; });

  
  els.sharePane.addEventListener('dragover', (e) => {
    if (activeCode) return;
    e.preventDefault();
    els.sharePane.classList.add('is-idle-dragover');
  });
  els.sharePane.addEventListener('dragleave', (e) => {
    if (e.target === els.sharePane) els.sharePane.classList.remove('is-idle-dragover');
  });
  els.sharePane.addEventListener('drop', (e) => {
    els.sharePane.classList.remove('is-idle-dragover');
    if (activeCode) return;
    e.preventDefault();
    const files = [...(e.dataTransfer?.files || [])];
    if (files.length) {
      pendingIdleFiles = files;
      startHostRoom(generateSixDigitCode(), els.createPassInput.value.trim());
      showSnackbar(`Room ready — ${files.length} file${files.length > 1 ? 's' : ''} queued to send on connect`);
    }
  });

  els.dropZone.addEventListener('dragover', (e) => { e.preventDefault(); if (!els.dropZone.classList.contains('is-disabled')) els.dropZone.classList.add('is-dragover'); });
  els.dropZone.addEventListener('dragleave', () => els.dropZone.classList.remove('is-dragover'));
  els.dropZone.addEventListener('drop', (e) => {
    e.preventDefault(); els.dropZone.classList.remove('is-dragover');
    if (!els.dropZone.classList.contains('is-disabled') && e.dataTransfer?.files?.length) engine.sendFiles(e.dataTransfer.files);
  });


  els.joinCodeInput.addEventListener('keydown', (e) => {
    if (e.key === 'Backspace' && els.joinCodeInput.selectionStart === 4 && els.joinCodeInput.selectionEnd === 4 && els.joinCodeInput.value[3] === ' ') {
      e.preventDefault();
      const digits = els.joinCodeInput.value.replace(/\D/g, '');
      const next = digits.slice(0, 2) + digits.slice(3);
      els.joinCodeInput.value = next.length > 3 ? `${next.slice(0, 3)} ${next.slice(3)}` : next;
      els.joinCodeInput.setSelectionRange(2, 2);
    }
  });

  els.joinCodeInput.addEventListener('input', () => {
    hideJoinError();
    const raw = els.joinCodeInput.value.trim();
      const hashIdx = raw.indexOf('#');
    if (hashIdx >= 0) {
      const parsed = parseRoomHash(raw.slice(hashIdx));
      if (parsed) {
        els.joinCodeInput.value = formatCodeDisplay(parsed.code);
        if (parsed.locked && !els.joinPassInput.value.trim()) {
          els.joinCodeInput.dataset.pendingQrNonce = parsed.qrNonce;
          els.joinPassField.classList.remove('hidden');
          els.toggleJoinPassBtn.setAttribute('aria-expanded', 'true');
          els.joinPassInput.focus();
          showJoinError('This room is locked. Enter the passphrase to connect.');
        } else {
          startJoinRoom(parsed.code, els.joinPassInput.value.trim(), parsed.qrNonce);
        }
        return;
      }
    }

    delete els.joinCodeInput.dataset.pendingQrNonce;
    const digits = raw.replace(/\D/g, '').slice(0, 6);
    const formatted = digits.length > 3 ? `${digits.slice(0, 3)} ${digits.slice(3)}` : digits;
    if (els.joinCodeInput.value !== formatted) {
      els.joinCodeInput.value = formatted;
    }

    const passOpen = !els.joinPassField.classList.contains('hidden');
    if (digits.length === 6) {
      if (passOpen && !els.joinPassInput.value.trim()) {
        els.joinPassInput.focus();
      } else {
        startJoinRoom(digits, els.joinPassInput.value.trim(), '');
      }
    }
  });
  els.joinForm.addEventListener('submit', (e) => {
    e.preventDefault();
    const code = els.joinCodeInput.value.replace(/\D/g, '');
    if (code.length !== 6) { showJoinError('Enter a valid 6-digit room code.'); els.joinCodeInput.focus(); return; }
    const qrNonce = els.joinCodeInput.dataset.pendingQrNonce || '';
    delete els.joinCodeInput.dataset.pendingQrNonce;
    startJoinRoom(code, els.joinPassInput.value.trim(), qrNonce);
  });
  els.scanQrBtn.addEventListener('click', toggleQrScanner);

  els.clearDoneBtn.addEventListener('click', () => {
    for (const [id, item] of transfers.entries()) {
      if (item.status !== 'active' && item.status !== 'pending') {
        engine.revokeTransferUrl(id);
        item.row.remove();
        transfers.delete(id);
      }
    }
    updateTransferCountBadge();
  });





  document.addEventListener('click', () => toggleSplitMenu(false));
  document.addEventListener('keydown', (e) => {
    if (e.key === 'Tab' && openDialogEl) {
      const focusables = getFocusable(openDialogEl);
      if (focusables.length) {
        const first = focusables[0], last = focusables[focusables.length - 1];
        if (e.shiftKey && document.activeElement === first) { e.preventDefault(); last.focus(); }
        else if (!e.shiftKey && document.activeElement === last) { e.preventDefault(); first.focus(); }
      }
      return;
    }
    if (e.key === 'Escape') {
      toggleSplitMenu(false);
      if (!els.trustBackdrop.classList.contains('hidden')) setDialog(els.trustBackdrop, els.trustDialog, false);
      if (!els.themeBackdrop.classList.contains('hidden')) setDialog(els.themeBackdrop, els.themeDialog, false);
      if (!els.infoBackdrop.classList.contains('hidden')) setDialog(els.infoBackdrop, els.infoDialog, false);
      if (!els.mediaBackdrop.classList.contains('hidden')) driveCtrl?.closeMediaDialog();
      if (!els.folderQrBackdrop.classList.contains('hidden')) driveCtrl?.closeFolderQrDialog();
    }
    if (driveCtrl && driveCtrl.handleMediaKey(e.key)) { e.preventDefault(); return; }
    if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'o' && activeCode && session.getVerifiedPeers().length > 0) {
      e.preventDefault(); els.fileInput.click();
    }
  });
  document.addEventListener('paste', (e) => {
    if (!activeCode || session.getVerifiedPeers().length === 0 || e.target?.tagName === 'INPUT') return;
    const files = [...(e.clipboardData?.files || [])];
    if (files.length) { e.preventDefault(); engine.sendFiles(files); showSnackbar(`Offering ${files.length} pasted file${files.length > 1 ? 's' : ''}`); }
  });

  async function handleIncomingHash(hashStr) {
    const parsed = parseRoomHash(hashStr);
    if (!parsed) return;
    const tabHost = getTabHostState();
    if (tabHost && tabHost.roomCode === parsed.code && tabHost.hostDeviceId === identity.deviceId) {
      await startHostRoom(parsed.code, '', tabHost);
      showSnackbar('Host session restored');
      return;
    }
    if (await session.isLocalDeviceHosting(parsed.code)) {
      setView('join');
      showJoinError("You can't join your own room on this device.");
      return;
    }
    if (parsed.locked) {
      setView('join');
      els.joinCodeInput.value = formatCodeDisplay(parsed.code);
      els.joinCodeInput.dataset.pendingQrNonce = parsed.qrNonce;
      els.joinPassField.classList.remove('hidden');
      els.toggleJoinPassBtn.setAttribute('aria-expanded', 'true');
      els.joinPassInput.focus();
      showJoinError('This room requires a passphrase. Enter it below to connect.');
      return;
    }
    await startJoinRoom(parsed.code, '', parsed.qrNonce);
  }

  window.addEventListener('hashchange', () => {
    if (driveCtrl && driveCtrl.handleDeepLink(location.hash)) return;
    const parsed = parseRoomHash(location.hash);
    if (parsed && parsed.code !== activeCode) handleIncomingHash(location.hash);
  });


  setView('share');
  updatePeerUI();
  updateTransferCountBadge();

  if (env.lanAvailable) {
    els.navDriveBtn.classList.remove('hidden');
    driveCtrl = initDriveModule({
      env,
      els,
      makeIcon,
      setDialog,
      showSnackbar,
      formatBytes,
      loadQrMod,
      onNavigateDrive: () => setView('drive'),
    });
    driveCtrl.refresh();
    pollOpenLanRooms();
    pollNearbyDesktops();
    setInterval(pollOpenLanRooms, 2000);
    setInterval(pollNearbyDesktops, 4000);
    document.addEventListener('visibilitychange', () => { if (!document.hidden && !activeCode) { pollOpenLanRooms(); pollNearbyDesktops(); } });
  }

  if (driveCtrl && driveCtrl.handleDeepLink(location.hash)) {
    return;
  }
  if (location.hash) {
    await handleIncomingHash(location.hash);
  } else {
    const tabHost = getTabHostState();
    if (tabHost && tabHost.hostDeviceId === identity.deviceId) {
      await startHostRoom(tabHost.roomCode, '', tabHost);
      showSnackbar('Host session restored');
    }
  }
}
init().catch((err) => {
  try {
    els.securityStrip.classList.remove('hidden');
    els.securityStrip.classList.add('security-strip--warn');
    setIcon(els.securityStripIcon, 'error');
    els.securityStripTitle.textContent = err?.message || 'App failed to start';
  } catch {}
});
