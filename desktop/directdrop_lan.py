#!/usr/bin/env python3
"""DirectDrop local-network HTTP/SSE server and UDP discovery daemon."""

import argparse, base64, collections, gzip, hashlib, hmac, json, mimetypes, os, platform
import queue, re, secrets, shutil, socket, ssl, struct, subprocess, tempfile, threading, time
import ipaddress, urllib.parse, webbrowser, zipfile
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

ROOT_DIR = Path(__file__).resolve().parent.parent.resolve()
UDP_PORT = 41876
UDP_MAGIC = "DIRECTDROP_LAN_V4"
MULTICAST_GROUP = "224.0.0.167"
MULTICAST_PORT = 53317

PIPE_CHUNK_SIZE = 1024 * 1024
PIPE_MAX_CHUNKS = 16
MAX_FILE_BYTES = 2 * 1024 ** 3
MAX_JSON_BYTES = 16 * 1024
MAX_ROOMS = 32
MAX_PEERS_PER_ROOM = 4
MAX_CONCURRENT_STREAMS = 8
PAIR_TTL_SEC = 300.0
IDLE_TIMEOUT_SEC = 300.0
MAX_PAIR_ATTEMPTS = 5
RATE_WINDOW_SEC = 60.0
RATE_MAX_GENERAL = 120
RATE_MAX_JOIN = 15

ALLOWED_STATIC = {
    "/": ROOT_DIR / "index.html",
    "/index.html": ROOT_DIR / "index.html",
    "/css/tokens.css": ROOT_DIR / "css" / "tokens.css",
    "/css/components.css": ROOT_DIR / "css" / "components.css",
    "/css/layout.css": ROOT_DIR / "css" / "layout.css",
    "/js/boot.js": ROOT_DIR / "js" / "boot.js",
    "/js/app.js": ROOT_DIR / "js" / "app.js",
    "/js/env.js": ROOT_DIR / "js" / "env.js",
    "/js/motion.js": ROOT_DIR / "js" / "motion.js",
    "/js/p2p.js": ROOT_DIR / "js" / "p2p.js",
    "/js/qr.js": ROOT_DIR / "js" / "qr.js",
    "/js/security.js": ROOT_DIR / "js" / "security.js",
    "/js/transfer.js": ROOT_DIR / "js" / "transfer.js",
    "/js/drive.js": ROOT_DIR / "js" / "drive.js",
}

try:
    from argon2 import PasswordHasher as _Argon2Hasher
    _ARGON2 = _Argon2Hasher()
except Exception:
    _ARGON2 = None


def hash_passphrase(password: str) -> str:
    if not password:
        return ""
    if _ARGON2 is not None:
        return "argon2:" + _ARGON2.hash(password)
    salt = os.urandom(16)
    dk = hashlib.scrypt(password.encode("utf-8"), salt=salt, n=16384, r=8, p=1, dklen=32)
    return "scrypt:" + base64.b64encode(salt).decode("ascii") + ":" + base64.b64encode(dk).decode("ascii")


def verify_passphrase(stored: str, candidate: str) -> bool:
    if not stored and not candidate:
        return True
    if bool(stored) != bool(candidate):
        return False
    if stored.startswith("argon2:") and _ARGON2 is not None:
        try: return bool(_ARGON2.verify(stored[7:], candidate))
        except Exception: return False
    if stored.startswith("scrypt:"):
        try:
            _, b64_salt, b64_dk = stored.split(":", 2)
            salt = base64.b64decode(b64_salt)
            expected = base64.b64decode(b64_dk)
            actual = hashlib.scrypt(candidate.encode("utf-8"), salt=salt, n=16384, r=8, p=1, dklen=32)
            return hmac.compare_digest(expected, actual)
        except Exception:
            return False
    return False


def sanitize_filename(name: str) -> str:
    base = os.path.basename(name or "file")
    cleaned = re.sub(r'[\x00-\x1f\x7f"\\/:*?<>|]', "_", base).strip(" .")
    return (cleaned or "file")[:180]


def sanitize_text(val: str, max_len: int = 48, fallback: str = "Device") -> str:
    cleaned = re.sub(r"[\x00-\x1f\x7f]", "", str(val or "")).strip()
    return cleaned[:max_len] or fallback


def detect_lan_ip() -> str:
    targets = (
        ("1.1.1.1", 80),
        ("8.8.8.8", 80),
        ("192.168.1.1", 80),
        ("192.168.0.1", 80),
        ("192.168.43.1", 80),
        ("192.168.137.1", 80),
        ("10.255.255.255", 1),
    )
    for target in targets:
        try:
            with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
                s.connect(target)
                ip = s.getsockname()[0]
                if ip and not ip.startswith("127.") and not ip.startswith("169.254."):
                    return ip
        except OSError:
            continue
    try:
        for res in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ip = res[4][0]
            if ip and not ip.startswith("127.") and not ip.startswith("169.254."):
                return ip
    except OSError:
        pass
    if platform.system() == "Linux" and shutil.which("hostname"):
        try:
            out = subprocess.check_output(["hostname", "-I"], timeout=1.5, text=True)
            for token in out.split():
                if "." in token and not token.startswith("127.") and not token.startswith("169.254."):
                    return token
        except Exception:
            pass
    return "127.0.0.1"


def find_open_port(preferred: int = 8765) -> int:
    start = preferred if 1024 <= preferred <= 65500 else 8765
    for port in range(start, start + 20):
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
            try:
                s.bind(("0.0.0.0", port))
                return port
            except OSError:
                continue
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("0.0.0.0", 0))
        return s.getsockname()[1]


