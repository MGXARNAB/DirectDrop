"""Native Material 3 Expressive Desktop UI for DirectDrop PC (Tkinter, zero external GUI deps)."""

from __future__ import annotations

import math
import os
import queue
import shutil
import subprocess
import sys
import threading
import time
import tkinter as tk
from tkinter import filedialog, messagebox, simpledialog, ttk
from typing import Dict, List, Optional, Tuple
import webbrowser

from . import APP_NAME, APP_VERSION, PROTOCOL_ID
from .config import ConfigStore, QUICK_SAVE_ALL, QUICK_SAVE_OFF, QUICK_SAVE_TRUSTED, current_os_label
from .discovery import DiscoveryDaemon, NearbyDevice
from .drive import LocalDriveManager
from .http_server import DirectDropHttpServer
from .qr import make_qr_matrix
from .security import ClientAccessManager, ClientRecord, detect_lan_ip, format_bytes, format_speed
from .transfers import DirectTransferManager, RemoteEntry, TransferItem

THEMES: Dict[str, Dict[str, str]] = {
    "light": {
        "surface": "#F6F8FC",
        "surface_low": "#EFF3F9",
        "surface_med": "#E8EEF6",
        "surface_high": "#E1E8F2",
        "on_surface": "#181C22",
        "on_variant": "#434A54",
        "outline": "#C4CBD6",
        "primary": "#005F94",
        "on_primary": "#FFFFFF",
        "primary_cont": "#CDE5FF",
        "on_primary_cont": "#001D33",
        "secondary_cont": "#D5E4F7",
        "on_secondary_cont": "#101E2E",
        "tertiary_cont": "#CBEAD7",
        "on_tertiary_cont": "#082114",
        "error": "#BA1A1A",
        "error_cont": "#FFDAD6",
        "status_live": "#157A42",
        "status_off": "#737B86",
        "status_warn": "#B25D00",
    },
    "dark": {
        "surface": "#101318",
        "surface_low": "#171B22",
        "surface_med": "#1D222B",
        "surface_high": "#252B36",
        "on_surface": "#E3E7EF",
        "on_variant": "#BFC7D4",
        "outline": "#3E4652",
        "primary": "#93CCFF",
        "on_primary": "#003251",
        "primary_cont": "#004973",
        "on_primary_cont": "#CDE5FF",
        "secondary_cont": "#2B3B4D",
        "on_secondary_cont": "#D5E4F7",
        "tertiary_cont": "#1D4732",
        "on_tertiary_cont": "#CBEAD7",
        "error": "#FFB4AB",
        "error_cont": "#93000A",
        "status_live": "#73DC9D",
        "status_off": "#89919E",
        "status_warn": "#FFBA69",
    },
}


def enable_high_dpi() -> None:
    if sys.platform == "win32":
        try:
            import ctypes
            ctypes.windll.shcore.SetProcessDpiAwareness(1)
        except Exception:
            pass


def open_path_in_os(path: str) -> None:
    try:
        if sys.platform == "win32":
            os.startfile(path)  # type: ignore[attr-defined]
        elif sys.platform == "darwin":
            subprocess.Popen(["open", path])
        else:
            subprocess.Popen(["xdg-open", path])
    except Exception:
        pass


def launch_browser_app_mode(url: str) -> bool:
    """Open URL in a chromeless zero-edge browser app window if Chromium/Edge/Brave is available."""
    browsers = (
        ["brave-browser", "brave", "google-chrome", "chromium", "chromium-browser", "microsoft-edge"]
        if sys.platform != "win32"
        else [
            r"C:\Program Files\BraveSoftware\Brave-Browser\Application\brave.exe",
            r"C:\Program Files\Google\Chrome\Application\chrome.exe",
            r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
            "chrome",
            "msedge",
            "brave",
        ]
    )
    for b in browsers:
        exe = b if os.path.isfile(b) else shutil.which(b)
        if exe:
            try:
                subprocess.Popen([exe, f"--app={url}", "--start-fullscreen"])
                return True
            except Exception:
                pass
    webbrowser.open(url)
    return False


