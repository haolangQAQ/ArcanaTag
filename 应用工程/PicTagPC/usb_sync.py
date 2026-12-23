"""Zero-WiFi phone discovery, media browse/pull, and .ptvault push via USB ADB / Bluetooth."""

from __future__ import annotations

import hashlib
import json
import os
import posixpath
import re
import shlex
import subprocess
import threading
import uuid
from concurrent.futures import FIRST_COMPLETED, ThreadPoolExecutor, wait
from dataclasses import dataclass
from functools import lru_cache
from pathlib import Path
from typing import Any, Callable

from .config import adb_candidates, find_adb_path
from .media_utils import MEDIA_EXTS, VIDEO_EXTS
import time

PHONE_ROOTS: dict[str, list[str]] = {
    "ALL": ["/sdcard/DCIM", "/sdcard/Pictures", "/sdcard/Download", "/sdcard/Movies"],
    "DCIM": ["/sdcard/DCIM"],
    "Pictures": ["/sdcard/Pictures"],
    "Download": ["/sdcard/Download"],
    "Movies": ["/sdcard/Movies"],
}

_ALLOWED_PREFIXES = ("/sdcard", "/storage/emulated/0")

_CREATE_NO_WINDOW = getattr(subprocess, "CREATE_NO_WINDOW", 0)


@dataclass
class AdbDevice:
    serial: str
    state: str
    model: str
    device_name: str
    transport_id: str

    @property
    def ready(self) -> bool:
        return self.state == "device"

    @property
    def status_zh(self) -> str:
        if self.state == "device":
            return "USB 已授权就绪 (零流量)"
        if self.state == "unauthorized":
            return "请在手机弹窗点击「允许 USB 调试」"
        if self.state == "offline":
            return "设备离线，请重新插拔数据线"
        if self.state == "no permissions":
            return "ADB 无权访问设备，请检查 USB 驱动和设备授权"
        return f"状态: {self.state}"


@dataclass
class PhoneMediaEntry:
    remote_path: str
    name: str
    folder: str
    size_bytes: int
    mtime: int
    kind: str  # image | video | ptvault


class PhoneDirectoryMissing(RuntimeError):
    pass


@lru_cache(maxsize=12)
def _probe_adb(executable: str, mtime: int, length: int) -> bool:
    proc = subprocess.run([executable, "version"], capture_output=True, text=True, encoding="utf-8",
                          errors="replace", timeout=2.0, creationflags=_CREATE_NO_WINDOW)
    return proc.returncode == 0 and "Android Debug Bridge" in proc.stdout


_chosen_adb: Path | None = None


def adb_path_options() -> dict[str, Any]:
    rows = []
    for source, path in adb_candidates():
        try:
            stat = path.stat()
            valid = _probe_adb(str(path), stat.st_mtime_ns, stat.st_size)
            message = "可用" if valid else "版本验证失败"
        except FileNotFoundError:
            valid, message = False, "未找到"
        except subprocess.TimeoutExpired:
            valid, message = False, "验证超时"
        except OSError:
            valid, message = False, "不可执行"
        rows.append({"source": source, "path": str(path), "valid": valid, "message": message})
    return {"paths": rows, "selected": str(_chosen_adb or "")}


def select_adb_path(choice: str) -> None:
    global _chosen_adb
    if not choice:
        _chosen_adb = None
        return
    valid = {row["path"] for row in adb_path_options()["paths"] if row["valid"]}
    if choice not in valid:
        raise ValueError("所选 ADB 已不可用，请刷新候选路径。")
    _chosen_adb = Path(choice)


def require_usb_device(serial: str) -> None:
    selected = next((device for device in list_usb_devices(strict=True) if device.serial == serial), None)
    if selected is None:
        raise OSError("所选 USB 设备已断开，请重新选择。")
    if not selected.ready:
        raise OSError(selected.status_zh)


def _adb_executable() -> str:
    chosen = _chosen_adb
    if chosen is not None:
        try:
            stat = chosen.stat()
            if _probe_adb(str(chosen), stat.st_mtime_ns, stat.st_size):
                return str(chosen)
        except (OSError, subprocess.TimeoutExpired):
            pass
        raise OSError("所选 ADB 已不可用，请切换为自动选择。")
    located = find_adb_path()
    if not located:
        raise FileNotFoundError("未找到 ADB，请检查 Platform-Tools 或 ADB_PATH。")
    candidates = dict.fromkeys([Path(located), *(path for _, path in adb_candidates())])
    for executable in candidates:
        try:
            stat = executable.stat()
            if _probe_adb(str(executable), stat.st_mtime_ns, stat.st_size):
                return str(executable)
        except (OSError, subprocess.TimeoutExpired):
            continue
    raise OSError("ADB 路径已找到，版本验证失败，请检查 Platform-Tools。")


