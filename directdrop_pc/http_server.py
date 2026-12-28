"""Threaded HTTP/1.1 server: dd-e2e-v1 native protocol + /api/drive/* + HTTP 206 + Chunked Upload + Web UI."""

from __future__ import annotations

import datetime
import gzip
import http.server
import io
import json
import os
import socketserver
import threading
import urllib.parse
from typing import Callable, List, Optional, Tuple

from . import APP_NAME, PROTOCOL_ID
from .config import ConfigStore, current_os_label, current_platform_id
from .discovery import DiscoveryDaemon
from .drive import LocalDriveManager, iter_streaming_zip
from .security import (
    ACTIVE_CONTENT_EXTS,
    ClientAccessManager,
    classify_kind_and_mime,
    constant_time_equals,
    get_all_local_ipv4s,
    get_extension,
    is_loopback_ip,
    normalize_ip,
    parse_basic_auth_password,
    sanitize_filename,
)
from .transfers import DirectTransferManager, FileSpec
from .web_ui import get_web_asset

MAX_JSON_BYTES = 64 * 1024


class _ChunkedBodyStream(io.RawIOBase):
    """Streaming RFC 9112 chunked transfer-encoding decoder (O(1) RAM for large Android uploads)."""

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
                self._chunk_rem = int(hex_part, 16)
                if self._chunk_rem == 0:
                    # Drain trailing headers until CRLF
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
                # Consume trailing CRLF after chunk payload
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


