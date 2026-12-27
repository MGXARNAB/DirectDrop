const ALIAS_KEY = 'dd-device-alias';
const ADJECTIVES = [
  'Swift', 'Bright', 'Calm', 'Clever', 'Crisp', 'Gentle', 'Golden', 'Keen',
  'Lively', 'Misty', 'Nimble', 'Quiet', 'Silver', 'Solar', 'Steady', 'Sunny',
];
const NOUNS = [
  'Falcon', 'Mango', 'Tiger', 'Cedar', 'Comet', 'Coral', 'Finch', 'Harbor',
  'Lotus', 'Maple', 'Otter', 'Panda', 'Pebble', 'River', 'Robin', 'Spark',
];

export function detectOS() {
  const ua = navigator.userAgent || '';
  const platform = navigator.userAgentData?.platform || navigator.platform || '';
  if (/Android/i.test(ua)) return 'Android';
  if (/iPhone|iPad|iPod/i.test(ua)) return 'iOS';
  if (/Win/i.test(platform) || /Windows/i.test(ua)) return 'Windows';
  if (/Linux|X11/i.test(platform) || /Linux/i.test(ua)) return 'Linux';
  if (/Mac/i.test(platform) || /Mac OS/i.test(ua)) return 'macOS';
  return 'Unknown OS';
}

export function detectBrowser() {
  const ua = navigator.userAgent || '';
  if (/Firefox\//i.test(ua)) return 'Firefox';
  if (/Edg\//i.test(ua)) return 'Edge';
  if (/Chrome|Chromium/i.test(ua)) return 'Chromium';
  if (/Safari\//i.test(ua)) return 'Safari';
  return 'Browser';
}

export function getWindowSizeClass() {
  const w = window.innerWidth;
  if (w >= 840) return 'expanded';
  if (w >= 600) return 'medium';
  return 'compact';
}

export function isDesktopFormFactor() {
  const os = detectOS();
  if (os === 'Android' || os === 'iOS') return false;
  return os === 'Linux' || os === 'Windows' || os === 'macOS';
}

function isLocalHostOrigin() {
  const host = location.hostname || '';
  return (
    host === 'localhost' ||
    host === '127.0.0.1' ||
    host === '[::1]' ||
    host.endsWith('.local') ||
    /^192\.168\.\d+\.\d+$/.test(host) ||
    /^10\.\d+\.\d+\.\d+$/.test(host) ||
    /^172\.(1[6-9]|2\d|3[0-1])\.\d+\.\d+$/.test(host)
  );
}

function generateDefaultAlias() {
  const buf = new Uint32Array(2);
  try { crypto.getRandomValues(buf); } catch {
    buf[0] = Math.floor(Math.random() * 100000);
    buf[1] = Math.floor(Math.random() * 100000);
  }
  return `${ADJECTIVES[buf[0] % ADJECTIVES.length]} ${NOUNS[buf[1] % NOUNS.length]}`;
}

export function getSavedDeviceAlias(fallbackName = '') {
  try {
    const saved = (localStorage.getItem(ALIAS_KEY) || '').replace(/[\x00-\x1f\x7f]/g, '').trim().slice(0, 36);
    if (saved) return saved;
  } catch {}
  const initial = (fallbackName || generateDefaultAlias()).replace(/[\x00-\x1f\x7f]/g, '').trim().slice(0, 36);
  try { localStorage.setItem(ALIAS_KEY, initial); } catch {}
  return initial;
}

export function setSavedDeviceAlias(rawName) {
  const cleaned = String(rawName || '').replace(/[\x00-\x1f\x7f]/g, '').trim().slice(0, 36);
  if (!cleaned) return '';
  try { localStorage.setItem(ALIAS_KEY, cleaned); } catch {}
  return cleaned;
}

export async function detectEnvironment() {
  const os = detectOS();
  const browser = detectBrowser();
  const ua = navigator.userAgent || '';
  const isInAppBrowser = /Instagram|FBAN|FBAV|FB_IAB|Messenger|Line\/|MicroMessenger|Snapchat|ByteLocale|TikTok/i.test(ua);
  const isDesktop = isDesktopFormFactor();
  const supportsFileSystemAccess = Boolean(
    isDesktop && window.isSecureContext && typeof window.showDirectoryPicker === 'function'
  );
  const supportsCameraQr = Boolean(
    window.isSecureContext && navigator.mediaDevices?.getUserMedia && typeof window.BarcodeDetector === 'function'
  );
  const supportsWebCrypto = Boolean(window.crypto && window.crypto.subtle);

  let lanServer = null;
  if ((location.protocol === 'http:' || location.protocol === 'https:') && isLocalHostOrigin()) {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), 450);
    try {
      const res = await fetch('/api/lan-info', { cache: 'no-store', signal: controller.signal });
      if (res.ok) {
        const data = await res.json();
        if (data && data.mode === 'lan-desktop') lanServer = data;
      }
    } catch {}
    finally { clearTimeout(timer); }
  }

  const isLoopback = location.hostname === 'localhost' || location.hostname === '127.0.0.1' || location.hostname === '[::1]';
  const defaultAlias = (lanServer?.deviceName && isLoopback) ? lanServer.deviceName : generateDefaultAlias();
  const deviceName = getSavedDeviceAlias(defaultAlias);

  return {
    os,
    browser,
    isDesktop,
    deviceType: isDesktop ? 'desktop' : 'mobile',
    isInAppBrowser,
    windowClass: getWindowSizeClass(),
    supportsFileSystemAccess,
    supportsCameraQr,
    supportsWebCrypto,
    isSecureContext: window.isSecureContext,
    transportMode: lanServer ? 'lan-desktop' : 'wifi-p2p',
    lanAvailable: Boolean(lanServer),
    lanEncrypted: Boolean(lanServer?.encrypted),
    lanServer,
    deviceName,
  };
}
