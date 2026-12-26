# DirectDrop

Fast peer-to-peer and local-network file sharing with Material 3 Expressive UI and zero backend infrastructure.

## Modes

- **Peer-to-Peer Internet Mode (GitHub Pages):** Full end-to-end encryption (WebRTC DTLS + fresh ephemeral `X25519` + `Ed25519` mutual auth + 12-digit Safety Number + pipelined 8x parallel `AES-256-GCM` chunks + `SHA-256` root verification).
- **Local LAN Desktop Mode (`desktop/`):** Fast, unencrypted direct HTTP streaming over your local Wi-Fi/Ethernet (no self-signed certificate warnings, 1 MiB server pipe, 4 MiB TCP buffers, native browser downloads for >256 MiB files). Pass `--tls` if you ever want optional local TLS 1.3.

## Usage

### GitHub Pages (Encrypted P2P)
1. Upload the contents of `DirectDrop/` to a GitHub repository.
2. Enable **Settings -> Pages -> Deploy from a branch** (`main` / `/ (root)`).

### Desktop LAN (Linux & Windows)
- **Linux**: `python3 desktop/directdrop_lan.py` (or `chmod +x desktop/launch-linux.sh && ./desktop/launch-linux.sh`)
- **Windows**: Double-click `desktop\launch-windows.bat`