def generate_self_signed_tls(lan_ip: str) -> tuple[str, str] | None:
    openssl = shutil.which("openssl")
    if not openssl:
        return None
    tmpdir = Path(tempfile.mkdtemp(prefix="directdrop_tls_"))
    try: os.chmod(tmpdir, 0o700)
    except OSError: pass
    cert_path, key_path = tmpdir / "cert.pem", tmpdir / "key.pem"
    cmd = [
        openssl, "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1",
        "-keyout", str(key_path), "-out", str(cert_path), "-days", "30", "-nodes",
        "-subj", f"/CN={lan_ip}",
        "-addext", f"subjectAltName=IP:{lan_ip},IP:127.0.0.1,DNS:localhost",
    ]
    res = subprocess.run(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    if res.returncode == 0 and cert_path.exists() and key_path.exists():
        try: os.chmod(key_path, 0o600)
        except OSError: pass
        return str(cert_path), str(key_path)
    shutil.rmtree(tmpdir, ignore_errors=True)
    return None


class SlidingRateLimiter:
    def __init__(self) -> None:
        self.lock = threading.Lock()
        self.buckets: dict[str, collections.deque] = {}
        self._last_prune = time.monotonic()

    def allow(self, key: str, limit: int, window_sec: float = RATE_WINDOW_SEC) -> bool:
        now = time.monotonic()
        with self.lock:
            if now - self._last_prune > 60.0:
                self._last_prune = now
                stale = [k for k, d in self.buckets.items() if not d or now - d[-1] > window_sec * 2]
                for k in stale:
                    self.buckets.pop(k, None)
            dq = self.buckets.get(key)
            if dq is None:
                dq = collections.deque()
                self.buckets[key] = dq
            while dq and now - dq[0] > window_sec:
                dq.popleft()
            if len(dq) >= limit:
                return False
            dq.append(now)
            return True


class LanRoomHub:
    def __init__(self, pair_ttl_sec: float = PAIR_TTL_SEC, idle_timeout_sec: float = IDLE_TIMEOUT_SEC) -> None:
        self.lock = threading.Lock()
        self.pair_ttl_sec = pair_ttl_sec
        self.idle_timeout_sec = idle_timeout_sec
        self.rooms: dict[str, dict] = {}
        self.tokens: dict[str, tuple[str, str]] = {}
        self.streams: dict[str, dict] = {}
        self.nearby: dict[str, dict] = {}
        self.presence: dict[str, dict] = {}

    def authenticate_join(self, room_code: str, peer_id: str, role: str, device_id: str, host_session_id: str, qr_nonce: str, password: str, device_name: str = "LAN Device"):
        if not re.fullmatch(r"\d{6}", room_code):
            return None, (400, "invalid-code", "Room code must be 6 digits.")
        safe_peer = re.sub(r"[^a-zA-Z0-9_-]", "", peer_id)[:32]
        safe_dev = re.sub(r"[^a-zA-Z0-9_-]", "", device_id)[:64]
        if not safe_peer or len(safe_dev) < 16:
            return None, (400, "invalid-identity", "Valid device identity key is required.")
        if role not in ("host", "joiner"):
            return None, (400, "invalid-role", "Invalid role.")

        now = time.time()
        with self.lock:
            room = self.rooms.get(room_code)
            stored_hash = room["pass_hash"] if room else None

        if role == "host" and stored_hash is None:
            new_hash = hash_passphrase(password)
        elif stored_hash is not None:
            pass_ok = verify_passphrase(stored_hash, password)
        else:
            return None, (404, "room-not-found", "Room does not exist or expired.")

        token = secrets.token_urlsafe(32)
        with self.lock:
            room = self.rooms.get(room_code)
            if role == "host":
                if room is None:
                    if len(self.rooms) >= MAX_ROOMS:
                        return None, (429, "server-busy", "Maximum active rooms reached.")
                    room = {
                        "pass_hash": new_hash,
                        "host_device_id": safe_dev,
                        "host_name": sanitize_text(device_name, 48, "LAN Device"),
                        "host_session_id": host_session_id[:48],
                        "host_peer_id": safe_peer,
                        "expires_at": now + self.pair_ttl_sec,
                        "qr_nonces": [qr_nonce] if qr_nonce else [],
                        "pair_consumed": False,
                        "paired_devices": set(),
                        "failed_attempts": 0,
                        "peers": {},
                    }
                    self.rooms[room_code] = room
                else:
                    if not hmac.compare_digest(room["host_device_id"], safe_dev):
                        return None, (403, "room-taken", "Room code is already hosted by another device.")
                    old_host_pid = room.get("host_peer_id")
                    if old_host_pid and old_host_pid in room["peers"]:
                        old = room["peers"].pop(old_host_pid)
                        self.tokens.pop(old["token"], None)
                    room["host_peer_id"] = safe_peer
                    if qr_nonce:
                        room["qr_nonces"] = ([qr_nonce] + room["qr_nonces"])[:2]
            else:
                if room is None:
                    return None, (404, "room-not-found", "Room does not exist or expired.")
                if hmac.compare_digest(room["host_device_id"], safe_dev):
                    return None, (403, "self-join-forbidden", "You can't join your own room on this device.")
                is_reconnecting = safe_dev in room["paired_devices"]
                if not is_reconnecting:
                    if now > room["expires_at"]:
                        return None, (403, "code-expired", "Pairing code expired (5-minute limit).")
                    if room["failed_attempts"] >= MAX_PAIR_ATTEMPTS:
                        return None, (429, "too-many-attempts", "Too many failed pairing attempts. Code locked.")
                    if room["pair_consumed"]:
                        return None, (403, "code-used", "This single-use pairing code was already used.")
                    if not pass_ok:
                        room["failed_attempts"] += 1
                        return None, (403, "decrypt-failed", "Room passphrase did not match.")
                    if qr_nonce and room["qr_nonces"] and qr_nonce not in room["qr_nonces"]:
                        room["failed_attempts"] += 1
                        return None, (403, "qr-expired", "QR code expired (refreshes every 30s). Scan the latest QR.")
                    if len(room["peers"]) >= MAX_PEERS_PER_ROOM:
                        return None, (429, "room-full", "Room reached maximum peer limit.")
                    room["pair_consumed"] = True
                    room["paired_devices"].add(safe_dev)
                else:
                    if not pass_ok:
                        return None, (403, "decrypt-failed", "Room passphrase did not match.")
                    for old_pid in [pid for pid, p in room["peers"].items() if p["device_id"] == safe_dev]:
                        old_p = room["peers"].pop(old_pid, None)
                        if old_p:
                            self.tokens.pop(old_p["token"], None)

            room["peers"][safe_peer] = {
                "id": safe_peer, "role": role, "device_id": safe_dev,
                "token": token, "queue": queue.Queue(maxsize=96), "sse_active": False, "last_seen": now,
            }
            self.tokens[token] = (room_code, safe_peer)
            self._broadcast_peers_locked(room_code)
            return {"ok": True, "token": token, "expiresAt": int(room["expires_at"]), "hasPassphrase": bool(room["pass_hash"])}, None

    def update_qr_nonce(self, room_code: str, peer_id: str, qr_nonce: str) -> bool:
        if not qr_nonce or len(qr_nonce) > 64:
            return False
        with self.lock:
            room = self.rooms.get(room_code)
            if not room or room.get("host_peer_id") != peer_id:
                return False
            room["qr_nonces"] = ([qr_nonce] + room["qr_nonces"])[:2]
            return True

    def rotate_pairing(self, room_code: str, peer_id: str, qr_nonce: str) -> float | None:
        with self.lock:
            room = self.rooms.get(room_code)
            if not room or room.get("host_peer_id") != peer_id:
                return None
            room["expires_at"] = time.time() + self.pair_ttl_sec
            room["pair_consumed"] = False
            room["failed_attempts"] = 0
            if qr_nonce:
                room["qr_nonces"] = [qr_nonce]
            return room["expires_at"]

    def validate_token(self, token: str, room_code: str) -> str | None:
        if not token:
            return None
        with self.lock:
            entry = self.tokens.get(token)
            if not entry or not hmac.compare_digest(entry[0], room_code):
                return None
            room = self.rooms.get(room_code)
            if not room or entry[1] not in room["peers"]:
                return None
            room["peers"][entry[1]]["last_seen"] = time.time()
            return entry[1]

    def attach_sse(self, room_code: str, peer_id: str, token: str) -> queue.Queue | None:
        with self.lock:
            entry = self.tokens.get(token)
            if not entry or entry != (room_code, peer_id):
                return None
            room = self.rooms.get(room_code)
            if not room or peer_id not in room["peers"]:
                return None
            peer = room["peers"][peer_id]
            peer["sse_active"] = True
            peer["last_seen"] = time.time()
            self._broadcast_peers_locked(room_code)
            return peer["queue"]

    def detach_sse(self, room_code: str, peer_id: str, token: str) -> None:
        with self.lock:
            room = self.rooms.get(room_code)
            if not room or peer_id not in room["peers"]:
                return
            peer = room["peers"][peer_id]
            if peer["token"] != token:
                return
            peer["sse_active"] = False
            peer["last_seen"] = time.time()

        def reaper():
            time.sleep(8.0)
            with self.lock:
                room = self.rooms.get(room_code)
                if not room or peer_id not in room["peers"]:
                    return
                peer = room["peers"][peer_id]
                if peer["token"] == token and not peer["sse_active"]:
                    self._remove_peer_locked(room_code, peer_id)

        threading.Thread(target=reaper, daemon=True).start()

    def leave_room(self, room_code: str, peer_id: str) -> None:
        with self.lock:
            self._remove_peer_locked(room_code, peer_id)

    def reap_idle_peers(self) -> None:
        now = time.time()
        with self.lock:
            for rcode in list(self.rooms.keys()):
                room = self.rooms.get(rcode)
                if not room:
                    continue
                idle_pids = [pid for pid, p in room["peers"].items() if now - p["last_seen"] > self.idle_timeout_sec]
                for pid in idle_pids:
                    self._remove_peer_locked(rcode, pid)

    def _remove_peer_locked(self, room_code: str, peer_id: str) -> None:
        room = self.rooms.get(room_code)
        if not room:
            return
        peer = room["peers"].pop(peer_id, None)
        if peer:
            self.tokens.pop(peer["token"], None)
        if not room["peers"]:
            self.rooms.pop(room_code, None)
        else:
            self._broadcast_peers_locked(room_code)

    def _broadcast_peers_locked(self, room_code: str) -> None:
        room = self.rooms.get(room_code)
        if not room:
            return
        payload = [{"id": p["id"], "role": p["role"]} for p in room["peers"].values()]
        for p in room["peers"].values():
            try: p["queue"].put_nowait(("peers", payload))
            except queue.Full: pass

    def relay_signal(self, room_code: str, from_peer: str, to_peer: str, payload: object) -> bool:
        with self.lock:
            room = self.rooms.get(room_code)
            if not room or from_peer not in room["peers"]:
                return False
            room["peers"][from_peer]["last_seen"] = time.time()
            target = room["peers"].get(to_peer)
            if not target:
                return False
            try:
                target["queue"].put_nowait(("signal", {"from": from_peer, "payload": payload}))
                return True
            except queue.Full:
                return False

    def create_opaque_stream(self, room_code: str, transfer_id: str, sender_id: str, cipher_size: int, filename: str = "file", target_peer_id: str = "") -> dict | None:
        with self.lock:
            if len(self.streams) >= MAX_CONCURRENT_STREAMS:
                return None
            room = self.rooms.get(room_code)
            if not room:
                return None
            if target_peer_id:
                receivers = [target_peer_id] if (target_peer_id in room["peers"] and target_peer_id != sender_id) else []
            else:
                receivers = [pid for pid in room["peers"] if pid != sender_id]
            if not receivers:
                return None
            slots = {}
            for rpid in receivers:
                ticket = secrets.token_urlsafe(24)
                slots[ticket] = {"peer_id": rpid, "queue": queue.Queue(maxsize=PIPE_MAX_CHUNKS), "claimed": False, "done": False, "done_ev": threading.Event()}
                try:
                    room["peers"][rpid]["queue"].put_nowait(("stream", {"id": transfer_id, "from": sender_id, "ticket": ticket}))
                except queue.Full:
                    pass
            st = {
                "id": transfer_id, "room": room_code, "size": cipher_size, "name": sanitize_filename(filename), "slots": slots,
                "any_ready": threading.Event(), "all_ready": threading.Event(), "canceled": threading.Event(),
            }
            self.streams[f"{room_code}:{transfer_id}"] = st
            return st

    def claim_stream_slot(self, room_code: str, transfer_id: str, ticket: str):
        with self.lock:
            st = self.streams.get(f"{room_code}:{transfer_id}")
            if not st or not ticket:
                return None
            matched = None
            for t, slot in st["slots"].items():
                if hmac.compare_digest(t, ticket):
                    matched = slot
                    break
            if not matched or matched["claimed"]:
                return None
            matched["claimed"] = True
            st["any_ready"].set()
            if all(s["claimed"] for s in st["slots"].values()):
                st["all_ready"].set()
            return st, matched

    def touch_peer(self, room_code: str, peer_id: str) -> None:
        with self.lock:
            room = self.rooms.get(room_code)
            if room and peer_id in room["peers"]:
                room["peers"][peer_id]["last_seen"] = time.time()

    def mark_slot_done(self, room_code: str, transfer_id: str, slot: dict) -> None:
        with self.lock:
            slot["done"] = True
            slot["done_ev"].set()
            st = self.streams.get(f"{room_code}:{transfer_id}")
            if st and all(s["done"] or not s["claimed"] for s in st["slots"].values()):
                self.streams.pop(f"{room_code}:{transfer_id}", None)

    def cancel_stream(self, room_code: str, transfer_id: str) -> None:
        with self.lock:
            st = self.streams.get(f"{room_code}:{transfer_id}")
            if st:
                st["canceled"].set()
                for slot in st["slots"].values():
                    try: slot["queue"].put_nowait(None)
                    except queue.Full: pass
            room = self.rooms.get(room_code)
            if room:
                for p in room["peers"].values():
                    try: p["queue"].put_nowait(("cancel", {"id": transfer_id}))
                    except queue.Full: pass

    def remove_stream(self, room_code: str, transfer_id: str) -> None:
        with self.lock:
            self.streams.pop(f"{room_code}:{transfer_id}", None)

    def register_presence(self, peer_id: str, device_id: str, name: str, device_type: str, os_name: str, browser: str) -> dict:
        safe_pid = re.sub(r"[^a-zA-Z0-9_-]", "", peer_id)[:32]
        safe_dev = re.sub(r"[^a-zA-Z0-9_-]", "", device_id)[:64]
        if not safe_pid or len(safe_dev) < 8:
            return None
        safe_type = device_type if device_type in ("mobile", "desktop") else "desktop"
        now = time.time()
        with self.lock:
            existing = self.presence.get(safe_pid)
            q = existing["queue"] if existing else queue.Queue(maxsize=64)
            self.presence[safe_pid] = {
                "id": safe_pid,
                "deviceId": safe_dev,
                "name": sanitize_text(name, 48, "LAN Device"),
                "deviceType": safe_type,
                "os": sanitize_text(os_name, 24, ""),
                "browser": sanitize_text(browser, 24, ""),
                "queue": q,
                "last_seen": now,
            }
            self._broadcast_presence_locked()
            return self.presence[safe_pid]

    def attach_presence_sse(self, peer_id: str) -> queue.Queue | None:
        safe_pid = re.sub(r"[^a-zA-Z0-9_-]", "", peer_id)[:32]
        with self.lock:
            entry = self.presence.get(safe_pid)
            if not entry:
                return None
            entry["last_seen"] = time.time()
            snapshot = self._presence_snapshot_locked()
            try: entry["queue"].put_nowait(("devices", snapshot))
            except queue.Full: pass
            return entry["queue"]

    def remove_presence(self, peer_id: str) -> None:
        safe_pid = re.sub(r"[^a-zA-Z0-9_-]", "", peer_id)[:32]
        with self.lock:
            if self.presence.pop(safe_pid, None) is not None:
                self._broadcast_presence_locked()

    def touch_presence(self, peer_id: str) -> None:
        safe_pid = re.sub(r"[^a-zA-Z0-9_-]", "", peer_id)[:32]
        with self.lock:
            entry = self.presence.get(safe_pid)
            if entry:
                entry["last_seen"] = time.time()

    def send_presence_invite(self, from_peer: str, to_peer: str, room_code: str, qr_nonce: str = "") -> bool:
        if not re.fullmatch(r"\d{6}", room_code):
            return False
        with self.lock:
            sender = self.presence.get(from_peer)
            target = self.presence.get(to_peer)
            if not sender or not target:
                return False
            sender["last_seen"] = time.time()
            payload = {
                "fromPeer": sender["id"],
                "fromDeviceId": sender["deviceId"],
                "fromName": sender["name"],
                "fromType": sender["deviceType"],
                "roomCode": room_code,
                "qrNonce": str(qr_nonce or "")[:64],
            }
            try:
                target["queue"].put_nowait(("invite", payload))
                return True
            except queue.Full:
                return False

    def list_presence_devices(self) -> list[dict]:
        with self.lock:
            return self._presence_snapshot_locked()

    def _presence_snapshot_locked(self) -> list[dict]:
        now = time.time()
        stale = [pid for pid, p in self.presence.items() if now - p["last_seen"] > 60.0]
        for pid in stale:
            self.presence.pop(pid, None)
        return [
            {
                "id": p["id"],
                "deviceId": p["deviceId"],
                "name": p["name"],
                "deviceType": p["deviceType"],
                "os": p["os"],
                "browser": p["browser"],
            }
            for p in self.presence.values()
        ]

    def _broadcast_presence_locked(self) -> None:
        snap = self._presence_snapshot_locked()
        for p in self.presence.values():
            try: p["queue"].put_nowait(("devices", snap))
            except queue.Full: pass

    def update_nearby(self, src_ip: str, info: dict) -> None:
        try:
            port = int(info.get("port", 0))
            if not (1024 <= port <= 65535):
                return
        except (TypeError, ValueError):
            return
        with self.lock:
            self.nearby[f"{src_ip}:{port}"] = {
                "name": sanitize_text(info.get("name"), 48, "Desktop"),
                "os": sanitize_text(info.get("os"), 24, "Unknown"),
                "ip": src_ip, "port": port, "encrypted": bool(info.get("encrypted")), "seen": time.time(),
            }

    def get_nearby(self, self_ip: str, self_port: int) -> list[dict]:
        now = time.time()
        with self.lock:
            for k in [k for k, v in self.nearby.items() if now - v["seen"] > 10.0]:
                self.nearby.pop(k, None)
            return [
                {"name": v["name"], "os": v["os"], "ip": v["ip"], "port": v["port"], "encrypted": v["encrypted"]}
                for v in self.nearby.values()
                if not (v["ip"] == self_ip and v["port"] == self_port)
            ]


    def list_open_rooms(self) -> list[dict]:
        now = time.time()
        with self.lock:
            out = []
            for code, room in self.rooms.items():
                if now > room["expires_at"] or room["pair_consumed"] or room["failed_attempts"] >= MAX_PAIR_ATTEMPTS:
                    continue
                if len(room["peers"]) >= MAX_PEERS_PER_ROOM:
                    continue
                out.append({
                    "code": code,
                    "hostName": room.get("host_name") or "LAN Device",
                    "hostDeviceId": room["host_device_id"],
                    "locked": bool(room["pass_hash"]),
                    "qrNonce": room["qr_nonces"][0] if room["qr_nonces"] else "",
                })
            return out

def start_background_tasks(hub: LanRoomHub, ip: str, port: int, device_name: str, os_name: str, encrypted: bool, stop_ev: threading.Event):
    beacon = json.dumps({
        "magic": UDP_MAGIC, "alias": device_name, "name": device_name,
        "os": os_name, "deviceType": "desktop", "port": port,
        "protocol": "https" if encrypted else "http", "encrypted": encrypted,
    }).encode("utf-8")

    def broadcaster():
        try:
            with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
                s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
                try: s.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_TTL, 2)
                except OSError: pass
                while not stop_ev.is_set():
                    targets = [("255.255.255.255", UDP_PORT), (MULTICAST_GROUP, MULTICAST_PORT)]
                    parts = ip.split(".")
                    if len(parts) == 4 and parts[0] != "127":
                        targets.append((f"{parts[0]}.{parts[1]}.{parts[2]}.255", UDP_PORT))
                    for dst in targets:
                        try: s.sendto(beacon, dst)
                        except OSError: pass
                    stop_ev.wait(3.0)
        except OSError: pass

    def _listen_udp(listen_port: int, multicast_group: str | None = None):
        try:
            with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
                s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
                try: s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEPORT, 1)
                except (AttributeError, OSError): pass
                s.settimeout(1.0)
                s.bind(("", listen_port))
                if multicast_group:
                    try:
                        mreq = struct.pack("4s4s", socket.inet_aton(multicast_group), socket.inet_aton("0.0.0.0"))
                        s.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, mreq)
                    except OSError: pass
                while not stop_ev.is_set():
                    try:
                        data, addr = s.recvfrom(2048)
                        msg = json.loads(data.decode("utf-8", errors="ignore"))
                        if isinstance(msg, dict) and addr and addr[0]:
                            if msg.get("magic") == UDP_MAGIC:
                                hub.update_nearby(addr[0], msg)
                            elif msg.get("alias") and msg.get("port"):
                                # Interoperate with LocalSend v2 multicast announcements on 224.0.0.167:53317
                                hub.update_nearby(addr[0], {
                                    "name": f"{msg.get('alias')} (LocalSend)",
                                    "os": msg.get("deviceModel") or msg.get("deviceType") or "LocalSend",
                                    "port": msg.get("port"),
                                    "encrypted": msg.get("protocol") == "https",
                                })
                    except (socket.timeout, ValueError, OSError):
                        continue
        except OSError: pass

    def idle_reaper():
        while not stop_ev.is_set():
            stop_ev.wait(15.0)
            hub.reap_idle_peers()

    threading.Thread(target=broadcaster, daemon=True).start()
    threading.Thread(target=_listen_udp, args=(UDP_PORT, None), daemon=True).start()
    threading.Thread(target=_listen_udp, args=(MULTICAST_PORT, MULTICAST_GROUP), daemon=True).start()
    threading.Thread(target=idle_reaper, daemon=True).start()