def _run_adb(args: list[str], serial: str | None = None, timeout: float = 30.0) -> tuple[int, str, str]:
    cmd = [_adb_executable()]
    if serial:
        cmd.extend(["-s", serial])
    cmd.extend(args)
    proc = subprocess.run(
        cmd,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        timeout=timeout,
        creationflags=_CREATE_NO_WINDOW,
    )
    return proc.returncode, proc.stdout, proc.stderr


def list_usb_devices(*, strict: bool = False) -> list[AdbDevice]:
    """List Android devices connected over USB Debugging (no WiFi / network traffic)."""
    try:
        rc, out, err = _run_adb(["devices", "-l"], timeout=10.0)
        if rc != 0:
            raise OSError(f"ADB 无法列出设备（退出码 {rc}）。请检查 USB 驱动和 ADB 服务。")
        _, header, rows = out.partition("List of devices attached")
        if not header:
            raise OSError("ADB 返回了无法识别的设备列表。")
    except (OSError, subprocess.TimeoutExpired):
        if strict:
            raise
        return []
    devices: list[AdbDevice] = []
    for raw in rows.splitlines():
        parts = raw.split()
        if len(parts) < 2:
            continue
        serial, state = parts[0], parts[1]
        if serial.startswith(("emulator-", "*")) or ":" in serial or "._adb-tls-" in serial:
            continue
        if parts[1:3] == ["no", "permissions"]:
            state = "no permissions"
        kv: dict[str, str] = {}
        for tok in parts[2:]:
            if ":" in tok:
                k, v = tok.split(":", 1)
                kv[k] = v
        model = kv.get("model", "").replace("_", " ") or serial
        dev_name = kv.get("device", "")
        tid = kv.get("transport_id", "")
        devices.append(AdbDevice(serial=serial, state=state, model=model, device_name=dev_name, transport_id=tid))
    return devices


def _normalize_phone_dir(remote_dir: str | None) -> str:
    raw = (remote_dir or "").strip().replace("\\", "/")
    if not raw or raw == "/":
        return "/sdcard"
    norm = posixpath.normpath(raw)
    if norm == "/storage/emulated/0":
        return "/sdcard"
    if norm.startswith("/storage/emulated/0/"):
        norm = "/sdcard/" + norm[len("/storage/emulated/0/"):]
    if not any(norm == p or norm.startswith(p + "/") for p in _ALLOWED_PREFIXES):
        return "/sdcard"
    return norm


def _classify_kind(name: str) -> str:
    ext = Path(name).suffix.lower()
    if ext in VIDEO_EXTS:
        return "video"
    if ext == ".gif":
        return "gif"
    return "image"