class _ThreadedHTTPServer(socketserver.ThreadingMixIn, http.server.HTTPServer):
    allow_reuse_address = True
    daemon_threads = True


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

    def start(self) -> None:
        if self._httpd is not None:
            return
        ctx = self

        class Handler(http.server.BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"

            def log_message(self, fmt, *args):
                return

            def _remote_ip(self) -> str:
                return normalize_ip(self.client_address[0] if self.client_address else "")

            def _add_cors(self) -> None:
                self.send_header("Access-Control-Allow-Origin", "*")
                self.send_header("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS, HEAD")
                self.send_header("Access-Control-Allow-Headers", "Content-Type, Authorization, Range")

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

            def _send_text(self, code: int, text: str, content_type: str = "text/plain; charset=utf-8") -> None:
                raw = text.encode("utf-8")
                self.send_response(code)
                self._add_cors()
                self.send_header("Content-Type", content_type)
                self.send_header("Content-Length", str(len(raw)))
                self.end_headers()
                if self.command != "HEAD":
                    self.wfile.write(raw)

            def _body_stream(self):
                te = (self.headers.get("Transfer-Encoding") or "").lower()
                if "chunked" in te:
                    return _ChunkedBodyStream(self.rfile)
                cl = int(self.headers.get("Content-Length") or "0")
                return _LimitedBodyStream(self.rfile, cl)

            def _read_json_body(self) -> Optional[dict]:
                stream = self._body_stream()
                raw = stream.read(MAX_JSON_BYTES + 1)
                if len(raw) > MAX_JSON_BYTES:
                    return None
                try:
                    obj = json.loads(raw.decode("utf-8"))
                    return obj if isinstance(obj, dict) else None
                except Exception:
                    return None

            def _require_drive_auth(self) -> bool:
                if not ctx.config.has_drive_password():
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
                return False

            def _check_access(self, path: str) -> bool:
                if path.startswith("/api/v1/") or path in ("/", "/manifest.webmanifest"):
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

                # 1. Info / Web UI / curl root
                if path == "/api/v1/info":
                    self._send_json(200, {
                        "app": APP_NAME,
                        "platform": current_platform_id(),
                        "os": current_os_label(),
                        "protocol": PROTOCOL_ID,
                        "deviceId": ctx.config.device_id,
                        "deviceName": ctx.config.device_alias,
                        "port": ctx.port,
                        "driveEnabled": ctx.drive.has_roots(),
                    })
                    return

                if path == "/api/v1/devices":
                    devs = [
                        {"ip": d.ip, "port": d.port, "name": d.name, "os": d.os_name, "encrypted": d.encrypted, "deviceId": d.device_id}
                        for d in ctx.discovery.get_devices()
                    ]
                    self._send_json(200, {"devices": devs})
                    return

                if path == "/manifest.webmanifest":
                    raw = get_web_asset("manifest.webmanifest")
                    self.send_response(200)
                    self._add_cors()
                    self.send_header("Content-Type", "application/manifest+json; charset=utf-8")
                    self.send_header("Content-Length", str(len(raw)))
                    self.end_headers()
                    if not head_only:
                        self.wfile.write(raw)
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
                        self._send_json(200, {
                            "app": APP_NAME,
                            "platform": current_platform_id(),
                            "os": current_os_label(),
                            "protocol": PROTOCOL_ID,
                            "deviceId": ctx.config.device_id,
                            "deviceName": ctx.config.device_alias,
                            "port": ctx.port,
                            "driveEnabled": ctx.drive.has_roots(),
                        })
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
                    return

                if path == "/api/v1/offer":
                    tid = q("id")
                    self._send_json(200, ctx.transfers.await_offer_status(tid, 20.0))
                    return

                # 2. Shared Folders API
                if path == "/api/drive/roots":
                    if not self._require_drive_auth():
                        return
                    self._send_json(200, ctx.drive.list_roots_dict(is_loopback_ip(self._remote_ip()), ctx.access.ip_approve_enabled))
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

                # 3. Direct curl file download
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

                # ---- Native Encrypted One-Tap Protocol (dd-e2e-v1) ----
                if path == "/api/v1/offer":
                    body = self._read_json_body()
                    if body is None:
                        self._send_json(400, {"error": "bad-request", "message": "Invalid JSON"})
                        return
                    sender_dev_id = str(body.get("senderDeviceId") or "")
                    sender_port = int(body.get("senderPort") or 0)
                    remote_ip = self._remote_ip()
                    if (sender_dev_id and constant_time_equals(ctx.config.device_id, sender_dev_id)) or (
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
                        self._send_json(400, {"error": "encryption-required", "message": "Encrypted handshake required (dd-e2e-v1)."})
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

                # ---- Shared Folders POST API ----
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
                        self.send_response(416)
                        self._add_cors()
                        self.send_header("Content-Range", f"bytes */{total}")
                        self.send_header("Content-Length", "0")
                        self.end_headers()
                        return
                    partial = True

                length = 0 if total == 0 else (end - start + 1)
                safe_name = sanitize_filename(filename).replace('"', "_")
                self.send_response(206 if partial else 200)
                self._add_cors()
                self.send_header("Content-Type", mime)
                self.send_header("Accept-Ranges", "bytes")
                self.send_header("X-Content-Type-Options", "nosniff")
                self.send_header("Content-Disposition", f'{disp}; filename="{safe_name}"')
                if partial:
                    self.send_header("Content-Range", f"bytes {start}-{end}/{total}")
                self.send_header("Content-Length", str(length))
                self.end_headers()
                if head_only or length == 0:
                    return
                with open(filepath, "rb") as f:
                    if start > 0:
                        f.seek(start)
                    rem = length
                    while rem > 0:
                        chunk = f.read(min(64 * 1024, rem))
                        if not chunk:
                            break
                        self.wfile.write(chunk)
                        rem -= len(chunk)

            def _serve_zip(self, items: List[Tuple[str, str]], head_only: bool) -> None:
                if not items:
                    self._send_json(422, {"error": "empty", "message": "No files to zip"})
                    return
                stamp = datetime.datetime.now().strftime("%Y%m%d_%H%M%S")
                self.send_response(200)
                self._add_cors()
                self.send_header("Content-Type", "application/zip")
                self.send_header("Content-Disposition", f'attachment; filename="directdrop_{stamp}.zip"')
                self.send_header("Transfer-Encoding", "chunked")
                self.end_headers()
                if head_only:
                    return
                for chunk in iter_streaming_zip(items):
                    if chunk:
                        self.wfile.write(f"{len(chunk):x}\r\n".encode("ascii") + chunk + b"\r\n")
                self.wfile.write(b"0\r\n\r\n")
                self.wfile.flush()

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