ALREADY_COMPRESSED_EXTS = frozenset({
    "zip", "rar", "7z", "gz", "xz", "bz2", "zst", "apk", "jar",
    "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "avif",
    "mp3", "m4a", "aac", "ogg", "oga", "opus", "flac", "wma",
    "mp4", "m4v", "mkv", "mov", "webm", "avi", "3gp", "wmv", "pdf",
})

MEDIA_MIME_MAP = {
    "mp4": "video/mp4", "m4v": "video/mp4", "webm": "video/webm", "ogv": "video/ogg",
    "mov": "video/quicktime", "mkv": "video/x-matroska", "avi": "video/x-msvideo",
    "3gp": "video/3gpp", "wmv": "video/x-ms-wmv", "mpeg": "video/mpeg", "mpg": "video/mpeg",
    "ts": "video/mp2t", "flv": "video/x-flv",
    "mp3": "audio/mpeg", "m4a": "audio/mp4", "aac": "audio/aac", "wav": "audio/wav",
    "flac": "audio/flac", "ogg": "audio/ogg", "oga": "audio/ogg", "opus": "audio/opus",
    "jpg": "image/jpeg", "jpeg": "image/jpeg", "png": "image/png", "gif": "image/gif",
    "webp": "image/webp", "avif": "image/avif", "bmp": "image/bmp", "ico": "image/x-icon",
}

ACTIVE_CONTENT_EXTS = frozenset({"svg", "svgz", "html", "htm", "xhtml", "xml", "js", "mjs"})


def is_loopback_ip(ip_str: str) -> bool:
    raw = (ip_str or "").strip()
    if raw.startswith("::ffff:"):
        raw = raw[7:]
    try:
        return ipaddress.ip_address(raw).is_loopback
    except ValueError:
        return raw in ("127.0.0.1", "::1", "localhost")


def normalize_client_ip(ip_str: str) -> str:
    raw = (ip_str or "").strip()
    return raw[7:] if raw.startswith("::ffff:") else raw


def classify_file_kind(name: str, is_dir: bool) -> tuple[str, str]:
    if is_dir:
        return "folder", "inode/directory"
    ext = name.rsplit(".", 1)[-1].lower() if "." in name else ""
    if ext in ACTIVE_CONTENT_EXTS:
        return "doc", "application/octet-stream"
    mime = MEDIA_MIME_MAP.get(ext) or (mimetypes.guess_type(name)[0] or "application/octet-stream")
    if mime.startswith("video/"):
        return "video", mime
    if mime.startswith("audio/"):
        return "audio", mime
    if mime.startswith("image/"):
        return "image", mime
    if ext in ("zip", "rar", "7z", "tar", "gz", "xz", "bz2", "apk"):
        return "archive", mime
    if ext in ("pdf", "txt", "md", "json", "csv", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "log", "py", "css", "kt"):
        return "doc", mime
    return "file", mime


def friendly_ua_name(ua: str) -> str:
    s = ua or ""
    if not s:
        return "Unknown device"
    if "curl" in s.lower():
        return "CLI (curl)"
    m = re.search(r"Android[^;)]*;\s*([^;)]+)", s, re.I)
    if "android" in s.lower():
        model = m.group(1).strip() if m else ""
        return f"{model} (Android)" if model and model.lower() != "k" else "Android device"
    if "iphone" in s.lower():
        return "iPhone"
    if "ipad" in s.lower():
        return "iPad"
    if "windows" in s.lower():
        return "Windows PC"
    if "macintosh" in s.lower() or "mac os" in s.lower():
        return "Mac"
    if "linux" in s.lower():
        return "Linux device"
    return "LAN device"


