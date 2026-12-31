"""Multi-root local shared folder manager matching DirectDrop Android & Web UI /api/drive/*."""

from __future__ import annotations

import datetime
import os
import shutil
import struct
import threading
import zlib
from dataclasses import dataclass
from typing import Dict, Generator, Iterable, List, Optional, Tuple

from .config import ConfigStore, SharedFolderEntry
from .security import (
    ALREADY_COMPRESSED_EXTS,
    classify_kind_and_mime,
    get_extension,
    safe_join_inside,
    sanitize_filename,
    unique_filepath,
)

@dataclass
class ResolvedEntry:
    root: SharedFolderEntry
    abs_path: str
    virtual_path: str
    name: str
    is_dir: bool
    size: int
    mtime_ms: int

class LocalDriveManager:
    def __init__(self, config: ConfigStore):
        self.config = config
        self._lock = threading.RLock()

    def has_roots(self) -> bool:
        return len(self.config.get_shared_folders()) > 0

    def is_read_only(self) -> bool:
        return self.config.read_only

    def _roots_by_name(self) -> Dict[str, SharedFolderEntry]:
        return {r.name: r for r in self.config.get_shared_folders()}

    def list_roots_dict(self, is_host: bool, ip_approve: bool) -> dict:
        roots = []
        for r in self.config.get_shared_folders():
            try:
                cnt = sum(1 for _ in os.scandir(r.path))
            except OSError:
                cnt = 0
            roots.append({"name": r.name, "path": r.path, "count": cnt})
        return {
            "roots": roots,
            "isHost": bool(is_host),
            "canAddByPath": True,
            "readOnly": self.is_read_only(),
            "ipApprove": bool(ip_approve),
        }

    def resolve_path(self, virtual_path: str) -> Optional[ResolvedEntry]:
        clean = (virtual_path or "").replace("\\", "/").strip("/")
        if not clean:
            return None
        segs = [s for s in clean.split("/") if s]
        if not segs:
            return None
        roots = self._roots_by_name()
        root = roots.get(segs[0])
        if root is None:
            # Single-root convenience fallback (for curl / direct paths)
            all_roots = list(roots.values())
            if len(all_roots) == 1:
                root = all_roots[0]
                rel = segs
            else:
                return None
        else:
            rel = segs[1:]

        abs_path = safe_join_inside(root.path, rel) if rel else os.path.realpath(root.path)
        if not abs_path or not os.path.exists(abs_path):
            return None
        try:
            st = os.stat(abs_path)
        except OSError:
            return None
        is_dir = os.path.isdir(abs_path)
        vp = root.name if not rel else f"{root.name}/{'/'.join(rel)}"
        name = root.name if not rel else os.path.basename(abs_path)
        return ResolvedEntry(
            root=root,
            abs_path=abs_path,
            virtual_path=vp,
            name=name,
            is_dir=is_dir,
            size=0 if is_dir else st.st_size,
            mtime_ms=int(st.st_mtime * 1000),
        )

    def _entry_dict(self, name: str, vpath: str, size: int, mtime_ms: int, is_dir: bool) -> dict:
        if is_dir:
            kind, mime = "folder", "inode/directory"
        else:
            kind, mime = classify_kind_and_mime(name)
        return {
            "name": name,
            "path": vpath,
            "size": 0 if is_dir else size,
            "mtime": mtime_ms,
            "kind": kind,
            "mime": mime,
        }

    def list_entries_dict(self, virtual_path: str = "", query: str = "") -> Optional[dict]:
        q = (query or "").strip().lower()
        roots = self.config.get_shared_folders()

        if q:
            hits: List[dict] = []
            max_hits = 250
            start_roots: List[Tuple[str, str]] = []
            if virtual_path and virtual_path.strip("/"):
                res = self.resolve_path(virtual_path)
                if res is None or not res.is_dir:
                    return None
                start_roots.append((res.virtual_path, res.abs_path))
            else:
                for r in roots:
                    start_roots.append((r.name, r.path))

            for base_vp, base_abs in start_roots:
                for dirpath, dirnames, filenames in os.walk(base_abs):
                    dirnames[:] = [d for d in dirnames if not d.startswith(".")]
                    rel_dir = os.path.relpath(dirpath, base_abs)
                    rel_prefix = "" if rel_dir == "." else rel_dir.replace("\\", "/")
                    for d in dirnames:
                        if q in d.lower():
                            vp = f"{base_vp}/{rel_prefix}/{d}" if rel_prefix else f"{base_vp}/{d}"
                            try:
                                mtime = int(os.stat(os.path.join(dirpath, d)).st_mtime * 1000)
                            except OSError:
                                mtime = 0
                            hits.append(self._entry_dict(d, vp, 0, mtime, True))
                            if len(hits) >= max_hits:
                                break
                    for fn in filenames:
                        if fn.startswith("."):
                            continue
                        if q in fn.lower():
                            vp = f"{base_vp}/{rel_prefix}/{fn}" if rel_prefix else f"{base_vp}/{fn}"
                            full = os.path.join(dirpath, fn)
                            try:
                                st = os.stat(full)
                                sz, mt = st.st_size, int(st.st_mtime * 1000)
                            except OSError:
                                sz, mt = 0, 0
                            hits.append(self._entry_dict(fn, vp, sz, mt, False))
                            if len(hits) >= max_hits:
                                break
                    if len(hits) >= max_hits:
                        break
            return {"path": virtual_path.strip("/"), "query": query, "entries": hits}

        clean = (virtual_path or "").replace("\\", "/").strip("/")
        if not clean:
            entries = []
            for r in roots:
                try:
                    mt = int(os.stat(r.path).st_mtime * 1000)
                except OSError:
                    mt = 0
                entries.append(self._entry_dict(r.name, r.name, 0, mt, True))
            return {"path": "", "entries": entries}

        res = self.resolve_path(clean)
        if res is None or not res.is_dir:
            return None

        dirs: List[dict] = []
        files: List[dict] = []
        try:
            with os.scandir(res.abs_path) as it:
                for entry in it:
                    if entry.name.startswith("."):
                        continue
                    try:
                        st = entry.stat()
                        is_d = entry.is_dir()
                    except OSError:
                        continue
                    vp = f"{res.virtual_path}/{entry.name}"
                    item = self._entry_dict(entry.name, vp, st.st_size, int(st.st_mtime * 1000), is_d)
                    (dirs if is_d else files).append(item)
        except OSError:
            return None

        dirs.sort(key=lambda x: x["name"].lower())
        files.sort(key=lambda x: x["name"].lower())
        return {"path": res.virtual_path, "entries": dirs + files}

    def upload_stream(self, folder_vpath: str, filename: str, stream, allow_overwrite: bool = False) -> Tuple[Optional[str], Optional[str]]:
        if self.is_read_only():
            return None, "Shared folders are in read-only mode"
        roots = self.config.get_shared_folders()
        if not roots:
            return None, "No shared folders configured"

        if folder_vpath and folder_vpath.strip("/"):
            res = self.resolve_path(folder_vpath)
            if res is None or not res.is_dir:
                return None, "Target folder not found"
            dest_dir = res.abs_path
        else:
            dest_dir = roots[0].path

        # Support relative subpaths (folder uploads / curl PUT)
        rel_parts = [sanitize_filename(p) for p in filename.replace("\\", "/").split("/") if p and p not in (".", "..")]
        if not rel_parts:
            rel_parts = ["upload"]
        sub_dirs, leaf = rel_parts[:-1], rel_parts[-1]
        if sub_dirs:
            target_dir = safe_join_inside(dest_dir, sub_dirs)
            if not target_dir:
                return None, "Invalid upload path"
            os.makedirs(target_dir, exist_ok=True)
        else:
            target_dir = dest_dir

        if allow_overwrite:
            final_path = safe_join_inside(target_dir, [leaf])
            if not final_path:
                return None, "Invalid filename"
        else:
            final_path = unique_filepath(target_dir, leaf)

        tmp_path = final_path + ".ddtmp"
        try:
            with open(tmp_path, "wb", buffering=256 * 1024) as f:
                while True:
                    chunk = stream.read(256 * 1024)
                    if not chunk:
                        break
                    f.write(chunk)
            os.replace(tmp_path, final_path)
            return os.path.basename(final_path), None
        except Exception as e:
            try:
                if os.path.exists(tmp_path):
                    os.remove(tmp_path)
            except OSError:
                pass
            return None, str(e)

    def save_pasted_text(self, folder_vpath: str, text: str) -> Tuple[Optional[str], Optional[str]]:
        if self.is_read_only():
            return None, "Shared folders are in read-only mode"
        stamp = datetime.datetime.now().strftime("%Y%m%d_%H%M%S")
        fname = f"clipboard_{stamp}.txt"
        import io
        return self.upload_stream(folder_vpath, fname, io.BytesIO(text.encode("utf-8")), allow_overwrite=False)


    def create_folder(self, parent_vpath: str, folder_name: str) -> Tuple[Optional[str], Optional[str]]:
        if self.is_read_only():
            return None, "Shared folders are in read-only mode"
        clean_name = sanitize_filename(folder_name, "")
        if not clean_name:
            return None, "Invalid folder name"
        if parent_vpath and parent_vpath.strip("/"):
            res = self.resolve_path(parent_vpath)
            if res is None or not res.is_dir:
                return None, "Parent folder not found"
            base_dir = res.abs_path
        else:
            roots = self.config.get_shared_folders()
            if not roots:
                return None, "No shared folders configured"
            base_dir = roots[0].path
        target = safe_join_inside(base_dir, [clean_name])
        if not target:
            return None, "Invalid folder path"
        if os.path.exists(target):
            return None, "An item with that name already exists"
        try:
            os.makedirs(target, exist_ok=False)
            return clean_name, None
        except OSError as e:
            return None, str(e)

    def rename_path(self, vpath: str, new_name: str) -> Tuple[Optional[str], Optional[str]]:
        if self.is_read_only():
            return None, "Shared folders are in read-only mode"
        res = self.resolve_path(vpath)
        if res is None:
            return None, "Item not found"
        root_reals = {os.path.realpath(r.path) for r in self.config.get_shared_folders()}
        if os.path.realpath(res.abs_path) in root_reals:
            return None, "Cannot rename a shared root folder"
        clean_name = sanitize_filename(new_name, "")
        if not clean_name:
            return None, "Invalid name"
        parent_dir = os.path.dirname(res.abs_path)
        target = safe_join_inside(parent_dir, [clean_name])
        if not target:
            return None, "Invalid target name"
        if os.path.exists(target):
            return None, "An item with that name already exists"
        try:
            os.rename(res.abs_path, target)
            return clean_name, None
        except OSError as e:
            return None, str(e)

    def delete_paths(self, vpaths: List[str]) -> Tuple[int, List[str]]:
        if self.is_read_only():
            return 0, ["Shared folders are in read-only mode"]
        deleted = 0
        errors: List[str] = []
        root_reals = {os.path.realpath(r.path) for r in self.config.get_shared_folders()}
        for vp in vpaths:
            res = self.resolve_path(vp)
            if res is None:
                errors.append(f"Not found: {vp}")
                continue
            if os.path.realpath(res.abs_path) in root_reals:
                errors.append(f"Cannot delete root folder: {vp}")
                continue
            try:
                if res.is_dir:
                    shutil.rmtree(res.abs_path)
                else:
                    os.remove(res.abs_path)
                deleted += 1
            except OSError as e:
                errors.append(f"{vp}: {e}")
        return deleted, errors

    def collect_zip_items(self, paths: Optional[List[str]], folder_vpath: str = "") -> List[Tuple[str, str]]:
        """Return list of (arcname, abs_filepath) pairs for on-the-fly streaming ZIP."""
        items: List[Tuple[str, str]] = []
        targets: List[ResolvedEntry] = []
        if paths:
            for p in paths:
                res = self.resolve_path(p)
                if res is not None:
                    targets.append(res)
        elif folder_vpath and folder_vpath.strip("/"):
            res = self.resolve_path(folder_vpath)
            if res is not None:
                targets.append(res)
        else:
            for r in self.config.get_shared_folders():
                res = self.resolve_path(r.name)
                if res is not None:
                    targets.append(res)

        seen_arcs = set()
        for t in targets:
            if not t.is_dir:
                arc = t.name
                if arc not in seen_arcs:
                    seen_arcs.add(arc)
                    items.append((arc, t.abs_path))
            else:
                base_prefix = t.name
                for dirpath, dirnames, filenames in os.walk(t.abs_path):
                    dirnames[:] = [d for d in dirnames if not d.startswith(".")]
                    rel_d = os.path.relpath(dirpath, t.abs_path)
                    for fn in filenames:
                        if fn.startswith("."):
                            continue
                        full = os.path.join(dirpath, fn)
                        arc = f"{base_prefix}/{fn}" if rel_d == "." else f"{base_prefix}/{rel_d.replace(os.sep, '/')}/{fn}"
                        if arc not in seen_arcs:
                            seen_arcs.add(arc)
                            items.append((arc, full))
        return items