# ---- M3 Expressive 7-Shape Morphing Status Canvas (matches Android StatusPillView.java) ----
class MorphStatusCanvas(tk.Canvas):
    SAMPLES = 72
    SHAPE_COUNT = 7

    def __init__(self, parent, size: int = 24, bg: str = "#CBEAD7", fg: str = "#157A42"):
        super().__init__(parent, width=size, height=size, bg=bg, highlightthickness=0, bd=0)
        self._size = size
        self._fg = fg
        self._active = False
        self._step_ms = 1300.0
        self._start_t = time.monotonic()
        self._after_id: Optional[str] = None
        self._cos = [math.cos(2.0 * math.pi * k / self.SAMPLES) for k in range(self.SAMPLES)]
        self._sin = [math.sin(2.0 * math.pi * k / self.SAMPLES) for k in range(self.SAMPLES)]
        self._shapes = [
            self._scallop(10, 0.72, 0.25, 0.65),
            self._scallop(9, 0.80, 0.16, 0.55),
            self._scallop(5, 0.80, 0.17, 0.70),
            self._scallop(2, 0.64, 0.30, 0.65),
            self._scallop(8, 0.74, 0.23, 0.60),
            self._scallop(4, 0.68, 0.28, 0.58),
            self._squircle(3.6, 0.82),
        ]
        self._draw_static()

    def _scallop(self, lobes: int, base_r: float, amp: float, sharp: float) -> List[float]:
        out = []
        for k in range(self.SAMPLES):
            th = 2.0 * math.pi * k / self.SAMPLES
            u = 0.5 + 0.5 * math.cos(lobes * th)
            out.append(base_r + amp * (u ** sharp))
        return out

    def _squircle(self, power: float, scale: float) -> List[float]:
        out = []
        for k in range(self.SAMPLES):
            ac, as_ = abs(self._cos[k]), abs(self._sin[k])
            out.append(scale / ((ac ** power + as_ ** power) ** (1.0 / power)))
        return out

    @staticmethod
    def _spring_ease(t: float) -> float:
        if t <= 0.0:
            return 0.0
        if t >= 1.0:
            return 1.0
        z, wn = 0.68, 8.2
        wd = wn * math.sqrt(1.0 - z * z)
        v = 1.0 - math.exp(-z * wn * t) * (math.cos(wd * t) + (z / math.sqrt(1.0 - z * z)) * math.sin(wd * t))
        if t > 0.85:
            b = (t - 0.85) / 0.15
            v = v * (1.0 - b) + b
        return v

    def set_colors(self, bg: str, fg: str) -> None:
        self._fg = fg
        self.configure(bg=bg)
        if not self._active:
            self._draw_static()

    def set_state(self, active: bool, step_ms: float = 1300.0) -> None:
        self._active = active
        self._step_ms = max(450.0, step_ms)
        if active:
            if self._after_id is None:
                self._start_t = time.monotonic()
                self._tick()
        else:
            if self._after_id is not None:
                try:
                    self.after_cancel(self._after_id)
                except Exception:
                    pass
                self._after_id = None
            self._draw_static()

    def _draw_static(self) -> None:
        self.delete("all")
        c = self._size / 2.0
        r = self._size * 0.26
        self.create_oval(c - r, c - r, c + r, c + r, fill=self._fg, outline="")

    def _tick(self) -> None:
        if not self._active:
            self._after_id = None
            return
        elapsed_ms = (time.monotonic() - self._start_t) * 1000.0
        g = (elapsed_ms / self._step_ms) % self.SHAPE_COUNT
        idx_a = int(g)
        idx_b = (idx_a + 1) % self.SHAPE_COUNT
        lt = g - idx_a
        m = self._spring_ease(lt)
        ang = math.radians(idx_a * 90.0 + lt * 50.0 + m * 40.0)
        ca, sa = math.cos(ang), math.sin(ang)
        cx = cy = self._size / 2.0
        max_r = self._size * 0.45
        ra, rb = self._shapes[idx_a], self._shapes[idx_b]

        pts: List[float] = []
        for k in range(self.SAMPLES):
            r = (ra[k] + (rb[k] - ra[k]) * m) * max_r
            x0, y0 = r * self._cos[k], r * self._sin[k]
            pts.append(cx + x0 * ca - y0 * sa)
            pts.append(cy + x0 * sa + y0 * ca)

        self.delete("all")
        self.create_polygon(pts, fill=self._fg, outline="", smooth=True)
        self._after_id = self.after(33, self._tick)


