"""Cross-platform LAN discovery: UDP broadcast (41876), Multicast (224.0.0.167:53317), and /24 HTTP probe."""

from __future__ import annotations

import concurrent.futures
import json
import socket
import struct
import threading
import time
import urllib.request
from dataclasses import dataclass
from typing import Callable, Dict, List, Optional

from . import APP_VERSION, MULTICAST_PORT, PROTOCOL_ID, UDP_MAGIC, UDP_PORT
from .config import ConfigStore, current_os_label
from .security import constant_time_equals, detect_lan_ip, get_all_local_ipv4s, is_non_lan_ip, normalize_ip

@dataclass
class NearbyDevice:
    ip: str
    port: int
    name: str
    os_name: str
    encrypted: bool
    device_id: str
    last_seen: float

    @property
    def base_url(self) -> str:
        return f"http://{self.ip}:{self.port}"

    @property
    def key(self) -> str:
        return self.device_id if self.device_id else f"{self.ip}:{self.port}"

class DiscoveryDaemon:
    STALE_SEC = 25.0

    def __init__(self, config: ConfigStore, on_devices_changed: Optional[Callable[[], None]] = None):
        self.config = config
        self.on_devices_changed = on_devices_changed
        self._lock = threading.Lock()
        self._devices: Dict[str, NearbyDevice] = {}
        self._running = threading.Event()
        self._scanning = threading.Event()
        self._threads: List[threading.Thread] = []
        self._lan_ip = ""
        self._port = config.port

    @property
    def lan_ip(self) -> str:
        return self._lan_ip

    def is_scanning(self) -> bool:
        return self._scanning.is_set()

    def get_devices(self) -> List[NearbyDevice]:
        now = time.time()
        with self._lock:
            stale = [k for k, d in self._devices.items() if now - d.last_seen > self.STALE_SEC]
            for k in stale:
                del self._devices[k]
            devs = list(self._devices.values())
        devs.sort(key=lambda d: (d.name.lower(), d.ip))
        return devs

    def update_device(self, ip: str, port: int, name: str, os_name: str, encrypted: bool, device_id: str) -> None:
        src_ip = normalize_ip(ip)
        if not src_ip or is_non_lan_ip(src_ip):
            return
        if device_id and constant_time_equals(self.config.device_id, device_id):
            return
        dev = NearbyDevice(
            ip=src_ip,
            port=int(port),
            name=(name or "DirectDrop").strip()[:48],
            os_name=(os_name or "Device").strip()[:24],
            encrypted=bool(encrypted),
            device_id=device_id or "",
            last_seen=time.time(),
        )
        with self._lock:
            self._devices[dev.key] = dev
        if self.on_devices_changed:
            try:
                self.on_devices_changed()
            except Exception:
                pass

    def start(self, lan_ip: str, port: int) -> None:
        self.stop()
        self._lan_ip = lan_ip or detect_lan_ip(self.config.ip_filter)
        self._port = port
        self._running.set()

        t_tx = threading.Thread(target=self._broadcast_loop, name="dd-udp-tx", daemon=True)
        t_rx_b = threading.Thread(target=self._listen_broadcast, name="dd-udp-rx", daemon=True)
        t_rx_m = threading.Thread(target=self._listen_multicast, name="dd-mcast-rx", daemon=True)
        self._threads = [t_tx, t_rx_b, t_rx_m]
        for t in self._threads:
            t.start()

    def stop(self) -> None:
        self._running.clear()
        self._threads.clear()

    def _build_beacon(self) -> bytes:
        alias = self.config.device_alias
        payload = {
            "magic": UDP_MAGIC,
            "deviceId": self.config.device_id,
            "alias": alias,
            "name": alias,
            "os": current_os_label(),
            "deviceType": "desktop",
            "port": self._port,
            "protocol": PROTOCOL_ID,
            "encrypted": True,
        }
        return json.dumps(payload, separators=(",", ":")).encode("utf-8")

    def _lan_ipv4s(self) -> List[str]:
        return [ip for ip in get_all_local_ipv4s() if not is_non_lan_ip(ip)]

    def _broadcast_loop(self) -> None:
        bcast_sock = None
        mcast_sock = None
        last_ip_check = 0.0
        lan_ips: List[str] = []
        try:
            bcast_sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
            bcast_sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
            mcast_sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
            mcast_sock.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_TTL, struct.pack("b", 2))

            while self._running.is_set():
                now = time.monotonic()
                if now - last_ip_check >= 5.0:
                    last_ip_check = now
                    fresh_ip = detect_lan_ip(self.config.ip_filter)
                    if fresh_ip != self._lan_ip:
                        self._lan_ip = fresh_ip
                    lan_ips = self._lan_ipv4s()

                mcast_group = self.config.multicast_group
                beacon = self._build_beacon()
                try:
                    bcast_sock.sendto(beacon, ("255.255.255.255", UDP_PORT))
                except OSError:
                    pass

                # Transmit subnet broadcast and multicast per active LAN adapter.
                seen_subnets = set()
                for ip in (lan_ips or ([self._lan_ip] if self._lan_ip else [])):
                    parts = ip.split(".")
                    if len(parts) == 4 and parts[0] != "127":
                        sb = f"{parts[0]}.{parts[1]}.{parts[2]}.255"
                        if sb not in seen_subnets:
                            seen_subnets.add(sb)
                            try:
                                bcast_sock.sendto(beacon, (sb, UDP_PORT))
                            except OSError:
                                pass
                    try:
                        mcast_sock.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_IF, socket.inet_aton(ip))
                        mcast_sock.sendto(beacon, (mcast_group, MULTICAST_PORT))
                    except OSError:
                        pass

                if not lan_ips:
                    try:
                        mcast_sock.sendto(beacon, (mcast_group, MULTICAST_PORT))
                    except OSError:
                        pass

                self._running.wait(2.5)
        except Exception:
            pass
        finally:
            for s in (bcast_sock, mcast_sock):
                try:
                    if s:
                        s.close()
                except OSError:
                    pass

    def _listen_broadcast(self) -> None:
        sock = None
        try:
            sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            if hasattr(socket, "SO_REUSEPORT"):
                try:
                    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEPORT, 1)
                except OSError:
                    pass
            sock.settimeout(1.0)
            sock.bind(("", UDP_PORT))
            while self._running.is_set():
                try:
                    data, addr = sock.recvfrom(4096)
                    self._handle_packet(addr[0], data)
                except socket.timeout:
                    continue
                except OSError:
                    if not self._running.is_set():
                        break
        except Exception:
            pass
        finally:
            if sock:
                try:
                    sock.close()
                except OSError:
                    pass

    def _listen_multicast(self) -> None:
        sock = None
        mcast_group = self.config.multicast_group
        try:
            sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            if hasattr(socket, "SO_REUSEPORT"):
                try:
                    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEPORT, 1)
                except OSError:
                    pass
            sock.settimeout(1.0)
            sock.bind(("", MULTICAST_PORT))

            joined = False
            for ip in self._lan_ipv4s():
                try:
                    mreq = struct.pack("4s4s", socket.inet_aton(mcast_group), socket.inet_aton(ip))
                    sock.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, mreq)
                    joined = True
                except OSError:
                    pass
            if not joined:
                try:
                    mreq = struct.pack("4sL", socket.inet_aton(mcast_group), socket.INADDR_ANY)
                    sock.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, mreq)
                except OSError:
                    pass

            while self._running.is_set():
                try:
                    data, addr = sock.recvfrom(4096)
                    self._handle_packet(addr[0], data)
                except socket.timeout:
                    continue
                except OSError:
                    if not self._running.is_set():
                        break
        except Exception:
            pass
        finally:
            if sock:
                try:
                    sock.close()
                except OSError:
                    pass

    def _handle_packet(self, raw_ip: str, raw_bytes: bytes) -> None:
        src_ip = normalize_ip(raw_ip)
        if not src_ip or is_non_lan_ip(src_ip):
            return
        if src_ip in get_all_local_ipv4s():
            return
        try:
            obj = json.loads(raw_bytes.decode("utf-8", errors="ignore"))
        except Exception:
            return
        if not isinstance(obj, dict) or obj.get("magic") != UDP_MAGIC:
            return
        remote_dev_id = str(obj.get("deviceId") or "")
        if remote_dev_id and constant_time_equals(self.config.device_id, remote_dev_id):
            return
        port = int(obj.get("port") or 0)
        if not (1 <= port <= 65535):
            return
        name = str(obj.get("name") or obj.get("alias") or "DirectDrop")
        os_name = str(obj.get("os") or "Device")
        encrypted = bool(obj.get("encrypted", False))
        self.update_device(src_ip, port, name, os_name, encrypted, remote_dev_id)

    def scan_subnet_async(self, lan_ip: str = "", target_port: Optional[int] = None, on_done: Optional[Callable[[], None]] = None) -> bool:
        use_ip = lan_ip or self._lan_ip or detect_lan_ip(self.config.ip_filter)
        use_port = target_port or self._port
        if not use_ip or self._scanning.is_set():
            if on_done:
                on_done()
            return False
        parts = use_ip.split(".")
        if len(parts) != 4 or parts[0] == "127":
            if on_done:
                on_done()
            return False
        self._scanning.set()
        prefix = f"{parts[0]}.{parts[1]}.{parts[2]}."
        local_ips = get_all_local_ipv4s()
        timeout_sec = max(0.2, self.config.discovery_timeout_ms / 1000.0)

        def _probe(candidate: str) -> None:
            url = f"http://{candidate}:{use_port}/api/v1/info"
            try:
                req = urllib.request.Request(url, headers={"User-Agent": f"DirectDrop-PC/{APP_VERSION}"})
                with urllib.request.urlopen(req, timeout=timeout_sec) as resp:
                    if resp.status != 200:
                        return
                    data = json.loads(resp.read(4096).decode("utf-8", errors="ignore"))
                if data.get("app") != "DirectDrop":
                    return
                remote_id = str(data.get("deviceId") or "")
                if remote_id and constant_time_equals(self.config.device_id, remote_id):
                    return
                name = str(data.get("deviceName") or "DirectDrop")
                os_name = str(data.get("os") or ("Android" if data.get("platform") == "android" else "Desktop"))
                self.update_device(candidate, int(data.get("port") or use_port), name, os_name, True, remote_id)
            except Exception:
                pass

        def _runner() -> None:
            try:
                candidates = [f"{prefix}{h}" for h in range(1, 255) if f"{prefix}{h}" not in local_ips]
                with concurrent.futures.ThreadPoolExecutor(max_workers=48) as ex:
                    list(ex.map(_probe, candidates))
            finally:
                self._scanning.clear()
                if on_done:
                    try:
                        on_done()
                    except Exception:
                        pass

        threading.Thread(target=_runner, name="dd-subnet-scan", daemon=True).start()
        return True
