"""Security helpers, path isolation, PBKDF2 auth, smart LAN IP selection, and ClientAccessManager."""

from __future__ import annotations

import base64
import collections
import hashlib
import hmac
import ipaddress
import mimetypes
import os
import re
import secrets
import socket
import subprocess
import sys
import threading
import time
from dataclasses import dataclass
from typing import Callable, Deque, Dict, List, Optional, Set, Tuple

PBKDF2_ITERATIONS = 120_000
PBKDF2_KEY_LEN = 32

WIN_RESERVED_RE = re.compile(r"^(con|prn|aux|nul|com[1-9]|lpt[1-9])(\.|$)", re.IGNORECASE)
ANDROID_MODEL_RE = re.compile(r"Android[^;)]*;\s*([^;)]+)", re.IGNORECASE)

ALREADY_COMPRESSED_EXTS: Set[str] = {
    "zip", "rar", "7z", "gz", "xz", "bz2", "zst", "apk", "jar",
    "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "avif",
    "mp3", "m4a", "aac", "ogg", "oga", "opus", "flac", "wma",
    "mp4", "m4v", "mkv", "mov", "webm", "avi", "3gp", "wmv", "pdf",
}

ACTIVE_CONTENT_EXTS: Set[str] = {
    "svg", "svgz", "html", "htm", "xhtml", "xml", "js", "mjs",
}

ARCHIVE_EXTS: Set[str] = {"zip", "rar", "7z", "tar", "gz", "xz", "bz2", "apk"}
DOC_EXTS: Set[str] = {
    "pdf", "txt", "md", "json", "csv", "doc", "docx", "xls", "xlsx",
    "ppt", "pptx", "log", "py", "css", "kt", "java", "c", "cpp", "rs",
}

MEDIA_MIME_MAP: Dict[str, str] = {
    "mp4": "video/mp4",
    "m4v": "video/mp4",
    "webm": "video/webm",
    "ogv": "video/ogg",
    "mov": "video/quicktime",
    "mkv": "video/x-matroska",
    "avi": "video/x-msvideo",
    "3gp": "video/3gpp",
    "wmv": "video/x-ms-wmv",
    "mpeg": "video/mpeg",
    "mpg": "video/mpeg",
    "ts": "video/mp2t",
    "flv": "video/x-flv",
    "mp3": "audio/mpeg",
    "m4a": "audio/mp4",
    "aac": "audio/aac",
    "wav": "audio/wav",
    "flac": "audio/flac",
    "ogg": "audio/ogg",
    "oga": "audio/ogg",
    "opus": "audio/opus",
    "jpg": "image/jpeg",
    "jpeg": "image/jpeg",
    "png": "image/png",
    "gif": "image/gif",
    "webp": "image/webp",
    "avif": "image/avif",
    "bmp": "image/bmp",
    "ico": "image/x-icon",
    "pdf": "application/pdf",
    "txt": "text/plain; charset=utf-8",
    "md": "text/plain; charset=utf-8",
    "json": "application/json",
    "csv": "text/csv",
    "zip": "application/zip",
    "apk": "application/vnd.android.package-archive",
}

def random_token(byte_count: int = 16) -> str:
    return base64.urlsafe_b64encode(secrets.token_bytes(byte_count)).rstrip(b"=").decode("ascii")

def constant_time_equals(a: Optional[str], b: Optional[str]) -> bool:
    if a is None or b is None:
        return False
    return hmac.compare_digest(a.encode("utf-8"), b.encode("utf-8"))

def hash_password(password: str) -> str:
    salt = secrets.token_bytes(16)
    derived = hashlib.pbkdf2_hmac("sha256", password.encode("utf-8"), salt, PBKDF2_ITERATIONS, dklen=PBKDF2_KEY_LEN)
    s_b64 = base64.urlsafe_b64encode(salt).rstrip(b"=").decode("ascii")
    d_b64 = base64.urlsafe_b64encode(derived).rstrip(b"=").decode("ascii")
    return f"pbkdf2${PBKDF2_ITERATIONS}${s_b64}${d_b64}"

def verify_password(stored_hash: Optional[str], candidate: Optional[str]) -> bool:
    if not stored_hash or not stored_hash.strip():
        return True
    if candidate is None:
        return False
    parts = stored_hash.split("$")
    if len(parts) != 4 or parts[0] != "pbkdf2":
        return False
    try:
        iterations = int(parts[1])
        salt = _b64url_decode(parts[2])
        expected = _b64url_decode(parts[3])
        actual = hashlib.pbkdf2_hmac("sha256", candidate.encode("utf-8"), salt, iterations, dklen=len(expected))
        return hmac.compare_digest(expected, actual)
    except Exception:
        return False

