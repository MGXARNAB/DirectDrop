<div align="center">

# DirectDrop

**Serverless peer-to-peer & high-speed local Wi-Fi file sharing.**  
Zero cloud storage · Zero build step · Zero dependencies

<p>
  <a href="https://mgxarnab.github.io/DirectDrop/">
    <img src="https://img.shields.io/badge/Launch_Web_App-GitHub_Pages-006398?style=for-the-badge&logo=githubpages&logoColor=white" alt="Launch Web App" />
  </a>
  <a href="https://github.com/MGXARNAB/DirectDrop/blob/main/LICENSE">
    <img src="https://img.shields.io/github/license/MGXARNAB/DirectDrop?style=for-the-badge&color=1E6B47" alt="GPL-3.0 License" />
  </a>
  <a href="https://github.com/MGXARNAB/DirectDrop/blob/main/SECURITY.md">
    <img src="https://img.shields.io/badge/Security-Policy-2D3135?style=for-the-badge&logo=github&logoColor=white" alt="Security Policy" />
  </a>
</p>

</div>

---

## Features

- **Internet P2P Mode (Web):** Serverless WebRTC with end-to-end encryption (`X25519` + `Ed25519` + `AES-256-GCM` + `SHA-256`).
- **Local LAN Mode (Desktop):** Unencrypted direct HTTP over Wi-Fi/Ethernet for maximum transfer speed with 1-tap connect.
- **Fast & Lightweight:** ~51 KB gzipped startup, offline-ready Material 3 UI, and zero external font/icon requests.
- **Safe by Default:** No self-joining, explicit receiver accept/decline, sanitized filenames, and auto-cleanup of failed transfers.

---

## Quick Start

### Web (Internet P2P)
Open **[https://mgxarnab.github.io/DirectDrop/](https://mgxarnab.github.io/DirectDrop/)** on both devices—no setup needed.

### Linux (Local LAN)
```bash
git clone https://github.com/MGXARNAB/DirectDrop.git
cd DirectDrop
python3 desktop/directdrop_lan.py
```
*(If your phone can't connect on Wi-Fi, allow the ports once: `sudo ufw allow 8765/tcp && sudo ufw allow 41876/udp`)*

### Windows (Local LAN)
Requires [Python 3](https://www.python.org/downloads/). Download and extract the repo, then double-click `desktop\launch-windows.bat` or run:
```bat
py -3 desktop\directdrop_lan.py
```

### Phone (Same Wi-Fi)
Start DirectDrop on your PC, open the `Phone/Wi-Fi` URL printed in the terminal (or scan the QR code), and tap **Connect**.

---

## Optional Flags

`--port <num>` (default `8765`) · `--tls` (enable local TLS 1.3) · `--no-browser` (headless/Termux)

---

## License

Licensed under the [GNU General Public License v3.0](./LICENSE).