class ClientAccessManager:
    ACTIVE_WINDOW_SEC = 60.0

    def __init__(self, ip_approve: bool = False) -> None:
        self.lock = threading.Lock()
        self.ip_approve_enabled = ip_approve
        self.clients: dict[str, dict] = {}

    def check_and_touch(self, raw_ip: str, user_agent: str) -> tuple[bool, str]:
        ip = normalize_client_ip(raw_ip)
        if is_loopback_ip(ip):
            return True, "allowed"
        now = time.time()
        name = friendly_ua_name(user_agent)
        with self.lock:
            rec = self.clients.get(ip)
            if rec is None:
                status = "pending" if self.ip_approve_enabled else "allowed"
                rec = {"ip": ip, "name": name, "status": status, "last_seen": now}
                self.clients[ip] = rec
            else:
                rec["last_seen"] = now
                if user_agent:
                    rec["name"] = name
            if rec["status"] == "blocked":
                return False, "blocked"
            if self.ip_approve_enabled and rec["status"] != "allowed":
                rec["status"] = "pending"
                return False, "pending"
            return True, "allowed"

    def set_ip_approve(self, enabled: bool) -> None:
        with self.lock:
            self.ip_approve_enabled = bool(enabled)

    def set_client_status(self, ip: str, action: str) -> bool:
        clean_ip = normalize_client_ip(ip)
        if not clean_ip or is_loopback_ip(clean_ip):
            return False
        now = time.time()
        with self.lock:
            rec = self.clients.get(clean_ip)
            if rec is None:
                rec = {"ip": clean_ip, "name": "LAN device", "status": "allowed", "last_seen": now}
                self.clients[clean_ip] = rec
            if action in ("allow", "unblock"):
                rec["status"] = "allowed"
            elif action == "block":
                rec["status"] = "blocked"
            else:
                return False
            rec["last_seen"] = now
            return True

    def list_clients(self) -> dict:
        now = time.time()
        with self.lock:
            stale = [
                ip for ip, r in self.clients.items()
                if (now - r["last_seen"] > self.ACTIVE_WINDOW_SEC) and r["status"] == "allowed"
            ]
            for ip in stale:
                self.clients.pop(ip, None)
            rows = [
                {"ip": r["ip"], "name": r["name"], "status": r["status"]}
                for r in sorted(self.clients.values(), key=lambda x: (x["status"] != "pending", x["ip"]))
            ]
            return {"ipApprove": self.ip_approve_enabled, "clients": rows}


class SharedDriveManager:
    def __init__(self, initial_dirs: list[str], password: str = "", read_only: bool = False) -> None:
        self.lock = threading.Lock()
        self.roots: list[tuple[str, Path]] = []
        self.pass_hash = hash_passphrase(password) if password else ""
        self.read_only = read_only
        for d in initial_dirs:
            self.add_root(d)

    def has_password(self) -> bool:
        return bool(self.pass_hash)

    def check_basic_auth(self, auth_header: str) -> bool:
        if not self.pass_hash:
            return True
        if not auth_header or not auth_header.startswith("Basic "):
            return False
        try:
            decoded = base64.b64decode(auth_header[6:].strip()).decode("utf-8", errors="ignore")
            password = decoded.split(":", 1)[1] if ":" in decoded else decoded
            return verify_passphrase(self.pass_hash, password)
        except Exception:
            return False

    def add_root(self, raw_dir: str) -> tuple[str | None, str | None]:
        raw = (raw_dir or "").strip()
        if not raw:
            return None, "Folder path is empty."
        try:
            resolved = Path(raw).expanduser().resolve(strict=True)
        except OSError:
            return None, f"Folder does not exist: {raw}"
        if not resolved.is_dir():
            return None, f"Not a directory: {raw}"
        with self.lock:
            for existing_name, existing_path in self.roots:
                if existing_path == resolved:
                    return existing_name, None
            base_name = sanitize_filename(resolved.name or "Shared")
            used = {n for n, _ in self.roots}
            name = base_name
            idx = 2
            while name in used:
                name = f"{base_name} ({idx})"
                idx += 1
            self.roots.append((name, resolved))
            return name, None

    def remove_root(self, name: str) -> bool:
        with self.lock:
            before = len(self.roots)
            self.roots = [(n, p) for n, p in self.roots if n != name]
            return len(self.roots) != before

    def list_roots(self) -> list[dict]:
        with self.lock:
            snapshot = list(self.roots)
        out = []
        for name, path in snapshot:
            if not path.is_dir():
                continue
            count = 0
            try:
                with os.scandir(path) as it:
                    for _ in it:
                        count += 1
            except OSError:
                pass
            out.append({"name": name, "count": count})
        return out

    def resolve_path(self, virtual_path: str, allow_missing: bool = False) -> tuple[str, Path, Path, str] | None:
        norm = (virtual_path or "").replace("\\", "/").strip("/")
        with self.lock:
            snapshot = list(self.roots)
        if not snapshot or not norm:
            return None
        parts = [p for p in norm.split("/") if p]
        if any(p in (".", "..") for p in parts):
            return None
        root_name = None
        root_path = None
        rel_parts: list[str] = []
        for n, p in snapshot:
            if parts[0] == n:
                root_name, root_path = n, p
                rel_parts = parts[1:]
                break
        if root_path is None:
            if len(snapshot) == 1:
                root_name, root_path = snapshot[0]
                rel_parts = parts
            else:
                return None
        safe_rel = [sanitize_filename(seg) for seg in rel_parts]
        candidate = root_path.joinpath(*safe_rel) if safe_rel else root_path
        try:
            resolved = candidate.resolve(strict=not allow_missing)
        except OSError:
            return None
        if not resolved.is_relative_to(root_path):
            return None
        clean_vpath = root_name if not safe_rel else f"{root_name}/" + "/".join(safe_rel)
        return root_name, root_path, resolved, clean_vpath

    def list_entries(self, virtual_path: str = "", query: str = "") -> dict | None:
        q = (query or "").strip().lower()
        with self.lock:
            snapshot = list(self.roots)
        if q:
            results = []
            for rname, rpath in snapshot:
                if not rpath.is_dir():
                    continue
                for dirpath, dirnames, filenames in os.walk(rpath, followlinks=False):
                    dirnames[:] = [d for d in dirnames if not d.startswith(".")]
                    base_p = Path(dirpath)
                    for fname in filenames:
                        if fname.startswith(".") or q not in fname.lower():
                            continue
                        fp = base_p / fname
                        try:
                            rfp = fp.resolve(strict=True)
                            if not rfp.is_relative_to(rpath):
                                continue
                            st = rfp.stat()
                        except OSError:
                            continue
                        rel = rfp.relative_to(rpath).as_posix()
                        kind, mime = classify_file_kind(fname, False)
                        results.append({
                            "name": fname,
                            "path": f"{rname}/{rel}",
                            "size": st.st_size,
                            "mtime": int(st.st_mtime * 1000),
                            "kind": kind,
                            "mime": mime,
                        })
                        if len(results) >= 300:
                            break
                    if len(results) >= 300:
                        break
            results.sort(key=lambda x: x["name"].lower())
            return {"path": "", "query": query, "entries": results}

        if not virtual_path.strip("/"):
            if len(snapshot) == 1:
                virtual_path = snapshot[0][0]
            else:
                entries = []
                for rname, rpath in snapshot:
                    if not rpath.is_dir():
                        continue
                    try:
                        st = rpath.stat()
                        mtime = int(st.st_mtime * 1000)
                    except OSError:
                        mtime = 0
                    entries.append({
                        "name": rname, "path": rname, "size": 0,
                        "mtime": mtime, "kind": "folder", "mime": "inode/directory",
                    })
                return {"path": "", "entries": entries}

        res = self.resolve_path(virtual_path)
        if not res:
            return None
        root_name, root_path, target, clean_vpath = res
        if not target.is_dir():
            return None

        folders = []
        files = []
        try:
            with os.scandir(target) as it:
                for entry in it:
                    if entry.name.startswith("."):
                        continue
                    try:
                        resolved_child = Path(entry.path).resolve(strict=True)
                        if not resolved_child.is_relative_to(root_path):
                            continue
                        st = entry.stat(follow_symlinks=True)
                    except OSError:
                        continue
                    is_dir = entry.is_dir(follow_symlinks=True)
                    rel = f"{clean_vpath}/{entry.name}"
                    kind, mime = classify_file_kind(entry.name, is_dir)
                    item = {
                        "name": entry.name,
                        "path": rel,
                        "size": 0 if is_dir else st.st_size,
                        "mtime": int(st.st_mtime * 1000),
                        "kind": kind,
                        "mime": mime,
                    }
                    (folders if is_dir else files).append(item)
        except OSError:
            return None

        folders.sort(key=lambda x: x["name"].lower())
        files.sort(key=lambda x: x["name"].lower())
        return {"path": clean_vpath, "entries": folders + files}

    def collect_zip_items(self, paths: list[str] | None, folder_path: str = "") -> list[tuple[str, Path]]:
        items: list[tuple[str, Path]] = []
        seen: set[Path] = set()

        def add_target(vpath: str) -> None:
            res = self.resolve_path(vpath)
            if not res:
                return
            rname, rpath, target, clean_vpath = res
            if target.is_file():
                if target not in seen:
                    seen.add(target)
                    items.append((clean_vpath, target))
            elif target.is_dir():
                for dp, dns, fns in os.walk(target, followlinks=False):
                    dns[:] = [d for d in dns if not d.startswith(".")]
                    base_p = Path(dp)
                    for fn in fns:
                        if fn.startswith("."):
                            continue
                        fp = base_p / fn
                        try:
                            rfp = fp.resolve(strict=True)
                        except OSError:
                            continue
                        if not rfp.is_relative_to(rpath) or not rfp.is_file() or rfp in seen:
                            continue
                        seen.add(rfp)
                        arc = f"{rname}/{rfp.relative_to(rpath).as_posix()}"
                        items.append((arc, rfp))

        if paths:
            for p in paths[:2000]:
                add_target(str(p))
        elif folder_path.strip("/"):
            add_target(folder_path)
        else:
            with self.lock:
                rnames = [n for n, _ in self.roots]
            for rn in rnames:
                add_target(rn)
        return items

    def pick_unique_target(self, parent_dir: Path, raw_name: str) -> Path:
        clean = sanitize_filename(raw_name)
        dot = clean.rfind(".")
        stem, ext = (clean[:dot], clean[dot:]) if dot > 0 else (clean, "")
        candidate = parent_dir / clean
        idx = 1
        while candidate.exists() and idx < 10000:
            candidate = parent_dir / f"{stem} ({idx}){ext}"
            idx += 1
        return candidate

    def prepare_upload_target(self, folder_vpath: str, rel_filename: str, overwrite: bool = False) -> tuple[Path | None, str | None]:
        if self.read_only:
            return None, "Shared drive is read-only."
        with self.lock:
            snapshot = list(self.roots)
        if not snapshot:
            return None, "No shared folder is configured."
        target_folder_vpath = folder_vpath.strip("/") or snapshot[0][0]
        res = self.resolve_path(target_folder_vpath)
        if not res:
            return None, "Shared folder not found."
        _, root_path, parent_dir, _ = res
        if not parent_dir.is_dir():
            return None, "Upload destination is not a folder."
        parts = [p for p in (rel_filename or "upload").replace("\\", "/").split("/") if p]
        if not parts or any(p in (".", "..") for p in parts):
            return None, "Invalid filename."
        sub_dirs = [sanitize_filename(p) for p in parts[:-1]]
        cur = parent_dir
        for sd in sub_dirs:
            nxt = cur / sd
            nxt.mkdir(exist_ok=True)
            resolved_nxt = nxt.resolve(strict=True)
            if not resolved_nxt.is_relative_to(root_path):
                return None, "Invalid upload path."
            cur = resolved_nxt
        final_name = sanitize_filename(parts[-1])
        target = (cur / final_name) if overwrite else self.pick_unique_target(cur, final_name)
        if not target.resolve(strict=False).is_relative_to(root_path):
            return None, "Invalid upload destination."
        return target, None

    def delete_paths(self, paths: list[str]) -> tuple[int, list[str]]:
        if self.read_only:
            return 0, ["Shared drive is read-only."]
        deleted = 0
        errors = []
        for p in paths:
            res = self.resolve_path(str(p))
            if not res:
                errors.append(f"Not found: {p}")
                continue
            _, root_path, target, _ = res
            if target == root_path:
                errors.append("Cannot delete a shared root folder.")
                continue
            try:
                if target.is_dir():
                    shutil.rmtree(target)
                else:
                    target.unlink()
                deleted += 1
            except OSError as exc:
                errors.append(f"Failed to delete {target.name}: {exc.strerror or exc}")
        return deleted, errors