class DirectDropDesktopApp:
    def __init__(
        self,
        config: ConfigStore,
        drive: LocalDriveManager,
        access: ClientAccessManager,
        transfers: DirectTransferManager,
        discovery: DiscoveryDaemon,
        server: DirectDropHttpServer,
        start_fullscreen: bool = False,
    ):
        enable_high_dpi()
        self.config = config
        self.drive = drive
        self.access = access
        self.transfers = transfers
        self.discovery = discovery
        self.server = server
        self._ui_queue: "queue.Queue[Tuple[str, object]]" = queue.Queue()
        self._is_fullscreen = bool(start_fullscreen or config.fullscreen)
        self._lan_ip = detect_lan_ip(config.ip_filter)
        self._active_tab = "share"

        self.root = tk.Tk()
        self.root.title(f"{APP_NAME} v{APP_VERSION} — {current_os_label()}")
        self.root.geometry("980x680")
        self.root.minsize(780, 560)

        # Bind callbacks safely through the thread-safe UI queue
        self.discovery.on_devices_changed = lambda: self._ui_queue.put(("devices", None))
        self.transfers.on_transfers_updated = lambda: self._ui_queue.put(("transfers", None))
        self.transfers.on_incoming_offer = lambda offer: self._ui_queue.put(("offer", offer))
        self.transfers.on_pin_required = lambda item: self._ui_queue.put(("pin", item))
        self.access.set_pending_listener(lambda rec: self._ui_queue.put(("pending_client", rec)))

        self._build_ui()
        self._apply_theme()

        # Fullscreen hotkeys (F11 toggles zero-edge fullscreen, Esc exits)
        self.root.bind("<F11>", lambda e: self.toggle_fullscreen())
        self.root.bind("<Escape>", lambda e: self.set_fullscreen(False) if self._is_fullscreen else None)
        if self._is_fullscreen:
            self.root.after(80, lambda: self.set_fullscreen(True))

        self.root.protocol("WM_DELETE_WINDOW", self._on_close)
        self._start_services()
        self._drain_queue()
        self._poll_network()

    def _c(self, key: str) -> str:
        return THEMES[self.config.theme][key]

    def _build_ui(self) -> None:
        self.main_wrap = tk.Frame(self.root, padx=18, pady=14)
        self.main_wrap.pack(fill="both", expand=True)

        # ---- Top Header Card ----
        self.header = tk.Frame(self.main_wrap, padx=16, pady=12, highlightthickness=1)
        self.header.pack(fill="x", pady=(0, 12))

        left = tk.Frame(self.header)
        left.pack(side="left", fill="y")
        self.lbl_title = tk.Label(left, text=f"⚡ {APP_NAME}", font=("Segoe UI", 16, "bold"))
        self.lbl_title.pack(anchor="w")
        self.lbl_sub = tk.Label(left, text="", font=("Segoe UI", 9))
        self.lbl_sub.pack(anchor="w")

        right = tk.Frame(self.header)
        right.pack(side="right", fill="y")

        self.pill_frame = tk.Frame(right, padx=10, pady=5)
        self.pill_frame.pack(side="left", padx=(0, 8))
        self.morph_canvas = MorphStatusCanvas(self.pill_frame, size=22)
        self.morph_canvas.pack(side="left", padx=(0, 6))
        self.lbl_status = tk.Label(self.pill_frame, text="Starting…", font=("Segoe UI", 10, "bold"))
        self.lbl_status.pack(side="left")

        self.btn_fs = tk.Button(right, text="⛶ Fullscreen", relief="flat", padx=12, pady=6, cursor="hand2", command=self.toggle_fullscreen)
        self.btn_fs.pack(side="left", padx=4)
        self.btn_web = tk.Button(right, text="🌐 Web UI", relief="flat", padx=12, pady=6, cursor="hand2", command=self._open_web_ui)
        self.btn_web.pack(side="left", padx=4)
        self.btn_qr = tk.Button(right, text="▦ QR", relief="flat", padx=10, pady=6, cursor="hand2", command=self._show_qr_dialog)
        self.btn_qr.pack(side="left", padx=4)
        self.btn_settings = tk.Button(right, text="⚙ Settings", relief="flat", padx=10, pady=6, cursor="hand2", command=self._open_settings)
        self.btn_settings.pack(side="left", padx=4)
        self.btn_dev = tk.Button(right, text="Developer", relief="flat", padx=10, pady=6, cursor="hand2", command=self._open_developer)
        self.btn_dev.pack(side="left", padx=(4, 0))

        # ---- Navigation Bar ----
        self.nav_bar = tk.Frame(self.main_wrap)
        self.nav_bar.pack(fill="x", pady=(0, 10))
        self.nav_btns: Dict[str, tk.Button] = {}
        for tid, label in (("share", "⚡ Share & Devices"), ("files", "📁 Shared Folders"), ("transfers", "⇄ Transfers")):
            b = tk.Button(
                self.nav_bar, text=label, relief="flat", padx=18, pady=8,
                font=("Segoe UI", 10, "bold"), cursor="hand2",
                command=lambda k=tid: self._switch_tab(k),
            )
            b.pack(side="left", padx=(0, 8))
            self.nav_btns[tid] = b

        self.btn_theme = tk.Button(self.nav_bar, text="◐ Theme", relief="flat", padx=12, pady=7, cursor="hand2", command=self._toggle_theme)
        self.btn_theme.pack(side="right")

        # ---- Content Container ----
        self.content = tk.Frame(self.main_wrap)
        self.content.pack(fill="both", expand=True)

        self.panes: Dict[str, tk.Frame] = {
            "share": tk.Frame(self.content),
            "files": tk.Frame(self.content),
            "transfers": tk.Frame(self.content),
        }
        self._build_share_tab(self.panes["share"])
        self._build_files_tab(self.panes["files"])
        self._build_transfers_tab(self.panes["transfers"])
        self._switch_tab("share")

    def _build_share_tab(self, parent: tk.Frame) -> None:
        # LAN Banner
        self.lan_card = tk.Frame(parent, padx=14, pady=12, highlightthickness=1)
        self.lan_card.pack(fill="x", pady=(0, 12))
        self.lbl_lan = tk.Label(self.lan_card, text="LAN Address: detecting…", font=("Consolas", 11, "bold"))
        self.lbl_lan.pack(side="left")
        tk.Button(self.lan_card, text="Copy URL", relief="flat", padx=12, pady=5, cursor="hand2", command=self._copy_url).pack(side="right", padx=(6, 0))
        tk.Button(self.lan_card, text="Scan Subnet", relief="flat", padx=12, pady=5, cursor="hand2", command=self._scan_subnet).pack(side="right", padx=(6, 0))
        tk.Button(self.lan_card, text="Manual IP Send", relief="flat", padx=12, pady=5, cursor="hand2", command=self._manual_send_dialog).pack(side="right")

        # Devices List Card
        self.dev_card = tk.Frame(parent, padx=14, pady=12, highlightthickness=1)
        self.dev_card.pack(fill="both", expand=True)
        top = tk.Frame(self.dev_card)
        top.pack(fill="x", pady=(0, 8))
        tk.Label(top, text="Nearby Devices on Wi-Fi", font=("Segoe UI", 12, "bold")).pack(side="left")
        self.lbl_dev_count = tk.Label(top, text="0 found", font=("Segoe UI", 9))
        self.lbl_dev_count.pack(side="right")

        self.dev_list_frame = tk.Frame(self.dev_card)
        self.dev_list_frame.pack(fill="both", expand=True)

    def _build_files_tab(self, parent: tk.Frame) -> None:
        bar = tk.Frame(parent)
        bar.pack(fill="x", pady=(0, 10))
        tk.Button(bar, text="+ Add Shared Folder", relief="flat", padx=14, pady=7, font=("Segoe UI", 10, "bold"), cursor="hand2", command=self._add_shared_folder).pack(side="left")
        tk.Button(bar, text="Open Downloads Folder", relief="flat", padx=14, pady=7, cursor="hand2", command=lambda: open_path_in_os(self.config.save_dir)).pack(side="left", padx=8)
        tk.Button(bar, text="Copy curl Command", relief="flat", padx=12, pady=7, cursor="hand2", command=self._copy_curl).pack(side="right")

        self.folders_card = tk.Frame(parent, padx=14, pady=12, highlightthickness=1)
        self.folders_card.pack(fill="both", expand=True)
        self.folders_list_frame = tk.Frame(self.folders_card)
        self.folders_list_frame.pack(fill="both", expand=True)

    def _build_transfers_tab(self, parent: tk.Frame) -> None:
        bar = tk.Frame(parent)
        bar.pack(fill="x", pady=(0, 10))
        tk.Label(bar, text="Active & Recent Transfers", font=("Segoe UI", 12, "bold")).pack(side="left")
        tk.Button(bar, text="Clear Completed", relief="flat", padx=12, pady=6, cursor="hand2", command=self.transfers.clear_completed).pack(side="right")

        self.tx_card = tk.Frame(parent, padx=14, pady=12, highlightthickness=1)
        self.tx_card.pack(fill="both", expand=True)
        self.tx_list_frame = tk.Frame(self.tx_card)
        self.tx_list_frame.pack(fill="both", expand=True)

    def _switch_tab(self, tab_id: str) -> None:
        self._active_tab = tab_id
        for k, pane in self.panes.items():
            pane.pack_forget()
        self.panes[tab_id].pack(fill="both", expand=True)
        self._refresh_nav_styles()
        if tab_id == "share":
            self._render_devices()
        elif tab_id == "files":
            self._render_folders()
        elif tab_id == "transfers":
            self._render_transfers()

    def _refresh_nav_styles(self) -> None:
        for k, btn in self.nav_btns.items():
            if k == self._active_tab:
                btn.configure(bg=self._c("primary_cont"), fg=self._c("on_primary_cont"))
            else:
                btn.configure(bg=self._c("surface_med"), fg=self._c("on_variant"))

    def _apply_theme(self) -> None:
        surf = self._c("surface")
        low = self._c("surface_low")
        med = self._c("surface_med")
        fg = self._c("on_surface")
        var = self._c("on_variant")
        out = self._c("outline")

        self.root.configure(bg=surf)
        self.main_wrap.configure(bg=surf)
        self.nav_bar.configure(bg=surf)
        self.content.configure(bg=surf)
        for p in self.panes.values():
            p.configure(bg=surf)

        for card in (self.header, self.lan_card, self.dev_card, self.folders_card, self.tx_card):
            card.configure(bg=low, highlightbackground=out, highlightcolor=out)
        for w in self.header.winfo_children():
            if isinstance(w, tk.Frame):
                w.configure(bg=low)
        self.lbl_title.configure(bg=low, fg=fg)
        self.lbl_sub.configure(bg=low, fg=var)
        self.lbl_lan.configure(bg=low, fg=fg)
        self.dev_list_frame.configure(bg=low)
        self.folders_list_frame.configure(bg=low)
        self.tx_list_frame.configure(bg=low)

        for btn in (self.btn_fs, self.btn_web, self.btn_qr, self.btn_settings, self.btn_dev, self.btn_theme):
            btn.configure(bg=med, fg=fg, activebackground=self._c("primary_cont"))
        self._refresh_nav_styles()
        self._update_status_pill()
        self._render_devices()
        self._render_folders()
        self._render_transfers()

    def _toggle_theme(self) -> None:
        self.config.theme = "dark" if self.config.theme == "light" else "light"
        self._apply_theme()

    # ---- Fullscreen / Zero-Edge Window Control ----
    def set_fullscreen(self, enabled: bool) -> None:
        self._is_fullscreen = bool(enabled)
        self.config.fullscreen = self._is_fullscreen
        try:
            self.root.attributes("-fullscreen", self._is_fullscreen)
        except Exception:
            pass
        self.btn_fs.configure(text="🗗 Exit Fullscreen" if self._is_fullscreen else "⛶ Fullscreen")

    def toggle_fullscreen(self) -> None:
        self.set_fullscreen(not self._is_fullscreen)

    # ---- Lifecycle & Polling ----
    def _start_services(self) -> None:
        try:
            self.server.start()
        except OSError as e:
            messagebox.showerror("Port Busy", f"Could not start server on port {self.server.port}:\n{e}")
        self.discovery.start(self._lan_ip, self.server.port)
        self._update_status_pill()

    def _poll_network(self) -> None:
        new_ip = detect_lan_ip(self.config.ip_filter)
        if new_ip != self._lan_ip:
            self._lan_ip = new_ip
            self.discovery.start(self._lan_ip, self.server.port)
        self._update_status_pill()
        self.root.after(4000, self._poll_network)

    def _update_status_pill(self) -> None:
        alias = self.config.device_alias
        if self._lan_ip:
            url = f"http://{self._lan_ip}:{self.server.port}"
            self.lbl_sub.configure(text=f"{alias} · {current_os_label()} · {PROTOCOL_ID}")
            self.lbl_lan.configure(text=f"LAN Address: {url}")
            pill_bg = self._c("tertiary_cont")
            pill_fg = self._c("status_live")
            self.pill_frame.configure(bg=pill_bg)
            self.lbl_status.configure(bg=pill_bg, fg=self._c("on_tertiary_cont"), text="Live on Wi-Fi")
            self.morph_canvas.set_colors(pill_bg, pill_fg)
            self.morph_canvas.set_state(self.config.animations_enabled, 1300.0)
        else:
            self.lbl_sub.configure(text=f"{alias} · Waiting for Wi-Fi / LAN")
            self.lbl_lan.configure(text="LAN Address: Offline (connect to Wi-Fi or hotspot)")
            pill_bg = self._c("surface_high")
            self.pill_frame.configure(bg=pill_bg)
            self.lbl_status.configure(bg=pill_bg, fg=self._c("on_variant"), text="Waiting for Wi-Fi")
            self.morph_canvas.set_colors(pill_bg, self._c("status_warn"))
            self.morph_canvas.set_state(self.config.animations_enabled, 900.0)

    def _drain_queue(self) -> None:
        try:
            while True:
                kind, payload = self._ui_queue.get_nowait()
                if kind == "devices":
                    self._render_devices()
                elif kind == "transfers":
                    self._render_transfers()
                elif kind == "offer" and isinstance(payload, TransferItem):
                    self._show_incoming_offer_dialog(payload)
                elif kind == "pin" and isinstance(payload, TransferItem):
                    pin = simpledialog.askstring("PIN Required", f"{payload.peer_name} requires a Receive PIN:", parent=self.root)
                    if pin:
                        self.transfers.retry_with_pin(payload.id, pin)
                elif kind == "pending_client" and isinstance(payload, ClientRecord):
                    ans = messagebox.askyesno("Approve LAN Device?", f"Allow {payload.name} ({payload.ip}) to access Shared Folders?", parent=self.root)
                    self.access.set_client_status(payload.ip, "allow" if ans else "block")
        except queue.Empty:
            pass
        self.root.after(60, self._drain_queue)

    # ---- Rendering Lists ----
    def _render_devices(self) -> None:
        for w in self.dev_list_frame.winfo_children():
            w.destroy()
        devs = self.discovery.get_devices()
        self.lbl_dev_count.configure(text=f"{len(devs)} found", bg=self._c("surface_low"), fg=self._c("on_variant"))
        if not devs:
            tk.Label(
                self.dev_list_frame,
                text="No nearby DirectDrop devices detected yet.\nOpen DirectDrop on Android or another PC on the same Wi-Fi, or click Scan Subnet.",
                bg=self._c("surface_low"), fg=self._c("on_variant"), justify="center", pady=36,
            ).pack(fill="both", expand=True)
            return

        for d in devs:
            row = tk.Frame(self.dev_list_frame, bg=self._c("surface_med"), padx=12, pady=10)
            row.pack(fill="x", pady=4)
            icon = "📱" if "android" in d.os_name.lower() else "💻"
            trusted = self.config.is_device_trusted(d.device_id)
            star = " ★" if trusted else ""
            tk.Label(row, text=f"{icon}  {d.name}{star}", font=("Segoe UI", 11, "bold"), bg=self._c("surface_med"), fg=self._c("on_surface")).pack(side="left")
            tk.Label(row, text=f"  {d.os_name} · {d.ip}:{d.port}", font=("Segoe UI", 9), bg=self._c("surface_med"), fg=self._c("on_variant")).pack(side="left")

            tk.Button(row, text="Send Files", relief="flat", bg=self._c("primary"), fg=self._c("on_primary"), padx=10, pady=4, cursor="hand2",
                      command=lambda dev=d: self._send_files_to(dev.base_url, dev.name)).pack(side="right", padx=(6, 0))
            tk.Button(row, text="Send Text", relief="flat", bg=self._c("secondary_cont"), fg=self._c("on_secondary_cont"), padx=10, pady=4, cursor="hand2",
                      command=lambda dev=d: self._send_text_to(dev.base_url, dev.name)).pack(side="right", padx=(6, 0))
            tk.Button(row, text="Browse", relief="flat", bg=self._c("surface_high"), fg=self._c("on_surface"), padx=10, pady=4, cursor="hand2",
                      command=lambda dev=d: self._open_remote_browser(dev.base_url, dev.name)).pack(side="right", padx=(6, 0))
            if d.device_id:
                tk.Button(row, text="Untrust" if trusted else "Trust", relief="flat", bg=self._c("surface_high"), fg=self._c("on_variant"), padx=8, pady=4, cursor="hand2",
                          command=lambda dev=d, tr=trusted: self._toggle_trust(dev.device_id, not tr)).pack(side="right")

    def _render_folders(self) -> None:
        for w in self.folders_list_frame.winfo_children():
            w.destroy()
        roots = self.config.get_shared_folders()
        if not roots:
            tk.Label(
                self.folders_list_frame,
                text="No shared folders yet.\nClick '+ Add Shared Folder' to stream movies, photos, and files to Android or any browser.",
                bg=self._c("surface_low"), fg=self._c("on_variant"), justify="center", pady=36,
            ).pack(fill="both", expand=True)
            return
        for r in roots:
            row = tk.Frame(self.folders_list_frame, bg=self._c("surface_med"), padx=12, pady=10)
            row.pack(fill="x", pady=4)
            tk.Label(row, text=f"📁  {r.name}", font=("Segoe UI", 11, "bold"), bg=self._c("surface_med"), fg=self._c("on_surface")).pack(side="left")
            tk.Label(row, text=f"  {r.path}", font=("Segoe UI", 9), bg=self._c("surface_med"), fg=self._c("on_variant")).pack(side="left")
            tk.Button(row, text="Remove", relief="flat", bg=self._c("error_cont"), fg=self._c("error"), padx=10, pady=4, cursor="hand2",
                      command=lambda nm=r.name: self._remove_shared_folder(nm)).pack(side="right", padx=(6, 0))
            tk.Button(row, text="Open", relief="flat", bg=self._c("surface_high"), fg=self._c("on_surface"), padx=10, pady=4, cursor="hand2",
                      command=lambda p=r.path: open_path_in_os(p)).pack(side="right")

    def _render_transfers(self) -> None:
        for w in self.tx_list_frame.winfo_children():
            w.destroy()
        items = self.transfers.get_snapshot()
        if not items:
            tk.Label(
                self.tx_list_frame,
                text="No transfers yet. Send a file or text from the Share tab, or receive from DirectDrop Android.",
                bg=self._c("surface_low"), fg=self._c("on_variant"), justify="center", pady=36,
            ).pack(fill="both", expand=True)
            return
        for t in items[:25]:
            row = tk.Frame(self.tx_list_frame, bg=self._c("surface_med"), padx=12, pady=10)
            row.pack(fill="x", pady=4)
            arrow = "↑" if t.direction == "OUTGOING" else "↓"
            spd = f" · {format_speed(t.speed_bps)}" if t.state == "TRANSFERRING" and t.speed_bps > 0 else ""
            tk.Label(row, text=f"{arrow} {t.display_title} ({t.peer_name})", font=("Segoe UI", 10, "bold"), bg=self._c("surface_med"), fg=self._c("on_surface")).pack(anchor="w")
            tk.Label(row, text=f"{t.state} · {t.message}{spd} · {format_bytes(t.total_bytes)}", font=("Segoe UI", 9), bg=self._c("surface_med"), fg=self._c("on_variant")).pack(anchor="w")

            act = tk.Frame(row, bg=self._c("surface_med"))
            act.pack(anchor="e", pady=(4, 0))
            if t.state in ("PENDING_APPROVAL", "TRANSFERRING"):
                tk.Button(act, text="Cancel", relief="flat", bg=self._c("error_cont"), fg=self._c("error"), padx=10, pady=3,
                          command=lambda tid=t.id: self.transfers.cancel_transfer(tid)).pack(side="right")
            if t.received_text:
                tk.Button(act, text="Copy Text", relief="flat", bg=self._c("primary_cont"), fg=self._c("on_primary_cont"), padx=10, pady=3,
                          command=lambda txt=t.received_text: self._copy_text(txt)).pack(side="right", padx=(6, 0))
            if t.last_saved_path and os.path.exists(t.last_saved_path):
                tk.Button(act, text="Open File", relief="flat", bg=self._c("primary_cont"), fg=self._c("on_primary_cont"), padx=10, pady=3,
                          command=lambda p=t.last_saved_path: open_path_in_os(p)).pack(side="right", padx=(6, 0))

    # ---- Actions ----
    def _copy_text(self, text: str) -> None:
        self.root.clipboard_clear()
        self.root.clipboard_append(text)

    def _copy_url(self) -> None:
        if not self._lan_ip:
            messagebox.showinfo("Offline", "Connect to Wi-Fi or a hotspot first.")
            return
        self._copy_text(f"http://{self._lan_ip}:{self.server.port}")

    def _copy_curl(self) -> None:
        host = self._lan_ip or "127.0.0.1"
        self._copy_text(f"curl http://{host}:{self.server.port}/")

    def _open_web_ui(self) -> None:
        host = self._lan_ip or "127.0.0.1"
        launch_browser_app_mode(f"http://{host}:{self.server.port}/")

    def _scan_subnet(self) -> None:
        if not self._lan_ip:
            messagebox.showinfo("Offline", "No local LAN IP detected.")
            return
        self.discovery.scan_subnet_async(self._lan_ip, self.server.port, lambda: self._ui_queue.put(("devices", None)))

    def _toggle_trust(self, device_id: str, trusted: bool) -> None:
        self.config.set_device_trusted(device_id, trusted)
        self._render_devices()

    def _add_shared_folder(self) -> None:
        path = filedialog.askdirectory(title="Select Folder to Share on LAN")
        if path:
            self.config.add_shared_folder(path)
            self._render_folders()

    def _remove_shared_folder(self, name: str) -> None:
        self.config.remove_shared_folder(name)
        self._render_folders()

    def _send_files_to(self, base_url: str, peer_name: str) -> None:
        paths = filedialog.askopenfilenames(title=f"Select Files to Send to {peer_name}")
        if paths:
            self.transfers.send_files_to_peer(base_url, peer_name, list(paths))
            self._switch_tab("transfers")

    def _send_text_to(self, base_url: str, peer_name: str) -> None:
        txt = simpledialog.askstring("Send Text / Link", f"Message for {peer_name}:", parent=self.root)
        if txt:
            self.transfers.send_text_to_peer(base_url, peer_name, txt)
            self._switch_tab("transfers")

    def _manual_send_dialog(self) -> None:
        addr = simpledialog.askstring("Manual IP Send", "Enter peer address (e.g. 192.168.1.25:8765):", parent=self.root)
        if not addr:
            return
        if ":" not in addr.replace("http://", "").replace("https://", ""):
            addr = f"{addr}:{self.server.port}"
        self._send_files_to(addr, addr)

    # ---- Dialogs ----
    def _show_qr_dialog(self) -> None:
        url = f"http://{self._lan_ip or '127.0.0.1'}:{self.server.port}"
        win = tk.Toplevel(self.root)
        win.title("Scan QR to Connect")
        win.configure(bg=self._c("surface"))
        win.resizable(False, False)

        mat = make_qr_matrix(url)
        n = len(mat)
        scale = max(5, 240 // (n + 8))
        quiet = 4
        canvas_sz = (n + quiet * 2) * scale
        cv = tk.Canvas(win, width=canvas_sz, height=canvas_sz, bg="#FFFFFF", highlightthickness=0)
        cv.pack(padx=24, pady=(20, 12))
        for r in range(n):
            for c in range(n):
                if mat[r][c]:
                    x0 = (c + quiet) * scale
                    y0 = (r + quiet) * scale
                    cv.create_rectangle(x0, y0, x0 + scale, y0 + scale, fill="#001D33", outline="")

        tk.Label(win, text=url, font=("Consolas", 11, "bold"), bg=self._c("surface"), fg=self._c("on_surface")).pack(padx=20)
        tk.Label(win, text="Scan from Android camera or DirectDrop App", font=("Segoe UI", 9), bg=self._c("surface"), fg=self._c("on_variant")).pack(pady=(4, 16))

    def _show_incoming_offer_dialog(self, offer: TransferItem) -> None:
        win = tk.Toplevel(self.root)
        win.title(f"Incoming from {offer.peer_name}")
        win.configure(bg=self._c("surface"))
        win.geometry("440x360")
        win.transient(self.root)

        tk.Label(win, text=f"Incoming from {offer.peer_name}", font=("Segoe UI", 13, "bold"), bg=self._c("surface"), fg=self._c("on_surface")).pack(anchor="w", padx=18, pady=(16, 4))
        tk.Label(win, text=f"{len(offer.files)} item(s) · {format_bytes(offer.total_bytes)} · Encrypted ({PROTOCOL_ID})", font=("Segoe UI", 9), bg=self._c("surface"), fg=self._c("on_variant")).pack(anchor="w", padx=18, pady=(0, 10))

        box = tk.Frame(win, bg=self._c("surface_low"), padx=10, pady=8)
        box.pack(fill="both", expand=True, padx=18)
        vars_list: List[Tuple[int, tk.BooleanVar]] = []
        for idx, fs in enumerate(offer.files[:20]):
            v = tk.BooleanVar(value=True)
            vars_list.append((idx, v))
            lbl = f"{fs.name} ({format_bytes(fs.size)})"
            if fs.inline_text:
                lbl = f"Text: {fs.inline_text[:70]}"
            tk.Checkbutton(box, text=lbl, variable=v, bg=self._c("surface_low"), fg=self._c("on_surface"), selectcolor=self._c("surface_med"), anchor="w").pack(fill="x")

        trust_var = tk.BooleanVar(value=False)
        if offer.peer_device_id:
            tk.Checkbutton(win, text=f"Always trust {offer.peer_name}", variable=trust_var, bg=self._c("surface"), fg=self._c("on_variant"), selectcolor=self._c("surface_med")).pack(anchor="w", padx=18, pady=(8, 0))

        btns = tk.Frame(win, bg=self._c("surface"))
        btns.pack(fill="x", padx=18, pady=14)

        def _accept() -> None:
            if trust_var.get() and offer.peer_device_id:
                self.config.set_device_trusted(offer.peer_device_id, True)
            sel = [i for i, v in vars_list if v.get()]
            self.transfers.respond_to_offer(offer.id, True, sel)
            win.destroy()
            self._switch_tab("transfers")

        def _decline() -> None:
            self.transfers.respond_to_offer(offer.id, False)
            win.destroy()

        tk.Button(btns, text="Accept", relief="flat", bg=self._c("primary"), fg=self._c("on_primary"), padx=16, pady=7, command=_accept).pack(side="right")
        tk.Button(btns, text="Decline", relief="flat", bg=self._c("error_cont"), fg=self._c("error"), padx=14, pady=7, command=_decline).pack(side="right", padx=(0, 8))

    def _open_remote_browser(self, base_url: str, peer_name: str) -> None:
        win = tk.Toplevel(self.root)
        win.title(f"Shared Folders — {peer_name}")
        win.configure(bg=self._c("surface"))
        win.geometry("620x460")
        state = {"path": "", "pw": ""}

        top = tk.Frame(win, bg=self._c("surface"), padx=14, pady=10)
        top.pack(fill="x")
        lbl_p = tk.Label(top, text="Root", font=("Segoe UI", 11, "bold"), bg=self._c("surface"), fg=self._c("on_surface"))
        lbl_p.pack(side="left")

        body = tk.Frame(win, bg=self._c("surface_low"), padx=12, pady=10)
        body.pack(fill="both", expand=True, padx=14, pady=(0, 14))

        def _load(vp: str) -> None:
            state["path"] = vp
            lbl_p.configure(text=vp or f"{peer_name} / Shared Folders")
            for w in body.winfo_children():
                w.destroy()
            tk.Label(body, text="Loading…", bg=self._c("surface_low"), fg=self._c("on_variant")).pack(pady=20)

            def _bg() -> None:
                res = self.transfers.fetch_remote_files(base_url, vp, state["pw"])
                win.after(0, lambda: _render(res))

            threading.Thread(target=_bg, daemon=True).start()

        def _render(res) -> None:
            for w in body.winfo_children():
                w.destroy()
            if res.error:
                tk.Label(body, text=res.error, bg=self._c("surface_low"), fg=self._c("error")).pack(pady=16)
                if "password" in res.error.lower():
                    def _ask_pw():
                        pw = simpledialog.askstring("Password", f"Shared folder password for {peer_name}:", show="*", parent=win)
                        if pw is not None:
                            state["pw"] = pw
                            _load(state["path"])
                    tk.Button(body, text="Enter Password", command=_ask_pw).pack()
                return
            if not res.entries:
                tk.Label(body, text="Folder is empty.", bg=self._c("surface_low"), fg=self._c("on_variant")).pack(pady=20)
                return
            for e in res.entries[:60]:
                row = tk.Frame(body, bg=self._c("surface_med"), padx=10, pady=6)
                row.pack(fill="x", pady=3)
                icon = "📁" if e.kind == "folder" else "📄"
                tk.Label(row, text=f"{icon} {e.name}", bg=self._c("surface_med"), fg=self._c("on_surface")).pack(side="left")
                if e.kind == "folder":
                    tk.Button(row, text="Open", relief="flat", command=lambda p=e.path: _load(p)).pack(side="right")
                else:
                    tk.Button(row, text=f"Download ({format_bytes(e.size)})", relief="flat",
                              command=lambda ent=e: (self.transfers.download_remote_file(base_url, peer_name, ent, state["pw"]), self._switch_tab("transfers"))).pack(side="right")

        tk.Button(top, text="↑ Up", relief="flat", command=lambda: _load("/".join(state["path"].split("/")[:-1]))).pack(side="right")
        _load("")

    def _open_settings(self) -> None:
        win = tk.Toplevel(self.root)
        win.title("DirectDrop Settings")
        win.configure(bg=self._c("surface"))
        win.geometry("480x500")
        win.transient(self.root)

        pad = {"padx": 16, "pady": 6}
        tk.Label(win, text="Device Alias:", bg=self._c("surface"), fg=self._c("on_surface")).pack(anchor="w", **pad)
        e_alias = tk.Entry(win)
        e_alias.insert(0, self.config.device_alias)
        e_alias.pack(fill="x", padx=16)

        tk.Label(win, text="Quick Save Mode:", bg=self._c("surface"), fg=self._c("on_surface")).pack(anchor="w", **pad)
        qs_var = tk.StringVar(value=self.config.quick_save_mode)
        qs_box = ttk.Combobox(win, textvariable=qs_var, values=[QUICK_SAVE_OFF, QUICK_SAVE_TRUSTED, QUICK_SAVE_ALL], state="readonly")
        qs_box.pack(fill="x", padx=16)

        ro_var = tk.BooleanVar(value=self.config.read_only)
        ip_var = tk.BooleanVar(value=self.config.ip_approve)
        an_var = tk.BooleanVar(value=self.config.animations_enabled)
        hi_var = tk.BooleanVar(value=self.config.save_history)

        for txt, var in (
            ("Read-Only Shared Folders", ro_var),
            ("Require IP Approval for LAN Browser Clients", ip_var),
            ("Enable M3 Expressive Morphing Animation", an_var),
            ("Save Transfer History", hi_var),
        ):
            tk.Checkbutton(win, text=txt, variable=var, bg=self._c("surface"), fg=self._c("on_surface"), selectcolor=self._c("surface_med")).pack(anchor="w", padx=16, pady=4)

        def _set_pin():
            p = simpledialog.askstring("Receive PIN", "Enter new Receive PIN (leave blank to clear):", show="*", parent=win)
            if p is not None:
                self.config.set_receive_pin(p)
                messagebox.showinfo("PIN", "Receive PIN updated." if p.strip() else "Receive PIN cleared.", parent=win)

        def _set_pw():
            p = simpledialog.askstring("Drive Password", "Enter Shared Folder password (leave blank to clear):", show="*", parent=win)
            if p is not None:
                self.config.set_drive_password(p)
                messagebox.showinfo("Password", "Shared folder password updated." if p else "Password cleared.", parent=win)

        def _pick_save():
            d = filedialog.askdirectory(title="Select Downloads Save Folder", initialdir=self.config.save_dir, parent=win)
            if d:
                self.config.save_dir = d

        row_b = tk.Frame(win, bg=self._c("surface"))
        row_b.pack(fill="x", padx=16, pady=10)
        tk.Button(row_b, text="Set Receive PIN", command=_set_pin).pack(side="left", padx=(0, 6))
        tk.Button(row_b, text="Set Drive Password", command=_set_pw).pack(side="left", padx=(0, 6))
        tk.Button(row_b, text="Save Folder…", command=_pick_save).pack(side="left")

        def _save() -> None:
            self.config.device_alias = e_alias.get().strip() or self.config.device_alias
            self.config.quick_save_mode = qs_var.get()
            self.config.read_only = ro_var.get()
            self.config.ip_approve = ip_var.get()
            self.access.set_ip_approve(ip_var.get())
            self.config.animations_enabled = an_var.get()
            self.config.save_history = hi_var.get()
            self._update_status_pill()
            win.destroy()

        tk.Button(win, text="Save Settings", relief="flat", bg=self._c("primary"), fg=self._c("on_primary"), padx=18, pady=8, command=_save).pack(pady=16)

    def _open_developer(self) -> None:
        messagebox.showinfo(
            "Developer — DirectDrop",
            f"DirectDrop PC v{APP_VERSION}\n"
            f"Developer: mgxarnab (@aosp_arnab)\n"
            f"Protocol: {PROTOCOL_ID} (ECDH P-256 + AES-256-GCM)\n"
            f"Fullscreen Mode: Press F11 or tap Fullscreen\n\n"
            "Open-Source Credits:\n"
            "• SpotCast & matan-h/Transfer\n"
            "• LocalSend (LAN discovery inspiration)\n"
            "• Material 3 Expressive\n\n"
            "Licensed under GPL-3.0",
            parent=self.root,
        )

    def _on_close(self) -> None:
        self.discovery.stop()
        self.server.stop()
        self.root.destroy()

    def run(self) -> None:
        self.root.mainloop()
