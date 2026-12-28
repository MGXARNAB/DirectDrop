(() => {
  "use strict";

  const $ = (id) => document.getElementById(id);
  const AVATAR_URL = "avatar.png";

  const ICONS = {
    logo: '<path d="M12 3L5 10h4.5v6h5v-6H19L12 3zm-6 16v2h12v-2H6z"/>',
    wifi_tethering: '<path d="M12 11c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2zm6 2c0-3.31-2.69-6-6-6s-6 2.69-6 6c0 2.22 1.21 4.15 3 5.19l1-1.74c-1.19-.7-2-1.97-2-3.45 0-2.21 1.79-4 4-4s4 1.79 4 4c0 1.48-.81 2.75-2 3.45l1 1.74c1.79-1.04 3-2.97 3-5.19zM12 3C6.48 3 2 7.48 2 13c0 3.7 2.01 6.92 4.99 8.65l1-1.73C5.61 18.53 4 15.96 4 13c0-4.42 3.58-8 8-8s8 3.58 8 8c0 2.96-1.61 5.53-4 6.92l1 1.73c2.99-1.73 5-4.95 5-8.65 0-5.52-4.48-10-10-10z"/>',
    folder: '<path d="M10 4H4c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V8c0-1.1-.9-2-2-2h-8l-2-2z"/>',
    swap_vert: '<path d="M16 17.01V10h-2v7.01h-3L15 21l4-3.99h-3zM9 3L5 6.99h3V14h2V6.99h3L9 3z"/>',
    settings: '<path d="M19.14 12.94c.04-.31.06-.63.06-.94s-.02-.63-.06-.94l2.03-1.58a.5.5 0 00.12-.64l-1.92-3.32a.5.5 0 00-.61-.22l-2.39.96a7.2 7.2 0 00-1.62-.94l-.36-2.54a.49.49 0 00-.49-.42h-3.84a.49.49 0 00-.49.42l-.36 2.54c-.59.24-1.13.56-1.62.94l-2.39-.96a.5.5 0 00-.61.22L2.71 8.84a.5.5 0 00.12.64l2.03 1.58c-.04.31-.06.63-.06.94s.02.63.06.94l-2.03 1.58a.5.5 0 00-.12.64l1.92 3.32a.5.5 0 00.61.22l2.39-.96c.49.38 1.03.7 1.62.94l.36 2.54c.05.24.25.42.49.42h3.84c.24 0 .44-.18.49-.42l.36-2.54c.59-.24 1.13-.56 1.62-.94l2.39.96a.5.5 0 00.61-.22l1.92-3.32a.5.5 0 00-.12-.64l-2.03-1.58zM12 15.6A3.6 3.6 0 1115.6 12 3.6 3.6 0 0112 15.6z"/>',
    info: '<path d="M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm1 15h-2v-6h2v6zm0-8h-2V7h2v2z"/>',
    qr: '<path d="M3 11h8V3H3v8zm2-6h4v4H5V5zm8-2v8h8V3h-8zm6 6h-4V5h4v4zM3 21h8v-8H3v8zm2-6h4v4H5v-4zm13-2h-2v2h2v-2zm2 2h-2v2h2v-2zm-2 2h-2v2h2v-2zm2 2h-2v2h2v-2zm-4-4h-2v2h2v-2zm0 4h-2v2h2v-2zm2-2h-2v2h2v-2z"/>',
    fullscreen: '<path d="M7 14H5v5h5v-2H7v-3zm-2-4h2V7h3V5H5v5zm12 7h-3v2h5v-5h-2v3zM14 5v2h3v3h2V5h-5z"/>',
    fullscreen_exit: '<path d="M5 16h3v3h2v-5H5v2zm3-8H5v2h5V5H8v3zm6 11h2v-3h3v-2h-5v5zm2-11V5h-2v5h5V8h-3z"/>',
    dark_mode: '<path d="M12 3a9 9 0 109 9c0-.46-.04-.92-.1-1.36a5.39 5.39 0 01-4.4 2.26 5.403 5.403 0 01-3.14-9.8c-.44-.06-.9-.1-1.36-.1z"/>',
    light_mode: '<path d="M12 7a5 5 0 100 10 5 5 0 000-10zm0-5a1 1 0 011 1v2a1 1 0 01-2 0V3a1 1 0 011-1zm0 16a1 1 0 011 1v2a1 1 0 01-2 0v-2a1 1 0 011-1zm9-7a1 1 0 010 2h-2a1 1 0 010-2h2zM5 11a1 1 0 010 2H3a1 1 0 010-2h2zm13.36-5.36a1 1 0 010 1.41l-1.41 1.41a1 1 0 11-1.41-1.41l1.41-1.41a1 1 0 011.41 0zM7.05 16.95a1 1 0 010 1.41l-1.41 1.41a1 1 0 11-1.41-1.41l1.41-1.41a1 1 0 011.41 0zm11.31 2.82a1 1 0 01-1.41 0l-1.41-1.41a1 1 0 111.41-1.41l1.41 1.41a1 1 0 010 1.41zM7.05 7.05a1 1 0 01-1.41 0L4.23 5.64a1 1 0 111.41-1.41l1.41 1.41a1 1 0 010 1.41z"/>',
    copy: '<path d="M16 1H4c-1.1 0-2 .9-2 2v14h2V3h12V1zm3 4H8c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h11c1.1 0 2-.9 2-2V7c0-1.1-.9-2-2-2zm0 16H8V7h11v14z"/>',
    radar: '<path d="M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm0 18c-4.41 0-8-3.59-8-8s3.59-8 8-8 8 3.59 8 8-3.59 8-8 8zm0-14c-3.31 0-6 2.69-6 6s2.69 6 6 6 6-2.69 6-6-2.69-6-6-6zm0 10c-2.21 0-4-1.79-4-4s1.79-4 4-4 4 1.79 4 4-1.79 4-4 4zm0-6a2 2 0 100 4 2 2 0 000-4z"/>',
    send: '<path d="M2.01 21L23 12 2.01 3 2 10l15 2-15 2z"/>',
    chat: '<path d="M20 2H4c-1.1 0-2 .9-2 2v18l4-4h14c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2zm-2 10H6v-2h12v2zm0-3H6V7h12v2z"/>',
    phone: '<path d="M17 1.01L7 1c-1.1 0-2 .9-2 2v18c0 1.1.9 2 2 2h10c1.1 0 2-.9 2-2V3c0-1.1-.9-1.99-2-1.99zM17 19H7V5h10v14z"/>',
    laptop: '<path d="M20 18c1.1 0 2-.9 2-2V6c0-1.1-.9-2-2-2H4c-1.1 0-2 .9-2 2v10c0 1.1.9 2 2 2H0v2h24v-2h-4zM4 6h16v10H4V6z"/>',
    star: '<path d="M12 17.27L18.18 21l-1.64-7.03L22 9.24l-7.19-.61L12 2 9.19 8.63 2 9.24l5.46 4.73L5.82 21z"/>',
    star_outline: '<path d="M22 9.24l-7.19-.62L12 2 9.19 8.63 2 9.24l5.46 4.73L5.82 21 12 17.27 18.18 21l-1.63-7.03L22 9.24zM12 15.4l-3.76 2.27 1-4.28-3.32-2.88 4.38-.38L12 6.1l1.71 4.04 4.38.38-3.32 2.88 1 4.28L12 15.4z"/>',
    upload: '<path d="M9 16h6v-6h4l-7-7-7 7h4v6zm-4 2h14v2H5v-2z"/>',
    download: '<path d="M19 9h-4V3H9v6H5l7 7 7-7zM5 18v2h14v-2H5z"/>',
    zip: '<path d="M20 6h-8l-2-2H4c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V8c0-1.1-.9-2-2-2zm-6 10h-2v-2h2v2zm0-4h-2v-2h2v2zm0-4h-2V6h2v2z"/>',
    video: '<path d="M18 4l2 4h-3l-2-4h-2l2 4h-3l-2-4H8l2 4H7L5 4H4c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V4h-4z"/>',
    audio: '<path d="M12 3v10.55c-.59-.34-1.27-.55-2-.55-2.21 0-4 1.79-4 4s1.79 4 4 4 4-1.79 4-4V7h4V3h-6z"/>',
    image: '<path d="M21 19V5c0-1.1-.9-2-2-2H5c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2zM8.5 13.5l2.5 3.01L14.5 12l4.5 6H5l3.5-4.5z"/>',
    file: '<path d="M14 2H6c-1.1 0-2 .9-2 2v16c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V8l-6-6zm2 16H8v-2h8v2zm0-4H8v-2h8v2zm-3-5V3.5L18.5 9H13z"/>',
    play: '<path d="M8 5v14l11-7z"/>',
    trash: '<path d="M6 19c0 1.1.9 2 2 2h8c1.1 0 2-.9 2-2V7H6v12zM19 4h-3.5l-1-1h-5l-1 1H5v2h14V4z"/>',
    refresh: '<path d="M17.65 6.35A7.958 7.958 0 0012 4c-4.42 0-7.99 3.58-7.99 8s3.57 8 7.99 8c3.73 0 6.84-2.55 7.73-6h-2.08A5.99 5.99 0 0112 18c-3.31 0-6-2.69-6-6s2.69-6 6-6c1.66 0 3.14.69 4.22 1.78L13 11h7V4l-2.35 2.35z"/>',
    search: '<path d="M15.5 14h-.79l-.28-.27A6.471 6.471 0 0016 9.5 6.5 6.5 0 109.5 16c1.61 0 3.09-.59 4.23-1.57l.27.28v.79l5 4.99L20.49 19l-4.99-5zm-6 0C7.01 14 5 11.99 5 9.5S7.01 5 9.5 5 14 7.01 14 9.5 11.99 14 9.5 14z"/>',
    close: '<path d="M19 6.41L17.59 5 12 10.59 6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 12 13.41 17.59 19 19 17.59 13.41 12z"/>',
    add: '<path d="M19 13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z"/>',
    edit: '<path d="M3 17.25V21h3.75L17.81 9.94l-3.75-3.75L3 17.25zM20.71 7.04a1 1 0 000-1.41l-2.34-2.34a1 1 0 00-1.41 0l-1.83 1.83 3.75 3.75 1.83-1.83z"/>',
    arrow_up: '<path d="M4 12l1.41 1.41L11 7.83V20h2V7.83l5.58 5.59L20 12l-8-8-8 8z"/>',
    arrow_down: '<path d="M20 12l-1.41-1.41L13 16.17V4h-2v12.17l-5.58-5.59L4 12l8 8 8-8z"/>',
    open_new: '<path d="M19 19H5V5h7V3H5a2 2 0 00-2 2v14a2 2 0 002 2h14c1.1 0 2-.9 2-2v-7h-2v7zM14 3v2h3.59l-9.83 9.83 1.41 1.41L19 6.41V10h2V3h-7z"/>',
    link: '<path d="M3.9 12c0-1.71 1.39-3.1 3.1-3.1h4V7H7c-2.76 0-5 2.24-5 5s2.24 5 5 5h4v-1.9H7c-1.71 0-3.1-1.39-3.1-3.1zM8 13h8v-2H8v2zm9-6h-4v1.9h4c1.71 0 3.1 1.39 3.1 3.1s-1.39 3.1-3.1 3.1h-4V17h4c2.76 0 5-2.24 5-5s-2.24-5-5-5z"/>',
  };

  const ic = (name, cls = "") =>
    `<svg class="ic ${cls}" viewBox="0 0 24 24" aria-hidden="true">${ICONS[name] || ICONS.file}</svg>`;

  const esc = (s) =>
    String(s ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));

  function fmtBytes(n) {
    if (!n || n <= 0) return "0 B";
    const u = ["B", "KB", "MB", "GB", "TB"];
    let i = 0;
    let v = Number(n);
    while (v >= 1024 && i < u.length - 1) { v /= 1024; i++; }
    return (v >= 100 || i === 0 ? v.toFixed(0) : v.toFixed(1)) + " " + u[i];
  }

  function fmtSpeed(bytesPerSec) {
    if (!bytesPerSec || bytesPerSec <= 0) return "";
    let bits = Number(bytesPerSec) * 8;
    if (bits < 1000) return bits.toFixed(0) + " b/s";
    const u = ["Kb/s", "Mb/s", "Gb/s", "Tb/s"];
    let i = -1;
    while (bits >= 1000 && i < u.length - 1) { bits /= 1000; i++; }
    return (bits >= 100 ? bits.toFixed(0) : bits.toFixed(1)) + " " + u[i];
  }

  function parsePeerBaseUrl(raw) {
    let s = (raw || "").trim();
    if (!s) return "";
    if (!/^https?:\/\//i.test(s)) s = "http://" + s;
    try {
      const u = new URL(s);
      return `${u.protocol}//${u.hostname}:${u.port || "8765"}`;
    } catch {
      return s.replace(/\/+$/, "");
    }
  }

  function toast(msg) {
    const el = $("snackbar");
    el.textContent = msg;
    el.classList.add("show");
    clearTimeout(toast._tm);
    toast._tm = setTimeout(() => el.classList.remove("show"), 2600);
  }

  function detectClientPlatform() {
    const ua = navigator.userAgent || "";
    const uad = navigator.userAgentData;
    const isTouchIpad = /Macintosh/i.test(ua) && navigator.maxTouchPoints > 1;
    const coarseOnly = matchMedia("(pointer: coarse) and (hover: none)").matches && Math.min(screen.width, screen.height) <= 900;

    if (isTouchIpad) return { os: "iPadOS", isDesktop: false, label: "iPadOS" };
    if (/Android/i.test(ua)) return { os: "Android", isDesktop: false, label: "Android" };
    if (/iPhone|iPad|iPod/i.test(ua)) {
      const os = /iPad/i.test(ua) ? "iPadOS" : "iOS";
      return { os, isDesktop: false, label: os };
    }
    if ((uad && uad.mobile) || /Mobile|IEMobile|Opera Mini|BlackBerry/i.test(ua) || coarseOnly) {
      return { os: (uad && uad.platform) || "Mobile", isDesktop: false, label: "Mobile" };
    }

    let os = "Desktop";
    if (uad && uad.platform) os = uad.platform;
    else if (/Windows/i.test(ua)) os = "Windows";
    else if (/Mac OS X|Macintosh/i.test(ua)) os = "macOS";
    else if (/CrOS/i.test(ua)) os = "ChromeOS";
    else if (/Linux/i.test(ua)) os = "Linux";
    return { os, isDesktop: true, label: `${os} Desktop` };
  }

  const CLIENT = detectClientPlatform();

  const state = {
    apiBase: "",
    connected: false,
    isHost: false,
    info: null,
    scanning: false,
    devices: [],
    roots: [],
    transfers: [],
    pendingOffers: [],
    clients: [],
    settings: null,
    currentPath: "",
    searchQuery: "",
    typeFilter: "all",
    fileEntries: [],
    activeTab: "share",
    shownOfferIds: new Set(),
    shownPinIds: new Set(),
    pendingSendPeer: null,
    animationsEnabled: true,
    dialogToken: 0,
    detecting: false,
    polling: false,
    pollFailures: 0,
    // Render signatures prevent redundant innerHTML rebuilds on unchanged polls.
    sig: { devices: "", roots: "", transfers: "", clients: "" },
  };

  // Theme setup runs before the mobile gate so the gate inherits light/dark mode.
  const darkMedia = matchMedia("(prefers-color-scheme: dark)");
  let themePref = localStorage.getItem("dd_theme_pref") || "system";

  function applyTheme(pref) {
    themePref = pref;
    localStorage.setItem("dd_theme_pref", pref);
    const resolved = pref === "system" ? (darkMedia.matches ? "dark" : "light") : pref;
    document.documentElement.setAttribute("data-theme", resolved);
    $("metaThemeColor").setAttribute("content", resolved === "dark" ? "#101318" : "#F6F8FC");
    const iconHtml = ic(resolved === "dark" ? "light_mode" : "dark_mode");
    $("btnTopTheme").innerHTML = iconHtml;
    $("railThemeBtn").innerHTML = iconHtml;
    $("themeSegmented").querySelectorAll(".seg-btn").forEach((b) => {
      b.classList.toggle("active", b.dataset.themeOpt === pref);
    });
  }

  applyTheme(themePref);

  if (!CLIENT.isDesktop) {
    document.body.classList.add("blocked-mobile");
    $("desktopOnlyIcon").innerHTML = ic("laptop", "lg");
    $("desktopOnlyMsg").textContent =
      `Detected ${CLIENT.os}. DirectDrop PC is only for Windows, Linux, and macOS desktops. Install the native Android app on mobile devices.`;
    $("desktopOnlyScreen").classList.add("show");
    return;
  }

  darkMedia.addEventListener("change", () => {
    if (themePref === "system") applyTheme("system");
  });

  // Populate static button & nav icons.
  $("railLogo").innerHTML = ic("logo", "lg");
  document.querySelectorAll("[data-ic]").forEach((el) => {
    const badge = el.querySelector(".nav-badge");
    el.innerHTML = ic(el.dataset.ic) + (badge ? badge.outerHTML : "");
  });
  $("btnTopQr").innerHTML = ic("qr");
  $("btnTopInfo").innerHTML = ic("info");
  $("railInfoBtn").innerHTML = ic("info");
  $("btnHeroQr").innerHTML = ic("qr", "sm");
  $("btnCopyUrl").innerHTML = ic("copy", "sm");
  $("btnHeroRename").innerHTML = ic("edit", "sm");
  $("btnHeroScan").innerHTML = `${ic("radar", "sm")}<span>Scan Subnet</span>`;
  $("btnHeroManual").innerHTML = `${ic("link", "sm")}<span>Manual IP</span>`;
  $("btnHeroSendText").innerHTML = `${ic("chat", "sm")}<span>Send Text</span>`;
  $("btnRefreshDevices").innerHTML = `${ic("refresh", "sm")}<span>Refresh</span>`;
  $("dropIcon").innerHTML = ic("upload", "lg");
  $("btnSavePaste").innerHTML = `${ic("send", "sm")}<span>Save</span>`;
  $("btnAddFolder").innerHTML = `${ic("add", "sm")}<span>Add Folder</span>`;
  $("btnOpenDownloads").innerHTML = `${ic("folder", "sm")}<span>Downloads</span>`;
  $("btnZipFolder").innerHTML = `${ic("zip", "sm")}<span>ZIP</span>`;
  $("btnFilesRefresh").innerHTML = ic("refresh", "sm");
  $("searchIconWrap").innerHTML = ic("search", "sm");
  $("btnClearSearch").innerHTML = ic("close", "sm");
  $("btnUpDir").innerHTML = `${ic("arrow_up", "sm")}<span>Up</span>`;
  $("btnTxOpenDownloads").innerHTML = `${ic("folder", "sm")}<span>Downloads</span>`;
  $("btnClearTx").innerHTML = `${ic("trash", "sm")}<span>Clear Done</span>`;
  $("btnAutoDetectAgain").innerHTML = `${ic("radar", "sm")}<span>Auto-Detect Desktop</span>`;
  $("btnConnectLan").innerHTML = `${ic("open_new", "sm")}<span>Connect</span>`;
  $("lbFsBtn").innerHTML = `${ic("fullscreen", "sm")}<span>Fullscreen</span>`;
  $("lbCloseBtn").innerHTML = `${ic("close", "sm")}<span>Close</span>`;

  function cycleTheme() {
    const cur = document.documentElement.getAttribute("data-theme");
    applyTheme(cur === "dark" ? "light" : "dark");
  }
  $("btnTopTheme").onclick = cycleTheme;
  $("railThemeBtn").onclick = cycleTheme;
  $("themeSegmented").querySelectorAll(".seg-btn").forEach((b) => {
    b.onclick = () => applyTheme(b.dataset.themeOpt);
  });

  // Fullscreen controls (F11 and Fullscreen API).
  const isFullscreen = () => !!(document.fullscreenElement || document.webkitFullscreenElement);

  function updateFsIcons() {
    const fs = isFullscreen();
    document.body.classList.toggle("is-fullscreen", fs);
    const ico = ic(fs ? "fullscreen_exit" : "fullscreen");
    $("btnTopFs").innerHTML = ico;
    $("railFsBtn").innerHTML = ico;
    $("btnSetFullscreen").innerHTML = `${ic(fs ? "fullscreen_exit" : "fullscreen", "sm")}<span>${fs ? "Exit Fullscreen" : "Enter Fullscreen"}</span>`;
  }

  async function toggleFullscreen(target) {
    const el = target || document.documentElement;
    try {
      if (!isFullscreen()) {
        if (el.requestFullscreen) await el.requestFullscreen({ navigationUI: "hide" });
        else if (el.webkitRequestFullscreen) el.webkitRequestFullscreen();
      } else {
        if (document.exitFullscreen) await document.exitFullscreen();
        else if (document.webkitExitFullscreen) document.webkitExitFullscreen();
      }
    } catch {
      toast("Press F11 to toggle fullscreen");
    }
    updateFsIcons();
  }

  updateFsIcons();
  $("btnTopFs").onclick = () => toggleFullscreen(document.documentElement);
  $("railFsBtn").onclick = () => toggleFullscreen(document.documentElement);
  $("btnSetFullscreen").onclick = () => toggleFullscreen(document.documentElement);
  $("lbFsBtn").onclick = () => toggleFullscreen($("lightbox"));
  document.addEventListener("fullscreenchange", updateFsIcons);
  document.addEventListener("webkitfullscreenchange", updateFsIcons);

  document.addEventListener("keydown", (e) => {
    if (e.key === "F11") {
      e.preventDefault();
      toggleFullscreen(document.documentElement);
    } else if (e.key === "Escape") {
      if ($("lightbox").classList.contains("open")) closeLightbox();
      else if ($("dialogBackdrop").classList.contains("open")) closeDialog();
    }
  });

  // 7-shape morphing indicator matching Android StatusPillView.java.
  // RAF loop runs only when connected, visible, and animations are enabled.
  const SAMPLES = 96;
  const COS = new Float32Array(SAMPLES);
  const SIN = new Float32Array(SAMPLES);
  for (let k = 0; k < SAMPLES; k++) {
    const th = (2 * Math.PI * k) / SAMPLES;
    COS[k] = Math.cos(th);
    SIN[k] = Math.sin(th);
  }
  const makeScallop = (lobes, baseR, amp, sharp) => {
    const a = new Float32Array(SAMPLES);
    for (let k = 0; k < SAMPLES; k++) {
      a[k] = baseR + amp * Math.pow(0.5 + 0.5 * Math.cos(lobes * (2 * Math.PI * k) / SAMPLES), sharp);
    }
    return a;
  };
  const makeSquircle = (p, scale) => {
    const a = new Float32Array(SAMPLES);
    for (let k = 0; k < SAMPLES; k++) {
      a[k] = scale / Math.pow(Math.pow(Math.abs(COS[k]), p) + Math.pow(Math.abs(SIN[k]), p), 1 / p);
    }
    return a;
  };
  const SHAPES = [
    makeScallop(10, 0.72, 0.25, 0.65),
    makeScallop(9, 0.80, 0.16, 0.55),
    makeScallop(5, 0.80, 0.17, 0.70),
    makeScallop(2, 0.64, 0.30, 0.65),
    makeScallop(8, 0.74, 0.23, 0.60),
    makeScallop(4, 0.68, 0.28, 0.58),
    makeSquircle(3.6, 0.82),
  ];
  const STATIC_DOT_PATH = "M 0 -0.52 A 0.52 0.52 0 1 0 0.001 -0.52 Z";

  function springEase(t) {
    if (t <= 0) return 0;
    if (t >= 1) return 1;
    const z = 0.68, wn = 8.2, wd = wn * Math.sqrt(1 - z * z);
    let v = 1 - Math.exp(-z * wn * t) * (Math.cos(wd * t) + (z / Math.sqrt(1 - z * z)) * Math.sin(wd * t));
    if (t > 0.85) {
      const b = (t - 0.85) / 0.15;
      v = v * (1 - b) + b;
    }
    return v;
  }

  let morphRafId = 0;
  let morphStart = performance.now();

  function tickMorph(now) {
    morphRafId = 0;
    if (!state.connected || !state.animationsEnabled || document.hidden) {
      $("morphPath").setAttribute("d", STATIC_DOT_PATH);
      return;
    }
    const stepMs = state.scanning ? 900 : 1300;
    const g = ((now - morphStart) / stepMs) % SHAPES.length;
    const iA = Math.floor(g);
    const iB = (iA + 1) % SHAPES.length;
    const lt = g - iA;
    const m = springEase(lt);
    const ang = (iA * 90 + lt * 50 + m * 40) * Math.PI / 180;
    const ca = Math.cos(ang), sa = Math.sin(ang);
    const rA = SHAPES[iA], rB = SHAPES[iB];
    let d = "";
    for (let k = 0; k < SAMPLES; k++) {
      const r = rA[k] + (rB[k] - rA[k]) * m;
      const x0 = r * COS[k], y0 = r * SIN[k];
      d += (k === 0 ? "M" : "L") + (x0 * ca - y0 * sa).toFixed(3) + " " + (x0 * sa + y0 * ca).toFixed(3) + " ";
    }
    $("morphPath").setAttribute("d", d + "Z");
    morphRafId = requestAnimationFrame(tickMorph);
  }

  function syncMorphLoop() {
    const shouldRun = state.connected && state.animationsEnabled && !document.hidden;
    if (shouldRun && !morphRafId) {
      morphStart = performance.now();
      morphRafId = requestAnimationFrame(tickMorph);
    } else if (!shouldRun) {
      if (morphRafId) {
        cancelAnimationFrame(morphRafId);
        morphRafId = 0;
      }
      $("morphPath").setAttribute("d", STATIC_DOT_PATH);
    }
  }

  document.addEventListener("visibilitychange", () => {
    syncMorphLoop();
    if (!document.hidden && state.connected) pollState();
  });

  // Tab navigation.
  function switchTab(tab) {
    state.activeTab = tab;
    document.querySelectorAll("[data-tab]").forEach((b) => b.classList.toggle("active", b.dataset.tab === tab));
    document.querySelectorAll(".tab-pane").forEach((p) => p.classList.toggle("active", p.id === "tab-" + tab));
    if (tab === "files" && state.connected) loadFiles(state.currentPath, state.searchQuery);
  }
  document.querySelectorAll("[data-tab]").forEach((b) => {
    b.onclick = () => switchTab(b.dataset.tab);
  });
  $("railLogo").onclick = () => switchTab("share");

  // Modal helpers. Incrementing dialogToken invalidates stale async renders if the dialog closes early.
  function openDialog(html, wide = false) {
    state.dialogToken++;
    const box = $("dialogBox");
    box.className = "dialog" + (wide ? " wide" : "");
    box.innerHTML = html;
    $("dialogBackdrop").classList.add("open");
    const firstInput = box.querySelector("input, textarea");
    if (firstInput) firstInput.focus();
    return state.dialogToken;
  }

  function closeDialog() {
    state.dialogToken++;
    $("dialogBackdrop").classList.remove("open");
    $("dialogBox").innerHTML = "";
  }

  function bindEnterSubmit(inputEl, action) {
    if (!inputEl) return;
    inputEl.addEventListener("keydown", (e) => {
      if (e.key === "Enter" && !e.shiftKey) {
        e.preventDefault();
        action();
      }
    });
  }

  $("dialogBackdrop").onclick = (e) => {
    if (e.target === $("dialogBackdrop")) closeDialog();
  };

  // Developer avatar loads strictly from local avatar.png; falls back to "M" monogram if absent.
  function bindDevAvatars(scope) {
    (scope || document).querySelectorAll("img.dev-avatar-img").forEach((img) => {
      if (img.dataset.bound === "1") return;
      img.dataset.bound = "1";
      img.onerror = () => {
        img.onerror = null;
        if (img.parentElement) img.parentElement.textContent = "M";
      };
    });
  }
  bindDevAvatars(document);

  function openCreditsDialog() {
    openDialog(`
      <h3>About DirectDrop</h3>
      <div class="muted">v2.1.2 · Local LAN file sharing &amp; media streaming · GPL-3.0</div>
      <div class="stack">
        <div class="credit-item">
          <div class="dev-credit">
            <div class="dev-avatar">
              <img class="dev-avatar-img" src="${AVATAR_URL}" alt="mgxarnab" />
            </div>
            <div class="dev-meta">
              <div class="credit-head">
                <strong>mgxarnab</strong>
                <span class="row-actions">
                  <a class="credit-link" href="https://github.com/MGXARNAB/DirectDrop" target="_blank" rel="noopener">GitHub</a>
                  <span class="muted">·</span>
                  <a class="credit-link" href="https://instagram.com/aosp_arnab" target="_blank" rel="noopener">@aosp_arnab</a>
                </span>
              </div>
              <div class="muted">Developer</div>
            </div>
          </div>
        </div>
        <div class="credit-item">
          <div class="credit-head"><a class="credit-link" href="https://github.com/Cyberkillert/SpotCast" target="_blank" rel="noopener">SpotCast</a></div>
          <div class="muted">Shared folders, HTTP 206 media streaming, streaming ZIP, and CLI workflows.</div>
        </div>
        <div class="credit-item">
          <div class="credit-head"><a class="credit-link" href="https://github.com/matan-h/Transfer" target="_blank" rel="noopener">matan-h/Transfer</a></div>
          <div class="muted">Upstream LAN file server behind SpotCast (IP approval, password auth, paste, curl).</div>
        </div>
        <div class="credit-item">
          <div class="credit-head"><a class="credit-link" href="https://github.com/localsend/localsend" target="_blank" rel="noopener">LocalSend</a></div>
          <div class="muted">LAN discovery, selective file acceptance, Quick Save, and Receive PIN / passcode inspiration.</div>
        </div>
      </div>
      <div class="dialog-actions">
        <button class="btn primary" id="dlgCreditsDone">Close</button>
      </div>
    `);
    bindDevAvatars($("dialogBox"));
    $("dlgCreditsDone").onclick = closeDialog;
  }
  $("btnTopInfo").onclick = openCreditsDialog;
  $("railInfoBtn").onclick = openCreditsDialog;

  const apiFetch = (path, opts = {}) => fetch((state.apiBase || "") + path, opts);

  // Local server discovery (supports same-origin and HTTPS GitHub Pages -> loopback via PNA).
  async function probeServer(baseUrl, timeoutMs = 1400) {
    const ctrl = new AbortController();
    const timer = setTimeout(() => ctrl.abort(), timeoutMs);
    try {
      const res = await fetch(baseUrl + "/api/v1/info", {
        signal: ctrl.signal,
        headers: { Accept: "application/json" },
      });
      if (!res.ok) return null;
      const info = await res.json();
      if (info && info.app === "DirectDrop") return { baseUrl, info };
    } catch {
      return null;
    } finally {
      clearTimeout(timer);
    }
    return null;
  }

  async function autoDetectDesktop(manualUrl = "", silent = false) {
    if (state.detecting) return false;
    state.detecting = true;
    try {
      const isGhOrFile = location.hostname.endsWith("github.io") || location.protocol === "file:";
      const candidates = [];
      if (manualUrl) {
        candidates.push(manualUrl.replace(/\/+$/, ""));
      } else {
        if (!isGhOrFile) candidates.push("");
        candidates.push("http://127.0.0.1:8765", "http://localhost:8765", "http://127.0.0.1:8766");
        const saved = localStorage.getItem("dd_last_lan_host");
        if (saved && !candidates.includes(saved)) candidates.push(saved);
      }

      if (!silent) $("platformChipText").textContent = `${CLIENT.label} · Scanning…`;
      for (const cand of candidates) {
        const hit = await probeServer(cand, cand === "" ? 2000 : 1100);
        if (hit) {
          state.apiBase = hit.baseUrl;
          state.connected = true;
          state.pollFailures = 0;
          state.info = hit.info;
          state.isHost = !!hit.info.isHost;
          state.sig = { devices: "", roots: "", transfers: "", clients: "" };
          if (hit.baseUrl) localStorage.setItem("dd_last_lan_host", hit.baseUrl);
          $("connectCard").classList.remove("show");
          syncMorphLoop();
          await pollState();
          loadFiles("");
          if (isGhOrFile && hit.baseUrl) {
            toast(`Connected to ${hit.info.os || "Desktop"} server (${hit.info.deviceName})`);
          }
          return true;
        }
      }

      state.connected = false;
      state.isHost = false;
      syncMorphLoop();
      renderOfflineState(isGhOrFile);
      return false;
    } finally {
      state.detecting = false;
    }
  }

  function renderOfflineState(isGh) {
    $("connectCard").classList.add("show");
    $("platformChip").classList.add("offline");
    $("platformChipText").textContent = `${CLIENT.label} · Standalone`;
    $("statusPill").className = "status-pill stopped";
    $("statusText").textContent = isGh ? "GitHub Pages Hub" : "Server Offline";
    $("hostModeText").textContent = CLIENT.label;
    $("heroDeviceName").textContent = "DirectDrop";
    $("heroUrlText").textContent = "Start desktop/run.py or enter LAN IP";
    if (document.activeElement !== $("lanHostInput") && !$("lanHostInput").value) {
      $("lanHostInput").value = localStorage.getItem("dd_last_lan_host") || "http://192.168.1.10:8765";
    }
    ["btnHeroRename", "btnHeroScan", "btnHeroManual", "btnHeroSendText", "btnAddFolder", "btnOpenDownloads",
      "btnTxOpenDownloads", "btnClearTx", "hostSecurityCard", "clientNoticeCard", "setAliasRow", "setHistoryRow"]
      .forEach((id) => { $(id).hidden = true; });
    state.devices = [];
    state.transfers = [];
    state.sig = { devices: "", roots: "", transfers: "", clients: "" };
    renderDevices(true);
    renderTransfers(true);
  }

  $("btnAutoDetectAgain").onclick = async () => {
    toast("Scanning for local DirectDrop server…");
    const ok = await autoDetectDesktop("", false);
    if (!ok) toast("No local DirectDrop server running on port 8765");
  };

  async function connectManualHost() {
    const url = parsePeerBaseUrl($("lanHostInput").value);
    if (!url) return;
    localStorage.setItem("dd_last_lan_host", url);
    const isLocalLoopback = /^http:\/\/(127\.0\.0\.1|localhost)(:\d+)?$/i.test(url);
    if (location.protocol === "https:" && url.startsWith("http://") && !isLocalLoopback) {
      window.location.href = url;
      return;
    }
    const ok = await autoDetectDesktop(url, false);
    if (!ok) toast("Could not reach DirectDrop at " + url);
  }
  $("btnConnectLan").onclick = connectManualHost;
  bindEnterSubmit($("lanHostInput"), connectManualHost);

  // Unified host/client state polling with disconnect recovery.
  async function pollState() {
    if (!state.connected || state.polling) return;
    state.polling = true;
    try {
      const res = await apiFetch("/api/v1/state");
      if (!res.ok) throw new Error("HTTP " + res.status);
      const data = await res.json();
      state.pollFailures = 0;
      state.info = data.info;
      state.isHost = !!data.info.isHost;
      state.scanning = !!data.scanning;
      state.devices = data.devices || [];
      state.roots = data.roots || [];
      state.transfers = data.transfers || [];
      state.pendingOffers = data.pendingOffers || [];
      state.clients = data.clients || [];
      if (data.settings) {
        state.settings = data.settings;
        state.animationsEnabled = !!data.settings.animationsEnabled;
      }
      syncMorphLoop();
      renderAll();
      checkIncomingModals();
    } catch {
      state.pollFailures++;
      if (state.pollFailures >= 3) {
        state.connected = false;
        state.isHost = false;
        syncMorphLoop();
        renderOfflineState(location.hostname.endsWith("github.io") || location.protocol === "file:");
      }
    } finally {
      state.polling = false;
    }
  }

  setInterval(() => {
    if (state.connected && !document.hidden) pollState();
  }, 1800);

  setInterval(() => {
    if (!state.connected && !document.hidden) autoDetectDesktop("", true);
  }, 8000);

  function renderAll() {
    const info = state.info || {};
    const onlineLan = !!info.lanIp;

    $("platformChip").classList.toggle("offline", !onlineLan);
    $("platformChipText").textContent = `${CLIENT.label}${state.isHost ? " · Host" : " · Client"}`;

    $("statusPill").className = "status-pill" + (onlineLan ? "" : " warn");
    $("statusText").textContent = state.scanning ? "Scanning Wi-Fi…" : (onlineLan ? "Live on Wi-Fi" : "Localhost Only");
    $("hostModeText").textContent = `${info.os || CLIENT.os} · Port ${info.port || 8765}`;

    $("heroDeviceName").textContent = info.deviceName || "DirectDrop";
    $("heroUrlText").textContent = info.lanUrl || location.origin;

    const hostHidden = !state.isHost;
    ["btnHeroRename", "btnHeroScan", "btnHeroManual", "btnHeroSendText", "btnAddFolder", "btnOpenDownloads",
      "btnTxOpenDownloads", "btnClearTx", "hostSecurityCard", "setAliasRow", "setHistoryRow"]
      .forEach((id) => { $(id).hidden = hostHidden; });
    $("clientNoticeCard").hidden = !(state.connected && !state.isHost);

    const activeCount = state.transfers.filter((t) => t.state === "TRANSFERRING" || t.state === "PENDING_APPROVAL").length;
    const railBadge = $("railTxBadge");
    if (railBadge) {
      railBadge.textContent = String(activeCount);
      railBadge.classList.toggle("show", activeCount > 0);
    }

    renderDevices(false);
    renderRootChips(false);
    renderTransfers(false);
    renderSettings();
  }

  function renderDevices(force = false) {
    const sig = JSON.stringify({ h: state.isHost, d: state.devices });
    if (!force && sig === state.sig.devices) return;
    state.sig.devices = sig;

    const box = $("devicesList");
    $("devCount").textContent = String(state.devices.length);
    if (!state.devices.length) {
      box.innerHTML = `
        <div class="empty-box">
          <div class="empty-icon">${ic("radar", "lg")}</div>
          <strong>No nearby devices yet</strong>
          <div class="muted">
            Open DirectDrop on Android or another PC on the same Wi-Fi, or tap <strong>Scan Subnet</strong> if your router blocks multicast.
          </div>
        </div>`;
      return;
    }
    box.innerHTML = state.devices.map((d) => {
      const devIcon = /android/i.test(d.os || "") ? "phone" : "laptop";
      const baseUrl = `http://${d.ip}:${d.port}`;
      return `
        <div class="device-row">
          <div class="device-info">
            <div class="avatar-tile">${ic(devIcon, "lg")}</div>
            <div class="device-text">
              <div class="row-title">
                <span class="truncate">${esc(d.name)}</span>
                ${d.trusted ? `<span class="trust-star" title="Trusted device">${ic("star", "sm")}</span>` : ""}
              </div>
              <div class="row-sub truncate">${esc(d.os || "Device")} · ${esc(d.ip)}:${d.port}</div>
            </div>
          </div>
          <div class="row-actions">
            ${state.isHost ? `
              <button class="btn primary sm" data-act="send-files" data-url="${esc(baseUrl)}" data-name="${esc(d.name)}">${ic("send", "sm")}<span>Send</span></button>
              <button class="btn tonal sm" data-act="send-text" data-url="${esc(baseUrl)}" data-name="${esc(d.name)}">${ic("chat", "sm")}<span>Text</span></button>
              <button class="btn sm" data-act="browse" data-url="${esc(baseUrl)}" data-name="${esc(d.name)}">${ic("folder", "sm")}<span>Browse</span></button>
              ${d.deviceId ? `<button class="icon-btn" data-act="trust" data-id="${esc(d.deviceId)}" data-trusted="${d.trusted ? "1" : "0"}" title="${d.trusted ? "Remove trust" : "Trust device"}">${ic(d.trusted ? "star" : "star_outline")}</button>` : ""}
            ` : `
              <a class="btn tonal sm" href="${esc(baseUrl)}" target="_blank" rel="noopener">${ic("open_new", "sm")}<span>Open</span></a>
            `}
          </div>
        </div>`;
    }).join("");

    box.querySelectorAll("[data-act]").forEach((btn) => {
      btn.onclick = () => {
        const act = btn.dataset.act;
        if (act === "send-files") triggerPeerFileSend(btn.dataset.url, btn.dataset.name);
        else if (act === "send-text") openSendTextDialog(btn.dataset.url, btn.dataset.name);
        else if (act === "browse") openRemoteBrowserDialog(btn.dataset.url, btn.dataset.name);
        else if (act === "trust") toggleTrustDevice(btn.dataset.id, btn.dataset.trusted !== "1");
      };
    });
  }

  function renderRootChips(force = false) {
    const activeRoot = state.currentPath ? state.currentPath.split("/")[0] : "";
    const sig = JSON.stringify({ h: state.isHost, a: activeRoot, r: state.roots.map((r) => r.name) });
    if (!force && sig === state.sig.roots) return;
    state.sig.roots = sig;

    const row = $("rootsChips");
    let html = `<button class="chip ${!activeRoot ? "active" : ""}" data-root="">All Folders</button>`;
    for (const r of state.roots) {
      const isAct = activeRoot === r.name;
      html += `<button class="chip ${isAct ? "active" : ""}" data-root="${esc(r.name)}">
        ${ic("folder", "sm")}<span>${esc(r.name)}</span>
        ${state.isHost ? `<span class="chip-x" data-rm-root="${esc(r.name)}" title="Unshare">${ic("close", "sm")}</span>` : ""}
      </button>`;
    }
    row.innerHTML = html;
    row.querySelectorAll("[data-root]").forEach((b) => {
      b.onclick = (e) => {
        if (e.target.closest("[data-rm-root]")) return;
        loadFiles(b.dataset.root, "");
      };
    });
    row.querySelectorAll("[data-rm-root]").forEach((x) => {
      x.onclick = async (e) => {
        e.stopPropagation();
        await apiFetch("/api/drive/roots/remove", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ name: x.dataset.rmRoot }),
        });
        toast("Removed shared folder");
        await pollState();
        loadFiles("", "");
      };
    });
  }

  // Shared folders & DirectStream media lightbox.
  async function loadFiles(vpath, query = "") {
    if (!state.connected) return;
    state.currentPath = vpath || "";
    state.searchQuery = query || "";
    $("breadcrumb").textContent = state.currentPath ? `Shared Folders / ${state.currentPath.split("/").join(" / ")}` : "Shared Folders";
    $("btnUpDir").hidden = !state.currentPath;
    renderRootChips(false);

    const qs = new URLSearchParams();
    if (state.currentPath) qs.set("path", state.currentPath);
    if (state.searchQuery) qs.set("q", state.searchQuery);
    try {
      const res = await apiFetch("/api/drive/files?" + qs.toString());
      if (!res.ok) {
        $("filesList").innerHTML = `<div class="empty-box"><strong>Could not load files</strong><span class="muted">HTTP ${res.status}</span></div>`;
        return;
      }
      const data = await res.json();
      state.fileEntries = data.entries || [];
      renderFileEntries();
    } catch {
      $("filesList").innerHTML = `<div class="empty-box"><strong>Connection lost</strong></div>`;
    }
  }

  function renderFileEntries() {
    const box = $("filesList");
    const flt = state.typeFilter;
    const list = flt === "all"
      ? state.fileEntries
      : state.fileEntries.filter((e) => e.kind === "folder" || e.kind === flt);

    if (!list.length) {
      box.innerHTML = `
        <div class="empty-box">
          <div class="empty-icon">${ic("folder", "lg")}</div>
          <strong>No files here</strong>
          <span class="muted">${state.isHost ? "Click Add Folder above or drop files on the Share tab." : "No matching files in this shared folder."}</span>
        </div>`;
      return;
    }

    const ro = state.settings && state.settings.readOnly;
    box.innerHTML = list.map((e) => {
      const isDir = e.kind === "folder";
      const iconName = isDir ? "folder" : e.kind === "video" ? "video" : e.kind === "audio" ? "audio" : e.kind === "image" ? "image" : e.kind === "archive" ? "zip" : "file";
      const streamable = ["video", "audio", "image"].includes(e.kind);
      const dlUrl = `${state.apiBase}/api/drive/download?path=${encodeURIComponent(e.path)}`;
      return `
        <div class="device-row">
          <div class="device-info${isDir || streamable ? " clickable" : ""}" data-f-act="${isDir ? "open" : (streamable ? "stream" : "")}" data-path="${esc(e.path)}" data-kind="${esc(e.kind)}" data-name="${esc(e.name)}">
            <div class="avatar-tile ${esc(e.kind)}">${ic(iconName, "lg")}</div>
            <div class="device-text">
              <div class="row-title"><span class="truncate">${esc(e.name)}</span></div>
              <div class="row-sub">${isDir ? "Folder" : fmtBytes(e.size)}</div>
            </div>
          </div>
          <div class="row-actions">
            ${streamable ? `<button class="btn tonal sm" data-f-act="stream" data-path="${esc(e.path)}" data-kind="${esc(e.kind)}" data-name="${esc(e.name)}">${ic("play", "sm")}<span>Play</span></button>` : ""}
            ${!isDir ? `<a class="btn sm" href="${dlUrl}" download>${ic("download", "sm")}<span>Save</span></a>` : ""}
            ${(!ro && state.currentPath) ? `<button class="icon-btn" data-f-act="delete" data-path="${esc(e.path)}" data-name="${esc(e.name)}" title="Delete">${ic("trash", "sm")}</button>` : ""}
          </div>
        </div>`;
    }).join("");

    box.querySelectorAll("[data-f-act]").forEach((el) => {
      el.onclick = () => {
        const act = el.dataset.fAct;
        if (act === "open") loadFiles(el.dataset.path, "");
        else if (act === "stream") openLightbox(el.dataset.name, el.dataset.kind, el.dataset.path);
        else if (act === "delete") confirmDeleteFile(el.dataset.path, el.dataset.name);
      };
    });
  }

  $("typeFilterChips").querySelectorAll(".chip").forEach((c) => {
    c.onclick = () => {
      state.typeFilter = c.dataset.filter;
      $("typeFilterChips").querySelectorAll(".chip").forEach((b) => b.classList.toggle("active", b === c));
      renderFileEntries();
    };
  });

  $("searchInput").oninput = () => {
    const v = $("searchInput").value.trim();
    $("btnClearSearch").hidden = !v;
    clearTimeout(loadFiles._st);
    loadFiles._st = setTimeout(() => loadFiles(state.currentPath, v), 260);
  };
  $("btnClearSearch").onclick = () => {
    $("searchInput").value = "";
    $("btnClearSearch").hidden = true;
    loadFiles(state.currentPath, "");
  };
  $("btnUpDir").onclick = () => {
    const parts = state.currentPath.split("/").filter(Boolean);
    parts.pop();
    loadFiles(parts.join("/"), "");
  };
  $("btnFilesRefresh").onclick = () => loadFiles(state.currentPath, state.searchQuery);
  $("btnZipFolder").onclick = () => {
    if (!state.connected) return toast("Connect to a DirectDrop server first");
    window.location.href = `${state.apiBase}/api/drive/zip?path=${encodeURIComponent(state.currentPath)}`;
  };

  function confirmDeleteFile(vpath, name) {
    openDialog(`
      <h3>Delete item?</h3>
      <div class="muted">Permanently delete <strong>${esc(name)}</strong> from your shared folder?</div>
      <div class="dialog-actions">
        <button class="btn" id="dlgCancel">Cancel</button>
        <button class="btn danger" id="dlgConfirm">Delete</button>
      </div>
    `);
    $("dlgCancel").onclick = closeDialog;
    $("dlgConfirm").onclick = async () => {
      closeDialog();
      const res = await apiFetch("/api/drive/delete", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ paths: [vpath] }),
      });
      if (res.ok) { toast("Deleted " + name); loadFiles(state.currentPath, state.searchQuery); }
      else toast("Could not delete item");
    };
  }

  // Transfers tab.
  function renderTransfers(force = false) {
    const sig = JSON.stringify({ c: state.connected, h: state.isHost, t: state.transfers });
    if (!force && sig === state.sig.transfers) return;
    state.sig.transfers = sig;

    const box = $("transfersList");
    $("txCount").textContent = String(state.transfers.length);
    if (state.connected && !state.isHost) {
      box.innerHTML = `
        <div class="empty-box">
          <div class="empty-icon">${ic("swap_vert", "lg")}</div>
          <strong>Host-Only Transfer Log</strong>
          <span class="muted">Use the Share tab to upload files or the Files tab to download and stream from this host.</span>
        </div>`;
      return;
    }
    if (!state.transfers.length) {
      box.innerHTML = `
        <div class="empty-box">
          <div class="empty-icon">${ic("swap_vert", "lg")}</div>
          <strong>No transfers yet</strong>
          <span class="muted">Send files or text from the Share tab, or receive directly from DirectDrop Android.</span>
        </div>`;
      return;
    }

    box.innerHTML = state.transfers.map((t) => {
      const isOut = t.direction === "OUTGOING";
      const pillCls = t.state === "DONE" ? "done" : (t.state === "TRANSFERRING" || t.state === "PENDING_APPROVAL") ? "active" : "fail";
      const spd = t.speedBps > 0 ? ` · ${fmtSpeed(t.speedBps)}` : "";
      return `
        <div class="tx-card">
          <div class="tx-head">
            <div class="device-info">
              <div class="avatar-tile">${ic(isOut ? "arrow_up" : "arrow_down")}</div>
              <div class="device-text">
                <div class="row-title"><span class="truncate">${esc(t.title)}</span></div>
                <div class="row-sub truncate">${isOut ? "To" : "From"} ${esc(t.peerName)} · ${fmtBytes(t.totalBytes)}${spd}</div>
              </div>
            </div>
            <span class="tx-pill ${pillCls}">${esc(t.state.replace("_", " "))}</span>
          </div>
          ${t.state === "TRANSFERRING" ? `
            <div class="progress-track"><div class="progress-fill" style="width:${t.percent}%;"></div></div>
          ` : ""}
          <div class="muted small">${esc(t.message)}</div>
          ${t.receivedText ? `<div class="tx-text-box">${esc(t.receivedText)}</div>` : ""}
          <div class="row-actions end">
            ${(t.state === "TRANSFERRING" || t.state === "PENDING_APPROVAL") ? `<button class="btn danger sm" data-tx-act="cancel" data-id="${esc(t.id)}">Cancel</button>` : ""}
            ${t.pinRequired ? `<button class="btn primary sm" data-tx-act="pin" data-id="${esc(t.id)}" data-peer="${esc(t.peerName)}">Enter PIN</button>` : ""}
            ${t.receivedText ? `<button class="btn tonal sm" data-tx-act="copy-text" data-txt="${esc(t.receivedText)}">${ic("copy", "sm")}<span>Copy Text</span></button>` : ""}
            ${(t.lastSavedPath && state.isHost) ? `<button class="btn tonal sm" data-tx-act="open" data-path="${esc(t.lastSavedPath)}">${ic("open_new", "sm")}<span>Open File</span></button>` : ""}
          </div>
        </div>`;
    }).join("");

    box.querySelectorAll("[data-tx-act]").forEach((b) => {
      b.onclick = async () => {
        const act = b.dataset.txAct;
        if (act === "cancel") {
          await apiFetch("/api/v1/transfers/cancel", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ id: b.dataset.id }) });
          pollState();
        } else if (act === "pin") {
          openPinDialog(b.dataset.id, b.dataset.peer);
        } else if (act === "copy-text") {
          copyText(b.dataset.txt, "Copied received text");
        } else if (act === "open") {
          await apiFetch("/api/v1/host/open", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ path: b.dataset.path }) });
        }
      };
    });
  }

  // Incoming offer & PIN prompt triggers.
  function checkIncomingModals() {
    if (!state.isHost || $("dialogBackdrop").classList.contains("open")) return;
    for (const offer of state.pendingOffers) {
      if (!state.shownOfferIds.has(offer.id)) {
        state.shownOfferIds.add(offer.id);
        openIncomingOfferDialog(offer);
        return;
      }
    }
    for (const t of state.transfers) {
      if (t.pinRequired && !state.shownPinIds.has(t.id)) {
        state.shownPinIds.add(t.id);
        openPinDialog(t.id, t.peerName);
        return;
      }
    }
  }

  function openIncomingOfferDialog(offer) {
    const filesHtml = (offer.files || []).map((f) => `
      <label class="check-row">
        <input type="checkbox" class="offer-chk" value="${f.index}" checked />
        <div class="setting-grow">
          <div class="truncate row-title">${esc(f.name)}</div>
          <div class="muted small">${f.preview ? esc(f.preview) : fmtBytes(f.size)}</div>
        </div>
      </label>
    `).join("");

    openDialog(`
      <h3>Incoming from ${esc(offer.peerName)}</h3>
      <div class="muted">${(offer.files || []).length} item(s) · ${fmtBytes(offer.totalBytes)}</div>
      <div class="stack scroll-sm">${filesHtml}</div>
      ${offer.peerDeviceId ? `
        <label class="check-row plain">
          <input type="checkbox" id="chkTrustSender" />
          <span>Always trust <strong>${esc(offer.peerName)}</strong></span>
        </label>
      ` : ""}
      <div class="dialog-actions">
        <button class="btn danger" id="btnOfferDecline">Decline</button>
        <button class="btn primary" id="btnOfferAccept">Accept</button>
      </div>
    `);

    $("btnOfferDecline").onclick = async () => {
      closeDialog();
      await apiFetch("/api/v1/offer/respond", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ id: offer.id, accept: false }),
      });
      pollState();
    };
    $("btnOfferAccept").onclick = async () => {
      const selected = Array.from(document.querySelectorAll(".offer-chk:checked")).map((c) => Number(c.value));
      const trust = !!($("chkTrustSender") && $("chkTrustSender").checked);
      closeDialog();
      await apiFetch("/api/v1/offer/respond", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          id: offer.id,
          accept: true,
          acceptedIndices: selected,
          trustDevice: trust,
          peerDeviceId: offer.peerDeviceId || "",
        }),
      });
      switchTab("transfers");
      pollState();
    };
  }

  function openPinDialog(transferId, peerName) {
    openDialog(`
      <h3>Receive PIN Required</h3>
      <div class="muted">${esc(peerName)} requires a passcode to accept this transfer.</div>
      <input class="m3-input" type="password" id="pinPromptInput" placeholder="Enter PIN…" />
      <div class="dialog-actions">
        <button class="btn" id="btnPinCancel">Cancel</button>
        <button class="btn primary" id="btnPinSubmit">Send with PIN</button>
      </div>
    `);
    const submitPin = async () => {
      const pin = $("pinPromptInput").value.trim();
      if (!pin) return;
      // Clear guard so an incorrect PIN can trigger a fresh prompt.
      state.shownPinIds.delete(transferId);
      closeDialog();
      await apiFetch("/api/v1/transfers/retry-pin", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ id: transferId, pin }),
      });
      switchTab("transfers");
      pollState();
    };
    $("btnPinCancel").onclick = closeDialog;
    $("btnPinSubmit").onclick = submitPin;
    bindEnterSubmit($("pinPromptInput"), submitPin);
  }

  // Peer file & text sending.
  function triggerPeerFileSend(baseUrl, peerName) {
    state.pendingSendPeer = { baseUrl, peerName };
    $("peerSendFileInput").value = "";
    $("peerSendFileInput").click();
  }

  $("peerSendFileInput").onchange = async () => {
    const files = Array.from($("peerSendFileInput").files || []);
    const peer = state.pendingSendPeer;
    $("peerSendFileInput").value = "";
    if (!files.length || !peer) return;
    toast(`Preparing ${files.length} file(s) for ${peer.peerName}…`);
    const stagedPaths = [];
    for (const f of files) {
      const res = await apiFetch(`/api/v1/send-stage?name=${encodeURIComponent(f.name)}`, {
        method: "POST",
        body: f,
      });
      if (!res.ok) { toast("Failed to stage " + f.name); return; }
      const data = await res.json();
      if (data.path) stagedPaths.push(data.path);
    }
    if (!stagedPaths.length) return;
    const sendRes = await apiFetch("/api/v1/send-local", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        peerBaseUrl: peer.baseUrl,
        peerName: peer.peerName,
        paths: stagedPaths,
        cleanupPaths: stagedPaths,
      }),
    });
    if (sendRes.ok) {
      switchTab("transfers");
      pollState();
    } else {
      toast("Could not start transfer");
    }
  };

  function openSendTextDialog(presetUrl = "", presetName = "") {
    openDialog(`
      <h3>Send Text or Link</h3>
      ${!presetUrl ? `<input class="m3-input" type="text" id="dlgTextPeer" placeholder="Peer IP (e.g. 192.168.1.25:8765)" />` : `<div class="muted">Recipient: <strong>${esc(presetName)}</strong></div>`}
      <textarea class="m3-textarea" id="dlgTextBody" placeholder="Paste link or message…"></textarea>
      <div class="dialog-actions">
        <button class="btn" id="dlgCancel">Cancel</button>
        <button class="btn primary" id="dlgSend">${ic("send", "sm")}<span>Send</span></button>
      </div>
    `);
    $("dlgCancel").onclick = closeDialog;
    $("dlgSend").onclick = async () => {
      const base = presetUrl || parsePeerBaseUrl($("dlgTextPeer") ? $("dlgTextPeer").value : "");
      const text = $("dlgTextBody").value.trim();
      if (!base || !text) return toast("Enter recipient and message");
      closeDialog();
      const res = await apiFetch("/api/v1/send-text", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ peerBaseUrl: base, peerName: presetName || base, text }),
      });
      if (res.ok) { switchTab("transfers"); pollState(); }
      else toast("Failed to send text");
    };
  }

  function openManualSendDialog() {
    openDialog(`
      <h3>Send to Manual IP</h3>
      <div class="muted">Enter the target device's DirectDrop LAN address.</div>
      <input class="m3-input" type="text" id="dlgManualIp" placeholder="192.168.1.25:8765" />
      <div class="dialog-actions">
        <button class="btn" id="dlgCancel">Cancel</button>
        <button class="btn tonal" id="dlgManualText">Send Text</button>
        <button class="btn primary" id="dlgManualFiles">Pick Files</button>
      </div>
    `);
    const pickFiles = () => {
      const u = parsePeerBaseUrl($("dlgManualIp").value);
      if (!u) return;
      closeDialog();
      triggerPeerFileSend(u, u);
    };
    $("dlgCancel").onclick = closeDialog;
    $("dlgManualFiles").onclick = pickFiles;
    bindEnterSubmit($("dlgManualIp"), pickFiles);
    $("dlgManualText").onclick = () => {
      const u = parsePeerBaseUrl($("dlgManualIp").value);
      if (!u) return;
      closeDialog();
      openSendTextDialog(u, u);
    };
  }

  // Remote peer shared folder browser.
  function openRemoteBrowserDialog(baseUrl, peerName) {
    let remPath = "";
    let remPw = "";

    async function renderRemote() {
      const myToken = openDialog(`
        <div class="section-head">
          <h3>${esc(peerName)} — Shared Folders</h3>
          <div class="row-actions">
            ${remPath ? `<button class="btn sm" id="remUp">${ic("arrow_up", "sm")}<span>Up</span></button>` : ""}
            <button class="icon-btn" id="remClose">${ic("close")}</button>
          </div>
        </div>
        <div class="muted truncate breadcrumb-text">${remPath ? esc(remPath) : "Root"}</div>
        <div class="stack scroll-lg" id="remList">
          <div class="empty-box"><span class="muted">Loading shared folders…</span></div>
        </div>
      `, true);
      $("remClose").onclick = closeDialog;
      if ($("remUp")) {
        $("remUp").onclick = () => {
          const pts = remPath.split("/").filter(Boolean);
          pts.pop();
          remPath = pts.join("/");
          renderRemote();
        };
      }

      const qs = new URLSearchParams({ baseUrl, path: remPath });
      if (remPw) qs.set("password", remPw);
      const res = await apiFetch("/api/v1/remote/files?" + qs.toString());
      const data = await res.json();
      if (state.dialogToken !== myToken) return;
      const listEl = $("remList");
      if (!listEl) return;
      if (data.error) {
        listEl.innerHTML = `
          <div class="empty-box">
            <strong>${esc(data.error)}</strong>
            ${/password/i.test(data.error) ? `
              <div class="inline-form compact">
                <input class="m3-input" type="password" id="remPwIn" placeholder="Shared folder password" />
                <button class="btn primary sm" id="remPwGo">Unlock</button>
              </div>` : ""}
          </div>`;
        if ($("remPwGo")) {
          const unlock = () => { remPw = $("remPwIn").value; renderRemote(); };
          $("remPwGo").onclick = unlock;
          bindEnterSubmit($("remPwIn"), unlock);
        }
        return;
      }
      const entries = data.entries || [];
      if (!entries.length) {
        listEl.innerHTML = `<div class="empty-box"><span class="muted">Folder is empty.</span></div>`;
        return;
      }
      listEl.innerHTML = entries.map((e, i) => `
        <div class="device-row">
          <div class="device-info">
            <div class="avatar-tile ${esc(e.kind)}">${ic(e.kind === "folder" ? "folder" : "file")}</div>
            <div class="device-text">
              <div class="row-title"><span class="truncate">${esc(e.name)}</span></div>
              <div class="row-sub">${e.kind === "folder" ? "Folder" : fmtBytes(e.size)}</div>
            </div>
          </div>
          <div class="row-actions">
            ${e.kind === "folder"
              ? `<button class="btn tonal sm" data-rem-open="${esc(e.path)}">Open</button>`
              : `<button class="btn primary sm" data-rem-dl="${i}">${ic("download", "sm")}<span>Download</span></button>`}
          </div>
        </div>`).join("");

      listEl.querySelectorAll("[data-rem-open]").forEach((b) => {
        b.onclick = () => { remPath = b.dataset.remOpen; renderRemote(); };
      });
      listEl.querySelectorAll("[data-rem-dl]").forEach((b) => {
        b.onclick = async () => {
          const entry = entries[Number(b.dataset.remDl)];
          await apiFetch("/api/v1/remote/download", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ baseUrl, peerName, entry, password: remPw }),
          });
          closeDialog();
          switchTab("transfers");
          pollState();
        };
      });
    }
    renderRemote();
  }

  // QR pairing modal.
  async function openQrDialog() {
    const url = (state.info && state.info.lanUrl) || location.href;
    let svg = "";
    if (state.connected) {
      try {
        const res = await apiFetch("/api/v1/qr?text=" + encodeURIComponent(url));
        if (res.ok) svg = await res.text();
      } catch {}
    }
    openDialog(`
      <h3>Pair via QR Code</h3>
      <div class="muted">Scan with your Android camera or DirectDrop App on the same Wi-Fi.</div>
      <div class="qr-frame">${svg || `<span class="muted">Connect to local server to generate QR</span>`}</div>
      <div class="hero-url-row wide">
        <span class="hero-url-text">${esc(url)}</span>
        <button class="btn tonal sm" id="qrCopyBtn">${ic("copy", "sm")}<span>Copy</span></button>
      </div>
      <div class="dialog-actions">
        <button class="btn primary" id="qrDone">Done</button>
      </div>
    `);
    $("qrCopyBtn").onclick = () => copyText(url, "Copied LAN URL");
    $("qrDone").onclick = closeDialog;
  }

  // Settings tab sync.
  function renderSettings() {
    const s = state.settings;
    if (!s) return;
    if (document.activeElement !== $("setAliasInput")) $("setAliasInput").value = s.deviceAlias || "";
    $("swAnimations").checked = !!s.animationsEnabled;
    $("swHistory").checked = !!s.saveHistory;
    $("swReadOnly").checked = !!s.readOnly;
    $("swIpApprove").checked = !!s.ipApprove;
    $("saveDirDesc").textContent = s.saveDir || "~/Downloads/DirectDrop";

    $("qsSegmented").querySelectorAll(".seg-btn").forEach((b) => {
      b.classList.toggle("active", b.dataset.qs === s.quickSaveMode);
    });
    $("pinStatusDesc").textContent = s.hasReceivePin
      ? "PIN enabled"
      : "Require a PIN before accepting transfers (inspired by LocalSend)";
    $("btnClearPin").hidden = !s.hasReceivePin;

    $("pwStatusDesc").textContent = s.hasDrivePassword
      ? "Password active — LAN browsers & curl must authenticate"
      : "Require password for LAN browsers & curl";
    $("btnClearDrivePw").hidden = !s.hasDrivePassword;

    const clSig = JSON.stringify(state.clients);
    if (clSig === state.sig.clients) return;
    state.sig.clients = clSig;

    const clBox = $("clientsSection");
    if (state.clients.length) {
      clBox.hidden = false;
      $("clientsList").innerHTML = state.clients.map((c) => `
        <div class="device-row compact">
          <div>
            <div class="row-title">${esc(c.name)}</div>
            <div class="row-sub">${esc(c.ip)} · ${esc(c.status)}</div>
          </div>
          <div class="row-actions">
            ${c.status !== "allowed" ? `<button class="btn primary sm" data-cl-ip="${esc(c.ip)}" data-cl-act="allow">Allow</button>` : ""}
            ${c.status !== "blocked" ? `<button class="btn danger sm" data-cl-ip="${esc(c.ip)}" data-cl-act="block">Block</button>` : ""}
          </div>
        </div>`).join("");
      $("clientsList").querySelectorAll("[data-cl-ip]").forEach((b) => {
        b.onclick = async () => {
          await apiFetch("/api/v1/clients/action", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ ip: b.dataset.clIp, action: b.dataset.clAct }),
          });
          pollState();
        };
      });
    } else {
      clBox.hidden = true;
    }
  }

  async function updateSettings(patch) {
    if (!state.isHost) return;
    const res = await apiFetch("/api/v1/settings", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(patch),
    });
    if (res.ok) {
      const d = await res.json();
      state.settings = d.settings;
      state.animationsEnabled = !!d.settings.animationsEnabled;
      syncMorphLoop();
      await pollState();
    }
  }

  const saveAlias = async () => {
    const v = $("setAliasInput").value.trim();
    if (!v) return;
    await updateSettings({ deviceAlias: v });
    toast("Device name updated");
  };
  $("btnSaveAlias").onclick = saveAlias;
  bindEnterSubmit($("setAliasInput"), saveAlias);

  $("btnHeroRename").onclick = () => {
    openDialog(`
      <h3>Rename Device</h3>
      <input class="m3-input" type="text" id="dlgAliasIn" value="${esc((state.info && state.info.deviceName) || "")}" />
      <div class="dialog-actions">
        <button class="btn" id="dlgCancel">Cancel</button>
        <button class="btn primary" id="dlgSave">Save</button>
      </div>
    `);
    const submit = async () => {
      const v = $("dlgAliasIn").value.trim();
      if (!v) return;
      closeDialog();
      await updateSettings({ deviceAlias: v });
      toast("Renamed to " + v);
    };
    $("dlgCancel").onclick = closeDialog;
    $("dlgSave").onclick = submit;
    bindEnterSubmit($("dlgAliasIn"), submit);
  };

  $("swAnimations").onchange = () => {
    state.animationsEnabled = $("swAnimations").checked;
    syncMorphLoop();
    updateSettings({ animationsEnabled: $("swAnimations").checked });
  };
  $("swHistory").onchange = () => updateSettings({ saveHistory: $("swHistory").checked });
  $("swReadOnly").onchange = () => updateSettings({ readOnly: $("swReadOnly").checked });
  $("swIpApprove").onchange = () => updateSettings({ ipApprove: $("swIpApprove").checked });
  $("qsSegmented").querySelectorAll(".seg-btn").forEach((b) => {
    b.onclick = () => updateSettings({ quickSaveMode: b.dataset.qs });
  });

  $("btnSetPin").onclick = () => {
    openDialog(`
      <h3>Set Receive PIN</h3>
      <div class="muted">Senders must enter this PIN before transferring files (inspired by LocalSend).</div>
      <input class="m3-input" type="password" id="dlgPinIn" placeholder="Enter PIN (e.g. 2468)" />
      <div class="dialog-actions">
        <button class="btn" id="dlgCancel">Cancel</button>
        <button class="btn primary" id="dlgSave">Save PIN</button>
      </div>
    `);
    const submit = async () => {
      const p = $("dlgPinIn").value.trim();
      if (!p) return;
      closeDialog();
      await updateSettings({ receivePin: p });
      toast("Receive PIN enabled");
    };
    $("dlgCancel").onclick = closeDialog;
    $("dlgSave").onclick = submit;
    bindEnterSubmit($("dlgPinIn"), submit);
  };
  $("btnClearPin").onclick = async () => { await updateSettings({ clearReceivePin: true }); toast("Receive PIN cleared"); };

  $("btnSetDrivePw").onclick = () => {
    openDialog(`
      <h3>Set Shared Folder Password</h3>
      <input class="m3-input" type="password" id="dlgPwIn" placeholder="Enter password" />
      <div class="dialog-actions">
        <button class="btn" id="dlgCancel">Cancel</button>
        <button class="btn primary" id="dlgSave">Save Password</button>
      </div>
    `);
    const submit = async () => {
      const p = $("dlgPwIn").value;
      if (!p) return;
      closeDialog();
      await updateSettings({ drivePassword: p });
      toast("Shared folder password enabled");
    };
    $("dlgCancel").onclick = closeDialog;
    $("dlgSave").onclick = submit;
    bindEnterSubmit($("dlgPwIn"), submit);
  };
  $("btnClearDrivePw").onclick = async () => { await updateSettings({ clearDrivePassword: true }); toast("Password cleared"); };

  $("btnPickSaveDir").onclick = async () => {
    const res = await apiFetch("/api/v1/host/pick-folder", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ title: "Select Downloads Save Folder" }),
    });
    const data = await res.json();
    if (data.ok && data.path) {
      await updateSettings({ saveDir: data.path });
      toast("Downloads folder updated");
    }
  };

  $("btnAddFolder").onclick = async () => {
    const res = await apiFetch("/api/drive/roots/add", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ pick: true }),
    });
    if (res.ok) {
      toast("Shared folder added");
      await pollState();
      loadFiles("", "");
    } else {
      openDialog(`
        <h3>Add Shared Folder by Path</h3>
        <input class="m3-input" type="text" id="dlgFolderPath" placeholder="/home/user/Videos or C:\\Users\\You\\Downloads" />
        <div class="dialog-actions">
          <button class="btn" id="dlgCancel">Cancel</button>
          <button class="btn primary" id="dlgAdd">Add Folder</button>
        </div>
      `);
      const submit = async () => {
        const p = $("dlgFolderPath").value.trim();
        if (!p) return;
        const r2 = await apiFetch("/api/drive/roots/add", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ path: p }),
        });
        closeDialog();
        if (r2.ok) { toast("Shared folder added"); await pollState(); loadFiles("", ""); }
        else toast("Folder path not found");
      };
      $("dlgCancel").onclick = closeDialog;
      $("dlgAdd").onclick = submit;
      bindEnterSubmit($("dlgFolderPath"), submit);
    }
  };

  // Quick upload dropzone & clipboard paste.
  const dz = $("dropzone"), qi = $("quickUploadInput");
  dz.onclick = () => qi.click();
  dz.onkeydown = (e) => {
    if (e.key === "Enter" || e.key === " ") { e.preventDefault(); qi.click(); }
  };
  dz.ondragover = (e) => { e.preventDefault(); dz.classList.add("dragover"); };
  dz.ondragleave = () => dz.classList.remove("dragover");
  dz.ondrop = (e) => { e.preventDefault(); dz.classList.remove("dragover"); uploadQuickFiles(e.dataTransfer.files); };
  qi.onchange = () => uploadQuickFiles(qi.files);

  async function uploadQuickFiles(fileList) {
    try {
      if (!state.connected) return toast("Connect to a DirectDrop server first");
      const arr = Array.from(fileList || []);
      if (!arr.length) return;
      for (const f of arr) {
        toast("Uploading " + f.name + "…");
        const res = await apiFetch(`/api/drive/upload?path=${encodeURIComponent(state.currentPath)}&name=${encodeURIComponent(f.name)}`, {
          method: "POST",
          body: f,
        });
        if (!res.ok) {
          const err = await res.json().catch(() => ({}));
          toast(err.message || ("Upload failed: " + f.name));
          return;
        }
      }
      toast(`Uploaded ${arr.length} file(s)`);
      loadFiles(state.currentPath, state.searchQuery);
    } finally {
      qi.value = "";
    }
  }

  const savePaste = async () => {
    if (!state.connected) return toast("Connect to a DirectDrop server first");
    const text = $("pasteInput").value;
    if (!text.trim()) return;
    const res = await apiFetch("/api/drive/paste", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ path: state.currentPath, text }),
    });
    if (res.ok) { $("pasteInput").value = ""; toast("Saved clipboard text"); loadFiles(state.currentPath, state.searchQuery); }
    else toast("Could not save text (add a shared folder first)");
  };
  $("btnSavePaste").onclick = savePaste;
  bindEnterSubmit($("pasteInput"), savePaste);

  // DirectStream media lightbox.
  function openLightbox(name, kind, vpath) {
    const url = `${state.apiBase}/api/drive/stream?path=${encodeURIComponent(vpath)}`;
    $("lbTitle").textContent = name;
    const body = $("lbBody");
    if (kind === "video") body.innerHTML = `<video src="${url}" controls autoplay playsinline></video>`;
    else if (kind === "audio") body.innerHTML = `<audio src="${url}" controls autoplay></audio>`;
    else body.innerHTML = `<img src="${url}" alt="${esc(name)}" />`;
    $("lightbox").classList.add("open");
  }

  function closeLightbox() {
    $("lightbox").classList.remove("open");
    $("lbBody").innerHTML = "";
    if (isFullscreen() && document.fullscreenElement === $("lightbox")) toggleFullscreen($("lightbox"));
  }
  $("lbCloseBtn").onclick = closeLightbox;

  async function copyText(txt, okMsg = "Copied") {
    try { await navigator.clipboard.writeText(txt); toast(okMsg); }
    catch { toast("Copy failed"); }
  }

  async function toggleTrustDevice(deviceId, trusted) {
    await apiFetch("/api/v1/trust", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ deviceId, trusted }),
    });
    pollState();
  }

  $("btnTopQr").onclick = openQrDialog;
  $("btnHeroQr").onclick = openQrDialog;
  $("btnCopyUrl").onclick = () => copyText((state.info && state.info.lanUrl) || location.href, "Copied LAN address");
  $("btnHeroScan").onclick = async () => {
    await apiFetch("/api/v1/scan", { method: "POST" });
    toast("Scanning local Wi-Fi subnet…");
    pollState();
  };
  $("btnRefreshDevices").onclick = () => pollState();
  $("btnHeroManual").onclick = openManualSendDialog;
  $("btnHeroSendText").onclick = () => openSendTextDialog();
  $("btnClearTx").onclick = async () => { await apiFetch("/api/v1/transfers/clear", { method: "POST" }); pollState(); };
  const openDl = () => apiFetch("/api/v1/host/open", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({}) });
  $("btnOpenDownloads").onclick = openDl;
  $("btnTxOpenDownloads").onclick = openDl;

  autoDetectDesktop();
})();