def _b64url_decode(val: str) -> bytes:
    pad = "=" * ((4 - len(val) % 4) % 4)
    return base64.urlsafe_b64decode(val + pad)

def parse_basic_auth_password(auth_header: Optional[str]) -> Optional[str]:
    if not auth_header or not auth_header.lower().startswith("basic "):
        return None
    try:
        raw = base64.b64decode(auth_header[6:].strip()).decode("utf-8", errors="replace")
        return raw.split(":", 1)[1] if ":" in raw else raw
    except Exception:
        return None

def get_extension(filename: str) -> str:
    if not filename:
        return ""
    base = os.path.basename(filename)
    return base.rsplit(".", 1)[1].lower() if "." in base else ""

def classify_kind_and_mime(filename: str) -> Tuple[str, str]:
    ext = get_extension(filename)
    mime = MEDIA_MIME_MAP.get(ext)
    if not mime:
        guessed, _ = mimetypes.guess_type(filename)
        mime = guessed or "application/octet-stream"
    if mime.startswith("video/"):
        return "video", mime
    if mime.startswith("audio/"):
        return "audio", mime
    if mime.startswith("image/"):
        return "image", mime
    if ext in ARCHIVE_EXTS:
        return "archive", mime
    if ext in DOC_EXTS or mime.startswith("text/"):
        return "doc", mime
    return "file", mime

def sanitize_filename(raw: Optional[str], fallback: str = "file") -> str:
    if not raw:
        return fallback
    name = raw.replace("\\", "/").split("/")[-1]
    name = "".join(ch if ord(ch) >= 32 and ch not in '<>:"/\\|?*' else "_" for ch in name)
    name = name.strip(" .")
    if not name or name in (".", ".."):
        return fallback
    if WIN_RESERVED_RE.match(name):
        name = "_" + name
    if len(name) > 200:
        stem, dot, ext = name.rpartition(".")
        if dot and len(ext) <= 16:
            name = stem[: 200 - len(ext) - 1] + "." + ext
        else:
            name = name[:200]
    return name

def unique_filepath(directory: str, filename: str) -> str:
    safe = sanitize_filename(filename)
    base_path = os.path.join(directory, safe)
    if not os.path.exists(base_path):
        return base_path
    stem, ext = os.path.splitext(safe)
    for n in range(1, 10_000):
        cand = os.path.join(directory, f"{stem} ({n}){ext}")
        if not os.path.exists(cand):
            return cand
    return os.path.join(directory, f"{stem}_{random_token(4)}{ext}")

def safe_join_inside(root_dir: str, rel_segments: List[str]) -> Optional[str]:
    """Resolve a path strictly inside root_dir, blocking path traversal and symlink escapes."""
    root_real = os.path.realpath(root_dir)
    cur = root_real
    for seg in rel_segments:
        if not seg or seg in (".", "..") or "/" in seg or "\\" in seg or "\x00" in seg:
            return None
        cur = os.path.join(cur, seg)
    target_real = os.path.realpath(cur)
    try:
        if os.path.commonpath([root_real, target_real]) != root_real:
            return None
    except ValueError:
        return None
    return target_real

def normalize_ip(raw_ip: Optional[str]) -> str:
    if not raw_ip:
        return ""
    ip = raw_ip.strip()
    if ip.startswith("[") and "]" in ip:
        ip = ip[1 : ip.index("]")]
    if "%" in ip:
        ip = ip.split("%", 1)[0]
    if ip.lower().startswith("::ffff:"):
        ip = ip[7:]
    return ip

def is_loopback_ip(raw_ip: Optional[str]) -> bool:
    ip = normalize_ip(raw_ip)
    if not ip:
        return False
    if ip in ("localhost", "::1"):
        return True
    try:
        return ipaddress.ip_address(ip).is_loopback
    except ValueError:
        return ip.startswith("127.")

def is_non_lan_ip(raw_ip: Optional[str]) -> bool:
    ip = normalize_ip(raw_ip)
    if not ip:
        return True
    try:
        addr = ipaddress.ip_address(ip)
    except ValueError:
        return True
    if not isinstance(addr, ipaddress.IPv4Address):
        return True
    if addr.is_loopback or addr.is_link_local or addr.is_multicast or addr.is_unspecified:
        return True
    if addr in ipaddress.ip_network("100.64.0.0/10"):
        return True
    return False

