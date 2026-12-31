"""HTTP/1.1 LAN server for dd-e2e-v1 transfers, shared folders, DirectStream, and the desktop Web UI."""

from __future__ import annotations

import base64
import datetime
import gzip
import http.client
import http.server
import io
import json
import os
import shutil
import socket
import socketserver
import subprocess
import sys
import tempfile
import threading
import urllib.parse
from typing import List, Optional, Tuple

from . import APP_NAME, APP_VERSION, DEFAULT_PORT, PROTOCOL_ID
from .config import ConfigStore, current_os_label, current_platform_id
from .discovery import DiscoveryDaemon
from .drive import LocalDriveManager, iter_streaming_zip
from .qr import make_qr_svg
from .security import (
    ACTIVE_CONTENT_EXTS,
    ClientAccessManager,
    classify_kind_and_mime,
    detect_lan_ip,
    get_all_local_ipv4s,
    get_extension,
    is_loopback_ip,
    normalize_ip,
    parse_basic_auth_password,
    sanitize_filename,
)
from .transfers import DirectTransferManager, FileSpec, RemoteEntry, normalize_base_url
from .web_ui import get_web_asset

MAX_JSON_BYTES = 128 * 1024
SOCKET_BUF_BYTES = 512 * 1024
STREAM_CHUNK_BYTES = 256 * 1024

class _ChunkedBodyStream(io.RawIOBase):
    """Streaming RFC 9112 chunked transfer-encoding decoder (O(1) RAM)."""

    def __init__(self, rfile):
        self._rfile = rfile
        self._chunk_rem = 0
        self._eof = False

    def readable(self) -> bool:
        return True

    def read(self, size: int = -1) -> bytes:
        if self._eof or size == 0:
            return b""
        out = bytearray()
        while not self._eof:
            if self._chunk_rem == 0:
                line = self._rfile.readline()
                if not line:
                    self._eof = True
                    break
                hex_part = line.split(b";", 1)[0].strip()
                if not hex_part:
                    continue
                try:
                    self._chunk_rem = int(hex_part, 16)
                except ValueError as e:
                    raise IOError(f"Malformed chunk header: {hex_part!r}") from e
                if self._chunk_rem == 0:
                    while True:
                        tr = self._rfile.readline()
                        if not tr or tr in (b"\r\n", b"\n"):
                            break
                    self._eof = True
                    break
            want = self._chunk_rem if size < 0 else min(self._chunk_rem, size - len(out))
            data = self._rfile.read(want)
            if not data:
                self._eof = True
                break
            out.extend(data)
            self._chunk_rem -= len(data)
            if self._chunk_rem == 0:
                self._rfile.readline()
            if size > 0 and len(out) >= size:
                break
        return bytes(out)

class _LimitedBodyStream(io.RawIOBase):
    """Fixed Content-Length bounded reader."""

    def __init__(self, rfile, remaining: int):
        self._rfile = rfile
        self._rem = max(0, remaining)

    def readable(self) -> bool:
        return True

    def read(self, size: int = -1) -> bytes:
        if self._rem <= 0 or size == 0:
            return b""
        want = self._rem if size < 0 else min(self._rem, size)
        data = self._rfile.read(want)
        self._rem -= len(data)
        return data

def _native_pick_folder(title: str = "Select Folder") -> str:
    try:
        if sys.platform.startswith("linux"):
            if shutil.which("zenity"):
                r = subprocess.run(["zenity", "--file-selection", "--directory", f"--title={title}"], capture_output=True, text=True, timeout=120)
                return r.stdout.strip() if r.returncode == 0 else ""
            if shutil.which("kdialog"):
                r = subprocess.run(["kdialog", "--getexistingdirectory", os.path.expanduser("~"), "--title", title], capture_output=True, text=True, timeout=120)
                return r.stdout.strip() if r.returncode == 0 else ""
        elif sys.platform == "darwin":
            r = subprocess.run(["osascript", "-e", f'POSIX path of (choose folder with prompt "{title}")'], capture_output=True, text=True, timeout=120)
            return r.stdout.strip() if r.returncode == 0 else ""
        elif sys.platform == "win32":
            ps = (
                "Add-Type -AssemblyName System.Windows.Forms;"
                "$d = New-Object System.Windows.Forms.FolderBrowserDialog;"
                f"$d.Description = '{title}';"
                "if ($d.ShowDialog() -eq 'OK') { Write-Output $d.SelectedPath }"
            )
            r = subprocess.run(["powershell", "-NoProfile", "-Command", ps], capture_output=True, text=True, timeout=120, creationflags=0x08000000)
            return r.stdout.strip() if r.returncode == 0 else ""
    except Exception:
        pass
    try:
        import tkinter as tk
        from tkinter import filedialog
        root = tk.Tk()
        root.withdraw()
        root.attributes("-topmost", True)
        p = filedialog.askdirectory(title=title)
        root.destroy()
        return p or ""
    except Exception:
        return ""

