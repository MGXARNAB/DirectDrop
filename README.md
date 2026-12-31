<h1 align="center">DirectDrop</h1>

<p align="center">Local Wi-Fi and hotspot file sharing and media streaming between Android and desktop PCs (Linux, Windows, macOS). No cloud uploads, no external Python packages.</p>

<p align="center">
  <a href="https://github.com/MGXARNAB/DirectDrop/releases/latest">
    <img src="https://img.shields.io/badge/Release-v2.2.0-3DDC84?style=for-the-badge&logo=github&logoColor=black" alt="Release v2.2.0" />
  </a>
  <a href="https://mgxarnab.github.io/DirectDrop/">
    <img src="https://img.shields.io/badge/Web%20UI-Launch-005F94?style=for-the-badge&logo=githubpages&logoColor=white" alt="Launch Web UI" />
  </a>
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-GPL--3.0-2E7D32?style=for-the-badge&logo=gnu&logoColor=white" alt="License: GPL-3.0" />
  </a>
</p>

<p align="center">
  <a href="https://github.com/MGXARNAB/DirectDrop/releases/latest">
    <img src="https://img.shields.io/badge/Android-Native%20APK-3DDC84?style=flat-square&logo=android&logoColor=black" alt="Android Native APK" />
  </a>
  <img src="https://img.shields.io/badge/Linux-Desktop-FCC624?style=flat-square&logo=linux&logoColor=black" alt="Linux Desktop" />
  <img src="https://img.shields.io/badge/Windows-Desktop-0078D6?style=flat-square&logo=windows&logoColor=white" alt="Windows Desktop" />
  <a href="desktop/run.py">
    <img src="https://img.shields.io/badge/Python-3.8%2B-3776AB?style=flat-square&logo=python&logoColor=white" alt="Python 3.8+" />
  </a>
  <a href="#why-local-only">
    <img src="https://img.shields.io/badge/Local%20LAN-No%20Cloud-6A1B9A?style=flat-square" alt="Local LAN Only" />
  </a>
</p>

---

## How to Run

### Android (Native App)

1. Download `DirectDrop-v2.2.0.apk` from [GitHub Releases](https://github.com/MGXARNAB/DirectDrop/releases/latest).
2. Install the APK (uninstall older debug builds first).
3. Connect to Wi-Fi or a hotspot and open the app.

## Desktop mode is currently in maintenance

## Features

- **Cross-Connect:** Native Android app, desktop PC Web UI/server, and `curl` CLI speak the same local protocol over Wi-Fi or hotspot.
- **LAN Discovery:** UDP broadcast (`41876`), multicast (`224.0.0.167:53317`), and a `/24` HTTP subnet scan fallback.
- **Local Security Controls:** Receive PIN / passcode (inspired by LocalSend), manual Accept/Decline prompts with selective file acceptance, Quick Save (`off` / `trusted` / `all`), QR code pairing, shared folder password, read-only mode, and IP approval. Built for trusted local networks and personal hotspots.
- **Shared Folders & Streaming:** Multi-root folder sharing, search, file type filters, HTTP `206 Partial Content` media playback, on-the-fly streaming ZIP downloads, drag-and-drop uploads, clipboard paste, and `curl` `GET` / `PUT` / `DELETE`.
- **Desktop Fullscreen & Auto-Detect:** Edge-to-edge fullscreen (`F11`) and automatic local server detection from GitHub Pages.

## Why Local-Only?

Cross-network P2P transfers (mobile data to Wi-Fi) need TURN relay servers to get past carrier firewalls and CGNAT, and running reliable TURN relays costs money. I don't have the budget for TURN servers right now and don't expect donations, so DirectDrop stays free and local-only at Wi-Fi/Ethernet speed.

## Repository Structure

```text
DirectDrop/
├── .github/workflows/     # GitHub Pages workflow (deploys desktop/web/)
├── android/               # Native Android app (Java / Android SDK)
│   ├── app/               # Source, resources, and assets/avatar.png
│   └── gradlew
├── desktop/               # Currently in maintenance
│   ├── directdrop_pc/     # HTTP server, discovery, drive, transfers, optional Tk UI
│   ├── web/               # Split Web UI (index.html, style.css, app.js, manifest, avatar)
│   ├── tests/             # Automated test suite
│   ├── run.py
│   ├── launch-linux.sh
│   ├── launch-windows.bat
│   ├── requirements.txt
│   └── README.md
├── LICENSE
└── README.md
```

## Changelog

- **v2.2.0:** Pipelined PC encryption/decryption with coalesced `DDE1` frames, `TCP_NODELAY` and 512 KB buffers, zero-copy native PC file picker, multi-interface PC discovery, fixed PC DirectStream (HTTP 206 close + remote peer streaming proxy), true Android 14–16 Monet dynamic colors (`values-v34`) + PC accent color switcher, live transfer ETA & progress bytes, one-tap clipboard send & link launcher, recent peers quick-reconnect, PC New Folder/Rename/Folder Upload + keyboard shortcuts, transfer retry, multi-select batch ZIP/delete, Android Basic Auth prompt for remote folders, appwide `Mb` / `Mb/s` units, and a debloated UI.
- **v2.1.2:** Pipelined Android transfer engine with 512 KB TCP buffers and WakeLock/WifiLock during transfers, Monet dynamic status indicator, DirectStream duplicate-list fix, `Mb/s` speed display, local `avatar.png` support, and desktop-only split PC Web UI.
- **v2.1.1:** Native Android APK, desktop Python server + fullscreen Web UI, auto desktop server detection, Receive PIN, selective file accept, and multicast/chunked-upload fixes.
- **v2.0.0:** Multi-root shared folders, recursive search, HTTP 206 media streaming, streaming ZIP downloads, drag-and-drop uploads, clipboard paste, `curl` CLI, password auth, read-only mode, and IP approval.
- **v1.4.1:** Live Wi-Fi device discovery, device renaming, and 1-tap connect invites.

## Credits

- **[SpotCast](https://github.com/Cyberkillert/SpotCast) & [matan-h/Transfer](https://github.com/matan-h/Transfer):** Shared folder browsing, HTTP 206 streaming, streaming ZIP downloads, IP approval, password protection, clipboard paste, and `curl` CLI.
- **[LocalSend](https://github.com/localsend/localsend):** Inspiration for LAN discovery, selective file acceptance, Quick Save, and Receive PIN / passcode protection.

## License

Licensed under [GPL-3.0](LICENSE).