def _score_lan_ip(ip: str) -> int:
    if is_non_lan_ip(ip):
        return -100
    if ip.startswith("192.168."):
        if ip.startswith(("192.168.56.", "192.168.99.")):
            return 20
        return 100
    if ip.startswith("10."):
        return 80
    if ip.startswith("172."):
        return 40
    return 10

def get_all_local_ipv4s() -> Set[str]:
    ips: Set[str] = {"127.0.0.1"}
    for target in (("192.168.1.1", 80), ("10.0.0.1", 80), ("8.8.8.8", 80)):
        try:
            with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
                s.connect(target)
                ip = s.getsockname()[0]
                if ip:
                    ips.add(ip)
        except OSError:
            pass
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ip = info[4][0]
            if ip:
                ips.add(ip)
    except OSError:
        pass
    if sys.platform.startswith("linux"):
        try:
            out = subprocess.check_output(["ip", "-4", "-o", "addr", "show"], text=True, timeout=1.5, stderr=subprocess.DEVNULL)
            for m in re.finditer(r"inet\s+(\d+\.\d+\.\d+\.\d+)/", out):
                ips.add(m.group(1))
        except Exception:
            pass
    elif sys.platform == "win32":
        try:
            out = subprocess.check_output(["ipconfig"], text=True, timeout=2.0, stderr=subprocess.DEVNULL, creationflags=0x08000000)
            for m in re.finditer(r"IPv4[^:]*:\s*(\d+\.\d+\.\d+\.\d+)", out):
                ips.add(m.group(1))
        except Exception:
            pass
    elif sys.platform == "darwin":
        try:
            out = subprocess.check_output(["ifconfig"], text=True, timeout=1.5, stderr=subprocess.DEVNULL)
            for m in re.finditer(r"inet\s+(\d+\.\d+\.\d+\.\d+)\s+", out):
                ips.add(m.group(1))
        except Exception:
            pass
    return ips

def detect_lan_ip(ip_filter: str = "") -> str:
    all_ips = [ip for ip in get_all_local_ipv4s() if not is_non_lan_ip(ip)]
    if ip_filter and ip_filter.strip():
        pref = ip_filter.strip()
        filtered = [ip for ip in all_ips if ip.startswith(pref)]
        if filtered:
            all_ips = filtered
    if not all_ips:
        return ""
    default_ip = ""
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("8.8.8.8", 80))
            cand = s.getsockname()[0]
            if cand in all_ips:
                default_ip = cand
    except OSError:
        pass
    all_ips.sort(key=lambda ip: (_score_lan_ip(ip) + (15 if ip == default_ip else 0), ip), reverse=True)
    return all_ips[0]

def friendly_user_agent_name(ua: Optional[str]) -> str:
    if not ua or not ua.strip():
        return "LAN device"
    low = ua.lower()
    if "directdrop" in low:
        return "DirectDrop App"
    if "curl/" in low:
        return "curl CLI"
    m = ANDROID_MODEL_RE.search(ua)
    if m:
        model = m.group(1).split("Build")[0].strip()
        if model:
            return f"Android ({model})"
    if "iphone" in low:
        return "iPhone"
    if "ipad" in low:
        return "iPad"
    if "windows" in low:
        return "Windows Browser"
    if "linux" in low:
        return "Linux Browser"
    if "mac os" in low or "macintosh" in low:
        return "Mac Browser"
    return "LAN Browser"

def format_bytes(num_bytes: int) -> str:
    if num_bytes < 0:
        return "0 B"
    if num_bytes < 1024:
        return f"{num_bytes} B"
    val = float(num_bytes)
    for unit in ("Kb", "Mb", "Gb", "Tb"):
        val /= 1024.0
        if val < 1024.0 or unit == "Tb":
            return f"{val:.0f} {unit}" if val >= 100 else f"{val:.1f} {unit}"
    return f"{num_bytes} B"

def format_speed(bytes_per_sec: int) -> str:
    if bytes_per_sec <= 0:
        return ""
    bits = float(bytes_per_sec) * 8.0
    if bits < 1000.0:
        return f"{bits:.0f} b/s"
    for unit in ("Kb/s", "Mb/s", "Gb/s", "Tb/s"):
        bits /= 1000.0
        if bits < 1000.0 or unit == "Tb/s":
            return f"{bits:.0f} {unit}" if bits >= 100.0 else f"{bits:.1f} {unit}"
    return f"{bits:.0f} b/s"


