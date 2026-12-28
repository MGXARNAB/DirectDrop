"""DirectDrop PC launcher: local LAN server + chromeless Web UI."""

from __future__ import annotations

import argparse
import os
import shutil
import signal
import subprocess
import sys
import time
import webbrowser

from . import APP_NAME, APP_VERSION, DEFAULT_PORT
from .config import ConfigStore
from .discovery import DiscoveryDaemon
from .drive import LocalDriveManager
from .http_server import DirectDropHttpServer
from .security import ClientAccessManager, detect_lan_ip
from .transfers import DirectTransferManager


def launch_browser_app(url: str, fullscreen: bool = False) -> bool:
    """Open DirectDrop Web UI in a zero-edge chromeless browser app window (Brave/Chrome/Edge/Chromium)."""
    browsers = (
        ["brave-browser", "brave", "google-chrome", "chromium", "chromium-browser", "microsoft-edge"]
        if sys.platform != "win32"
        else [
            r"C:\Program Files\BraveSoftware\Brave-Browser\Application\brave.exe",
            r"C:\Program Files\Google\Chrome\Application\chrome.exe",
            r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
            r"C:\Program Files\Microsoft\Edge\Application\msedge.exe",
            "brave",
            "chrome",
            "msedge",
        ]
    )
    for b in browsers:
        exe = b if os.path.isfile(b) else shutil.which(b)
        if exe:
            try:
                cmd = [exe, f"--app={url}", "--window-size=1180,780"]
                if fullscreen:
                    cmd.append("--start-fullscreen")
                subprocess.Popen(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                return True
            except Exception:
                pass
    webbrowser.open(url)
    return False


def parse_args(argv=None):
    p = argparse.ArgumentParser(description=f"{APP_NAME} PC v{APP_VERSION} — Local Wi-Fi File Share & DirectStream")
    p.add_argument("--port", type=int, default=None, help=f"HTTP server port (default: {DEFAULT_PORT})")
    p.add_argument("--share", action="append", default=[], help="Share a local directory (repeatable)")
    p.add_argument("--drive-password", default=None, help="Protect shared folders with HTTP Basic Auth password")
    p.add_argument("--pin", default=None, help="Require a Receive PIN / passcode for incoming transfers")
    p.add_argument("--read-only", action="store_true", help="Make shared folders read-only")
    p.add_argument("--ip-approve", action="store_true", help="Require host approval for LAN browser clients")
    p.add_argument("--fullscreen", action="store_true", help="Launch directly in zero-edge fullscreen mode")
    p.add_argument("--web-app", action="store_true", help="Launch server + chromeless zero-edge Web UI (default)")
    p.add_argument("--browser", action="store_true", help="Open Web UI in your default browser tab instead of app window")
    p.add_argument("--headless", action="store_true", help="Run server + LAN discovery in terminal without opening UI")
    p.add_argument("--tk", action="store_true", help="Open optional lightweight Tkinter control window")
    return p.parse_args(argv)


def is_mobile_os() -> bool:
    """Return True when invoked on Android / Termux rather than a desktop OS."""
    if hasattr(sys, "getandroidapilevel"):
        return True
    if os.environ.get("TERMUX_VERSION") or os.environ.get("ANDROID_ROOT") or os.environ.get("ANDROID_DATA"):
        return True
    return os.path.isdir("/data/data/com.termux")


def main(argv=None) -> int:
    if is_mobile_os():
        print(
            "DirectDrop PC is only for desktop operating systems (Linux, Windows, macOS).\n"
            "On mobile devices, use the native Android app: https://github.com/MGXARNAB/DirectDrop/releases/latest",
            file=sys.stderr,
        )
        return 2
    args = parse_args(argv)
    config = ConfigStore()
    if args.port:
        config.port = args.port
    for folder in args.share:
        config.add_shared_folder(folder)
    if args.drive_password is not None:
        config.set_drive_password(args.drive_password)
    if args.pin is not None:
        config.set_receive_pin(args.pin)
    if args.read_only:
        config.read_only = True
    if args.ip_approve:
        config.ip_approve = True

    drive = LocalDriveManager(config)
    access = ClientAccessManager(config.ip_approve)
    transfers = DirectTransferManager(config)
    discovery = DiscoveryDaemon(config)
    server = DirectDropHttpServer(config, drive, access, transfers, discovery, port=config.port)

    if args.tk:
        from .gui import DirectDropDesktopApp
        app = DirectDropDesktopApp(
            config=config,
            drive=drive,
            access=access,
            transfers=transfers,
            discovery=discovery,
            server=server,
            start_fullscreen=args.fullscreen,
        )
        app.run()
        return 0

    lan_ip = detect_lan_ip(config.ip_filter)
    try:
        server.start()
    except OSError as e:
        print(f"Error: Could not bind port {config.port}: {e}", file=sys.stderr)
        return 1
    discovery.start(lan_ip, config.port)

    local_url = f"http://127.0.0.1:{config.port}/"
    lan_url = f"http://{lan_ip}:{config.port}/" if lan_ip else local_url
    print(f"DirectDrop PC v{APP_VERSION} live on {lan_url}")
    print(f"Local host UI: {local_url}  (Press Ctrl+C to stop)")

    if not args.headless:
        if args.browser:
            webbrowser.open(local_url)
        else:
            launch_browser_app(local_url, fullscreen=args.fullscreen)

    stop_flag = False
    def _sig(_s, _f):
        nonlocal stop_flag
        stop_flag = True
    signal.signal(signal.SIGINT, _sig)
    if hasattr(signal, "SIGTERM"):
        signal.signal(signal.SIGTERM, _sig)
    try:
        while not stop_flag:
            time.sleep(0.5)
    finally:
        discovery.stop()
        server.stop()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
