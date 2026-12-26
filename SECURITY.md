# DirectDrop Security Architecture

## Two Distinct Security Profiles

1. **Peer-to-Peer WebRTC Mode (GitHub Pages / Internet):**
   - **End-to-End Encrypted:** WebRTC DTLS transport + fresh ephemeral `X25519` per session + persistent non-extractable `Ed25519` (or `ECDSA P-256`) device identity in IndexedDB + `HKDF-SHA256` directional keys + 12-digit Safety Number.
   - **Per-Chunk AES-256-GCM + SHA-256 Root:** Every chunk uses a strictly monotonic 96-bit nonce and AAD (`dd-v3-chunk:<id>:<seq>:<total>:<isFinal>`), rejecting replayed, reordered, tampered, or truncated data, verified with a final SHA-256 digest root. Relays never see files or filenames.
2. **Local LAN Desktop Mode (`desktop/directdrop_lan.py`):**
   - **Unencrypted by default for maximum local Wi-Fi speed** (zero browser certificate warnings). Optional local TLS 1.3 is available via `--tls`.
   - Still enforces room passphrase hashing (`Argon2id`/`scrypt`), single-use 5-minute pairing codes, 30s rotating QR nonces, 5-attempt lockout, rate limits, No-Self-Join, receiver Accept/Decline prompts, non-overwriting disk saves, and strict static file whitelisting.

## No Self-Joining & Browser Limits

- Enforced across same-tab, cross-tab (`BroadcastChannel`), LAN server (`403 self-join-forbidden`), and the P2P cryptographic handshake.
- Reloading a host tab restores the host session without creating a duplicate peer.
- A web app cannot reliably recognize the same physical device across different browsers or private/incognito windows without invasive fingerprinting, which DirectDrop does not use.