def _native_pick_files(title: str = "Select Files to Send") -> List[str]:
    """Native multi-file picker returning local disk paths to avoid browser staging copies."""
    try:
        if sys.platform.startswith("linux"):
            if shutil.which("zenity"):
                r = subprocess.run(
                    ["zenity", "--file-selection", "--multiple", "--separator=\n", f"--title={title}"],
                    capture_output=True, text=True, timeout=120,
                )
                if r.returncode == 0 and r.stdout.strip():
                    return [p for p in r.stdout.splitlines() if p and os.path.isfile(p)]
                return []
            if shutil.which("kdialog"):
                r = subprocess.run(
                    ["kdialog", "--getopenfilename", "--multiple", "--separate-output", os.path.expanduser("~"), "--title", title],
                    capture_output=True, text=True, timeout=120,
                )
                if r.returncode == 0 and r.stdout.strip():
                    return [p for p in r.stdout.splitlines() if p and os.path.isfile(p)]
                return []
        elif sys.platform == "darwin":
            script = (
                f'set fs to choose file with prompt "{title}" with multiple selections allowed\n'
                'set out to ""\n'
                'repeat with f in fs\n'
                'set out to out & POSIX path of f & linefeed\n'
                'end repeat\n'
                'return out'
            )
            r = subprocess.run(["osascript", "-e", script], capture_output=True, text=True, timeout=120)
            if r.returncode == 0 and r.stdout.strip():
                return [p for p in r.stdout.splitlines() if p and os.path.isfile(p)]
            return []
        elif sys.platform == "win32":
            ps = (
                "Add-Type -AssemblyName System.Windows.Forms;"
                "$d = New-Object System.Windows.Forms.OpenFileDialog;"
                f"$d.Title = '{title}';"
                "$d.Multiselect = $true;"
                "if ($d.ShowDialog() -eq 'OK') { $d.FileNames | ForEach-Object { Write-Output $_ } }"
            )
            r = subprocess.run(["powershell", "-NoProfile", "-Command", ps], capture_output=True, text=True, timeout=120, creationflags=0x08000000)
            if r.returncode == 0 and r.stdout.strip():
                return [p for p in r.stdout.splitlines() if p and os.path.isfile(p)]
            return []
    except Exception:
        pass
    try:
        import tkinter as tk
        from tkinter import filedialog
        root = tk.Tk()
        root.withdraw()
        root.attributes("-topmost", True)
        paths = filedialog.askopenfilenames(title=title)
        root.destroy()
        return [p for p in (paths or []) if p and os.path.isfile(p)]
    except Exception:
        return []

def _open_os_path(path: str) -> bool:
    if not path or not os.path.exists(path):
        return False
    try:
        if sys.platform == "win32":
            os.startfile(path)  # type: ignore[attr-defined]
        elif sys.platform == "darwin":
            subprocess.Popen(["open", path])
        else:
            subprocess.Popen(["xdg-open", path])
        return True
    except Exception:
        return False

class _ThreadedHTTPServer(socketserver.ThreadingMixIn, http.server.HTTPServer):
    allow_reuse_address = True
    daemon_threads = True
    request_queue_size = 64

    def server_bind(self) -> None:
        try:
            self.socket.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, SOCKET_BUF_BYTES)
        except OSError:
            pass
        super().server_bind()

    def handle_error(self, request, client_address) -> None:
        exc = sys.exc_info()[1]
        if isinstance(exc, (BrokenPipeError, ConnectionResetError, ConnectionAbortedError, TimeoutError)):
            return
        super().handle_error(request, client_address)