class _ChunkedStreamWriter:
    """Streams non-seekable bytes (such as ZipFile output) using HTTP/1.1 chunked encoding."""
    def __init__(self, wfile) -> None:
        self.wfile = wfile
        self.pos = 0

    def write(self, data: bytes) -> int:
        if not data:
            return 0
        mv = memoryview(data)
        self.wfile.write(f"{len(mv):X}\r\n".encode("ascii"))
        self.wfile.write(mv)
        self.wfile.write(b"\r\n")
        self.pos += len(mv)
        return len(mv)

    def tell(self) -> int:
        return self.pos

    def flush(self) -> None:
        self.wfile.flush()

    def finish(self) -> None:
        self.wfile.write(b"0\r\n\r\n")
        self.wfile.flush()


class StaticAssetCache:
    """In-memory static asset cache keyed by mtime with gzip and ETag."""
    def __init__(self) -> None:
        self.lock = threading.Lock()
        self.entries: dict[Path, tuple[int, int, bytes, bytes, str, str]] = {}

    def get(self, resolved: Path):
        st = resolved.stat()
        mtime_ns, size = st.st_mtime_ns, st.st_size
        with self.lock:
            cached = self.entries.get(resolved)
            if cached and cached[0] == mtime_ns and cached[1] == size:
                return cached[2], cached[3], cached[4], cached[5]
        raw = resolved.read_bytes()
        gz = gzip.compress(raw, compresslevel=6) if len(raw) >= 512 else raw
        etag = f'"{hashlib.sha256(raw).hexdigest()[:16]}"'
        ctype = {
            ".js": "application/javascript; charset=utf-8",
            ".css": "text/css; charset=utf-8",
            ".html": "text/html; charset=utf-8",
        }.get(resolved.suffix, mimetypes.guess_type(str(resolved))[0] or "text/plain; charset=utf-8")
        with self.lock:
            self.entries[resolved] = (mtime_ns, size, raw, gz, etag, ctype)
        return raw, gz, etag, ctype


class FastDualStackHTTPServer(ThreadingHTTPServer):
    """Dual-stack ThreadingHTTPServer; defers TLS handshake to worker threads."""
    allow_reuse_address = True
    daemon_threads = True
    request_queue_size = 64

    def __init__(self, port: int, handler_cls, ssl_context: ssl.SSLContext | None = None):
        self._ssl_ctx = ssl_context
        try:
            self.address_family = socket.AF_INET6
            super().__init__(("::", port), handler_cls, bind_and_activate=False)
            self.socket.setsockopt(socket.IPPROTO_IPV6, socket.IPV6_V6ONLY, 0)
            self.server_bind()
            self.server_activate()
        except OSError:
            self.address_family = socket.AF_INET
            super().__init__(("0.0.0.0", port), handler_cls)

    def process_request_thread(self, request, client_address):
        try:
            request.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            request.setsockopt(socket.SOL_SOCKET, socket.SO_SNDBUF, 4 * 1024 * 1024)
            request.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 4 * 1024 * 1024)
        except OSError:
            pass
        if self._ssl_ctx is not None:
            try:
                request.settimeout(5.0)
                request = self._ssl_ctx.wrap_socket(request, server_side=True, do_handshake_on_connect=False)
                request.do_handshake()
                request.settimeout(30.0)
            except (ssl.SSLError, OSError, TimeoutError):
                try:
                    request.close()
                except OSError:
                    pass
                return
        else:
            try:
                request.settimeout(30.0)
            except OSError:
                pass
        super().process_request_thread(request, client_address)