def browse_phone_dir(serial: str, remote_dir: str = "/sdcard", show_hidden: bool = False) -> dict[str, Any]:
    """Browse any folder under /sdcard over USB ADB, returning direct subfolders and media files."""
    norm = _normalize_phone_dir(remote_dir)
    q_dir = shlex.quote(norm.rstrip("/") + "/")
    shell_cmd = (
        f"if [ ! -d {q_dir} ]; then exit 2; fi; "
        f"find {q_dir} -mindepth 1 -maxdepth 1 -exec stat -c '%F\t%s\t%Y\t%n' {{}} + 2>/dev/null"
    )
    rc, out, err = _run_adb(["shell", shell_cmd], serial=serial, timeout=20.0)
    if rc == 2 and not out.strip():
        raise RuntimeError(f"手机目录不存在或无法访问: {norm}")
    if rc != 0 and not out.strip() and err.strip():
        raise RuntimeError(f"读取手机目录失败: {err.strip()}")

    dirs: list[dict[str, Any]] = []
    files: list[dict[str, Any]] = []
    for line in out.splitlines():
        if "\t" not in line:
            continue
        parts = line.split("\t", 3)
        if len(parts) != 4:
            continue
        ftype, sz_s, mt_s, rpath_raw = parts
        try:
            sz = int(sz_s)
            mt = int(mt_s)
        except ValueError:
            continue
        rpath = posixpath.normpath(rpath_raw.strip())
        name = posixpath.basename(rpath)
        if not name:
            continue
        if not show_hidden and name.startswith("."):
            continue
        if "directory" in ftype:
            dirs.append(
                {
                    "name": name,
                    "remote_path": rpath,
                    "mtime": mt,
                }
            )
        else:
            ext = Path(name).suffix.lower()
            if ext not in MEDIA_EXTS or sz <= 0:
                continue
            files.append(
                {
                    "name": name,
                    "remote_path": rpath,
                    "size_bytes": sz,
                    "mtime": mt,
                    "kind": _classify_kind(name),
                }
            )

    dirs.sort(key=lambda d: (d["name"].lower()))
    files.sort(key=lambda f: f["mtime"], reverse=True)

    parent_dir: str | None = None
    if norm != "/sdcard":
        parent = posixpath.dirname(norm)
        parent_dir = parent if parent.startswith("/sdcard") else "/sdcard"

    breadcrumbs: list[dict[str, str]] = [{"label": "手机存储 (/sdcard)", "path": "/sdcard"}]
    if norm != "/sdcard":
        rel_parts = [p for p in norm[len("/sdcard"):].split("/") if p]
        acc = "/sdcard"
        for seg in rel_parts:
            acc = f"{acc}/{seg}"
            breadcrumbs.append({"label": seg, "path": acc})

    return {
        "current_dir": norm,
        "parent_dir": parent_dir,
        "breadcrumbs": breadcrumbs,
        "dirs": dirs,
        "files": files,
    }


def collect_phone_dir_media(
    serial: str,
    remote_dir: str,
    recursive: bool = True,
    limit: int = 20000,
) -> list[PhoneMediaEntry]:
    """Collect supported images/GIFs/videos inside a specified phone directory."""
    norm = _normalize_phone_dir(remote_dir)
    q_dir = shlex.quote(norm.rstrip("/") + "/")
    depth_flag = "-maxdepth 6" if recursive else "-maxdepth 1"
    skip_android = '! -path "*/Android/*"' if not norm.startswith("/sdcard/Android") else ""
    shell_cmd = (
        f"if [ ! -d {q_dir} ]; then exit 2; fi; "
        f'find {q_dir} {depth_flag} -type f ! -path "*/.*" {skip_android} -exec stat -c \'%s\t%Y\t%n\' {{}} + 2>/dev/null'
    )
    rc, out, err = _run_adb(["shell", shell_cmd], serial=serial, timeout=30.0)
    if rc == 2 and not out.strip():
        raise PhoneDirectoryMissing(f"手机目录不存在: {norm}")
    if rc != 0 and not out.strip() and err.strip():
        raise RuntimeError(f"扫描手机文件夹失败: {err.strip()}")

    entries: list[PhoneMediaEntry] = []
    for line in out.splitlines():
        if "\t" not in line:
            continue
        parts = line.split("\t", 2)
        if len(parts) != 3:
            continue
        try:
            sz = int(parts[0])
            mt = int(parts[1])
        except ValueError:
            continue
        rpath = posixpath.normpath(parts[2].strip())
        name = posixpath.basename(rpath)
        ext = Path(name).suffix.lower()
        if ext not in MEDIA_EXTS or sz <= 0:
            continue
        parent = posixpath.dirname(rpath).replace("/sdcard/", "")
        entries.append(
            PhoneMediaEntry(
                remote_path=rpath,
                name=name,
                folder=parent,
                size_bytes=sz,
                mtime=mt,
                kind=_classify_kind(name),
            )
        )
    entries.sort(key=lambda e: e.mtime, reverse=True)
    return entries[:limit]