class DirectDropHttpServer:
    def __init__(
        self,
        config: ConfigStore,
        drive: LocalDriveManager,
        access: ClientAccessManager,
        transfers: DirectTransferManager,
        discovery: DiscoveryDaemon,
        port: Optional[int] = None,
    ):
        self.config = config
        self.drive = drive
        self.access = access
        self.transfers = transfers
        self.discovery = discovery
        self.port = port or config.port
        self._httpd: Optional[_ThreadedHTTPServer] = None
        self._thread: Optional[threading.Thread] = None
        self._stage_dir = tempfile.mkdtemp(prefix="directdrop_stage_")

    def _current_lan_ip(self) -> str:
        return self.discovery.lan_ip or detect_lan_ip(self.config.ip_filter)

    def _info_dict(self, is_host: bool) -> dict:
        lan_ip = self._current_lan_ip()
        return {
            "app": APP_NAME,
            "version": APP_VERSION,
            "platform": current_platform_id(),
            "os": current_os_label(),
            "deviceType": "desktop",
            "protocol": PROTOCOL_ID,
            "deviceId": self.config.device_id,
            "deviceName": self.config.device_alias,
            "lanIp": lan_ip,
            "lanUrl": f"http://{lan_ip}:{self.port}" if lan_ip else f"http://127.0.0.1:{self.port}",
            "port": self.port,
            "isHost": bool(is_host),
            "driveEnabled": self.drive.has_roots(),
            "hasReceivePin": self.config.has_receive_pin(),
            "hasDrivePassword": self.config.has_drive_password(),
        }

    def _settings_dict(self) -> dict:
        return {
            "deviceAlias": self.config.device_alias,
            "port": self.config.port,
            "saveDir": self.config.save_dir,
            "quickSaveMode": self.config.quick_save_mode,
            "readOnly": self.config.read_only,
            "ipApprove": self.config.ip_approve,
            "hasReceivePin": self.config.has_receive_pin(),
            "hasDrivePassword": self.config.has_drive_password(),
            "animationsEnabled": self.config.animations_enabled,
            "saveHistory": self.config.save_history,
            "theme": self.config.theme,
            "accent": self.config.accent,
            "ipFilter": self.config.ip_filter,
        }

    def start(self) -> None:
        if self._httpd is not None:
            return
        ctx = self

        class Handler(http.server.BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"
            rbufsize = STREAM_CHUNK_BYTES
            wbufsize = STREAM_CHUNK_BYTES

            disable_nagle_algorithm = True

            def setup(self) -> None:
                try:
                    self.request.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
                    self.request.setsockopt(socket.SOL_SOCKET, socket.SO_SNDBUF, SOCKET_BUF_BYTES)
                    self.request.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, SOCKET_BUF_BYTES)
                except OSError:
                    pass
                super().setup()

            def log_message(self, fmt, *args):
                return

            def _remote_ip(self) -> str:
                return normalize_ip(self.client_address[0] if self.client_address else "")

            def _is_host(self) -> bool:
                return is_loopback_ip(self._remote_ip())

            def _add_cors(self) -> None:
                self.send_header("Access-Control-Allow-Origin", "*")
                self.send_header("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS, HEAD")
                self.send_header("Access-Control-Allow-Headers", "Content-Type, Authorization, Range, X-File-Name")
                self.send_header("Access-Control-Allow-Private-Network", "true")

            def _send_json(self, code: int, obj: dict) -> None:
                raw = json.dumps(obj, separators=(",", ":")).encode("utf-8")
                self.send_response(code)
                self._add_cors()
                self.send_header("Content-Type", "application/json; charset=utf-8")
                self.send_header("Cache-Control", "no-store")
                self.send_header("Content-Length", str(len(raw)))
                self.end_headers()
                if self.command != "HEAD":
                    self.wfile.write(raw)
                    self.wfile.flush()

            def _send_text(self, code: int, text: str, content_type: str = "text/plain; charset=utf-8") -> None:
                raw = text.encode("utf-8")
                self.send_response(code)
                self._add_cors()
                self.send_header("Content-Type", content_type)
                self.send_header("Content-Length", str(len(raw)))
                self.end_headers()
                if self.command != "HEAD":
                    self.wfile.write(raw)
                    self.wfile.flush()

            def _body_stream(self):
                te = (self.headers.get("Transfer-Encoding") or "").lower()
                if "chunked" in te:
                    return _ChunkedBodyStream(self.rfile)
                cl_raw = (self.headers.get("Content-Length") or "0").strip()
                try:
                    cl = max(0, int(cl_raw))
                except ValueError:
                    cl = 0
                return _LimitedBodyStream(self.rfile, cl)

            def _read_json_body(self) -> Optional[dict]:
                stream = self._body_stream()
                raw = stream.read(MAX_JSON_BYTES + 1)
                if len(raw) > MAX_JSON_BYTES or not raw:
                    return None
                try:
                    obj = json.loads(raw.decode("utf-8"))
                    return obj if isinstance(obj, dict) else None
                except Exception:
                    return None

            def _require_host(self) -> bool:
                if self._is_host():
                    return True
                self._send_json(403, {"error": "host-only", "message": "This action is only allowed from the local PC host."})
                return False

            def _require_drive_auth(self) -> bool:
                if self._is_host() or not ctx.config.has_drive_password():
                    return True
                pw = parse_basic_auth_password(self.headers.get("Authorization"))
                if ctx.config.verify_drive_password(pw):
                    return True
                raw = json.dumps({"error": "auth-required", "message": "Password required"}).encode("utf-8")
                self.send_response(401)
                self._add_cors()
                self.send_header("WWW-Authenticate", 'Basic realm="DirectDrop Shared Folders"')
                self.send_header("Content-Type", "application/json; charset=utf-8")
                self.send_header("Content-Length", str(len(raw)))
                self.end_headers()
                if self.command != "HEAD":
                    self.wfile.write(raw)
                    self.wfile.flush()
                return False

            def _check_access(self, path: str) -> bool:
                if self._is_host() or path.startswith("/api/v1/") or path in ("/", "/style.css", "/app.js", "/manifest.webmanifest", "/avatar.png"):
                    return True
                allowed, state = ctx.access.check_and_touch(self._remote_ip(), self.headers.get("User-Agent") or "")
                if not allowed:
                    msg = "Access blocked by host" if state == "blocked" else "Waiting for host approval"
                    self._send_json(403, {"error": state, "message": msg})
                    return False
                return True

            def do_OPTIONS(self):
                self.send_response(204)
                self._add_cors()
                self.send_header("Content-Length", "0")
                self.end_headers()

            def do_HEAD(self):
                self.do_GET(head_only=True)

            def do_GET(self, head_only: bool = False):
                parsed = urllib.parse.urlsplit(self.path)
                path = parsed.path
                qs = urllib.parse.parse_qs(parsed.query, keep_blank_values=True)
                def q(name: str) -> str:
                    return qs.get(name, [""])[0]

                if not self._check_access(path):
                    return

                if path == "/api/v1/info":
                    self._send_json(200, ctx._info_dict(self._is_host()))
                    return

                if path == "/api/v1/devices":
                    devs = [
                        {
                            "ip": d.ip,
                            "port": d.port,
                            "name": d.name,
                            "os": d.os_name,
                            "encrypted": d.encrypted,
                            "deviceId": d.device_id,
                            "trusted": ctx.config.is_device_trusted(d.device_id) if self._is_host() else False,
                        }
                        for d in ctx.discovery.get_devices()
                    ]
                    self._send_json(200, {"devices": devs, "scanning": ctx.discovery.is_scanning()})
                    return

                if path == "/api/v1/state":
                    is_host = self._is_host()
                    devs = [
                        {
                            "ip": d.ip,
                            "port": d.port,
                            "name": d.name,
                            "os": d.os_name,
                            "encrypted": d.encrypted,
                            "deviceId": d.device_id,
                            "trusted": ctx.config.is_device_trusted(d.device_id) if is_host else False,
                        }
                        for d in ctx.discovery.get_devices()
                    ]
                    payload = {
                        "info": ctx._info_dict(is_host),
                        "scanning": ctx.discovery.is_scanning(),
                        "devices": devs,
                        "roots": ctx.drive.list_roots_dict(is_host, ctx.access.ip_approve_enabled)["roots"],
                    }
                    if is_host:
                        payload["transfers"] = [t.to_dict() for t in ctx.transfers.get_snapshot()[:40]]
                        payload["pendingOffers"] = [t.to_dict() for t in ctx.transfers.get_pending_offers()]
                        payload["clients"] = ctx.access.to_dict()["clients"]
                        payload["settings"] = ctx._settings_dict()
                        payload["recentPeers"] = ctx.config.get_recent_peers()
                    else:
                        payload["transfers"] = []
                        payload["pendingOffers"] = []
                        payload["clients"] = []
                        payload["settings"] = None
                        payload["recentPeers"] = []
                    self._send_json(200, payload)
                    return

                if path == "/api/v1/settings":
                    if not self._require_host():
                        return
                    self._send_json(200, ctx._settings_dict())
                    return

                if path == "/api/v1/qr":
                    lan_ip = ctx._current_lan_ip()
                    target_url = q("text") or (f"http://{lan_ip}:{ctx.port}" if lan_ip else f"http://127.0.0.1:{ctx.port}")
                    svg = make_qr_svg(target_url)
                    self._send_text(200, svg, "image/svg+xml; charset=utf-8")
                    return

                if path == "/api/v1/remote/files":
                    if not self._require_host():
                        return
                    base = q("baseUrl")
                    if not base:
                        self._send_json(400, {"error": "bad-request", "message": "Missing baseUrl"})
                        return
                    listing = ctx.transfers.fetch_remote_files(base, q("path"), q("password"))
                    self._send_json(200, {
                        "path": listing.path,
                        "error": listing.error,
                        "entries": [
                            {"name": e.name, "path": e.path, "size": e.size, "kind": e.kind, "mime": e.mime}
                            for e in listing.entries
                        ],
                    })
                    return

                if path == "/api/v1/remote/stream":
                    if not self._require_host():
                        return
                    self._proxy_remote_stream(q("baseUrl"), q("path"), q("password"), head_only=head_only)
                    return

                static_assets = {
                    "/style.css": ("style.css", "text/css; charset=utf-8"),
                    "/app.js": ("app.js", "application/javascript; charset=utf-8"),
                    "/manifest.webmanifest": ("manifest.webmanifest", "application/manifest+json; charset=utf-8"),
                    "/avatar.png": ("avatar.png", "image/png"),
                }
                if path in static_assets:
                    fname, ctype = static_assets[path]
                    raw = get_web_asset(fname)
                    if not raw:
                        self._send_json(404, {"error": "not-found", "message": f"{fname} not found"})
                        return
                    self.send_response(200)
                    self._add_cors()
                    self.send_header("Content-Type", ctype)
                    self.send_header("Cache-Control", "no-cache")
                    self.send_header("Content-Length", str(len(raw)))
                    self.end_headers()
                    if not head_only:
                        self.wfile.write(raw)
                        self.wfile.flush()
                    return

                if path == "/":
                    ua = (self.headers.get("User-Agent") or "").lower()
                    accept = (self.headers.get("Accept") or "").lower()
                    if "curl" in ua and ctx.drive.has_roots():
                        if not self._require_drive_auth():
                            return
                        listing = ctx.drive.list_entries_dict("", "") or {}
                        lines = [
                            (e["path"] + ("/" if e["kind"] == "folder" else ""))
                            for e in listing.get("entries", [])
                        ]
                        self._send_text(200, "\n".join(lines) + ("\n" if lines else ""))
                        return
                    if "application/json" in accept and "text/html" not in accept:
                        self._send_json(200, ctx._info_dict(self._is_host()))
                        return
                    html = get_web_asset("index.html")
                    self.send_response(200)
                    self._add_cors()
                    self.send_header("Content-Type", "text/html; charset=utf-8")
                    self.send_header("Cache-Control", "no-cache")
                    self.send_header("Content-Length", str(len(html)))
                    self.end_headers()
                    if not head_only:
                        self.wfile.write(html)
                        self.wfile.flush()
                    return

                if path == "/api/v1/offer":
                    tid = q("id")
                    self._send_json(200, ctx.transfers.await_offer_status(tid, 20.0))
                    return

                if path == "/api/drive/roots":
                    if not self._require_drive_auth():
                        return
                    self._send_json(200, ctx.drive.list_roots_dict(self._is_host(), ctx.access.ip_approve_enabled))
                    return

                if path == "/api/drive/files":
                    if not self._require_drive_auth():
                        return
                    listing = ctx.drive.list_entries_dict(q("path"), q("q"))
                    if listing is None:
                        self._send_json(404, {"error": "not-found", "message": "Folder not found"})
                        return
                    raw = json.dumps(listing, separators=(",", ":")).encode("utf-8")
                    ae = (self.headers.get("Accept-Encoding") or "").lower()
                    use_gz = "gzip" in ae and len(raw) > 512
                    body = gzip.compress(raw) if use_gz else raw
                    self.send_response(200)
                    self._add_cors()
                    self.send_header("Content-Type", "application/json; charset=utf-8")
                    self.send_header("Cache-Control", "no-cache")
                    if use_gz:
                        self.send_header("Content-Encoding", "gzip")
                    self.send_header("Content-Length", str(len(body)))
                    self.end_headers()
                    if not head_only:
                        self.wfile.write(body)
                        self.wfile.flush()
                    return

                if path in ("/api/drive/download", "/api/drive/stream"):
                    if not self._require_drive_auth():
                        return
                    res = ctx.drive.resolve_path(q("path"))
                    if res is None or res.is_dir:
                        self._send_json(404, {"error": "not-found", "message": "File not found"})
                        return
                    self._serve_file(res.abs_path, res.name, inline=(path == "/api/drive/stream"), head_only=head_only)
                    return

                if path == "/api/drive/zip":
                    if not self._require_drive_auth():
                        return
                    items = ctx.drive.collect_zip_items(None, q("path"))
                    self._serve_zip(items, head_only=head_only)
                    return

                if not path.startswith("/api/") and ctx.drive.has_roots():
                    if not self._require_drive_auth():
                        return
                    decoded = urllib.parse.unquote(path.lstrip("/"))
                    res = ctx.drive.resolve_path(decoded)
                    if res is not None and not res.is_dir:
                        self._serve_file(res.abs_path, res.name, inline=False, head_only=head_only)
                        return

                self._send_json(404, {"error": "not-found", "message": "Not found"})

            def do_POST(self):
                parsed = urllib.parse.urlsplit(self.path)
                path = parsed.path
                qs = urllib.parse.parse_qs(parsed.query, keep_blank_values=True)
                def q(name: str) -> str:
                    return qs.get(name, [""])[0]

                if not self._check_access(path):
                    return

                if path == "/api/v1/offer":
                    body = self._read_json_body()
                    if body is None:
                        self._send_json(400, {"error": "bad-request", "message": "Invalid JSON"})
                        return
                    sender_dev_id = str(body.get("senderDeviceId") or "")
                    sender_port = int(body.get("senderPort") or 0)
                    remote_ip = self._remote_ip()
                    if (sender_dev_id and sender_dev_id == ctx.config.device_id) or (
                        remote_ip in get_all_local_ipv4s() and (sender_port == 0 or sender_port == ctx.port)
                    ):
                        self._send_json(403, {"error": "self-connection", "message": "Cannot send files to your own device."})
                        return

                    if ctx.config.has_receive_pin():
                        if not ctx.config.verify_receive_pin(str(body.get("pin") or "")):
                            self._send_json(401, {"error": "pin-required", "message": "Receiver requires a PIN."})
                            return

                    sender_pub = str(body.get("senderPubKey") or "")
                    if not sender_pub:
                        self._send_json(400, {"error": "handshake-required", "message": "Protocol handshake key required."})
                        return

                    is_text = body.get("kind") == "text"
                    files_raw = body.get("files") or []
                    files: List[FileSpec] = []
                    if isinstance(files_raw, list):
                        for fo in files_raw[:200]:
                            if not isinstance(fo, dict):
                                continue
                            files.append(FileSpec(
                                name=sanitize_filename(str(fo.get("name") or "file")),
                                size=max(0, int(fo.get("size") or 0)),
                                mime=str(fo.get("mime") or "application/octet-stream"),
                                inline_text=fo.get("preview") if "preview" in fo else None,
                            ))
                    if not files:
                        self._send_json(400, {"error": "empty-offer", "message": "No files specified"})
                        return

                    item = ctx.transfers.create_incoming_batch_offer(
                        str(body.get("senderName") or remote_ip),
                        sender_dev_id,
                        remote_ip,
                        sender_pub,
                        files,
                        is_text,
                    )
                    self._send_json(200, {"ok": True, "id": item.id, "protocol": PROTOCOL_ID})
                    return

                if path == "/api/v1/upload":
                    tid = q("id")
                    token = q("token")
                    try:
                        idx = int(q("index") or "0")
                    except ValueError:
                        idx = 0
                    self.close_connection = True
                    ok = ctx.transfers.receive_encrypted_file(tid, idx, token, self._body_stream())
                    if not ok:
                        self._send_json(403, {"error": "upload-rejected", "message": "Transfer rejected or canceled"})
                    else:
                        self._send_json(200, {"ok": True})
                    return

                if path == "/api/v1/cancel":
                    tid = q("id")
                    if tid:
                        ctx.transfers.cancel_transfer(tid, notify_remote=False)
                    self._send_json(200, {"ok": True})
                    return

                if path == "/api/v1/scan":
                    if not self._require_host():
                        return
                    started = ctx.discovery.scan_subnet_async(ctx._current_lan_ip(), ctx.port)
                    self._send_json(200, {"ok": True, "started": started})
                    return

                if path == "/api/v1/trust":
                    if not self._require_host():
                        return
                    body = self._read_json_body() or {}
                    dev_id = str(body.get("deviceId") or "")
                    if not dev_id:
                        self._send_json(400, {"error": "bad-request", "message": "Missing deviceId"})
                        return
                    ctx.config.set_device_trusted(dev_id, bool(body.get("trusted", True)))
                    self._send_json(200, {"ok": True})
                    return

                if path == "/api/v1/offer/respond":
                    if not self._require_host():
                        return
                    body = self._read_json_body() or {}
                    tid = str(body.get("id") or "")
                    accept = bool(body.get("accept", False))
                    sel = body.get("acceptedIndices")
                    if body.get("trustDevice") and body.get("peerDeviceId"):
                        ctx.config.set_device_trusted(str(body["peerDeviceId"]), True)
                    ctx.transfers.respond_to_offer(tid, accept, sel if isinstance(sel, list) else None)
                    self._send_json(200, {"ok": True})
                    return

                if path == "/api/v1/transfers/cancel":
                    if not self._require_host():
                        return
                    body = self._read_json_body() or {}
                    tid = str(body.get("id") or "")
                    if tid:
                        ctx.transfers.cancel_transfer(tid, notify_remote=True)
                    self._send_json(200, {"ok": True})
                    return

                if path == "/api/v1/transfers/retry":
                    if not self._require_host():
                        return
                    body = self._read_json_body() or {}
                    tid = str(body.get("id") or "")
                    ok = ctx.transfers.retry_transfer(tid) if tid else False
                    self._send_json(200 if ok else 400, {"ok": ok})
                    return

                if path == "/api/v1/transfers/clear":
                    if not self._require_host():
                        return
                    ctx.transfers.clear_completed()
                    self._send_json(200, {"ok": True})
                    return

                if path == "/api/v1/transfers/retry-pin":
                    if not self._require_host():
                        return
                    body = self._read_json_body() or {}
                    tid = str(body.get("id") or "")
                    pin = str(body.get("pin") or "")
                    if not tid:
                        self._send_json(400, {"error": "bad-request", "message": "Missing transfer id"})
                        return
                    ctx.transfers.retry_with_pin(tid, pin)
                    self._send_json(200, {"ok": True})
                    return

                if path == "/api/v1/send-text":
                    if not self._require_host():
                        return
                    body = self._read_json_body() or {}
                    base = str(body.get("peerBaseUrl") or "")
                    name = str(body.get("peerName") or base)
                    text = str(body.get("text") or "")
                    pin = str(body.get("pin") or "")
                    if not base or not text:
                        self._send_json(400, {"error": "bad-request", "message": "Missing peer or text"})
                        return
                    item = ctx.transfers.send_text_to_peer(base, name, text, pin=pin)
                    self._send_json(200, {"ok": True, "transfer": item.to_dict() if item else None})
                    return

                if path == "/api/v1/send-stage":
                    if not self._require_host():
                        return
                    fname = sanitize_filename(q("name") or self.headers.get("X-File-Name") or "file")
                    os.makedirs(ctx._stage_dir, exist_ok=True)
                    batch_dir = tempfile.mkdtemp(dir=ctx._stage_dir)
                    dest = os.path.join(batch_dir, fname)
                    stream = self._body_stream()
                    with open(dest, "wb", buffering=STREAM_CHUNK_BYTES) as f:
                        while True:
                            chunk = stream.read(STREAM_CHUNK_BYTES)
                            if not chunk:
                                break
                            f.write(chunk)
                    self._send_json(200, {"ok": True, "path": dest, "name": fname})
                    return

                if path == "/api/v1/send-local":
                    if not self._require_host():
                        return
                    body = self._read_json_body() or {}
                    base = str(body.get("peerBaseUrl") or "")
                    name = str(body.get("peerName") or base)
                    paths = [str(p) for p in (body.get("paths") or []) if p and os.path.isfile(str(p))]
                    cleanup = [str(p) for p in (body.get("cleanupPaths") or []) if p]
                    pin = str(body.get("pin") or "")
                    if not base or not paths:
                        self._send_json(400, {"error": "bad-request", "message": "Missing peer or valid files"})
                        return
                    item = ctx.transfers.send_files_to_peer(base, name, paths, pin=pin, cleanup_paths=cleanup)
                    self._send_json(200, {"ok": True, "transfer": item.to_dict() if item else None})
                    return

                if path == "/api/v1/remote/download":
                    if not self._require_host():
                        return
                    body = self._read_json_body() or {}
                    base = str(body.get("baseUrl") or "")
                    peer_name = str(body.get("peerName") or base)
                    pw = str(body.get("password") or "")
                    ent_raw = body.get("entry") or {}
                    if not base or not isinstance(ent_raw, dict) or not ent_raw.get("path"):
                        self._send_json(400, {"error": "bad-request", "message": "Missing remote file entry"})
                        return
                    entry = RemoteEntry(
                        name=str(ent_raw.get("name") or "file"),
                        path=str(ent_raw.get("path") or ""),
                        size=int(ent_raw.get("size") or 0),
                        kind=str(ent_raw.get("kind") or "file"),
                        mime=str(ent_raw.get("mime") or "application/octet-stream"),
                    )
                    item = ctx.transfers.download_remote_file(base, peer_name, entry, password=pw)
                    self._send_json(200, {"ok": True, "transfer": item.to_dict()})
                    return

                if path == "/api/v1/settings":
                    if not self._require_host():
                        return
                    body = self._read_json_body() or {}
                    if "deviceAlias" in body and str(body["deviceAlias"]).strip():
                        ctx.config.device_alias = str(body["deviceAlias"]).strip()
                    if "quickSaveMode" in body:
                        ctx.config.quick_save_mode = str(body["quickSaveMode"])
                    if "readOnly" in body:
                        ctx.config.read_only = bool(body["readOnly"])
                    if "ipApprove" in body:
                        ctx.config.ip_approve = bool(body["ipApprove"])
                        ctx.access.set_ip_approve(bool(body["ipApprove"]))
                    if "animationsEnabled" in body:
                        ctx.config.animations_enabled = bool(body["animationsEnabled"])
                    if "saveHistory" in body:
                        ctx.config.save_history = bool(body["saveHistory"])
                    if "theme" in body:
                        ctx.config.theme = str(body["theme"])
                    if "accent" in body:
                        ctx.config.accent = str(body["accent"])
                    if "ipFilter" in body:
                        ctx.config.ip_filter = str(body["ipFilter"])
                    if "saveDir" in body and str(body["saveDir"]).strip():
                        sd = os.path.abspath(os.path.expanduser(str(body["saveDir"]).strip()))
                        os.makedirs(sd, exist_ok=True)
                        ctx.config.save_dir = sd
                    if body.get("clearReceivePin"):
                        ctx.config.set_receive_pin("")
                    elif "receivePin" in body and body["receivePin"] is not None:
                        ctx.config.set_receive_pin(str(body["receivePin"]))
                    if body.get("clearDrivePassword"):
                        ctx.config.set_drive_password("")
                    elif "drivePassword" in body and body["drivePassword"] is not None:
                        ctx.config.set_drive_password(str(body["drivePassword"]))
                    self._send_json(200, {"ok": True, "settings": ctx._settings_dict()})
                    return

                if path == "/api/drive/roots/add":
                    if not self._require_host():
                        return
                    body = self._read_json_body() or {}
                    folder_path = str(body.get("path") or "").strip()
                    if not folder_path and body.get("pick"):
                        folder_path = _native_pick_folder("Select Folder to Share on LAN")
                    if not folder_path:
                        self._send_json(400, {"error": "cancelled", "message": "No folder selected"})
                        return
                    added = ctx.config.add_shared_folder(folder_path, body.get("name"))
                    if added is None:
                        self._send_json(400, {"error": "invalid-folder", "message": f"Folder not found: {folder_path}"})
                        return
                    self._send_json(200, {"ok": True, "root": {"name": added.name, "path": added.path}})
                    return

                if path == "/api/drive/roots/remove":
                    if not self._require_host():
                        return
                    body = self._read_json_body() or {}
                    target = str(body.get("name") or body.get("path") or "")
                    ok = ctx.config.remove_shared_folder(target)
                    self._send_json(200, {"ok": ok})
                    return

                if path == "/api/v1/clients/action":
                    if not self._require_host():
                        return
                    body = self._read_json_body() or {}
                    ok = ctx.access.set_client_status(str(body.get("ip") or ""), str(body.get("action") or ""))
                    self._send_json(200, {"ok": ok})
                    return

                if path == "/api/v1/host/pick-folder":
                    if not self._require_host():
                        return
                    body = self._read_json_body() or {}
                    picked = _native_pick_folder(str(body.get("title") or "Select Folder"))
                    self._send_json(200, {"ok": bool(picked), "path": picked})
                    return

                if path == "/api/v1/host/pick-files":
                    if not self._require_host():
                        return
                    body = self._read_json_body() or {}
                    picked = _native_pick_files(str(body.get("title") or "Select Files to Send"))
                    self._send_json(200, {"ok": bool(picked), "paths": picked})
                    return

                if path == "/api/v1/host/open":
                    if not self._require_host():
                        return
                    body = self._read_json_body() or {}
                    target = str(body.get("path") or ctx.config.save_dir)
                    ok = _open_os_path(target)
                    self._send_json(200, {"ok": ok})
                    return

                if path == "/api/drive/upload":
                    if not self._require_drive_auth():
                        return
                    saved, err = ctx.drive.upload_stream(q("path"), q("name") or "upload", self._body_stream(), allow_overwrite=False)
                    if saved is None:
                        self._send_json(400, {"error": "upload-failed", "message": err or "Upload failed"})
                    else:
                        self._send_json(200, {"ok": True, "name": saved})
                    return

                if path == "/api/drive/paste":
                    if not self._require_drive_auth():
                        return
                    body = self._read_json_body()
                    if not body or not str(body.get("text") or ""):
                        self._send_json(400, {"error": "bad-request", "message": "Text is empty"})
                        return
                    saved, err = ctx.drive.save_pasted_text(str(body.get("path") or ""), str(body.get("text")))
                    if saved is None:
                        self._send_json(400, {"error": "paste-failed", "message": err or "Could not save text"})
                    else:
                        self._send_json(200, {"ok": True, "name": saved})
                    return

                if path == "/api/drive/mkdir":
                    if not self._require_drive_auth():
                        return
                    body = self._read_json_body() or {}
                    created, err = ctx.drive.create_folder(str(body.get("path") or ""), str(body.get("name") or ""))
                    if created is None:
                        self._send_json(400, {"error": "mkdir-failed", "message": err or "Could not create folder"})
                    else:
                        self._send_json(200, {"ok": True, "name": created})
                    return

                if path == "/api/drive/rename":
                    if not self._require_drive_auth():
                        return
                    body = self._read_json_body() or {}
                    renamed, err = ctx.drive.rename_path(str(body.get("path") or ""), str(body.get("newName") or ""))
                    if renamed is None:
                        self._send_json(400, {"error": "rename-failed", "message": err or "Could not rename item"})
                    else:
                        self._send_json(200, {"ok": True, "name": renamed})
                    return

                if path == "/api/drive/delete":
                    if not self._require_drive_auth():
                        return
                    body = self._read_json_body()
                    paths = [str(p) for p in (body.get("paths") or []) if p] if body else []
                    if not paths:
                        self._send_json(400, {"error": "bad-request", "message": "No paths provided"})
                        return
                    deleted, errors = ctx.drive.delete_paths(paths)
                    if deleted == 0 and errors:
                        self._send_json(400, {"error": errors[0], "deleted": 0})
                    else:
                        self._send_json(200, {"ok": True, "deleted": deleted})
                    return

                if path == "/api/drive/zip":
                    if not self._require_drive_auth():
                        return
                    body = self._read_json_body() or {}
                    paths = [str(p) for p in (body.get("paths") or []) if p] if isinstance(body.get("paths"), list) else None
                    items = ctx.drive.collect_zip_items(paths, str(body.get("path") or ""))
                    self._serve_zip(items, head_only=False)
                    return

                self._send_json(404, {"error": "not-found", "message": "Not found"})

            def do_PUT(self):
                parsed = urllib.parse.urlsplit(self.path)
                path = parsed.path
                if not self._check_access(path) or not self._require_drive_auth():
                    return
                raw_rel = urllib.parse.unquote(path.lstrip("/"))
                if not raw_rel or raw_rel.startswith("api/"):
                    self._send_json(400, {"error": "bad-request", "message": "Invalid upload path"})
                    return
                root_names = {r.name for r in ctx.config.get_shared_folders()}
                segs = [s for s in raw_rel.replace("\\", "/").split("/") if s]
                if not segs:
                    self._send_json(400, {"error": "bad-request", "message": "Missing filename"})
                    return
                if len(segs) > 1 and segs[0] in root_names:
                    folder_vp, rel_file = segs[0], "/".join(segs[1:])
                else:
                    folder_vp, rel_file = "", raw_rel
                saved, err = ctx.drive.upload_stream(folder_vp, rel_file, self._body_stream(), allow_overwrite=True)
                if saved is None:
                    self._send_json(400, {"error": "upload-failed", "message": err or "Upload failed"})
                else:
                    self._send_text(201, f"Uploaded {saved}\n")

            def do_DELETE(self):
                parsed = urllib.parse.urlsplit(self.path)
                path = parsed.path
                if not self._check_access(path) or not self._require_drive_auth():
                    return
                raw_rel = urllib.parse.unquote(path.lstrip("/"))
                if not raw_rel or raw_rel.startswith("api/"):
                    self._send_json(400, {"error": "bad-request", "message": "Invalid delete path"})
                    return
                deleted, errors = ctx.drive.delete_paths([raw_rel])
                if deleted > 0:
                    self._send_text(200, f"Deleted {raw_rel}\n")
                else:
                    self._send_json(404, {"error": "not-found", "message": errors[0] if errors else "Delete failed"})

            def _proxy_remote_stream(self, raw_base: str, vpath: str, password: str, head_only: bool) -> None:
                """Proxy remote /api/drive/stream with Range/206 and optional Basic Auth for PC DirectStream."""
                base_url = normalize_base_url(raw_base)
                if not base_url or not vpath:
                    self._send_json(400, {"error": "bad-request", "message": "Missing baseUrl or path"})
                    return
                parsed = urllib.parse.urlsplit(base_url)
                host = parsed.hostname or ""
                port = parsed.port or DEFAULT_PORT
                req_path = f"/api/drive/stream?path={urllib.parse.quote(vpath)}"
                hdrs = {"User-Agent": f"DirectDrop-PC/{APP_VERSION}", "Connection": "close"}
                rng = self.headers.get("Range")
                if rng:
                    hdrs["Range"] = rng
                if password:
                    tok = base64.b64encode(f"directdrop:{password}".encode("utf-8")).decode("ascii")
                    hdrs["Authorization"] = f"Basic {tok}"

                self.close_connection = True
                conn = http.client.HTTPConnection(host, port, timeout=15)
                try:
                    conn.connect()
                    if conn.sock is not None:
                        try:
                            conn.sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
                            conn.sock.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, SOCKET_BUF_BYTES)
                        except OSError:
                            pass
                    conn.request("HEAD" if head_only else "GET", req_path, headers=hdrs)
                    resp = conn.getresponse()
                    self.send_response(resp.status)
                    self._add_cors()
                    for hk in ("Content-Type", "Content-Length", "Content-Range", "Accept-Ranges", "Content-Disposition"):
                        hv = resp.getheader(hk)
                        if hv:
                            self.send_header(hk, hv)
                    self.send_header("Cache-Control", "no-store")
                    self.send_header("Connection", "close")
                    self.end_headers()
                    if head_only:
                        return
                    while True:
                        chunk = resp.read(STREAM_CHUNK_BYTES)
                        if not chunk:
                            break
                        self.wfile.write(chunk)
                    self.wfile.flush()
                except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                    return
                except Exception as e:
                    try:
                        self._send_json(502, {"error": "proxy-failed", "message": str(e)[:120]})
                    except Exception:
                        pass
                finally:
                    try:
                        conn.close()
                    except Exception:
                        pass

            def _serve_file(self, filepath: str, filename: str, inline: bool, head_only: bool) -> None:
                total = os.path.getsize(filepath)
                ext = get_extension(filename)
                _, mime = classify_kind_and_mime(filename)
                force_attach = ext in ACTIVE_CONTENT_EXTS
                disp = "attachment" if (force_attach or not inline) else "inline"

                start, end = 0, max(0, total - 1)
                partial = False
                rng = self.headers.get("Range")
                if rng and rng.lower().startswith("bytes=") and total > 0:
                    spec = rng[6:].split(",", 1)[0].strip()
                    ok_range = False
                    if "-" in spec:
                        a, b = spec.split("-", 1)
                        try:
                            if a == "":
                                suf = int(b)
                                if suf > 0:
                                    start = max(0, total - suf)
                                    end = total - 1
                                    ok_range = True
                            else:
                                start = int(a)
                                end = (total - 1) if b == "" else min(total - 1, int(b))
                                ok_range = (0 <= start <= end < total)
                        except ValueError:
                            ok_range = False
                    if not ok_range:
                        self.close_connection = True
                        self.send_response(416)
                        self._add_cors()
                        self.send_header("Content-Range", f"bytes */{total}")
                        self.send_header("Content-Length", "0")
                        self.send_header("Connection", "close")
                        self.end_headers()
                        return
                    partial = True

                length = 0 if total == 0 else (end - start + 1)
                safe_name = sanitize_filename(filename).replace('"', "_")
                # Close ranged media connections so browser seek aborts cannot stall keep-alive sockets.
                self.close_connection = True
                self.send_response(206 if partial else 200)
                self._add_cors()
                self.send_header("Content-Type", mime)
                self.send_header("Accept-Ranges", "bytes")
                self.send_header("Cache-Control", "no-store")
                self.send_header("X-Content-Type-Options", "nosniff")
                self.send_header("Content-Disposition", f'{disp}; filename="{safe_name}"')
                if partial:
                    self.send_header("Content-Range", f"bytes {start}-{end}/{total}")
                self.send_header("Content-Length", str(length))
                self.send_header("Connection", "close")
                self.end_headers()
                if head_only or length == 0:
                    return
                try:
                    with open(filepath, "rb", buffering=STREAM_CHUNK_BYTES) as f:
                        if start > 0:
                            f.seek(start)
                        rem = length
                        while rem > 0:
                            chunk = f.read(min(STREAM_CHUNK_BYTES, rem))
                            if not chunk:
                                break
                            self.wfile.write(chunk)
                            rem -= len(chunk)
                    self.wfile.flush()
                except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                    return

            def _serve_zip(self, items: List[Tuple[str, str]], head_only: bool) -> None:
                if not items:
                    self._send_json(422, {"error": "empty", "message": "No files to zip"})
                    return
                stamp = datetime.datetime.now().strftime("%Y%m%d_%H%M%S")
                self.close_connection = True
                self.send_response(200)
                self._add_cors()
                self.send_header("Content-Type", "application/zip")
                self.send_header("Content-Disposition", f'attachment; filename="directdrop_{stamp}.zip"')
                self.send_header("Transfer-Encoding", "chunked")
                self.send_header("Connection", "close")
                self.end_headers()
                if head_only:
                    return
                try:
                    for chunk in iter_streaming_zip(items):
                        if chunk:
                            self.wfile.write(f"{len(chunk):x}\r\n".encode("ascii") + chunk + b"\r\n")
                    self.wfile.write(b"0\r\n\r\n")
                    self.wfile.flush()
                except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                    return

        self._httpd = _ThreadedHTTPServer(("0.0.0.0", self.port), Handler)
        self._thread = threading.Thread(target=self._httpd.serve_forever, name="dd-http-srv", daemon=True)
        self._thread.start()

    def stop(self) -> None:
        if self._httpd is not None:
            try:
                self._httpd.shutdown()
                self._httpd.server_close()
            except Exception:
                pass
            self._httpd = None
        self._thread = None
        try:
            shutil.rmtree(self._stage_dir, ignore_errors=True)
        except Exception:
            pass