def make_handler(hub: LanRoomHub, limiter: SlidingRateLimiter, server_info: dict, drive: SharedDriveManager, access: ClientAccessManager):
    static_cache = StaticAssetCache()
    for _fp in set(ALLOWED_STATIC.values()):
        if _fp.is_file() and not _fp.is_symlink():
            try: static_cache.get(_fp.resolve(strict=True))
            except OSError: pass
    class DirectDropHandler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        def log_message(self, fmt, *args): pass

        def _client_ip(self) -> str:
            ip = self.client_address[0] if self.client_address else "unknown"
            return ip[7:] if ip.startswith("::ffff:") else ip

        def _security_headers(self, is_html: bool = False):
            self.send_header("X-Content-Type-Options", "nosniff")
            self.send_header("X-Frame-Options", "DENY")
            self.send_header("Referrer-Policy", "no-referrer")
            if server_info.get("encrypted"):
                self.send_header("Strict-Transport-Security", "max-age=86400")
            if is_html:
                self.send_header(
                    "Content-Security-Policy",
                    "default-src 'self'; script-src 'self'; "
                    "style-src 'self'; font-src 'self'; "
                    "img-src 'self' https://github.com https://avatars.githubusercontent.com data: blob:; "
                    "media-src 'self' blob:; "
                    "connect-src 'self'; object-src 'none'; base-uri 'self'; frame-ancestors 'none'",
                )

        def _send_json(self, payload: object, status: int = 200, close: bool = False):
            raw = json.dumps(payload).encode("utf-8")
            self.send_response(status)
            self._security_headers()
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.send_header("Cache-Control", "no-store")
            if close:
                self.send_header("Connection", "close")
                self.close_connection = True
            self.end_headers()
            try:
                self.wfile.write(raw)
                self.wfile.flush()
                if close:
                    try: self.connection.shutdown(socket.SHUT_WR)
                    except OSError: pass
            except (BrokenPipeError, ConnectionResetError, OSError): pass

        def _send_static(self, path: str, head_only: bool = False):
            file_path = ALLOWED_STATIC.get(path)
            if not file_path or file_path.is_symlink() or not file_path.is_file():
                self._send_json({"error": "Not found"}, status=404); return
            try:
                resolved = file_path.resolve(strict=True)
                resolved.relative_to(ROOT_DIR)
            except Exception:
                self._send_json({"error": "Forbidden"}, status=403); return
            raw, gz, etag, ctype = static_cache.get(resolved)
            if self.headers.get("If-None-Match") == etag:
                self.send_response(304)
                self._security_headers(is_html=(resolved.suffix == ".html"))
                self.send_header("ETag", etag)
                self.send_header("Cache-Control", "public, max-age=60, must-revalidate")
                self.end_headers()
                return
            use_gzip = "gzip" in (self.headers.get("Accept-Encoding") or "").lower() and gz is not raw
            body = gz if use_gzip else raw
            self.send_response(200)
            self._security_headers(is_html=(resolved.suffix == ".html"))
            self.send_header("Content-Type", ctype)
            self.send_header("ETag", etag)
            self.send_header("Vary", "Accept-Encoding")
            self.send_header("Cache-Control", "public, max-age=60, must-revalidate")
            if use_gzip:
                self.send_header("Content-Encoding", "gzip")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            if not head_only:
                try:
                    self.wfile.write(body)
                    self.wfile.flush()
                except (BrokenPipeError, ConnectionResetError, OSError): pass

        def _read_json_body(self) -> dict | None:
            try: raw_len = int(self.headers.get("Content-Length", "0"))
            except ValueError: return None
            if raw_len <= 0 or raw_len > MAX_JSON_BYTES:
                if 0 < raw_len <= 65536:
                    try: self.rfile.read(raw_len)
                    except OSError: pass
                return None
            try:
                parsed = json.loads(self.rfile.read(raw_len).decode("utf-8"))
                return parsed if isinstance(parsed, dict) else None
            except Exception:
                return None

        def _is_host_client(self) -> bool:
            return is_loopback_ip(self._client_ip())

        def _require_ip_allowed(self) -> bool:
            ok, state = access.check_and_touch(self._client_ip(), self.headers.get("User-Agent", ""))
            if not ok:
                msg = "Waiting for host approval on this network." if state == "pending" else "Access blocked by host."
                self._send_json({"code": f"ip-{state}", "error": msg}, status=403, close=True)
                return False
            return True

        def _require_drive_auth(self) -> bool:
            if not drive.check_basic_auth(self.headers.get("Authorization", "")):
                self.send_response(401)
                self._security_headers()
                self.send_header("WWW-Authenticate", 'Basic realm="DirectDrop Shared Drive"')
                self.send_header("Content-Length", "0")
                self.send_header("Connection", "close")
                self.close_connection = True
                self.end_headers()
                return False
            return True

        def _serve_drive_file(self, target: Path, inline: bool) -> None:
            if not target.is_file():
                self._send_json({"error": "File not found"}, status=404); return
            try:
                total = target.stat().st_size
            except OSError:
                self._send_json({"error": "Cannot read file"}, status=500); return

            ext = target.name.rsplit(".", 1)[-1].lower() if "." in target.name else ""
            # Never serve active content (SVG/HTML/JS) inline on the app origin
            force_attachment = (not inline) or (ext in ACTIVE_CONTENT_EXTS)
            _, mime = classify_file_kind(target.name, False)
            if force_attachment and ext in ACTIVE_CONTENT_EXTS:
                mime = "application/octet-stream"

            range_hdr = self.headers.get("Range", "")
            start, end, partial = 0, max(0, total - 1), False
            if range_hdr.startswith("bytes=") and total > 0:
                spec = range_hdr[6:].split(",", 1)[0].strip()
                if "-" not in spec:
                    self.send_response(416)
                    self._security_headers()
                    self.send_header("Content-Range", f"bytes */{total}")
                    self.send_header("Content-Length", "0")
                    self.end_headers()
                    return
                p_start, p_end = spec.split("-", 1)
                try:
                    if not p_start:
                        suffix = int(p_end)
                        if suffix <= 0:
                            raise ValueError()
                        start = max(0, total - suffix)
                    else:
                        start = int(p_start)
                        if p_end:
                            end = int(p_end)
                    if start < 0 or start >= total or end < start:
                        raise ValueError()
                    end = min(end, total - 1)
                    partial = True
                except ValueError:
                    self.send_response(416)
                    self._security_headers()
                    self.send_header("Content-Range", f"bytes */{total}")
                    self.send_header("Content-Length", "0")
                    self.end_headers()
                    return

            resp_len = 0 if total == 0 else (end - start + 1)
            ascii_name = target.name.encode("ascii", "ignore").decode("ascii").replace('"', "_") or "file"
            utf8_name = urllib.parse.quote(target.name, safe="")
            disp = "attachment" if force_attachment else "inline"

            self.send_response(206 if partial else 200)
            self._security_headers()
            self.send_header("Content-Type", mime)
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("Content-Length", str(resp_len))
            self.send_header("Content-Disposition", f'{disp}; filename="{ascii_name}"; filename*=UTF-8\'\'{utf8_name}')
            if partial:
                self.send_header("Content-Range", f"bytes {start}-{end}/{total}")
            self.send_header("Cache-Control", "no-store")
            self.send_header("Connection", "close")
            self.close_connection = True
            self.end_headers()

            if resp_len == 0:
                return
            try:
                with target.open("rb") as f:
                    if start > 0:
                        f.seek(start)
                    remaining = resp_len
                    while remaining > 0:
                        chunk = f.read(min(256 * 1024, remaining))
                        if not chunk:
                            break
                        self.wfile.write(chunk)
                        remaining -= len(chunk)
                    self.wfile.flush()
            except (BrokenPipeError, ConnectionResetError, OSError):
                pass

        def _serve_drive_zip(self, items: list[tuple[str, Path]]) -> None:
            if not items:
                self._send_json({"error": "No files to zip"}, status=422); return
            stamp = time.strftime("%Y%m%d_%H%M%S")
            zname = f"directdrop_{stamp}.zip"
            self.send_response(200)
            self._security_headers()
            self.send_header("Content-Type", "application/zip")
            self.send_header("Content-Disposition", f'attachment; filename="{zname}"')
            self.send_header("Transfer-Encoding", "chunked")
            self.send_header("Cache-Control", "no-store")
            self.send_header("Connection", "close")
            self.close_connection = True
            self.end_headers()

            writer = _ChunkedStreamWriter(self.wfile)
            try:
                with zipfile.ZipFile(writer, mode="w", compression=zipfile.ZIP_DEFLATED, allowZip64=True) as zf:
                    for arcname, fpath in items:
                        ext = fpath.name.rsplit(".", 1)[-1].lower() if "." in fpath.name else ""
                        ctype = zipfile.ZIP_STORED if ext in ALREADY_COMPRESSED_EXTS else zipfile.ZIP_DEFLATED
                        info = zipfile.ZipInfo.from_file(fpath, arcname=arcname)
                        info.compress_type = ctype
                        with zf.open(info, "w") as dest, fpath.open("rb") as src:
                            while True:
                                buf = src.read(256 * 1024)
                                if not buf:
                                    break
                                dest.write(buf)
                writer.finish()
            except (BrokenPipeError, ConnectionResetError, OSError):
                pass

        def _handle_raw_drive_upload(self, target: Path) -> bool:
            try:
                content_length = int(self.headers.get("Content-Length", "-1"))
            except ValueError:
                content_length = -1
            if content_length < 0 or content_length > MAX_FILE_BYTES:
                self._send_json({"error": "Invalid Content-Length"}, status=413, close=True)
                return False
            try:
                with target.open("wb") as out:
                    remaining = content_length
                    while remaining > 0:
                        chunk = self.rfile.read(min(256 * 1024, remaining))
                        if not chunk:
                            raise OSError("Incomplete upload")
                        out.write(chunk)
                        remaining -= len(chunk)
                return True
            except Exception:
                try:
                    target.unlink(missing_ok=True)
                except OSError:
                    pass
                return False

        def do_HEAD(self):
            if not limiter.allow(f"g:{self._client_ip()}", RATE_MAX_GENERAL):
                self._send_json({"code": "rate-limited", "error": "Rate limit exceeded"}, status=429, close=True); return
            self._send_static(urllib.parse.urlparse(self.path).path, head_only=True)

        def do_GET(self):
            if not limiter.allow(f"g:{self._client_ip()}", RATE_MAX_GENERAL):
                self._send_json({"code": "rate-limited", "error": "Rate limit exceeded"}, status=429, close=True); return
            if not self._require_ip_allowed():
                return
            parsed = urllib.parse.urlparse(self.path)
            qs = urllib.parse.parse_qs(parsed.query)
            if parsed.path == "/api/lan-info":
                payload = dict(server_info)
                payload["isHost"] = self._is_host_client()
                payload["driveEnabled"] = bool(drive.list_roots())
                payload["driveReadOnly"] = drive.read_only
                self._send_json(payload); return
            if parsed.path == "/api/drive/roots":
                if not self._require_drive_auth(): return
                self._send_json({
                    "roots": drive.list_roots(),
                    "isHost": self._is_host_client(),
                    "readOnly": drive.read_only,
                    "ipApprove": access.ip_approve_enabled,
                }); return
            if parsed.path == "/api/drive/files":
                if not self._require_drive_auth(): return
                vpath = (qs.get("path") or [""])[0]
                query_str = (qs.get("q") or [""])[0]
                listing = drive.list_entries(vpath, query_str)
                if listing is None:
                    self._send_json({"error": "Folder not found"}, status=404); return
                raw_json = json.dumps(listing, separators=(",", ":")).encode("utf-8")
                etag = f'"{hashlib.sha256(raw_json).hexdigest()[:16]}"'
                if self.headers.get("If-None-Match") == etag:
                    self.send_response(304)
                    self._security_headers()
                    self.send_header("ETag", etag)
                    self.send_header("Cache-Control", "no-cache")
                    self.end_headers()
                    return
                use_gz = "gzip" in (self.headers.get("Accept-Encoding") or "").lower() and len(raw_json) > 512
                body_out = gzip.compress(raw_json, compresslevel=5) if use_gz else raw_json
                self.send_response(200)
                self._security_headers()
                self.send_header("Content-Type", "application/json; charset=utf-8")
                self.send_header("ETag", etag)
                self.send_header("Cache-Control", "no-cache")
                if use_gz:
                    self.send_header("Content-Encoding", "gzip")
                self.send_header("Content-Length", str(len(body_out)))
                self.end_headers()
                self.wfile.write(body_out)
                return
            if parsed.path == "/api/drive/download":
                if not self._require_drive_auth(): return
                res = drive.resolve_path((qs.get("path") or [""])[0])
                if not res:
                    self._send_json({"error": "File not found"}, status=404); return
                self._serve_drive_file(res[2], inline=False); return
            if parsed.path == "/api/drive/stream":
                if not self._require_drive_auth(): return
                res = drive.resolve_path((qs.get("path") or [""])[0])
                if not res:
                    self._send_json({"error": "File not found"}, status=404); return
                self._serve_drive_file(res[2], inline=True); return
            if parsed.path == "/api/drive/zip":
                if not self._require_drive_auth(): return
                vpath = (qs.get("path") or [""])[0]
                self._serve_drive_zip(drive.collect_zip_items(None, vpath)); return
            if parsed.path == "/api/drive/clients":
                if not self._is_host_client():
                    self._send_json({"error": "Host only"}, status=403, close=True); return
                self._send_json(access.list_clients()); return
            if parsed.path == "/api/lan/peers":
                self._send_json(hub.get_nearby(server_info["lanIp"], server_info["port"])); return
            if parsed.path == "/api/lan/rooms":
                self._send_json(hub.list_open_rooms()); return
            if parsed.path == "/api/lan/presence":
                self._send_json(hub.list_presence_devices()); return
            if parsed.path == "/api/lan/presence/events":
                peer = (qs.get("peer") or [""])[0]
                q = hub.attach_presence_sse(peer)
                if q is None:
                    self._send_json({"error": "Not registered"}, status=404, close=True); return
                self.send_response(200)
                self._security_headers()
                self.send_header("Content-Type", "text/event-stream")
                self.send_header("Cache-Control", "no-cache")
                self.send_header("Connection", "close")
                self.close_connection = True
                self.end_headers()
                try:
                    while True:
                        try:
                            event, data = q.get(timeout=15.0)
                            hub.touch_presence(peer)
                            self.wfile.write(f"event: {event}\ndata: {json.dumps(data)}\n\n".encode("utf-8"))
                            self.wfile.flush()
                        except queue.Empty:
                            hub.touch_presence(peer)
                            self.wfile.write(b": keepalive\n\n"); self.wfile.flush()
                except (BrokenPipeError, ConnectionResetError, OSError): pass
                finally: hub.remove_presence(peer)
                return
            if parsed.path == "/api/lan/events":
                room, peer, token = (qs.get("room") or [""])[0], (qs.get("peer") or [""])[0], (qs.get("token") or [""])[0]
                q = hub.attach_sse(room, peer, token)
                if q is None:
                    self._send_json({"error": "Unauthorized"}, status=401, close=True); return
                self.send_response(200)
                self._security_headers()
                self.send_header("Content-Type", "text/event-stream")
                self.send_header("Cache-Control", "no-cache")
                self.send_header("Connection", "close")
                self.close_connection = True
                self.end_headers()
                try:
                    while True:
                        try:
                            event, data = q.get(timeout=15.0)
                            self.wfile.write(f"event: {event}\ndata: {json.dumps(data)}\n\n".encode("utf-8"))
                            self.wfile.flush()
                        except queue.Empty:
                            self.wfile.write(b": keepalive\n\n"); self.wfile.flush()
                except (BrokenPipeError, ConnectionResetError, OSError): pass
                finally: hub.detach_sse(room, peer, token)
                return
            if parsed.path == "/api/lan/stream":
                room, tid, ticket = (qs.get("room") or [""])[0], (qs.get("id") or [""])[0], (qs.get("ticket") or [""])[0]
                claimed = hub.claim_stream_slot(room, tid, ticket)
                if not claimed:
                    self._send_json({"error": "Unauthorized or not found"}, status=404, close=True); return
                st, slot = claimed
                self.send_response(200)
                self._security_headers()
                self.send_header("Content-Type", "application/octet-stream")
                ascii_name = st["name"].encode("ascii", "ignore").decode("ascii").replace('"', "_") or "file"
                utf8_name = urllib.parse.quote(st["name"], safe="")
                self.send_header("Content-Disposition", f'attachment; filename="{ascii_name}"; filename*=UTF-8\'\'{utf8_name}')
                self.send_header("Content-Length", str(st["size"]))
                self.send_header("Cache-Control", "no-store")
                self.send_header("Connection", "close")
                self.close_connection = True
                self.end_headers()
                try:
                    self.connection.settimeout(120.0)
                except OSError:
                    pass
                bytes_sent = 0
                last_touch = time.monotonic()
                try:
                    while bytes_sent < st["size"] and not st["canceled"].is_set():
                        chunk = slot["queue"].get(timeout=60.0)
                        if chunk is None:
                            break
                        self.wfile.write(chunk)
                        self.wfile.flush()
                        bytes_sent += len(chunk)
                        now_m = time.monotonic()
                        if now_m - last_touch >= 5.0:
                            last_touch = now_m
                            hub.touch_peer(room, slot["peer_id"])
                    self.wfile.flush()
                except (BrokenPipeError, ConnectionResetError, queue.Empty, OSError):
                    slot["done"] = True
                finally:
                    hub.mark_slot_done(room, tid, slot)
                return
            ua = self.headers.get("User-Agent", "")
            if parsed.path == "/" and "curl" in ua.lower() and drive.list_roots():
                if not self._require_drive_auth(): return
                listing = drive.list_entries("")
                lines = [e["path"] + ("/" if e["kind"] == "folder" else "") for e in (listing or {}).get("entries", [])]
                txt = ("\n".join(lines) + ("\n" if lines else "")).encode("utf-8")
                self.send_response(200)
                self._security_headers()
                self.send_header("Content-Type", "text/plain; charset=utf-8")
                self.send_header("Content-Length", str(len(txt)))
                self.end_headers()
                self.wfile.write(txt)
                return
            if parsed.path not in ALLOWED_STATIC and not parsed.path.startswith("/api/") and drive.list_roots():
                if not self._require_drive_auth(): return
                raw_rel = urllib.parse.unquote(parsed.path.lstrip("/"))
                res = drive.resolve_path(raw_rel)
                if res and res[2].is_file():
                    self._serve_drive_file(res[2], inline=False); return
            self._send_static(parsed.path)

        def do_POST(self):
            ip = self._client_ip()
            if not limiter.allow(f"g:{ip}", RATE_MAX_GENERAL):
                self._send_json({"code": "rate-limited", "error": "Rate limit exceeded"}, status=429, close=True); return
            if not self._require_ip_allowed():
                return
            parsed = urllib.parse.urlparse(self.path)
            qs = urllib.parse.parse_qs(parsed.query)
            if parsed.path == "/api/drive/roots":
                if not self._is_host_client():
                    self._send_json({"error": "Host only"}, status=403, close=True); return
                body = self._read_json_body()
                if body is None:
                    self._send_json({"code": "bad-request", "error": "Invalid JSON object"}, status=400, close=True); return
                action = str(body.get("action", "add"))
                if action == "remove":
                    ok = drive.remove_root(str(body.get("name", "")))
                    if not ok:
                        self._send_json({"error": "Root not found"}, status=404); return
                    self._send_json({"ok": True, "roots": drive.list_roots()}); return
                name, err = drive.add_root(str(body.get("path", "")))
                if err:
                    self._send_json({"error": err}, status=400); return
                self._send_json({"ok": True, "name": name, "roots": drive.list_roots()}); return
            if parsed.path == "/api/drive/clients/access":
                if not self._is_host_client():
                    self._send_json({"error": "Host only"}, status=403, close=True); return
                body = self._read_json_body()
                if body is None:
                    self._send_json({"code": "bad-request", "error": "Invalid JSON object"}, status=400, close=True); return
                if "ipApprove" in body:
                    access.set_ip_approve(bool(body.get("ipApprove")))
                if "ip" in body and "action" in body:
                    if not access.set_client_status(str(body.get("ip", "")), str(body.get("action", ""))):
                        self._send_json({"error": "Invalid IP or action"}, status=400); return
                self._send_json({"ok": True, **access.list_clients()}); return
            if parsed.path == "/api/drive/upload":
                if not self._require_drive_auth(): return
                folder_vpath = (qs.get("path") or [""])[0]
                raw_name = (qs.get("name") or ["upload"])[0]
                target, err = drive.prepare_upload_target(folder_vpath, raw_name, overwrite=False)
                if err or not target:
                    self._send_json({"error": err or "Upload failed"}, status=400, close=True); return
                if not self._handle_raw_drive_upload(target):
                    self._send_json({"error": "Upload interrupted"}, status=400, close=True); return
                self._send_json({"ok": True, "name": target.name}); return
            if parsed.path == "/api/drive/paste":
                if not self._require_drive_auth(): return
                body = self._read_json_body()
                if body is None:
                    self._send_json({"code": "bad-request", "error": "Invalid JSON object"}, status=400, close=True); return
                text_val = str(body.get("text", ""))
                if not text_val:
                    self._send_json({"error": "Clipboard text is empty"}, status=400); return
                folder_vpath = str(body.get("path", ""))
                target, err = drive.prepare_upload_target(folder_vpath, "paste.txt", overwrite=False)
                if err or not target:
                    self._send_json({"error": err or "Could not save text"}, status=400); return
                try:
                    target.write_text(text_val, encoding="utf-8")
                except OSError as exc:
                    self._send_json({"error": f"Write failed: {exc.strerror or exc}"}, status=500); return
                self._send_json({"ok": True, "name": target.name}); return
            if parsed.path == "/api/drive/delete":
                if not self._require_drive_auth(): return
                body = self._read_json_body()
                if body is None:
                    self._send_json({"code": "bad-request", "error": "Invalid JSON object"}, status=400, close=True); return
                paths = body.get("paths")
                if not isinstance(paths, list) or not paths:
                    self._send_json({"error": "No paths provided"}, status=400); return
                deleted, errs = drive.delete_paths([str(x) for x in paths])
                if deleted == 0 and errs:
                    self._send_json({"error": errs[0], "deleted": 0}, status=400); return
                self._send_json({"ok": True, "deleted": deleted, "errors": errs}); return
            if parsed.path == "/api/drive/zip":
                if not self._require_drive_auth(): return
                body = self._read_json_body()
                if body is None:
                    self._send_json({"code": "bad-request", "error": "Invalid JSON object"}, status=400, close=True); return
                paths = body.get("paths")
                folder_vpath = str(body.get("path", ""))
                items = drive.collect_zip_items(paths if isinstance(paths, list) and paths else None, folder_vpath)
                self._serve_drive_zip(items); return
            if parsed.path == "/api/lan/presence/join":
                body = self._read_json_body()
                if body is None:
                    self._send_json({"code": "bad-request", "error": "Invalid JSON object"}, status=400, close=True); return
                entry = hub.register_presence(
                    str(body.get("peer", "")), str(body.get("deviceId", "")),
                    str(body.get("name", "LAN Device")), str(body.get("deviceType", "desktop")),
                    str(body.get("os", "")), str(body.get("browser", "")),
                )
                if not entry:
                    self._send_json({"code": "bad-request", "error": "Invalid presence payload"}, status=400, close=True); return
                self._send_json({"ok": True, "devices": hub.list_presence_devices()}); return
            if parsed.path == "/api/lan/presence/invite":
                body = self._read_json_body()
                if body is None:
                    self._send_json({"code": "bad-request", "error": "Invalid JSON object"}, status=400, close=True); return
                ok = hub.send_presence_invite(
                    str(body.get("fromPeer", "")), str(body.get("toPeer", "")),
                    str(body.get("roomCode", "")), str(body.get("qrNonce", "")),
                )
                if not ok:
                    self._send_json({"error": "Target device offline"}, status=404); return
                self._send_json({"ok": True}); return
            if parsed.path == "/api/lan/presence/leave":
                peer = (qs.get("peer") or [""])[0]
                if peer: hub.remove_presence(peer)
                self._send_json({"ok": True}); return
            if parsed.path == "/api/lan/join":
                if not limiter.allow(f"join:{ip}", RATE_MAX_JOIN):
                    self._send_json({"code": "too-many-attempts", "error": "Too many join requests."}, status=429, close=True); return
                body = self._read_json_body()
                if body is None:
                    self._send_json({"code": "bad-request", "error": "Invalid or oversized JSON"}, status=400, close=True); return
                ok_data, err = hub.authenticate_join(
                    str(body.get("room", "")), str(body.get("peer", "")), str(body.get("role", "joiner")),
                    str(body.get("deviceId", "")), str(body.get("hostSessionId", "")), str(body.get("qrNonce", "")),
                    str(body.get("password", "")), str(body.get("deviceName", "LAN Device")),
                )
                if err:
                    status, code, msg = err
                    self._send_json({"code": code, "error": msg}, status=status); return
                self._send_json(ok_data); return
            if parsed.path == "/api/lan/qr-nonce":
                room = (qs.get("room") or [""])[0]
                peer_id = hub.validate_token(self.headers.get("X-Room-Token", ""), room)
                if not peer_id:
                    self._send_json({"error": "Unauthorized"}, status=401, close=True); return
                body = self._read_json_body()
                if body is None:
                    self._send_json({"code": "bad-request", "error": "Invalid JSON object"}, status=400, close=True); return
                if not hub.update_qr_nonce(room, peer_id, str(body.get("qrNonce", ""))):
                    self._send_json({"error": "Invalid QR nonce"}, status=400, close=True); return
                self._send_json({"ok": True}); return
            if parsed.path == "/api/lan/rotate-code":
                room = (qs.get("room") or [""])[0]
                peer_id = hub.validate_token(self.headers.get("X-Room-Token", ""), room)
                raw_cl = self.headers.get("Content-Length", "0")
                if raw_cl and raw_cl != "0":
                    body = self._read_json_body()
                    if body is None:
                        self._send_json({"code": "bad-request", "error": "Invalid JSON object"}, status=400, close=True); return
                else:
                    body = {}
                exp = hub.rotate_pairing(room, peer_id, str(body.get("qrNonce", ""))) if peer_id else None
                if exp is None:
                    self._send_json({"error": "Unauthorized"}, status=401, close=True); return
                self._send_json({"ok": True, "expiresAt": int(exp)}); return
            if parsed.path == "/api/lan/signal":
                room = (qs.get("room") or [""])[0]
                peer_id = hub.validate_token(self.headers.get("X-Room-Token", ""), room)
                if not peer_id:
                    self._send_json({"error": "Unauthorized"}, status=401, close=True); return
                body = self._read_json_body()
                if not body or not body.get("to") or "payload" not in body:
                    self._send_json({"error": "Invalid signal payload"}, status=400, close=True); return
                if not hub.relay_signal(room, peer_id, str(body["to"]), body["payload"]):
                    self._send_json({"error": "Target peer unavailable"}, status=404); return
                self._send_json({"ok": True}); return
            if parsed.path == "/api/lan/leave":
                room = (qs.get("room") or [""])[0]
                peer_id = hub.validate_token(self.headers.get("X-Room-Token", ""), room)
                if peer_id: hub.leave_room(room, peer_id)
                self._send_json({"ok": True}); return
            if parsed.path == "/api/lan/cancel":
                room, tid = (qs.get("room") or [""])[0], (qs.get("id") or [""])[0]
                if not hub.validate_token(self.headers.get("X-Room-Token", ""), room):
                    self._send_json({"error": "Unauthorized"}, status=401, close=True); return
                hub.cancel_stream(room, tid)
                self._send_json({"ok": True}); return
            if parsed.path == "/api/lan/stream":
                room = (qs.get("room") or [""])[0]
                tid = re.sub(r"[^a-zA-Z0-9_-]", "", (qs.get("id") or [""])[0])[:64]
                peer_id = hub.validate_token(self.headers.get("X-Room-Token", ""), room)
                if not peer_id or not tid:
                    self._send_json({"error": "Unauthorized"}, status=401, close=True); return
                try: content_length = int(self.headers.get("Content-Length", "-1"))
                except ValueError: content_length = -1
                if content_length < 0 or content_length > MAX_FILE_BYTES + (16 * 1024 * 1024):
                    self._send_json({"code": "oversized", "error": "Payload exceeds maximum allowed size"}, status=413, close=True); return
                fname = sanitize_filename((qs.get("name") or ["file"])[0])
                target_pid = re.sub(r"[^a-zA-Z0-9_-]", "", (qs.get("to") or [""])[0])[:32]
                st = hub.create_opaque_stream(room, tid, peer_id, content_length, fname, target_peer_id=target_pid)
                if not st:
                    self._send_json({"error": "No receivers available or stream limit reached"}, status=409, close=True); return
                st["any_ready"].wait(timeout=30.0)
                if not st["any_ready"].is_set() or st["canceled"].is_set():
                    hub.remove_stream(room, tid)
                    self._send_json({"error": "No receiver attached"}, status=408, close=True); return
                if not st["all_ready"].is_set():
                    st["all_ready"].wait(timeout=1.5)
                try:
                    self.connection.settimeout(120.0)
                except OSError:
                    pass
                active_slots = [s for s in st["slots"].values() if s["claimed"] and not s["done"]]
                remaining = content_length
                last_touch = time.monotonic()
                try:
                    while remaining > 0 and not st["canceled"].is_set():
                        chunk = self.rfile.read(min(PIPE_CHUNK_SIZE, remaining))
                        if not chunk:
                            break
                        remaining -= len(chunk)
                        now_m = time.monotonic()
                        if now_m - last_touch >= 5.0:
                            last_touch = now_m
                            hub.touch_peer(room, peer_id)
                        alive = []
                        for slot in active_slots:
                            if slot["done"]: continue
                            while not st["canceled"].is_set() and not slot["done"]:
                                try:
                                    slot["queue"].put(chunk, timeout=0.5)
                                    alive.append(slot)
                                    break
                                except queue.Full:
                                    continue
                        active_slots = alive
                        if not active_slots:
                            st["canceled"].set()
                            break
                    if remaining > 0:
                        st["canceled"].set()
                finally:
                    # Retry EOF enqueue while slow receivers drain their queue
                    eof_deadline = time.monotonic() + 60.0
                    for slot in st["slots"].values():
                        if not slot["claimed"] or slot["done"]:
                            continue
                        while not slot["done"] and time.monotonic() < eof_deadline:
                            try:
                                slot["queue"].put(None, timeout=0.5)
                                break
                            except queue.Full:
                                continue
                    # Wait for receivers to flush queued chunks before replying 200 to sender
                    if not st["canceled"].is_set():
                        for slot in active_slots:
                            slot["done_ev"].wait(timeout=60.0)
                if st["canceled"].is_set():
                    self._send_json({"canceled": True}, status=499, close=True)
                else:
                    self._send_json({"ok": True}, close=True)
                return
            self._send_json({"error": "Not found"}, status=404, close=True)

        def do_PUT(self):
            if not limiter.allow(f"g:{self._client_ip()}", RATE_MAX_GENERAL):
                self._send_json({"code": "rate-limited", "error": "Rate limit exceeded"}, status=429, close=True); return
            if not self._require_ip_allowed():
                return
            if not self._require_drive_auth():
                return
            parsed = urllib.parse.urlparse(self.path)
            raw_rel = urllib.parse.unquote(parsed.path.lstrip("/"))
            if not raw_rel or raw_rel.startswith("api/"):
                self._send_json({"error": "Invalid upload path"}, status=400, close=True); return
            roots = drive.list_roots()
            root_names = {r["name"] for r in roots}
            parts = [p for p in raw_rel.replace("\\", "/").split("/") if p]
            if not parts:
                self._send_json({"error": "Missing filename"}, status=400, close=True); return
            if parts[0] in root_names and len(parts) > 1:
                folder_vp, rel_file = parts[0], "/".join(parts[1:])
            else:
                folder_vp, rel_file = "", "/".join(parts)
            target, err = drive.prepare_upload_target(folder_vp, rel_file, overwrite=True)
            if err or not target:
                self._send_json({"error": err or "Upload failed"}, status=400, close=True); return
            if not self._handle_raw_drive_upload(target):
                self._send_json({"error": "Upload interrupted"}, status=400, close=True); return
            msg = f"Uploaded {target.name}\n".encode("utf-8")
            self.send_response(201)
            self._security_headers()
            self.send_header("Content-Type", "text/plain; charset=utf-8")
            self.send_header("Content-Length", str(len(msg)))
            self.end_headers()
            self.wfile.write(msg)

        def do_DELETE(self):
            if not limiter.allow(f"g:{self._client_ip()}", RATE_MAX_GENERAL):
                self._send_json({"code": "rate-limited", "error": "Rate limit exceeded"}, status=429, close=True); return
            if not self._require_ip_allowed():
                return
            if not self._require_drive_auth():
                return
            parsed = urllib.parse.urlparse(self.path)
            raw_rel = urllib.parse.unquote(parsed.path.lstrip("/"))
            if not raw_rel or raw_rel.startswith("api/"):
                self._send_json({"error": "Invalid delete path"}, status=400, close=True); return
            deleted, errs = drive.delete_paths([raw_rel])
            if deleted > 0:
                msg = f"Deleted {raw_rel}\n".encode("utf-8")
                self.send_response(200)
                self._security_headers()
                self.send_header("Content-Type", "text/plain; charset=utf-8")
                self.send_header("Content-Length", str(len(msg)))
                self.end_headers()
                self.wfile.write(msg)
            else:
                self._send_json({"error": errs[0] if errs else "Delete failed"}, status=404)

    return DirectDropHandler


