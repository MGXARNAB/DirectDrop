"""Persistent JSON configuration for DirectDrop PC (Linux / Windows / macOS)."""

from __future__ import annotations

import json
import os
import platform
import secrets
import socket
import sys
import threading
from dataclasses import dataclass
from typing import Any, Dict, List, Optional

from . import DEFAULT_MULTICAST_GROUP, DEFAULT_PORT
from .security import hash_password, verify_password

QUICK_SAVE_OFF = "off"
QUICK_SAVE_TRUSTED = "trusted"
QUICK_SAVE_ALL = "all"

@dataclass
class SharedFolderEntry:
    name: str
    path: str

def default_config_dir() -> str:
    if sys.platform == "win32":
        base = os.environ.get("APPDATA") or os.path.expanduser("~")
        return os.path.join(base, "DirectDrop")
    xdg = os.environ.get("XDG_CONFIG_HOME")
    if xdg:
        return os.path.join(xdg, "directdrop")
    return os.path.join(os.path.expanduser("~"), ".config", "directdrop")

def default_save_dir() -> str:
    return os.path.join(os.path.expanduser("~"), "Downloads", "DirectDrop")

def current_os_label() -> str:
    if sys.platform == "win32":
        return "Windows"
    if sys.platform == "darwin":
        return "macOS"
    return "Linux"

def current_platform_id() -> str:
    if sys.platform == "win32":
        return "windows"
    if sys.platform == "darwin":
        return "macos"
    return "linux"