def list_phone_media(serial: str, folder: str = "ALL", limit: int = 500) -> list[PhoneMediaEntry]:
    """Enumerate photos, GIFs, and videos on the phone over USB ADB."""
    roots = PHONE_ROOTS.get(folder, PHONE_ROOTS["ALL"])
    roots_arg = " ".join(shlex.quote(r.rstrip("/") + "/") for r in roots)
    shell_cmd = (
        f"for d in {roots_arg}; do "
        '[ -d "$d" ] && find "$d" -maxdepth 4 -type f ! -path "*/.*" ! -path "*/Android/*" -exec stat -c \'%s\t%Y\t%n\' {} + 2>/dev/null; '
        "done"
    )
    rc, out, err = _run_adb(["shell", shell_cmd], serial=serial, timeout=25.0)
    if rc != 0 and not out.strip():
        raise RuntimeError(f"读取手机目录失败: {err.strip() or rc}")

    entries: list[PhoneMediaEntry] = []
    for line in out.splitlines():
        if "\t" not in line:
            continue
        parts = line.strip().split("\t", 2)
        if len(parts) != 3:
            continue
        try:
            sz = int(parts[0])
            mt = int(parts[1])
        except ValueError:
            continue
        rpath = posixpath.normpath(parts[2].strip())
        name = posixpath.basename(rpath)
        ext = Path(name).suffix.lower()
        if ext not in MEDIA_EXTS or sz <= 0:
            continue
        parent = posixpath.dirname(rpath).replace("/sdcard/", "")
        entries.append(
            PhoneMediaEntry(
                remote_path=rpath,
                name=name,
                folder=parent,
                size_bytes=sz,
                mtime=mt,
                kind=_classify_kind(name),
            )
        )
    entries.sort(key=lambda e: e.mtime, reverse=True)
    return entries[:limit]


def list_phone_ptvaults(serial: str) -> list[PhoneMediaEntry]:
    """Scan `/sdcard/Download` and `/sdcard/Documents` for exported `.ptvault` backups."""
    shell_cmd = (
        'for d in "/sdcard/Download/" "/sdcard/Documents/"; do '
        '[ -d "$d" ] && find "$d" -maxdepth 3 -type f -name "*.ptvault" -exec stat -c \'%s\t%Y\t%n\' {} + 2>/dev/null; '
        "done"
    )
    rc, out, _ = _run_adb(["shell", shell_cmd], serial=serial, timeout=20.0)
    if rc != 0 and not out.strip():
        return []
    entries: list[PhoneMediaEntry] = []
    for line in out.splitlines():
        if "\t" not in line:
            continue
        parts = line.strip().split("\t", 2)
        if len(parts) != 3:
            continue
        try:
            sz = int(parts[0])
            mt = int(parts[1])
        except ValueError:
            continue
        rpath = posixpath.normpath(parts[2].strip())
        if sz <= 0:
            continue
        entries.append(
            PhoneMediaEntry(
                remote_path=rpath,
                name=posixpath.basename(rpath),
                folder=posixpath.dirname(rpath).replace("/sdcard/", ""),
                size_bytes=sz,
                mtime=mt,
                kind="ptvault",
            )
        )
    entries.sort(key=lambda e: e.mtime, reverse=True)
    return entries


@dataclass(frozen=True)
class RemoteFileVersion:
    size_bytes: int
    modified_at: str
    changed_at: str
    inode: int


def local_pull_path_for(
    dest_dir: Path, serial: str, remote_path: str, version: RemoteFileVersion | None
) -> Path:
    extension = posixpath.splitext(remote_path)[1].lower()
    if not re.fullmatch(r"\.[a-z0-9]{1,12}", extension):
        extension = ".bin"
    if version is None:
        # A file whose identity could not be verified must never be reused later.
        return dest_dir / f"uncached_{uuid.uuid4().hex}{extension}"
    identity = (serial, posixpath.normpath(remote_path), version.size_bytes,
                version.modified_at, version.changed_at, version.inode)
    digest = hashlib.sha256(json.dumps(identity).encode("utf-8")).hexdigest()[:32]
    return dest_dir / f"verified_{digest}{extension}"


def find_cached_phone_file(
    dest_dir: Path, serial: str, remote_path: str, version: RemoteFileVersion | None
) -> Path | None:
    if version is None:
        return None
    path = local_pull_path_for(dest_dir, serial, remote_path, version)
    try:
        if path.is_file() and not path.is_symlink() and path.stat().st_size == version.size_bytes:
            return path
    except FileNotFoundError:
        pass
    return None


def stat_remote_files(serial: str, remote_paths: list[str]) -> dict[str, RemoteFileVersion]:
    """Read the source version for a batch of files on this Android device."""
    versions: dict[str, RemoteFileVersion] = {}
    for i in range(0, len(remote_paths), 60):
        chunk = remote_paths[i : i + 60]
        args = " ".join(shlex.quote(p) for p in chunk)
        _, out, _ = _run_adb(
            ["shell", f"TZ=UTC stat -L -c '%s\t%y\t%z\t%i\t%n' -- {args} 2>/dev/null"],
            serial=serial, timeout=15.0,
        )
        for line in out.splitlines():
            parts = line.split("\t", 4)
            if len(parts) != 5:
                continue
            size, modified_at, changed_at, inode, remote_path = parts
            try:
                version = RemoteFileVersion(int(size), modified_at, changed_at, int(inode))
            except ValueError:
                continue
            if version.size_bytes > 0 and version.inode > 0 and modified_at and changed_at:
                versions[posixpath.normpath(remote_path)] = version
    return versions