def launch_desktop_window(url: str) -> None:
    system = platform.system()
    candidates = {
        "Linux": ["chromium", "chromium-browser", "google-chrome", "brave-browser", "microsoft-edge"],
        "Windows": ["msedge", "chrome", r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe", r"C:\Program Files\Google\Chrome\Application\chrome.exe"],
        "Darwin": ["/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"],
    }.get(system, [])
    for exe in candidates:
        path = shutil.which(exe) or (exe if os.path.exists(exe) else None)
        if path:
            try:
                subprocess.Popen([path, f"--app={url}", "--window-size=1120,760"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                return
            except OSError: continue
    webbrowser.open(url)


def main() -> None:
    parser = argparse.ArgumentParser(description="DirectDrop v3 Desktop & Local-Network Server")
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--tls", action="store_true", help="Enable optional local TLS 1.3 HTTPS")
    parser.add_argument("--no-browser", action="store_true")
    parser.add_argument("--pair-ttl", type=float, default=PAIR_TTL_SEC)
    parser.add_argument("--idle-timeout", type=float, default=IDLE_TIMEOUT_SEC)
    parser.add_argument("--share", action="append", default=[], help="Local folder to share on LAN (repeatable)")
    parser.add_argument("--drive-password", default="", help="Optional password for shared folder & CLI access")
    parser.add_argument("--read-only", action="store_true", help="Disable uploads and deletes on shared folders")
    parser.add_argument("--ip-approve", action="store_true", help="Require host approval before new LAN IPs can connect")
    args = parser.parse_args()

    lan_ip, port, os_name = detect_lan_ip(), find_open_port(args.port), platform.system()
    device_name = socket.gethostname() or f"{os_name} Desktop"
    tls_files = generate_self_signed_tls(lan_ip) if args.tls else None
    if args.tls and not tls_files:
        print("Warning: OpenSSL not found; falling back to HTTP.")
    encrypted = tls_files is not None
    proto = "https" if encrypted else "http"

    server_info = {
        "mode": "lan-desktop", "lanIp": lan_ip, "port": port, "lanUrl": f"{proto}://{lan_ip}:{port}",
        "deviceName": device_name, "os": os_name, "encrypted": encrypted, "tlsVersion": "TLS 1.3" if encrypted else "None",
    }
    hub = LanRoomHub(pair_ttl_sec=args.pair_ttl, idle_timeout_sec=args.idle_timeout)
    limiter = SlidingRateLimiter()
    drive = SharedDriveManager(args.share, password=args.drive_password, read_only=args.read_only)
    access = ClientAccessManager(ip_approve=args.ip_approve)
    stop_ev = threading.Event()
    start_background_tasks(hub, lan_ip, port, device_name, os_name, encrypted, stop_ev)

    ssl_ctx = None
    if tls_files:
        ssl_ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        if hasattr(ssl.TLSVersion, "TLSv1_3"):
            ssl_ctx.minimum_version = ssl.TLSVersion.TLSv1_3
        ssl_ctx.load_cert_chain(certfile=tls_files[0], keyfile=tls_files[1])
    httpd = FastDualStackHTTPServer(port, make_handler(hub, limiter, server_info, drive, access), ssl_context=ssl_ctx)

    local_url = f"{proto}://127.0.0.1:{port}"
    print(f"DirectDrop ready!\n  This PC:  {local_url}\n  Phone/Wi-Fi: {server_info['lanUrl']}")
    roots_now = drive.list_roots()
    if roots_now:
        print("  Shared Dirs: " + ", ".join(r["name"] for r in roots_now))
        print(f"  CLI Upload : curl -T file.txt {server_info['lanUrl']}/file.txt")
    if not args.no_browser:
        threading.Timer(0.05, launch_desktop_window, args=(local_url,)).start()
    try: httpd.serve_forever()
    except KeyboardInterrupt: pass
    finally:
        stop_ev.set()
        httpd.server_close()
        if tls_files:
            shutil.rmtree(Path(tls_files[0]).parent, ignore_errors=True)

if __name__ == "__main__":
    main()