def iter_streaming_zip(items: Iterable[Tuple[str, str]]) -> Generator[bytes, None, None]:
    """Generate a valid ZIP archive with Data Descriptors (zero temp files, O(1) RAM)."""
    central_dir: List[bytes] = []
    offset = 0
    now = datetime.datetime.now()
    dos_time = ((now.hour & 0x1F) << 11) | ((now.minute & 0x3F) << 5) | ((now.second // 2) & 0x1F)
    dos_date = (((max(1980, now.year) - 1980) & 0x7F) << 9) | ((now.month & 0x0F) << 5) | (now.day & 0x1F)

    for arcname, filepath in items:
        if not os.path.isfile(filepath):
            continue
        name_bytes = arcname.encode("utf-8")
        ext = get_extension(arcname)
        compress_method = 0 if ext in ALREADY_COMPRESSED_EXTS else 8  # STORE or DEFLATE
        flags = 0x0008 | 0x0800  # Data descriptor + UTF-8 filename

        local_header = struct.pack(
            "<IHHHHHIIIHH",
            0x04034B50, 20, flags, compress_method, dos_time, dos_date,
            0, 0, 0, len(name_bytes), 0,
        ) + name_bytes
        local_offset = offset
        yield local_header
        offset += len(local_header)

        crc = 0
        uncomp_size = 0
        comp_size = 0
        compressor = zlib.compressobj(6, zlib.DEFLATED, -zlib.MAX_WBITS) if compress_method == 8 else None

        try:
            with open(filepath, "rb", buffering=256 * 1024) as f:
                while True:
                    chunk = f.read(256 * 1024)
                    if not chunk:
                        break
                    crc = zlib.crc32(chunk, crc) & 0xFFFFFFFF
                    uncomp_size += len(chunk)
                    if compressor is not None:
                        out = compressor.compress(chunk)
                        if out:
                            comp_size += len(out)
                            yield out
                            offset += len(out)
                    else:
                        comp_size += len(chunk)
                        yield chunk
                        offset += len(chunk)
            if compressor is not None:
                tail = compressor.flush()
                if tail:
                    comp_size += len(tail)
                    yield tail
                    offset += len(tail)
        except OSError:
            pass

        dd = struct.pack("<IIII", 0x08074B50, crc, comp_size, uncomp_size)
        yield dd
        offset += len(dd)

        cd_entry = struct.pack(
            "<IHHHHHHIIIHHHHHII",
            0x02014B50, 20, 20, flags, compress_method, dos_time, dos_date,
            crc, comp_size, uncomp_size, len(name_bytes), 0, 0, 0, 0, 0, local_offset,
        ) + name_bytes
        central_dir.append(cd_entry)

    cd_start = offset
    cd_size = 0
    for entry in central_dir:
        yield entry
        cd_size += len(entry)

    eocd = struct.pack(
        "<IHHHHIIH",
        0x06054B50, 0, 0, len(central_dir), len(central_dir), cd_size, cd_start, 0,
    )
    yield eocd
