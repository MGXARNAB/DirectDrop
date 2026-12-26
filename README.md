<div align="center">

# DirectDrop

Fast local Wi-Fi & hotspot file sharing. Zero accounts, zero cloud storage, zero external dependencies.

[![License](https://img.shields.io/github/license/MGXARNAB/DirectDrop?style=for-the-badge)](https://github.com/MGXARNAB/DirectDrop/blob/main/LICENSE)

</div>

## How It Works

DirectDrop runs on your local network via `desktop/directdrop_lan.py` (Python 3 standard library only):

- **Same Wi-Fi / Hotspot:** Start the server on your PC or phone (Termux), open the printed local URL or QR code on the second device, and connect with 1-tap discovery or a 6-digit code.
- **Optional TLS:** Pass `--tls` if you want local TLS 1.3 HTTPS (requires OpenSSL).

## Quick Start

### Linux / macOS
```bash
git clone https://github.com/MGXARNAB/DirectDrop.git
cd DirectDrop
python3 desktop/directdrop_lan.py
```

### Windows
Double-click `desktop\launch-windows.bat`, or run:
```bat
py -3 desktop\directdrop_lan.py
```

### Android (Termux)
```bash
python desktop/directdrop_lan.py --no-browser
```

## Security Notes

- Local-network device trust and no-self-join checks are enforced per session.
- See [`SECURITY.md`](./SECURITY.md) for details.
