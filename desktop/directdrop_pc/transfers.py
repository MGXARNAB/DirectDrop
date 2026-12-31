"""Direct encrypted transfers (dd-e2e-v1) and remote shared-folder client."""

from __future__ import annotations

import base64
import http.client
import io
import json
import os
import socket
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass, field
from typing import Callable, Dict, List, Optional, Tuple

from . import APP_VERSION, DEFAULT_PORT, PROTOCOL_ID
from .config import ConfigStore, QUICK_SAVE_ALL, QUICK_SAVE_TRUSTED
from .crypto_e2e import decrypt_stream, derive_session_key, encrypt_stream, generate_ephemeral_keypair
from .security import (
    classify_kind_and_mime,
    constant_time_equals,
    get_all_local_ipv4s,
    random_token,
    unique_filepath,
)

SOCKET_BUF_BYTES = 512 * 1024
FILE_BUF_BYTES = 256 * 1024

def _tune_socket(sock: Optional[socket.socket]) -> None:
    if sock is None:
        return
    try:
        sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    except OSError:
        pass
    try:
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_SNDBUF, SOCKET_BUF_BYTES)
    except OSError:
        pass
    try:
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, SOCKET_BUF_BYTES)
    except OSError:
        pass

@dataclass
class FileSpec:
    name: str
    size: int
    mime: str
    source_path: Optional[str] = None
    inline_text: Optional[str] = None

@dataclass
class RemoteEntry:
    name: str
    path: str
    size: int
    kind: str
    mime: str

@dataclass
class RemoteListing:
    path: str
    entries: List[RemoteEntry]
    error: Optional[str] = None

@dataclass
class TransferItem:
    id: str
    direction: str
    peer_name: str
    peer_device_id: str
    peer_base_url: str
    files: List[FileSpec]
    total_bytes: int
    is_text_transfer: bool
    state: str
    message: str
    transferred_bytes: int = 0
    speed_bps: int = 0
    completed_files: int = 0
    expected_file_count: int = 0
    last_saved_path: Optional[str] = None
    last_saved_name: Optional[str] = None
    received_text: Optional[str] = None

    upload_token: Optional[str] = None
    sender_pub_key_b64: Optional[str] = None
    receiver_pub_key_b64: Optional[str] = None
    session_key: Optional[bytes] = None
    remote_offer_id: Optional[str] = None
    supplied_pin: str = ""
    pin_required: bool = False
    accepted_indices: Optional[List[int]] = None
    cleanup_paths: List[str] = field(default_factory=list)
    canceled: threading.Event = field(default_factory=threading.Event)
    decision_event: threading.Event = field(default_factory=threading.Event)
    created_at: float = field(default_factory=time.time)

    def __post_init__(self) -> None:
        if self.expected_file_count <= 0:
            self.expected_file_count = len(self.files)

    @property
    def display_title(self) -> str:
        if self.is_text_transfer:
            return "Text / Link"
        if not self.files:
            return "Transfer"
        if len(self.files) == 1:
            return self.files[0].name
        return f"{self.files[0].name} +{len(self.files) - 1} more"

    @property
    def percent(self) -> int:
        if self.state == "DONE":
            return 100
        if self.total_bytes <= 0:
            return 0
        return min(100, int((self.transferred_bytes * 100) / self.total_bytes))

    @property
    def can_retry(self) -> bool:
        if self.direction != "OUTGOING" or not self.peer_base_url or not self.files:
            return False
        if self.state not in ("FAILED", "CANCELED", "DECLINED"):
            return False
        if self.is_text_transfer:
            return True
        return all(f.source_path and os.path.isfile(f.source_path) for f in self.files)

    def cleanup_staged(self) -> None:
        for cp in self.cleanup_paths:
            try:
                if os.path.isfile(cp):
                    os.remove(cp)
                parent = os.path.dirname(cp)
                if parent and os.path.isdir(parent) and not os.listdir(parent):
                    os.rmdir(parent)
            except OSError:
                pass
        self.cleanup_paths.clear()

    def to_dict(self) -> dict:
        return {
            "id": self.id,
            "direction": self.direction,
            "peerName": self.peer_name,
            "peerDeviceId": self.peer_device_id,
            "peerBaseUrl": self.peer_base_url,
            "title": self.display_title,
            "totalBytes": self.total_bytes,
            "transferredBytes": self.transferred_bytes,
            "percent": self.percent,
            "speedBps": self.speed_bps if self.state == "TRANSFERRING" else 0,
            "completedFiles": self.completed_files,
            "expectedFileCount": self.expected_file_count,
            "isText": self.is_text_transfer,
            "state": self.state,
            "message": self.message,
            "pinRequired": self.pin_required,
            "canRetry": self.can_retry,
            "lastSavedPath": self.last_saved_path,
            "lastSavedName": self.last_saved_name,
            "receivedText": self.received_text,
            "files": [
                {
                    "index": idx,
                    "name": f.name,
                    "size": f.size,
                    "mime": f.mime,
                    "preview": f.inline_text[:280] if f.inline_text else None,
                }
                for idx, f in enumerate(self.files)
            ],
        }

