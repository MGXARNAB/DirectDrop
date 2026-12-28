# DirectDrop PC (v2.1.2)

Desktop-only local Wi-Fi file sharing server and Web UI for **Linux, Windows, and macOS**. Requires Python 3.8+ with no `pip install`.

> **PC Only:** This package and its Web UI are exclusively for desktop PCs (mobile browsers and Termux are blocked). On phones, use the native Android app (`DirectDrop-v2.1.2.apk`), which connects directly with DirectDrop PC over Wi-Fi.

## Run

| Mode | Command |
|---|---|
| **Linux / macOS** | `./launch-linux.sh` (add `--fullscreen` for edge-to-edge) |
| **Windows** | `launch-windows.bat` (or `python run.py --fullscreen`) |
| **Browser Tab** | `python3 run.py --browser` |
| **Headless Server** | `python3 run.py --headless --share ~/Downloads` |
| **Tkinter Window** | `python3 run.py --tk` |

## Credits
- **mgxarnab** (`@MGXARNAB` / `@aosp_arnab`) — Developer
- **SpotCast** (`Cyberkillert/SpotCast`) — Shared folders, HTTP 206 streaming, streaming ZIP, CLI
- **Transfer** (`matan-h/Transfer`) — Upstream LAN file server, IP approval, password auth, paste, `curl`
- **LocalSend** (`localsend/localsend`) — LAN discovery, selective accept, Quick Save, Receive PIN / passcode
- **License:** GPL-3.0
