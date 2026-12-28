"""Loader for embedded Web UI (index.html & manifest.webmanifest)."""

from __future__ import annotations

import os
import pathlib


def _web_dir() -> pathlib.Path:
    return pathlib.Path(__file__).resolve().parent.parent / "web"


def get_web_asset(filename: str) -> bytes:
    p = _web_dir() / filename
    if p.is_file():
        return p.read_bytes()
    return b""