class ConfigStore:
    def __init__(self, config_path: Optional[str] = None):
        self._lock = threading.RLock()
        if config_path:
            self.path = config_path
        else:
            cfg_dir = default_config_dir()
            os.makedirs(cfg_dir, exist_ok=True)
            self.path = os.path.join(cfg_dir, "config.json")
        self._data: Dict[str, Any] = {}
        self.load()

    def load(self) -> None:
        with self._lock:
            loaded: Dict[str, Any] = {}
            if os.path.isfile(self.path):
                try:
                    with open(self.path, "r", encoding="utf-8") as f:
                        obj = json.load(f)
                    if isinstance(obj, dict):
                        loaded = obj
                except Exception:
                    loaded = {}

            changed = False
            if not isinstance(loaded.get("device_id"), str) or len(loaded["device_id"]) < 16:
                loaded["device_id"] = secrets.token_hex(16)
                changed = True
            if not loaded.get("device_alias"):
                host = socket.gethostname() or platform.node() or f"{current_os_label()} PC"
                loaded["device_alias"] = host.split(".")[0][:32]
                changed = True
            defaults: Dict[str, Any] = {
                "port": DEFAULT_PORT,
                "save_dir": default_save_dir(),
                "shared_folders": [],
                "drive_password_hash": "",
                "read_only": False,
                "ip_approve": False,
                "quick_save_mode": QUICK_SAVE_OFF,
                "trusted_devices": [],
                "receive_pin_hash": "",
                "animations_enabled": True,
                "save_history": True,
                "transfer_history": [],
                "theme": "light",
                "accent": "blue",
                "recent_peers": [],
                "fullscreen": False,
                "discovery_timeout_ms": 500,
                "multicast_group": DEFAULT_MULTICAST_GROUP,
                "ip_filter": "",
            }
            for k, v in defaults.items():
                if k not in loaded:
                    loaded[k] = v
                    changed = True
            self._data = loaded
            if changed:
                self.save()

    def save(self) -> None:
        with self._lock:
            parent = os.path.dirname(self.path)
            if parent:
                os.makedirs(parent, exist_ok=True)
            tmp = self.path + ".tmp"
            with open(tmp, "w", encoding="utf-8") as f:
                json.dump(self._data, f, indent=2)
            os.replace(tmp, self.path)

    @property
    def device_id(self) -> str:
        with self._lock:
            return str(self._data["device_id"])

    @property
    def device_alias(self) -> str:
        with self._lock:
            return str(self._data.get("device_alias") or "DirectDrop PC")

    @device_alias.setter
    def device_alias(self, val: str) -> None:
        clean = (val or "").strip()[:40]
        if not clean:
            return
        with self._lock:
            self._data["device_alias"] = clean
            self.save()

    @property
    def port(self) -> int:
        with self._lock:
            p = int(self._data.get("port", DEFAULT_PORT))
            return p if 1024 <= p <= 65535 else DEFAULT_PORT

    @port.setter
    def port(self, val: int) -> None:
        p = int(val)
        if not (1024 <= p <= 65535):
            raise ValueError("Port must be between 1024 and 65535")
        with self._lock:
            self._data["port"] = p
            self.save()

    @property
    def save_dir(self) -> str:
        with self._lock:
            d = str(self._data.get("save_dir") or default_save_dir())
        os.makedirs(d, exist_ok=True)
        return d

    @save_dir.setter
    def save_dir(self, path: str) -> None:
        if path and path.strip():
            with self._lock:
                self._data["save_dir"] = os.path.abspath(path.strip())
                self.save()

    @property
    def read_only(self) -> bool:
        with self._lock:
            return bool(self._data.get("read_only", False))

    @read_only.setter
    def read_only(self, v: bool) -> None:
        with self._lock:
            self._data["read_only"] = bool(v)
            self.save()

    @property
    def ip_approve(self) -> bool:
        with self._lock:
            return bool(self._data.get("ip_approve", False))

    @ip_approve.setter
    def ip_approve(self, v: bool) -> None:
        with self._lock:
            self._data["ip_approve"] = bool(v)
            self.save()

    @property
    def quick_save_mode(self) -> str:
        with self._lock:
            m = str(self._data.get("quick_save_mode", QUICK_SAVE_OFF))
            return m if m in (QUICK_SAVE_OFF, QUICK_SAVE_TRUSTED, QUICK_SAVE_ALL) else QUICK_SAVE_OFF

    @quick_save_mode.setter
    def quick_save_mode(self, mode: str) -> None:
        if mode not in (QUICK_SAVE_OFF, QUICK_SAVE_TRUSTED, QUICK_SAVE_ALL):
            mode = QUICK_SAVE_OFF
        with self._lock:
            self._data["quick_save_mode"] = mode
            self.save()

    @property
    def animations_enabled(self) -> bool:
        with self._lock:
            return bool(self._data.get("animations_enabled", True))

    @animations_enabled.setter
    def animations_enabled(self, v: bool) -> None:
        with self._lock:
            self._data["animations_enabled"] = bool(v)
            self.save()

    @property
    def theme(self) -> str:
        with self._lock:
            t = str(self._data.get("theme", "light"))
            return t if t in ("light", "dark") else "light"

    @theme.setter
    def theme(self, t: str) -> None:
        with self._lock:
            self._data["theme"] = "dark" if t == "dark" else "light"
            self.save()

    @property
    def fullscreen(self) -> bool:
        with self._lock:
            return bool(self._data.get("fullscreen", False))

    @fullscreen.setter
    def fullscreen(self, v: bool) -> None:
        with self._lock:
            self._data["fullscreen"] = bool(v)
            self.save()

    @property
    def save_history(self) -> bool:
        with self._lock:
            return bool(self._data.get("save_history", True))

    @save_history.setter
    def save_history(self, v: bool) -> None:
        with self._lock:
            self._data["save_history"] = bool(v)
            if not v:
                self._data["transfer_history"] = []
            self.save()

    @property
    def discovery_timeout_ms(self) -> int:
        with self._lock:
            v = int(self._data.get("discovery_timeout_ms", 500))
            return max(150, min(3000, v))

    @discovery_timeout_ms.setter
    def discovery_timeout_ms(self, ms: int) -> None:
        with self._lock:
            self._data["discovery_timeout_ms"] = max(150, min(3000, int(ms)))
            self.save()

    @property
    def multicast_group(self) -> str:
        with self._lock:
            return str(self._data.get("multicast_group") or DEFAULT_MULTICAST_GROUP)

    @multicast_group.setter
    def multicast_group(self, grp: str) -> None:
        with self._lock:
            self._data["multicast_group"] = (grp or DEFAULT_MULTICAST_GROUP).strip()
            self.save()

    @property
    def ip_filter(self) -> str:
        with self._lock:
            return str(self._data.get("ip_filter") or "")

    @ip_filter.setter
    def ip_filter(self, flt: str) -> None:
        with self._lock:
            self._data["ip_filter"] = (flt or "").strip()
            self.save()

    def has_drive_password(self) -> bool:
        with self._lock:
            return bool(self._data.get("drive_password_hash"))

    def set_drive_password(self, raw_password: Optional[str]) -> None:
        with self._lock:
            self._data["drive_password_hash"] = hash_password(raw_password) if raw_password else ""
            self.save()

    def verify_drive_password(self, candidate: Optional[str]) -> bool:
        with self._lock:
            h = self._data.get("drive_password_hash", "")
        return verify_password(h, candidate)

    def has_receive_pin(self) -> bool:
        with self._lock:
            return bool(self._data.get("receive_pin_hash"))

    def set_receive_pin(self, raw_pin: Optional[str]) -> None:
        with self._lock:
            pin = (raw_pin or "").strip()
            self._data["receive_pin_hash"] = hash_password(pin) if pin else ""
            self.save()

    def verify_receive_pin(self, candidate: Optional[str]) -> bool:
        with self._lock:
            h = self._data.get("receive_pin_hash", "")
        return verify_password(h, (candidate or "").strip())

    def get_trusted_devices(self) -> List[str]:
        with self._lock:
            return list(self._data.get("trusted_devices") or [])

    def is_device_trusted(self, device_id: Optional[str]) -> bool:
        if not device_id:
            return False
        with self._lock:
            return device_id in (self._data.get("trusted_devices") or [])

    def set_device_trusted(self, device_id: str, trusted: bool) -> None:
        if not device_id:
            return
        with self._lock:
            cur = list(self._data.get("trusted_devices") or [])
            if trusted and device_id not in cur:
                cur.append(device_id)
            elif not trusted and device_id in cur:
                cur.remove(device_id)
            self._data["trusted_devices"] = cur
            self.save()

    def get_shared_folders(self) -> List[SharedFolderEntry]:
        with self._lock:
            raw = list(self._data.get("shared_folders") or [])
        out: List[SharedFolderEntry] = []
        used: set = set()
        for item in raw:
            if not isinstance(item, dict):
                continue
            path = str(item.get("path") or "")
            if not path or not os.path.isdir(path):
                continue
            base_name = str(item.get("name") or os.path.basename(os.path.normpath(path)) or "Folder")
            name = base_name
            n = 2
            while name in used:
                name = f"{base_name} ({n})"
                n += 1
            used.add(name)
            out.append(SharedFolderEntry(name=name, path=os.path.abspath(path)))
        return out

    def add_shared_folder(self, path: str, custom_name: Optional[str] = None) -> Optional[SharedFolderEntry]:
        abs_path = os.path.abspath(os.path.expanduser(path))
        if not os.path.isdir(abs_path):
            return None
        with self._lock:
            cur = list(self._data.get("shared_folders") or [])
            for item in cur:
                if os.path.abspath(item.get("path", "")) == abs_path:
                    return SharedFolderEntry(name=item["name"], path=abs_path)
            base_name = (custom_name or os.path.basename(os.path.normpath(abs_path)) or "Folder").strip()
            existing_names = {i.get("name") for i in cur}
            name = base_name
            n = 2
            while name in existing_names:
                name = f"{base_name} ({n})"
                n += 1
            cur.append({"name": name, "path": abs_path})
            self._data["shared_folders"] = cur
            self.save()
            return SharedFolderEntry(name=name, path=abs_path)

    def remove_shared_folder(self, name_or_path: str) -> bool:
        with self._lock:
            cur = list(self._data.get("shared_folders") or [])
            nxt = [
                i for i in cur
                if i.get("name") != name_or_path and os.path.abspath(i.get("path", "")) != os.path.abspath(name_or_path)
            ]
            if len(nxt) == len(cur):
                return False
            self._data["shared_folders"] = nxt
            self.save()
            return True

    def get_history(self) -> List[Dict[str, Any]]:
        with self._lock:
            return list(self._data.get("transfer_history") or [])

    def set_history(self, items: List[Dict[str, Any]]) -> None:
        with self._lock:
            if not self._data.get("save_history", True):
                self._data["transfer_history"] = []
            else:
                self._data["transfer_history"] = items[:50]
            self.save()

    @property
    def accent(self) -> str:
        with self._lock:
            a = str(self._data.get("accent", "blue"))
            return a if a in ("blue", "rose", "sage", "violet", "amber", "cyan") else "blue"

    @accent.setter
    def accent(self, val: str) -> None:
        a = (val or "blue").strip().lower()
        if a not in ("blue", "rose", "sage", "violet", "amber", "cyan"):
            a = "blue"
        with self._lock:
            self._data["accent"] = a
            self.save()

    def get_recent_peers(self) -> List[Dict[str, str]]:
        with self._lock:
            raw = list(self._data.get("recent_peers") or [])
        out: List[Dict[str, str]] = []
        for item in raw:
            if isinstance(item, dict) and item.get("url"):
                out.append({"name": str(item.get("name") or item["url"]), "url": str(item["url"])})
        return out[:6]

    def record_recent_peer(self, name: str, url: str) -> None:
        clean_url = (url or "").strip().rstrip("/")
        if not clean_url:
            return
        clean_name = (name or clean_url).strip()[:48]
        with self._lock:
            cur = self.get_recent_peers()
            nxt = [{"name": clean_name, "url": clean_url}]
            for p in cur:
                if p["url"].lower() != clean_url.lower() and len(nxt) < 6:
                    nxt.append(p)
            self._data["recent_peers"] = nxt
            self.save()