def pull_files_from_phone(
    serial: str,
    remote_paths: list[str],
    dest_dir: Path,
    on_progress: Callable[[int, int, str], None] | None = None,
    *,
    remote_versions: dict[str, RemoteFileVersion] | None = None,
    cancel_event: threading.Event | None = None,
    max_workers: int = 3,
    on_file_done: Callable[[Path, str, int, int, int, int, bool], None] | None = None,
) -> list[Path]:
    """Pull selected files over USB cable with cache reuse, atomic .part writes, concurrency, and cancel support."""
    dest_dir.mkdir(parents=True, exist_ok=True)
    adb = find_adb_path()
    if not adb:
        raise FileNotFoundError("未找到 adb.exe，请检查 PicTagAndroid/tools/android-sdk/platform-tools")

    dedup_paths = list(dict.fromkeys(posixpath.normpath(p) for p in remote_paths if p))
    total = len(dedup_paths)
    if total == 0:
        return []

    versions = stat_remote_files(serial, dedup_paths) if remote_versions is None else remote_versions
    total_bytes = sum(versions[path].size_bytes for path in dedup_paths if path in versions)

    state_lock = threading.Lock()
    active_procs: set[subprocess.Popen[str]] = set()
    pulled_by_index: dict[int, Path] = {}
    done_count = 0
    bytes_done = 0
    abort_event = threading.Event()

    def stopping() -> bool:
        return abort_event.is_set() or (cancel_event is not None and cancel_event.is_set())

    def abort_active_procs() -> None:
        with state_lock:
            procs = list(active_procs)
        for pr in procs:
            try:
                pr.terminate()
            except Exception:
                pass

    def pull_one(idx: int, rpath: str) -> tuple[int, Path, bool]:
        nonlocal done_count, bytes_done
        if stopping():
            raise InterruptedError("用户已取消 USB 拉取")

        version = versions.get(rpath)
        local_path = find_cached_phone_file(dest_dir, serial, rpath, version)
        if local_path is not None:
            verified_version = stat_remote_files(serial, [rpath]).get(rpath)
            if verified_version != version:
                version = verified_version
                local_path = find_cached_phone_file(dest_dir, serial, rpath, version)
        reused = local_path is not None
        if local_path is None:
            local_path = local_pull_path_for(dest_dir, serial, rpath, version)
            bname = posixpath.basename(rpath)
            part_path = local_path.with_name(f"{local_path.name}.{uuid.uuid4().hex}.part")
            proc: subprocess.Popen[str] | None = None
            try:
                proc = subprocess.Popen(
                    [adb, "-s", serial, "pull", rpath, str(part_path)],
                    stdout=subprocess.PIPE,
                    stderr=subprocess.PIPE,
                    text=True,
                    encoding="utf-8",
                    errors="replace",
                    creationflags=_CREATE_NO_WINDOW,
                )
                with state_lock:
                    active_procs.add(proc)

                while True:
                    if stopping():
                        raise InterruptedError("用户已取消 USB 拉取")
                    try:
                        _, err = proc.communicate(timeout=0.25)
                        break
                    except subprocess.TimeoutExpired:
                        continue

                if proc.returncode != 0 or not part_path.is_file():
                    raise RuntimeError(f"USB 拉取失败 ({bname}): {(err or '').strip() or proc.returncode}")
                transferred_size = part_path.stat().st_size
                if transferred_size <= 0 or (version is not None and transferred_size != version.size_bytes):
                    raise RuntimeError(f"USB 拉取大小校验失败：{bname}")
                if version is not None and stat_remote_files(serial, [rpath]).get(rpath) != version:
                    raise RuntimeError(f"手机源文件在传输时发生变化，请重新拉取：{bname}")
                if stopping():
                    raise InterruptedError("用户已取消 USB 拉取")
                part_path.replace(local_path)
            finally:
                if proc is not None:
                    if proc.poll() is None:
                        proc.kill()
                        proc.communicate()
                    with state_lock:
                        active_procs.discard(proc)
                part_path.unlink(missing_ok=True)

        actual_sz = local_path.stat().st_size
        with state_lock:
            done_count += 1
            bytes_done += actual_sz
            cur_done = done_count
            cur_bytes = bytes_done
            pulled_by_index[idx] = local_path

            if on_progress is not None:
                on_progress(cur_done, total, f"{'复用缓存' if reused else 'USB 拉取'} {cur_done}/{total}: {posixpath.basename(rpath)}")
            if on_file_done is not None:
                on_file_done(local_path, rpath, cur_done, total, cur_bytes, total_bytes, reused)
        return idx, local_path, reused

    workers = max(1, min(max_workers, total))
    if workers == 1:
        for i, rp in enumerate(dedup_paths):
            pull_one(i, rp)
    else:
        with ThreadPoolExecutor(max_workers=workers) as pool:
            pending = {}
            next_idx = 0
            # Seed up to workers * 2 futures so cancellation stops submission almost instantly
            while next_idx < total and len(pending) < workers * 2:
                if stopping():
                    break
                fut = pool.submit(pull_one, next_idx, dedup_paths[next_idx])
                pending[fut] = next_idx
                next_idx += 1

            try:
                while pending:
                    if stopping():
                        raise InterruptedError("用户已取消 USB 拉取")
                    finished, _ = wait(list(pending.keys()), timeout=0.25, return_when=FIRST_COMPLETED)
                    for fut in finished:
                        pending.pop(fut, None)
                        fut.result()
                        if next_idx < total and not stopping():
                            nf = pool.submit(pull_one, next_idx, dedup_paths[next_idx])
                            pending[nf] = next_idx
                            next_idx += 1
                if stopping():
                    raise InterruptedError("用户已取消 USB 拉取")
            except BaseException:
                abort_event.set()
                abort_active_procs()
                for fut in pending:
                    fut.cancel()
                raise

    return [pulled_by_index[i] for i in range(total) if i in pulled_by_index]


