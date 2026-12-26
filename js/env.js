/** DirectDrop v3 — Environment & Desktop Auto-Detection */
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

export async function detectEnvironment() {
  const os = detectOS();
  const browser = detectBrowser();
  const ua = navigator.userAgent || '';
  const isInAppBrowser = /Instagram|FBAN|FBAV|FB_IAB|Messenger|Line\/|MicroMessenger|Snapchat|ByteLocale|TikTok/i.test(ua);
  const isDesktop = isDesktopFormFactor();
  const supportsFileSystemAccess = Boolean(
    isDesktop && window.isSecureContext && typeof window.showDirectoryPicker === 'function'
  );
  const supportsCameraQr = Boolean(window.isSecureContext && navigator.mediaDevices?.getUserMedia);
  const supportsWebCrypto = Boolean(window.crypto && window.crypto.subtle);

  let lanServer = null;
  if ((location.protocol === 'http:' || location.protocol === 'https:') && isLocalHostOrigin()) {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), 200);
    try {
      const res = await fetch('/api/lan-info', { cache: 'no-store', signal: controller.signal });
      if (res.ok) {
        const data = await res.json();
        if (data && data.mode === 'lan-desktop') lanServer = data;
      }
    } catch {}
    finally { clearTimeout(timer); }
  }

  return {
    os,
    browser,
    isDesktop,
    isInAppBrowser,
    windowClass: getWindowSizeClass(),
    supportsFileSystemAccess,
    supportsCameraQr,
    supportsWebCrypto,
    isSecureContext: window.isSecureContext,
    transportMode: lanServer ? 'lan-desktop' : 'webrtc-global',
    lanEncrypted: Boolean(lanServer?.encrypted),
    lanServer,
    deviceName: (lanServer?.deviceName && (location.hostname === 'localhost' || location.hostname === '127.0.0.1' || location.hostname === '[::1]')) ? lanServer.deviceName : `${os} ${browser}`,
  };
}