def format_eta(remaining_bytes: int, bytes_per_sec: int) -> str:
    if remaining_bytes <= 0 or bytes_per_sec <= 0:
        return ""
    sec = max(1, int(remaining_bytes // bytes_per_sec))
    if sec < 60:
        return f"{sec}s left"
    mins, rem_s = divmod(sec, 60)
    if mins < 60:
        return f"{mins}m {rem_s}s left"
    hrs, rem_m = divmod(mins, 60)
    return f"{hrs}h {rem_m}m left"


@dataclass
class ClientRecord:
    ip: str
    name: str
    status: str  # "allowed" | "pending" | "blocked"
    last_seen_ms: int

class ClientAccessManager:
    ACTIVE_WINDOW_MS = 60_000

    def __init__(self, initial_ip_approve: bool = False):
        self._lock = threading.Lock()
        self._clients: Dict[str, ClientRecord] = {}
        self._rate_buckets: Dict[str, Deque[int]] = {}
        self.ip_approve_enabled: bool = bool(initial_ip_approve)
        self._pending_listener: Optional[Callable[[ClientRecord], None]] = None

    def set_pending_listener(self, listener: Optional[Callable[[ClientRecord], None]]) -> None:
        self._pending_listener = listener

    def set_ip_approve(self, enabled: bool) -> None:
        with self._lock:
            self.ip_approve_enabled = bool(enabled)

    def allow_rate(self, key: str, max_per_minute: int) -> bool:
        now = int(time.time() * 1000)
        with self._lock:
            dq = self._rate_buckets.setdefault(key, collections.deque())
            while dq and now - dq[0] > 60_000:
                dq.popleft()
            if len(dq) >= max_per_minute:
                return False
            dq.append(now)
            return True

    def check_and_touch(self, raw_ip: str, user_agent: str = "") -> Tuple[bool, str]:
        ip = normalize_ip(raw_ip)
        if is_loopback_ip(ip):
            return True, "allowed"
        now = int(time.time() * 1000)
        ua_name = friendly_user_agent_name(user_agent)
        notify_pending: Optional[ClientRecord] = None
        with self._lock:
            prev = self._clients.get(ip)
            if prev is None:
                st = "pending" if self.ip_approve_enabled else "allowed"
                cur = ClientRecord(ip=ip, name=ua_name, status=st, last_seen_ms=now)
                self._clients[ip] = cur
                if st == "pending":
                    notify_pending = cur
            else:
                next_name = ua_name if (user_agent and user_agent.strip()) else prev.name
                next_status = prev.status
                if prev.status != "blocked" and self.ip_approve_enabled and prev.status != "allowed":
                    next_status = "pending"
                cur = ClientRecord(ip=ip, name=next_name, status=next_status, last_seen_ms=now)
                self._clients[ip] = cur
                if next_status == "pending" and prev.status != "pending":
                    notify_pending = cur

            if cur.status == "blocked":
                allowed, state = False, "blocked"
            elif cur.status == "pending" and self.ip_approve_enabled:
                allowed, state = False, "pending"
            else:
                allowed, state = True, "allowed"

        if notify_pending is not None and self._pending_listener is not None:
            try:
                self._pending_listener(notify_pending)
            except Exception:
                pass
        return allowed, state

    def set_client_status(self, raw_ip: str, action: str) -> bool:
        ip = normalize_ip(raw_ip)
        if not ip or is_loopback_ip(ip):
            return False
        if action in ("allow", "unblock"):
            nxt = "allowed"
        elif action == "block":
            nxt = "blocked"
        else:
            return False
        now = int(time.time() * 1000)
        with self._lock:
            prev = self._clients.get(ip)
            name = prev.name if prev else "LAN device"
            self._clients[ip] = ClientRecord(ip=ip, name=name, status=nxt, last_seen_ms=now)
        return True

    def list_snapshot(self) -> List[ClientRecord]:
        cutoff = int(time.time() * 1000) - self.ACTIVE_WINDOW_MS
        with self._lock:
            stale = [ip for ip, r in self._clients.items() if r.last_seen_ms < cutoff and r.status == "allowed"]
            for ip in stale:
                del self._clients[ip]
            items = list(self._clients.values())
        items.sort(key=lambda r: (0 if r.status == "pending" else 1, r.ip))
        return items

    def pending_count(self) -> int:
        with self._lock:
            return sum(1 for r in self._clients.values() if r.status == "pending")

    def to_dict(self) -> dict:
        return {
            "ipApprove": self.ip_approve_enabled,
            "clients": [{"ip": c.ip, "name": c.name, "status": c.status} for c in self.list_snapshot()],
        }
