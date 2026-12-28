"""DirectDrop PC entrypoint: native GUI, fullscreen mode, --web-app chromeless mode, and --headless server."""

from __future__ import annotations

import argparse
import signal
import sys
import time

from . import APP_NAME, APP_VERSION, DEFAULT_PORT
from .config import ConfigStore
from .discovery import DiscoveryDaemon
from .drive import LocalDriveManager
from .http_server import DirectDropHttpServer
from .security import ClientAccessManager, detect_lan_ip
from .transfers import DirectTransferManager


def parse_args(argv=None):
    p = argparse.ArgumentParser(description=f"{APP_NAME} PC v{APP_VERSION} — Local Wi-Fi File Share & DirectStream")
    p.add_argument("--port", type=int, default=None, help=f"HTTP server port (default: {DEFAULT_PORT})")
    p.add_argument("--share", action="append", default=[], help="Share a local directory (repeatable)")
    p.add_argument("--drive-password", default=None, help="Protect shared folders with HTTP Basic Auth password")
    p.add_argument("--pin", default=None, help="Require a Receive PIN for incoming encrypted transfers")
    p.add_argument("--read-only", action="store_true", help="Make shared folders read-only")
    p.add_argument("--ip-approve", action="store_true", help="Require host approval for LAN browser clients")
    p.add_argument("--fullscreen", action="store_true", help="Launch native PC app directly in zero-edge fullscreen mode")
    p.add_argument("--web-app", action="store_true", help="Launch server + open Web UI in chromeless zero-edge fullscreen browser app mode")
    p.add_argument("--headless", action="store_true", help="Run server + LAN discovery without opening a GUI window")
    return p.parse_args(argv)


def main(argv=None) -> int:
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

    if args.headless or args.web_app:
        lan_ip = detect_lan_ip(config.ip_filter)
        server.start()
        discovery.start(lan_ip, config.port)
        url = f"http://{lan_ip or '127.0.0.1'}:{config.port}/"
        print(f"⚡ {APP_NAME} PC v{APP_VERSION} live on {url} (Ctrl+C to stop)")
        if args.web_app:
            from .gui import launch_browser_app_mode
            launch_browser_app_mode(url)
        stop_flag = False
        def _sig(_s, _f):
            nonlocal stop_flag
            stop_flag = True
        signal.signal(signal.SIGINT, _sig)
        try:
            while not stop_flag:
                time.sleep(0.5)
        finally:
            discovery.stop()
            server.stop()
        return 0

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


if __name__ == "__main__":
    raise SystemExit(main())