def push_ptvault_to_phone(
    serial: str,
    local_ptvault: Path,
    remote_dir: str = "/sdcard/Download/PicTagUSB",
    launch_app: bool = True,
) -> str:
    """Push `.ptvault` over USB Debugging, notify MediaScanner, and optionally bring PicTag to front."""
    if not local_ptvault.is_file():
        raise FileNotFoundError(f"归档文件不存在: {local_ptvault}")
    _run_adb(["shell", f'mkdir -p "{remote_dir}"'], serial=serial, timeout=10.0)
    remote_path = f"{remote_dir.rstrip('/')}/{local_ptvault.name}"
    rc, _, err = _run_adb(["push", str(local_ptvault), remote_path], serial=serial, timeout=600.0)
    if rc != 0:
        raise RuntimeError(f"USB 推送归档失败: {err.strip()}")

    # Verify byte count landed cleanly
    rc2, out2, _ = _run_adb(["shell", f'stat -c "%s" "{remote_path}"'], serial=serial, timeout=10.0)
    local_size = local_ptvault.stat().st_size
    if rc2 == 0 and out2.strip().isdigit():
        remote_size = int(out2.strip())
        if remote_size != local_size:
            raise RuntimeError(f"USB 传输校验不一致: 本地 {local_size} 字节 vs 手机 {remote_size} 字节")

    # Trigger Android MediaStore index refresh & bring PicTag forward (still zero network permissions!)
    _run_adb(
        [
            "shell",
            f'am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d "file://{remote_path}"',
        ],
        serial=serial,
        timeout=10.0,
    )
    if launch_app:
        _run_adb(
            ["shell", "monkey -p com.pictag.app -c android.intent.category.LAUNCHER 1"],
            serial=serial,
            timeout=10.0,
        )
    return remote_path


def open_bluetooth_sender(local_ptvault: Path) -> dict[str, str]:
    """Highlight `.ptvault` in Explorer and launch Windows Bluetooth File Transfer wizard."""
    if not local_ptvault.is_file():
        raise FileNotFoundError(f"归档文件不存在: {local_ptvault}")
    subprocess.Popen(["explorer.exe", f"/select,{local_ptvault}"])
    fsquirt = Path(os.environ.get("SystemRoot", r"C:\Windows")) / "System32" / "fsquirt.exe"
    if fsquirt.is_file():
        subprocess.Popen([str(fsquirt)])
        return {"status": "opened_fsquirt", "path": str(local_ptvault)}
    return {"status": "opened_explorer_only", "path": str(local_ptvault)}