def normalize_base_url(raw: str) -> str:
    s = (raw or "").strip()
    if not s:
        return ""
    if not s.startswith(("http://", "https://")):
        s = "http://" + s
    parsed = urllib.parse.urlsplit(s)
    host = parsed.hostname or ""
    if not host:
        return s.rstrip("/")
    port = parsed.port or DEFAULT_PORT
    scheme = parsed.scheme or "http"
    return f"{scheme}://{host}:{port}"

class DirectTransferManager:
    def __init__(
        self,
        config: ConfigStore,
        on_transfers_updated: Optional[Callable[[], None]] = None,
        on_incoming_offer: Optional[Callable[[TransferItem], None]] = None,
        on_pin_required: Optional[Callable[[TransferItem], None]] = None,
    ):
        self.config = config
        self.on_transfers_updated = on_transfers_updated
        self.on_incoming_offer = on_incoming_offer
        self.on_pin_required = on_pin_required
        self._lock = threading.RLock()
        self._transfers: Dict[str, TransferItem] = {}
        self._load_history()

    def _notify_updated(self) -> None:
        if self.on_transfers_updated:
            try:
                self.on_transfers_updated()
            except Exception:
                pass

    def _load_history(self) -> None:
        if not self.config.save_history:
            return
        for rec in self.config.get_history():
            try:
                tid = str(rec.get("id") or random_token(8))
                item = TransferItem(
                    id=tid,
                    direction=str(rec.get("direction") or "INCOMING"),
                    peer_name=str(rec.get("peerName") or "Device"),
                    peer_device_id="",
                    peer_base_url="",
                    files=[FileSpec(name=str(rec.get("title") or "File"), size=int(rec.get("totalBytes") or 0), mime="*/*")],
                    total_bytes=int(rec.get("totalBytes") or 0),
                    is_text_transfer=bool(rec.get("isText", False)),
                    state="DONE",
                    message=str(rec.get("message") or "Completed"),
                    transferred_bytes=int(rec.get("totalBytes") or 0),
                    completed_files=1,
                    expected_file_count=1,
                    last_saved_path=rec.get("savedPath"),
                    last_saved_name=rec.get("savedName"),
                    received_text=rec.get("receivedText"),
                )
                self._transfers[tid] = item
            except Exception:
                continue

    def _persist_history(self) -> None:
        if not self.config.save_history:
            return
        records = []
        with self._lock:
            for t in reversed(list(self._transfers.values())):
                if t.state != "DONE":
                    continue
                records.append({
                    "id": t.id,
                    "direction": t.direction,
                    "peerName": t.peer_name,
                    "title": t.display_title,
                    "totalBytes": t.total_bytes,
                    "isText": t.is_text_transfer,
                    "message": t.message,
                    "savedPath": t.last_saved_path,
                    "savedName": t.last_saved_name,
                    "receivedText": t.received_text,
                })
                if len(records) >= 50:
                    break
        self.config.set_history(list(reversed(records)))

    def get_snapshot(self) -> List[TransferItem]:
        with self._lock:
            return list(reversed(list(self._transfers.values())))

    def get_pending_offers(self) -> List[TransferItem]:
        with self._lock:
            return [t for t in self._transfers.values() if t.direction == "INCOMING" and t.state == "PENDING_APPROVAL"]

    def clear_completed(self) -> None:
        with self._lock:
            keep = {}
            for k, v in self._transfers.items():
                if v.state in ("PENDING_APPROVAL", "TRANSFERRING"):
                    keep[k] = v
                else:
                    v.cleanup_staged()
            self._transfers = keep
        self._persist_history()
        self._notify_updated()

    def create_incoming_batch_offer(
        self,
        sender_name: str,
        sender_device_id: str,
        sender_ip: str,
        sender_pub_key_b64: str,
        files: List[FileSpec],
        is_text: bool,
    ) -> TransferItem:
        tid = random_token(12)
        total = sum(max(0, f.size) for f in files)
        item = TransferItem(
            id=tid,
            direction="INCOMING",
            peer_name=sender_name or sender_ip,
            peer_device_id=sender_device_id or "",
            peer_base_url=f"http://{sender_ip}:{DEFAULT_PORT}",
            files=files,
            total_bytes=total,
            is_text_transfer=is_text,
            state="PENDING_APPROVAL",
            message=f"Incoming from {sender_name or sender_ip}",
            sender_pub_key_b64=sender_pub_key_b64,
        )
        with self._lock:
            self._transfers[tid] = item

        qs_mode = self.config.quick_save_mode
        auto_accept = (
            qs_mode == QUICK_SAVE_ALL
            or (qs_mode == QUICK_SAVE_TRUSTED and self.config.is_device_trusted(sender_device_id))
        )
        if auto_accept:
            self.respond_to_offer(tid, True, None)
        else:
            self._notify_updated()
            if self.on_incoming_offer:
                try:
                    self.on_incoming_offer(item)
                except Exception:
                    pass
        return item

    def respond_to_offer(self, transfer_id: str, accept: bool, selected_indices: Optional[List[int]] = None) -> None:
        with self._lock:
            item = self._transfers.get(transfer_id)
        if item is None or item.state != "PENDING_APPROVAL":
            return

        if accept:
            if selected_indices:
                accepted = sorted({i for i in selected_indices if 0 <= i < len(item.files)})
            else:
                accepted = list(range(len(item.files)))
            if not accepted:
                accepted = list(range(len(item.files)))
            item.accepted_indices = accepted
            item.expected_file_count = len(accepted)
            item.total_bytes = sum(max(0, item.files[i].size) for i in accepted)
            item.upload_token = random_token(18)

            try:
                kp = generate_ephemeral_keypair()
                item.receiver_pub_key_b64 = kp.public_key_b64()
                if item.sender_pub_key_b64:
                    item.session_key = derive_session_key(kp, item.sender_pub_key_b64, item.id)
                item.state = "TRANSFERRING"
                item.message = "Waiting for encrypted stream…"
            except Exception as e:
                item.state = "FAILED"
                item.message = f"Key exchange failed: {e}"
        else:
            item.state = "DECLINED"
            item.message = "Declined"

        item.decision_event.set()
        self._notify_updated()

    def await_offer_status(self, transfer_id: str, wait_sec: float = 20.0) -> dict:
        with self._lock:
            item = self._transfers.get(transfer_id)
        if item is None:
            return {"status": "not-found"}
        if item.state == "PENDING_APPROVAL":
            item.decision_event.wait(timeout=wait_sec)
        if item.canceled.is_set() or item.state == "CANCELED":
            return {"status": "canceled"}
        if item.state == "PENDING_APPROVAL":
            return {"status": "pending"}
        if item.state == "DECLINED":
            return {"status": "declined"}
        if item.state in ("TRANSFERRING", "DONE") and item.upload_token:
            out = {
                "status": "approved",
                "token": item.upload_token,
                "protocol": PROTOCOL_ID,
                "receiverPubKey": item.receiver_pub_key_b64 or "",
            }
            if item.accepted_indices is not None:
                out["acceptedIndices"] = list(item.accepted_indices)
            return out
        return {"status": "failed"}

    def receive_encrypted_file(self, transfer_id: str, file_index: int, token: str, stream) -> bool:
        with self._lock:
            item = self._transfers.get(transfer_id)
        if item is None or item.canceled.is_set() or not item.upload_token or not constant_time_equals(item.upload_token, token):
            return False
        if file_index < 0 or file_index >= len(item.files) or item.session_key is None:
            return False
        if item.accepted_indices is not None and file_index not in item.accepted_indices:
            return False

        fspec = item.files[file_index]
        if item.is_text_transfer:
            try:
                buf = io.BytesIO()
                plain_n = decrypt_stream(stream, buf, item.session_key, item.id, file_index, item.canceled)
                item.received_text = buf.getvalue().decode("utf-8", errors="replace")
                item.transferred_bytes = plain_n
                item.completed_files = 1
                item.upload_token = None
                item.session_key = None
                item.state = "DONE"
                item.message = "Message received"
                self._persist_history()
                self._notify_updated()
                return True
            except Exception as e:
                item.state = "CANCELED" if item.canceled.is_set() else "FAILED"
                item.message = "Canceled" if item.canceled.is_set() else f"Decryption error: {e}"
                self._notify_updated()
                return False

        save_dir = self.config.save_dir
        dest_path = unique_filepath(save_dir, fspec.name)
        tmp_path = dest_path + ".ddpart"
        base_done = item.transferred_bytes
        last_t = [time.monotonic()]
        last_bytes = [0]
        ema_bps = [0.0]

        def _on_prog(done: int) -> None:
            now = time.monotonic()
            dt = now - last_t[0]
            if dt >= 0.16:
                inst = (done - last_bytes[0]) / dt
                ema_bps[0] = inst if ema_bps[0] <= 0.0 else (ema_bps[0] * 0.65 + inst * 0.35)
                last_t[0] = now
                last_bytes[0] = done
                item.transferred_bytes = base_done + done
                item.speed_bps = int(ema_bps[0])
                item.message = f"Receiving {item.completed_files + 1}/{item.expected_file_count} · {item.percent}%"
                self._notify_updated()

        try:
            with open(tmp_path, "wb", buffering=FILE_BUF_BYTES) as out_f:
                plain_n = decrypt_stream(stream, out_f, item.session_key, item.id, file_index, item.canceled, _on_prog)
            os.replace(tmp_path, dest_path)
            item.transferred_bytes = base_done + plain_n
            item.completed_files += 1
            item.last_saved_path = dest_path
            item.last_saved_name = os.path.basename(dest_path)
            if item.completed_files >= item.expected_file_count:
                item.upload_token = None
                item.session_key = None
                item.state = "DONE"
                item.message = f"Saved to {os.path.basename(save_dir)}"
                self._persist_history()
            else:
                item.message = f"Received {item.completed_files}/{item.expected_file_count}"
            self._notify_updated()
            return True
        except Exception as e:
            try:
                if os.path.exists(tmp_path):
                    os.remove(tmp_path)
            except OSError:
                pass
            item.state = "CANCELED" if item.canceled.is_set() else "FAILED"
            item.message = "Canceled" if item.canceled.is_set() else f"Transfer interrupted: {e}"
            self._notify_updated()
            return False

    def cancel_transfer(self, transfer_id: str, notify_remote: bool = True) -> None:
        with self._lock:
            item = self._transfers.get(transfer_id)
        if item is None:
            return
        item.canceled.set()
        item.state = "CANCELED"
        item.message = "Canceled"
        item.decision_event.set()
        self._notify_updated()
        if notify_remote and item.remote_offer_id and item.peer_base_url:
            url = f"{item.peer_base_url}/api/v1/cancel?id={urllib.parse.quote(item.remote_offer_id)}"
            threading.Thread(
                target=lambda: self._post_json_quiet(url, {}),
                daemon=True,
            ).start()

    def send_files_to_peer(self, raw_base_url: str, peer_label: str, file_paths: List[str], pin: str = "", cleanup_paths: Optional[List[str]] = None) -> Optional[TransferItem]:
        specs: List[FileSpec] = []
        for p in file_paths:
            if not p or not os.path.isfile(p):
                continue
            name = os.path.basename(p)
            _, mime = classify_kind_and_mime(name)
            specs.append(FileSpec(name=name, size=os.path.getsize(p), mime=mime, source_path=p))
        if not specs:
            return None
        return self._start_outgoing(raw_base_url, peer_label, specs, is_text=False, pin=pin, cleanup_paths=cleanup_paths)

    def send_text_to_peer(self, raw_base_url: str, peer_label: str, text: str, pin: str = "") -> Optional[TransferItem]:
        if not text:
            return None
        raw = text.encode("utf-8")
        spec = FileSpec(name="message.txt", size=len(raw), mime="text/plain; charset=utf-8", inline_text=text)
        return self._start_outgoing(raw_base_url, peer_label, [spec], is_text=True, pin=pin)

    def retry_transfer(self, transfer_id: str) -> bool:
        with self._lock:
            old = self._transfers.get(transfer_id)
        if old is None or not old.can_retry:
            return False
        old.pin_required = False
        old.canceled.clear()
        old.remote_offer_id = None
        old.state = "TRANSFERRING"
        old.transferred_bytes = 0
        old.completed_files = 0
        old.speed_bps = 0
        old.message = f"Retrying connection to {old.peer_name}…"
        self._notify_updated()
        threading.Thread(target=self._run_outgoing_batch, args=(old,), daemon=True).start()
        return True

    def retry_with_pin(self, transfer_id: str, pin: str) -> None:
        with self._lock:
            old = self._transfers.get(transfer_id)
        if old is None or old.direction != "OUTGOING":
            return
        old.supplied_pin = (pin or "").strip()
        old.pin_required = False
        old.canceled.clear()
        old.state = "TRANSFERRING"
        old.transferred_bytes = 0
        old.completed_files = 0
        old.speed_bps = 0
        old.message = "Retrying with PIN…"
        self._notify_updated()
        threading.Thread(target=self._run_outgoing_batch, args=(old,), daemon=True).start()

    def _start_outgoing(self, raw_base_url: str, peer_label: str, specs: List[FileSpec], is_text: bool, pin: str = "", cleanup_paths: Optional[List[str]] = None) -> TransferItem:
        base_url = normalize_base_url(raw_base_url)
        self.config.record_recent_peer(peer_label or base_url, base_url)
        tid = random_token(10)
        total = sum(max(0, s.size) for s in specs)
        item = TransferItem(
            id=tid,
            direction="OUTGOING",
            peer_name=peer_label or base_url,
            peer_device_id="",
            peer_base_url=base_url,
            files=specs,
            total_bytes=total,
            is_text_transfer=is_text,
            state="TRANSFERRING",
            message=f"Connecting to {peer_label or base_url}…",
            supplied_pin=pin,
            cleanup_paths=list(cleanup_paths or []),
        )
        with self._lock:
            self._transfers[tid] = item
        self._notify_updated()
        threading.Thread(target=self._run_outgoing_batch, args=(item,), daemon=True).start()
        return item

    def _run_outgoing_batch(self, item: TransferItem) -> None:
        try:
            parsed = urllib.parse.urlparse(item.peer_base_url)
            host = parsed.hostname or ""
            target_port = parsed.port or DEFAULT_PORT
            if host in get_all_local_ipv4s() and target_port == self.config.port:
                item.state = "FAILED"
                item.message = "Cannot send to your own device"
                self._notify_updated()
                return

            sender_kp = generate_ephemeral_keypair()
            sender_pub_b64 = sender_kp.public_key_b64()

            files_payload = []
            for fs in item.files:
                fo = {"name": fs.name, "size": fs.size, "mime": fs.mime}
                if fs.inline_text is not None:
                    fo["preview"] = (fs.inline_text[:280] + "…") if len(fs.inline_text) > 280 else fs.inline_text
                files_payload.append(fo)

            offer_body = {
                "protocol": PROTOCOL_ID,
                "kind": "text" if item.is_text_transfer else "files",
                "senderName": self.config.device_alias,
                "senderDeviceId": self.config.device_id,
                "senderPort": self.config.port,
                "senderPubKey": sender_pub_b64,
                "files": files_payload,
            }
            if item.supplied_pin:
                offer_body["pin"] = item.supplied_pin

            status, body = self._post_json(f"{item.peer_base_url}/api/v1/offer", offer_body, timeout=10.0)
            if item.canceled.is_set():
                return
            if status == 401:
                item.pin_required = True
                item.state = "FAILED"
                item.message = f"PIN required by {item.peer_name}"
                self._notify_updated()
                if self.on_pin_required:
                    self.on_pin_required(item)
                return
            if status != 200:
                item.state = "FAILED"
                item.message = self._parse_err(body, f"Offer rejected (HTTP {status})")
                self._notify_updated()
                return

            offer_json = json.loads(body)
            remote_id = str(offer_json.get("id") or "")
            if not remote_id:
                raise IOError("Invalid response from receiver")
            item.remote_offer_id = remote_id
            item.message = f"Waiting for {item.peer_name} to accept…"
            self._notify_updated()

            upload_token = ""
            receiver_pub_b64 = ""
            accepted_indices: Optional[List[int]] = None

            for _ in range(3):
                if item.canceled.is_set():
                    return
                st_code, st_body = self._get_json(
                    f"{item.peer_base_url}/api/v1/offer?id={urllib.parse.quote(remote_id)}",
                    timeout=22.0,
                )
                if item.canceled.is_set():
                    return
                if st_code != 200:
                    break
                st_obj = json.loads(st_body)
                st = st_obj.get("status", "")
                if st == "approved":
                    upload_token = str(st_obj.get("token") or "")
                    receiver_pub_b64 = str(st_obj.get("receiverPubKey") or "")
                    acc = st_obj.get("acceptedIndices")
                    if isinstance(acc, list) and acc:
                        accepted_indices = [int(i) for i in acc]
                    break
                if st == "declined":
                    item.state = "DECLINED"
                    item.message = f"Declined by {item.peer_name}"
                    self._notify_updated()
                    return
                if st == "canceled":
                    item.state = "CANCELED"
                    item.message = f"Canceled by {item.peer_name}"
                    self._notify_updated()
                    return

            if not upload_token or not receiver_pub_b64:
                item.state = "FAILED"
                item.message = f"Timed out waiting for {item.peer_name}"
                self._notify_updated()
                return

            to_send = [i for i in accepted_indices if 0 <= i < len(item.files)] if accepted_indices else list(range(len(item.files)))
            item.total_bytes = sum(max(0, item.files[i].size) for i in to_send)
            item.expected_file_count = len(to_send)

            aes_key = derive_session_key(sender_kp, receiver_pub_b64, remote_id)
            base_sent = 0
            for pos, file_idx in enumerate(to_send):
                if item.canceled.is_set():
                    return
                fs = item.files[file_idx]
                sent_n = self._stream_encrypted_spec(
                    item.peer_base_url, remote_id, upload_token, file_idx, fs, aes_key, pos, len(to_send), base_sent, item
                )
                base_sent += sent_n
                item.transferred_bytes = base_sent
                item.completed_files = pos + 1
                self._notify_updated()

            item.transferred_bytes = max(item.transferred_bytes, item.total_bytes)
            item.state = "DONE"
            item.pin_required = False
            item.message = f"Message sent to {item.peer_name}" if item.is_text_transfer else f"Sent to {item.peer_name}"
            item.cleanup_staged()
            self._persist_history()
            self._notify_updated()
        except Exception as e:
            if item.canceled.is_set():
                item.state = "CANCELED"
                item.message = "Canceled"
            else:
                item.state = "FAILED"
                item.message = str(e)[:120]
            self._notify_updated()

    def _stream_encrypted_spec(
        self,
        base_url: str,
        remote_offer_id: str,
        token: str,
        file_idx: int,
        fs: FileSpec,
        aes_key: bytes,
        pos: int,
        total_files: int,
        base_sent: int,
        item: TransferItem,
    ) -> int:
        parsed = urllib.parse.urlparse(base_url)
        host = parsed.hostname or "127.0.0.1"
        port = parsed.port or DEFAULT_PORT
        path = (
            f"/api/v1/upload?id={urllib.parse.quote(remote_offer_id)}"
            f"&index={file_idx}&token={urllib.parse.quote(token)}"
        )

        conn = http.client.HTTPConnection(host, port, timeout=12)
        try:
            conn.connect()
            _tune_socket(conn.sock)
            # Disable read/write timeout during bulk streaming; restore before reading final status.
            if conn.sock is not None:
                conn.sock.settimeout(None)

            conn.putrequest("POST", path)
            conn.putheader("Content-Type", "application/octet-stream")
            conn.putheader("Transfer-Encoding", "chunked")
            conn.putheader("User-Agent", f"DirectDrop-PC/{APP_VERSION}")
            conn.putheader("Connection", "close")
            conn.endheaders()

            raw_sock = conn.sock

            class _ChunkedWriter:
                def write(self, data: bytes) -> int:
                    if data:
                        packet = f"{len(data):x}\r\n".encode("ascii") + data + b"\r\n"
                        raw_sock.sendall(packet)
                    return len(data)
                def flush(self) -> None:
                    pass

            last_t = [time.monotonic()]
            last_bytes = [0]
            ema_bps = [0.0]

            def _prog(done: int) -> None:
                now = time.monotonic()
                dt = now - last_t[0]
                if dt >= 0.16:
                    inst = (done - last_bytes[0]) / dt
                    ema_bps[0] = inst if ema_bps[0] <= 0.0 else (ema_bps[0] * 0.65 + inst * 0.35)
                    last_t[0] = now
                    last_bytes[0] = done
                    item.transferred_bytes = base_sent + done
                    item.speed_bps = int(ema_bps[0])
                    item.message = f"Sending {pos + 1}/{total_files} · {item.percent}%"
                    self._notify_updated()

            if fs.inline_text is not None:
                src = io.BytesIO(fs.inline_text.encode("utf-8"))
                plain_sent = encrypt_stream(src, _ChunkedWriter(), aes_key, remote_offer_id, file_idx, item.canceled, _prog)
            elif fs.source_path:
                with open(fs.source_path, "rb", buffering=FILE_BUF_BYTES) as src:
                    plain_sent = encrypt_stream(src, _ChunkedWriter(), aes_key, remote_offer_id, file_idx, item.canceled, _prog)
            else:
                raise IOError("Missing source file")

            raw_sock.sendall(b"0\r\n\r\n")
            if raw_sock is not None:
                raw_sock.settimeout(60.0)
            resp = conn.getresponse()
            resp_body = resp.read().decode("utf-8", errors="ignore")
            if resp.status < 200 or resp.status >= 300:
                raise IOError(self._parse_err(resp_body, f"Upload failed (HTTP {resp.status})"))
            return plain_sent
        finally:
            try:
                conn.close()
            except Exception:
                pass

    def fetch_remote_files(self, raw_base_url: str, vpath: str = "", password: str = "") -> RemoteListing:
        base_url = normalize_base_url(raw_base_url)
        url = f"{base_url}/api/drive/files"
        if vpath:
            url += f"?path={urllib.parse.quote(vpath)}"
        headers = {"User-Agent": f"DirectDrop-PC/{APP_VERSION}"}
        if password:
            tok = base64.b64encode(f"directdrop:{password}".encode("utf-8")).decode("ascii")
            headers["Authorization"] = f"Basic {tok}"
        try:
            code, body = self._get_json(url, timeout=10.0, extra_headers=headers)
            if code == 401:
                return RemoteListing("", [], "Device requires a shared folder password.")
            if code == 403:
                return RemoteListing("", [], self._parse_err(body, "Waiting for folder approval on that device."))
            if code != 200:
                return RemoteListing("", [], f"Could not load files (HTTP {code}).")
            obj = json.loads(body)
            entries = [
                RemoteEntry(
                    name=str(e.get("name") or "file"),
                    path=str(e.get("path") or ""),
                    size=int(e.get("size") or 0),
                    kind=str(e.get("kind") or "file"),
                    mime=str(e.get("mime") or "application/octet-stream"),
                )
                for e in (obj.get("entries") or [])
                if isinstance(e, dict)
            ]
            return RemoteListing(str(obj.get("path") or ""), entries, None)
        except Exception:
            return RemoteListing("", [], "Device unreachable on Wi-Fi.")

    def download_remote_file(self, raw_base_url: str, peer_name: str, entry: RemoteEntry, password: str = "") -> TransferItem:
        base_url = normalize_base_url(raw_base_url)
        self.config.record_recent_peer(peer_name or base_url, base_url)
        tid = random_token(10)
        item = TransferItem(
            id=tid,
            direction="INCOMING",
            peer_name=peer_name,
            peer_device_id="",
            peer_base_url=base_url,
            files=[FileSpec(name=entry.name, size=entry.size, mime=entry.mime)],
            total_bytes=entry.size,
            is_text_transfer=False,
            state="TRANSFERRING",
            message=f"Downloading from {peer_name}…",
        )
        with self._lock:
            self._transfers[tid] = item
        self._notify_updated()

        def _worker() -> None:
            save_dir = self.config.save_dir
            dest = unique_filepath(save_dir, entry.name)
            tmp = dest + ".ddpart"
            dl_url = f"{base_url}/api/drive/download?path={urllib.parse.quote(entry.path)}"
            headers = {"User-Agent": f"DirectDrop-PC/{APP_VERSION}"}
            if password:
                headers["Authorization"] = "Basic " + base64.b64encode(f"directdrop:{password}".encode("utf-8")).decode("ascii")
            try:
                req = urllib.request.Request(dl_url, headers=headers)
                with urllib.request.urlopen(req, timeout=120) as resp:
                    cl = resp.headers.get("Content-Length")
                    if cl and cl.isdigit() and item.total_bytes <= 0:
                        item.total_bytes = int(cl)
                    done = 0
                    last_t = time.monotonic()
                    last_bytes = 0
                    ema_bps = 0.0
                    with open(tmp, "wb", buffering=FILE_BUF_BYTES) as f:
                        while not item.canceled.is_set():
                            chunk = resp.read(FILE_BUF_BYTES)
                            if not chunk:
                                break
                            f.write(chunk)
                            done += len(chunk)
                            now = time.monotonic()
                            dt = now - last_t
                            if dt >= 0.16:
                                inst = (done - last_bytes) / dt
                                ema_bps = inst if ema_bps <= 0.0 else (ema_bps * 0.65 + inst * 0.35)
                                last_t = now
                                last_bytes = done
                                item.transferred_bytes = done
                                item.speed_bps = int(ema_bps)
                                item.message = f"Downloading · {item.percent}%"
                                self._notify_updated()
                if item.canceled.is_set():
                    if os.path.exists(tmp):
                        os.remove(tmp)
                    return
                os.replace(tmp, dest)
                item.transferred_bytes = max(done, item.total_bytes)
                item.completed_files = 1
                item.last_saved_path = dest
                item.last_saved_name = os.path.basename(dest)
                item.state = "DONE"
                item.message = f"Saved to {os.path.basename(save_dir)}"
                self._persist_history()
                self._notify_updated()
            except Exception as e:
                try:
                    if os.path.exists(tmp):
                        os.remove(tmp)
                except OSError:
                    pass
                item.state = "CANCELED" if item.canceled.is_set() else "FAILED"
                item.message = "Canceled" if item.canceled.is_set() else f"Download failed: {e}"
                self._notify_updated()

        threading.Thread(target=_worker, daemon=True).start()
        return item

    @staticmethod
    def _post_json(url: str, payload: dict, timeout: float = 10.0) -> Tuple[int, str]:
        data = json.dumps(payload).encode("utf-8")
        req = urllib.request.Request(
            url,
            data=data,
            headers={"Content-Type": "application/json", "User-Agent": f"DirectDrop-PC/{APP_VERSION}"},
            method="POST",
        )
        try:
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                return resp.status, resp.read().decode("utf-8", errors="ignore")
        except urllib.error.HTTPError as e:
            return e.code, e.read().decode("utf-8", errors="ignore")

    @staticmethod
    def _post_json_quiet(url: str, payload: dict) -> None:
        try:
            DirectTransferManager._post_json(url, payload, timeout=4.0)
        except Exception:
            pass

    @staticmethod
    def _get_json(url: str, timeout: float = 10.0, extra_headers: Optional[Dict[str, str]] = None) -> Tuple[int, str]:
        headers = {"User-Agent": f"DirectDrop-PC/{APP_VERSION}"}
        if extra_headers:
            headers.update(extra_headers)
        req = urllib.request.Request(url, headers=headers, method="GET")
        try:
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                return resp.status, resp.read().decode("utf-8", errors="ignore")
        except urllib.error.HTTPError as e:
            return e.code, e.read().decode("utf-8", errors="ignore")

    @staticmethod
    def _parse_err(body: str, fallback: str) -> str:
        try:
            obj = json.loads(body)
            if isinstance(obj, dict):
                return str(obj.get("message") or obj.get("error") or fallback)
        except Exception:
            pass
        return fallback
