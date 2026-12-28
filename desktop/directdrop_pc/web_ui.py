"""Static web asset loader for web/ (index.html, style.css, app.js, manifest.webmanifest)."""

from __future__ import annotations

import pathlib


def get_web_asset(filename: str) -> bytes:
    pkg_parent = pathlib.Path(__file__).resolve().parent.parent
    candidates = [
        pkg_parent / "web" / filename,
        pkg_parent / filename,
        pkg_parent.parent / filename,
    ]
    for p in candidates:
        if p.is_file():
            return p.read_bytes()
    return b""
