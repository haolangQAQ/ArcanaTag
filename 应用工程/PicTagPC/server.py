"""Local-only FastAPI backend orchestrating PC/USB phone media, GPU tagging, and .ptvault sync."""

from __future__ import annotations

import base64
import gc
import json
import os
import posixpath
import re
import subprocess
import sys
import threading
import time
import uuid
from dataclasses import asdict, dataclass, field, replace
from functools import wraps
from pathlib import Path
from typing import Any

from fastapi import FastAPI, HTTPException, Query
from fastapi.responses import FileResponse, HTMLResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel, Field

from .config import (
    DATA_DIR,
    EXPORTS_DIR,
    PULLED_PHONE_DIR,
    STATIC_DIR,
    THUMBS_DIR,
    UNPACKED_VAULT_DIR,
    audit_environment,
    ensure_data_dirs,
    query_gpu_memory_mb,
)
from .media_utils import MEDIA_EXTS, classify_media_path, decode_media, make_thumbnail_jpeg, sha256_file
from .model_engine import EngineConfig, PicTagEngine, TaggedItemResult
from .ptvault_codec import VaultCodecError, VaultItemRecord, pack_ptvault, unpack_ptvault
from .queue_store import QueueStore
from .usb_sync import (
    RemoteFileVersion,
    browse_phone_dir,
    collect_phone_dir_media,
    find_cached_phone_file,
    list_phone_media,
    list_phone_ptvaults,
    list_usb_devices,
    open_bluetooth_sender,
    pull_files_from_phone,
    push_ptvault_to_phone,
    stat_remote_files,
)

ensure_data_dirs()
_PICKER_SCRIPT = Path(__file__).resolve().parent / "file_picker_helper.py"
TAG_CHUNK_SIZE = 500
_NATURAL_TOKEN_RE = re.compile(r"(\d+)")
_SKIP_FOLDER_NAMES = {"", "sdcard", "0", "emulated", "storage"}
_cache_users = 0


def _natural_sort_key(text: str) -> tuple[tuple[int, int | str], ...]:
    parts: list[tuple[int, int | str]] = []
    for tok in _NATURAL_TOKEN_RE.split(text):
        if not tok:
            continue
        if tok.isdigit():
            parts.append((0, int(tok)))
        else:
            parts.append((1, tok.lower()))
    return tuple(parts)


def _infer_phone_album_name(remote_path: str) -> str:
    parent_dir = posixpath.dirname(remote_path.strip()).rstrip("/")
    folder = posixpath.basename(parent_dir).strip() if parent_dir else ""
    if folder.lower() in _SKIP_FOLDER_NAMES:
        return ""
    return folder


def _infer_pc_album_name(path: Path) -> str:
    parent = path.parent
    name = parent.name.strip()
    if not name or name == parent.anchor or name.lower() in _SKIP_FOLDER_NAMES:
        return ""
    return name


@dataclass
class QueueItem:
    item_id: str
    file_path: Path
    display_name: str
    source_kind: str  # pc_file | phone_usb | ptvault
    media_type: str
    mime_type: str
    size_bytes: int
    album_name: str = ""
    status: str = "pending"  # pending | done | error
    width: int = 0
    height: int = 0
    duration_ms: int | None = None
    is_animated_gif: bool = False
    is_r18: bool = False
    favorite: bool = False
    tags: list[str] = field(default_factory=list)
    manual_tags: list[str] = field(default_factory=list)
    suppressed_tags: list[str] = field(default_factory=list)
    manual_r18: bool | None = None
    tag_confidences: dict[str, float] = field(default_factory=dict)
    aesthetic_score: float = 0.0
    face_center_x: float | None = None
    face_center_y: float | None = None
    face_box_norm: str | None = None
    face_count: int = 0
    person_count: int = 0
    text_ratio: float = 0.0
    ocr_text: str = ""
    content_hash: str = ""
    perceptual_hash: str = ""
    block_hash: bytes = b""
    siglip_vec: bytes = b""
    dinov2_vec: bytes = b""
    models_used: list[str] = field(default_factory=list)
    low_confidence: bool = False
    taken_at: int = 0
    imported_at: int = 0
    entry_key: str = ""
    thumb_path: Path | None = None
    error: str = ""
    pixel_hash: str = ""
    trashed_at: float | None = None
    album_ids: list[str] = field(default_factory=list)
    tagged_at: float = 0.0
    nsfw_score: float = 0.0
    engine_id: str = ""

    def to_storage(self) -> dict[str, Any]:
        data = asdict(self)
        data["file_path"] = str(self.file_path)
        data["thumb_path"] = str(self.thumb_path) if self.thumb_path is not None else None
        for key in ("block_hash", "siglip_vec", "dinov2_vec"):
            data[key] = base64.b64encode(data[key]).decode("ascii")
        return data

    @classmethod
    def from_storage(cls, data: dict[str, Any]) -> QueueItem:
        from dataclasses import fields

        data["file_path"] = Path(data["file_path"])
        if data.get("thumb_path"):
            data["thumb_path"] = Path(data["thumb_path"])
        for key in ("block_hash", "siglip_vec", "dinov2_vec"):
            data[key] = base64.b64decode(data.get(key, ""))
        data.setdefault("manual_tags", data.get("tags", []))
        valid = {f.name for f in fields(cls)}
        filtered = {k: v for k, v in data.items() if k in valid}
        return cls(**filtered)

    def to_api(self) -> dict[str, Any]:
        return {
            "item_id": self.item_id,
            "display_name": self.display_name,
            "album_name": self.album_name,
            "file_path": str(self.file_path),
            "source_kind": self.source_kind,
            "media_type": self.media_type,
            "mime_type": self.mime_type,
            "size_bytes": self.size_bytes,
            "status": self.status,
            "width": self.width,
            "height": self.height,
            "duration_ms": self.duration_ms,
            "is_animated_gif": self.is_animated_gif,
            "is_r18": self.is_r18,
            "favorite": self.favorite,
            "tags": self.tags,
            "manual_tags": self.manual_tags,
            "tag_confidences": self.tag_confidences,
            "aesthetic_score": self.aesthetic_score,
            "face_count": self.face_count,
            "person_count": self.person_count,
            "text_ratio": round(self.text_ratio, 4),
            "ocr_text": self.ocr_text,
            "has_siglip": bool(self.siglip_vec),
            "has_dinov2": bool(self.dinov2_vec),
            "models_used": self.models_used,
            "low_confidence": self.low_confidence,
            "thumb_url": f"/api/thumb/{self.item_id}?v={int(self.thumb_path.stat().st_mtime) if self.thumb_path and self.thumb_path.is_file() else 0}",
            "error": self.error,
            "pixel_hash": self.pixel_hash,
            "trashed_at": self.trashed_at,
            "album_ids": self.album_ids,
            "tagged_at": self.tagged_at,
            "nsfw_score": self.nsfw_score,
            "engine_id": self.engine_id,
            "perceptual_hash": self.perceptual_hash,
            "content_hash": self.content_hash,
        }


class AppState:
    def __init__(self, db_path: Path = DATA_DIR / "queue.sqlite3") -> None:
        self.lock = threading.RLock()
        self.store = QueueStore(db_path)
        self.queue: dict[str, QueueItem] = {}
        self.vault_meta: dict[str, Any] = {
            "favoriteTags": [],
            "tagThresholds": {},
            "albums": [],
            "smartAlbums": [],
        }
        self.engine = PicTagEngine()
        self.running = False
        self.cancel_event = threading.Event()
        self.stage = "空闲"
        self.done = 0
        self.total = 0
        self.current_name = ""
        self.vram_used_mb = 0
        self.vram_peak_mb = 0
        self.logs: list[str] = []
        self.last_error = ""
        self.last_export_path = ""
        self.worker_thread: threading.Thread | None = None
        self.job_status = "idle"
        self.job_options: dict[str, Any] = {}
        self.job_outcomes: dict[str, str] = {}
        self.job_failed = 0
        self.job_succeeded = 0
        self.pull_running = False
        self.pull_cancel_event = threading.Event()
        self.pull_stage = "空闲"
        self.pull_done = 0
        self.pull_total = 0
        self.pull_bytes_done = 0
        self.pull_bytes_total = 0
        self.pull_current_name = ""
        self.pull_added = 0
        self.pull_reused = 0
        self.pull_error = ""
        self.pull_cancelled = False
        self.pull_thread: threading.Thread | None = None
        self._restore()

    def _restore(self) -> None:
        entries, state, outcomes = self.store.load()
        self.queue = {data["item_id"]: QueueItem.from_storage(data) for data in entries}
        self.vault_meta.update(state.get("vault_meta", {}))
        job = state.get("job", {})
        self.job_status = job.get("status", "idle")
        self.job_options = job.get("options", {})
        self.last_error = job.get("error", "")
        self.job_outcomes = outcomes
        self.job_succeeded = sum(value == "success" for value in outcomes.values())
        self.job_failed = sum(value == "error" for value in outcomes.values())
        self.done = self.job_succeeded + self.job_failed
        self.total = len(outcomes)
        if self.job_status == "running":
            if self.done < self.total:
                self.job_status = "interrupted"
            else:
                self.job_status = "partial" if self.job_failed else "complete"
        self.stage = {
            "interrupted": "上次任务中断，可继续",
            "stopped": "已停止",
            "failed": "出错",
            "complete": "完成",
            "partial": "完成，部分失败",
        }.get(self.job_status, "空闲")

    def persist_locked(self) -> None:
        self.store.save(state={"vault_meta": self.vault_meta})

    def save_job_locked(self, status: str, *, options: dict[str, Any] | None = None,
                        error: str = "", targets: list[str] | None = None) -> None:
        job_options = self.job_options if options is None else options
        job = {"status": status, "options": job_options, "error": error}
        self.store.save(state={"job": job}, new_targets=targets)
        self.job_status = status
        self.job_options = job_options
        self.last_error = error
        if targets is not None:
            self.job_outcomes = dict.fromkeys(targets, "pending")
            self.job_failed = 0
            self.job_succeeded = 0
            self.total = len(targets)
        self.done = self.job_failed + self.job_succeeded

    def save_item_locked(self, item: QueueItem, outcome: str | None = None) -> None:
        target_outcome = (item.item_id, outcome) if outcome is not None else None
        self.store.save(entries=(item.to_storage(),), outcome=target_outcome)
        self.queue[item.item_id] = item
        if outcome is not None:
            self.job_outcomes[item.item_id] = outcome
            self.job_succeeded += int(outcome == "success")
            self.job_failed += int(outcome == "error")

    def append_log(self, msg: str) -> None:
        ts = time.strftime("%H:%M:%S")
        line = f"[{ts}] {msg}"
        with self.lock:
            self.logs.append(line)
            if len(self.logs) > 200:
                self.logs = self.logs[-200:]


STATE = AppState()
app = FastAPI(title="PicTag PC Desktop Tagger")
app.mount("/static", StaticFiles(directory=str(STATIC_DIR)), name="static")


def _invoke_picker(mode: str, initial_name: str = "PicTag_PC打标同步.ptvault") -> list[str]:
    proc = subprocess.run(
        [sys.executable, str(_PICKER_SCRIPT), "--mode", mode, "--initial-name", initial_name],
        capture_output=True,
        timeout=300,
    )
    if proc.returncode != 0:
        raise HTTPException(status_code=500, detail=f"打开文件选择器失败: {proc.stderr.decode('utf-8', 'replace')}")
    payload = json.loads(proc.stdout.decode("utf-8"))
    if payload.get("cancelled"):
        return []
    return [str(p) for p in payload.get("paths", [])]


def _enqueue_path(path: Path, source_kind: str, extra_meta: dict[str, Any] | None = None) -> QueueItem | None:
    if not path.is_file():
        return None
    try:
        mtype, mime, is_gif = classify_media_path(path)
    except ValueError:
        return None
    with STATE.lock:
        meta = extra_meta or {}
        for existing in STATE.queue.values():
            if existing.file_path == path:
                if meta.get("displayName") and existing.display_name == path.name:
                    existing = replace(existing, display_name=str(meta["displayName"]))
                if meta.get("albumName") and not existing.album_name:
                    existing = replace(existing, album_name=str(meta["albumName"]).strip())
                if existing is not STATE.queue[existing.item_id]:
                    STATE.save_item_locked(existing)
                return existing
        item_id = uuid.uuid4().hex[:12]
        tags = list(meta.get("tags") or [])
        item = QueueItem(
            item_id=item_id,
            file_path=path,
            display_name=str(meta.get("displayName") or path.name),
            source_kind=source_kind,
            media_type=mtype,
            mime_type=mime,
            size_bytes=path.stat().st_size,
            album_name=str(meta.get("albumName") or "").strip(),
            status="done" if (source_kind == "ptvault" and tags and meta.get("tagStatus") == "done") else "pending",
            width=int(meta.get("width") or 0),
            height=int(meta.get("height") or 0),
            duration_ms=meta.get("durationMs"),
            is_animated_gif=is_gif,
            is_r18=bool(meta.get("isR18", False)),
            favorite=bool(meta.get("favorite", False)),
            tags=tags,
            manual_tags=list(meta["manualTags"]) if "manualTags" in meta else tags.copy(),
            suppressed_tags=list(meta.get("suppressedTags") or []),
            content_hash=str(meta.get("contentHash") or ""),
            perceptual_hash=str(meta.get("perceptualHash") or ""),
            taken_at=int(meta.get("takenAt") or int(path.stat().st_mtime * 1000)),
            imported_at=int(meta.get("importedAt") or int(time.time() * 1000)),
            entry_key=str(meta.get("entryKey") or f"pc_{item_id}"),
        )
        STATE.save_item_locked(item)
        return item


class TagStartRequest(BaseModel):
    use_cl: bool = True
    use_camie: bool = True
    use_jtp3: bool = True
    use_nudenet: bool = True
    use_waifu: bool = True
    use_face_person: bool = True
    use_text_ocr: bool = True
    use_siglip2: bool = True
    use_dinov2: bool = True
    use_vlm_fallback: bool = True
    long_image_crops: bool = True
    profile: str = "AUTO"
    sensitivity: str = "BALANCED"
    max_tags: int = Field(default=24, ge=1, le=34)
    include_character_tags: bool = False
    retag_all: bool = False
    failed_only: bool = False


class PatchItemRequest(BaseModel):
    tags: list[str] | None = None
    add_tag: str | None = None
    remove_tag: str | None = None
    is_r18: bool | None = None
    favorite: bool | None = None
    album_name: str | None = None


class FolderRequest(BaseModel):
    folder_path: str | None = None
    recursive: bool = True


class FilesRequest(BaseModel):
    paths: list[str] | None = None


class PtvaultImportRequest(BaseModel):
    archive_path: str | None = None
    password: str


class UsbPullRequest(BaseModel):
    serial: str
    remote_paths: list[str] = Field(default_factory=list)
    remote_dirs: list[str] = Field(default_factory=list)
    recursive: bool = True


class UsbPullVaultRequest(BaseModel):
    serial: str
    remote_path: str
    password: str


class SyncRequest(BaseModel):
    serial: str = ""
    password: str
    only_done: bool = True
    auto_folder_albums: bool = True
    launch_app: bool = True
    open_bluetooth: bool = False
    out_path: str | None = None
    pbkdf2_iterations: int = Field(default=210_000, ge=1_000, le=1_000_000)


@app.get("/")
def index() -> HTMLResponse:
    html_file = STATIC_DIR / "index.html"
    return HTMLResponse(html_file.read_text(encoding="utf-8"))


@app.get("/api/health")
def health() -> dict[str, str]:
    return {"status": "ok"}


@app.get("/api/status")
def api_status() -> dict[str, Any]:
    env = audit_environment()
    with STATE.lock:
        return {
            "env": env,
            "running": STATE.running,
            "queue_count": len(STATE.queue),
            "done_count": sum(1 for it in STATE.queue.values() if it.status == "done"),
            "last_export_path": STATE.last_export_path,
        }


@app.get("/api/queue")
def api_queue() -> dict[str, Any]:
    with STATE.lock:
        items = [it.to_api() for it in STATE.queue.values()]
        folder_names = {it.album_name for it in STATE.queue.values() if it.album_name}
        vault_names = {str(a.get("name") or "").strip() for a in (STATE.vault_meta.get("albums") or []) if a.get("name")}
        return {
            "items": items,
            "vault_albums_count": len(folder_names | vault_names),
            "folder_albums_count": len(folder_names),
        }


@app.delete("/api/queue/{item_id}")
def api_delete_item(item_id: str) -> dict[str, Any]:
    with STATE.lock:
        if STATE.running:
            raise HTTPException(status_code=409, detail="打标进行中，请先停止后再移除")
        if item_id not in STATE.queue:
            raise HTTPException(status_code=404, detail="条目不存在")
        STATE.store.save(removed=(item_id,))
        del STATE.queue[item_id]
        if (outcome := STATE.job_outcomes.pop(item_id, None)) is not None:
            STATE.job_succeeded -= int(outcome == "success")
            STATE.job_failed -= int(outcome == "error")
            STATE.done = STATE.job_succeeded + STATE.job_failed
            STATE.total = len(STATE.job_outcomes)
        return {"ok": True}


@app.post("/api/queue/clear")
def api_clear_queue() -> dict[str, Any]:
    with STATE.lock:
        if STATE.running:
            raise HTTPException(status_code=409, detail="打标进行中，请先停止后再清空")
        vault_meta = {"favoriteTags": [], "tagThresholds": {}, "albums": [], "smartAlbums": []}
        STATE.store.save(
            clear_queue=True, new_targets=[],
            state={"vault_meta": vault_meta, "job": {"status": "idle"}},
        )
        STATE.queue.clear()
        STATE.vault_meta = vault_meta
        STATE.job_status = "idle"
        STATE.job_options = {}
        STATE.job_outcomes.clear()
        STATE.job_succeeded = STATE.job_failed = STATE.done = STATE.total = 0
        STATE.stage = "空闲"
        STATE.current_name = ""
        STATE.last_error = ""
        STATE.logs.clear()
        return {"ok": True}


@app.patch("/api/queue/{item_id}")
def api_patch_item(item_id: str, req: PatchItemRequest) -> dict[str, Any]:
    with STATE.lock:
        item = STATE.queue.get(item_id)
        if item is None:
            raise HTTPException(status_code=404, detail="条目不存在")
        if req.tags is not None or req.add_tag or req.remove_tag:
            new_tags = list(item.tags) if req.tags is None else [t.strip() for t in req.tags if t.strip()]
            removed_tag = (req.remove_tag or "").strip()
            added_tag = (req.add_tag or "").strip()
            if removed_tag:
                new_tags = [tag for tag in new_tags if tag != removed_tag]
            if added_tag:
                new_tags.append(added_tag)
            new_tags = list(dict.fromkeys(new_tags))
            added = [tag for tag in new_tags if tag not in item.tags or tag == added_tag]
            removed = [tag for tag in item.tags if tag not in new_tags]
            if removed_tag and removed_tag not in new_tags:
                removed.append(removed_tag)
            suppressed = list(dict.fromkeys([*item.suppressed_tags, *removed]))
            manual = list(dict.fromkeys([tag for tag in item.manual_tags if tag in new_tags] + added))
            item = replace(
                item,
                tags=new_tags,
                manual_tags=manual,
                suppressed_tags=[tag for tag in suppressed if tag not in new_tags],
                tag_confidences={tag: 1.0 if tag in manual else item.tag_confidences.get(tag, 1.0) for tag in new_tags},
            )
        if req.is_r18 is not None:
            item = replace(item, is_r18=req.is_r18, manual_r18=req.is_r18)
        if req.favorite is not None:
            item = replace(item, favorite=req.favorite)
        if req.album_name is not None:
            item = replace(item, album_name=req.album_name.strip())
        STATE.save_item_locked(item)
        return {"item": item.to_api()}


def _using_media_cache(function):
    @wraps(function)
    def guarded(*args, **kwargs):
        global _cache_users
        with STATE.lock:
            _cache_users += 1
        try:
            return function(*args, **kwargs)
        finally:
            with STATE.lock:
                _cache_users -= 1
    return guarded


@app.get("/api/thumb/{item_id}")
@_using_media_cache
def api_thumb(item_id: str) -> FileResponse:
    with STATE.lock:
        item = STATE.queue.get(item_id)
        if item is None:
            raise HTTPException(status_code=404, detail="条目不存在")
        thumb_path = item.thumb_path
        src_path = item.file_path

    if thumb_path is None or not thumb_path.is_file():
        thumb_path = THUMBS_DIR / f"{item_id}.jpg"
        try:
            dec = decode_media(src_path)
            jpg = make_thumbnail_jpeg(dec.rep_image, max_side=360, quality=80)
            thumb_path.write_bytes(jpg)
            with STATE.lock:
                if item_id in STATE.queue:
                    STATE.queue[item_id].thumb_path = thumb_path
                    if STATE.queue[item_id].width <= 0:
                        STATE.queue[item_id].width = dec.width
                        STATE.queue[item_id].height = dec.height
                        STATE.queue[item_id].duration_ms = dec.duration_ms
        except Exception as exc:
            raise HTTPException(status_code=404, detail=f"生成缩略图失败: {exc}") from exc
    return FileResponse(thumb_path, media_type="image/jpeg")


@app.post("/api/pick/files")
@_using_media_cache
def api_pick_files(req: FilesRequest | None = None) -> dict[str, Any]:
    paths = req.paths if (req and req.paths is not None) else _invoke_picker("files")
    added = 0
    for raw in paths:
        p = Path(raw)
        if _enqueue_path(p, "pc_file", extra_meta={"albumName": _infer_pc_album_name(p)}) is not None:
            added += 1
    if added:
        STATE.append_log(f"从电脑添加 {added} 个媒体文件")
    return {"added": added, "queue_count": len(STATE.queue)}


@app.post("/api/pick/folder")
@_using_media_cache
def api_pick_folder(req: FolderRequest | None = None) -> dict[str, Any]:
    if req and req.folder_path:
        folders = [req.folder_path]
        recursive = req.recursive
    else:
        folders = _invoke_picker("folder")
        recursive = True
    if not folders:
        return {"added": 0, "queue_count": len(STATE.queue)}
    folder = Path(folders[0])
    if not folder.is_dir():
        raise HTTPException(status_code=400, detail="目录不存在")
    added = 0
    iterator = folder.rglob("*") if recursive else folder.glob("*")
    for p in sorted(iterator):
        if p.is_file() and p.suffix.lower() in MEDIA_EXTS:
            if _enqueue_path(p, "pc_file", extra_meta={"albumName": _infer_pc_album_name(p)}) is not None:
                added += 1
            if added >= 20000:
                break
    STATE.append_log(f"从文件夹 {folder.name} 导入 {added} 个媒体文件")
    return {"added": added, "queue_count": len(STATE.queue)}


@app.post("/api/pick/ptvault_path")
def api_pick_ptvault_path() -> dict[str, Any]:
    paths = _invoke_picker("ptvault")
    return {"path": paths[0] if paths else ""}


@app.post("/api/pick/ptvault")
def api_import_ptvault(req: PtvaultImportRequest) -> dict[str, Any]:
    path_str = req.archive_path
    if not path_str:
        picked = _invoke_picker("ptvault")
        path_str = picked[0] if picked else ""
    if not path_str:
        return {"added": 0, "cancelled": True}
    return _load_ptvault_into_queue(Path(path_str), req.password)


@_using_media_cache
def _load_ptvault_into_queue(archive_path: Path, password: str) -> dict[str, Any]:
    if not archive_path.is_file():
        raise HTTPException(status_code=404, detail="归档文件不存在")
    extract_dir = UNPACKED_VAULT_DIR / uuid.uuid4().hex[:10]
    try:
        unpacked = unpack_ptvault(archive_path, password, extract_dir)
    except VaultCodecError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    manifest = unpacked["manifest"]
    with STATE.lock:
        STATE.vault_meta["favoriteTags"] = sorted(
            set(STATE.vault_meta.get("favoriteTags") or []) | set(manifest.get("favoriteTags") or [])
        )
        STATE.vault_meta["tagThresholds"].update(manifest.get("tagThresholds") or {})
        existing_album_names = {a.get("name") for a in STATE.vault_meta["albums"]}
        for alb in manifest.get("albums") or []:
            if alb.get("name") not in existing_album_names:
                STATE.vault_meta["albums"].append(alb)
        existing_sa = {s.get("name") for s in STATE.vault_meta["smartAlbums"]}
        for sa in manifest.get("smartAlbums") or []:
            if sa.get("name") not in existing_sa:
                STATE.vault_meta["smartAlbums"].append(sa)

    entry_to_album: dict[str, str] = {}
    for alb in manifest.get("albums") or []:
        aname = str(alb.get("name") or "").strip()
        if not aname:
            continue
        for ek in alb.get("members") or []:
            ek_s = str(ek or "")
            if ek_s and ek_s not in entry_to_album:
                entry_to_album[ek_s] = aname

    added = 0
    for row in unpacked["items"]:
        meta = dict(row["meta"] or {})
        ek_s = str(meta.get("entryKey") or "")
        if ek_s and not meta.get("albumName") and ek_s in entry_to_album:
            meta["albumName"] = entry_to_album[ek_s]
        if _enqueue_path(row["local_path"], "ptvault", extra_meta=meta) is not None:
            added += 1
    STATE.append_log(f"从 .ptvault 解包 {added} 个媒体条目：{archive_path.name}")
    return {"added": added, "queue_count": len(STATE.queue)}


@app.get("/api/usb/devices")
def api_usb_devices() -> dict[str, Any]:
    devs = list_usb_devices()
    return {
        "devices": [
            {
                "serial": d.serial,
                "state": d.state,
                "ready": d.ready,
                "model": d.model,
                "device_name": d.device_name,
                "status_zh": d.status_zh,
            }
            for d in devs
        ]
    }


@app.get("/api/usb/media")
def api_usb_media(serial: str = Query(...), folder: str = Query("ALL"), limit: int = Query(400)) -> dict[str, Any]:
    try:
        entries = list_phone_media(serial=serial, folder=folder, limit=limit)
    except Exception as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    return {
        "entries": [
            {
                "remote_path": e.remote_path,
                "name": e.name,
                "folder": e.folder,
                "size_bytes": e.size_bytes,
                "mtime": e.mtime,
                "kind": e.kind,
            }
            for e in entries
        ]
    }


@app.get("/api/usb/browse")
def api_usb_browse(
    serial: str = Query(...),
    path: str = Query("/sdcard"),
    show_hidden: bool = Query(False),
) -> dict[str, Any]:
    try:
        return browse_phone_dir(serial=serial, remote_dir=path, show_hidden=show_hidden)
    except Exception as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc


@app.get("/api/usb/ptvaults")
def api_usb_ptvaults(serial: str = Query(...)) -> dict[str, Any]:
    entries = list_phone_ptvaults(serial=serial)
    return {
        "entries": [
            {
                "remote_path": e.remote_path,
                "name": e.name,
                "folder": e.folder,
                "size_bytes": e.size_bytes,
                "mtime": e.mtime,
            }
            for e in entries
        ]
    }


def _resolve_usb_targets(
    serial: str,
    remote_paths: list[str],
    remote_dirs: list[str],
    recursive: bool,
) -> tuple[list[str], dict[str, RemoteFileVersion]]:
    all_paths = [posixpath.normpath(path) for path in remote_paths if path]
    for rdir in remote_dirs:
        found = collect_phone_dir_media(serial=serial, remote_dir=rdir, recursive=recursive)
        all_paths.extend(entry.remote_path for entry in found)
    dedup = list(dict.fromkeys(all_paths))
    return dedup, stat_remote_files(serial, dedup)


@app.post("/api/usb/estimate")
def api_usb_estimate(req: UsbPullRequest) -> dict[str, Any]:
    try:
        dedup, versions = _resolve_usb_targets(
            req.serial, req.remote_paths, req.remote_dirs, req.recursive
        )
    except Exception as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc

    total_bytes = sum(version.size_bytes for version in versions.values())
    cached_count = 0
    cached_bytes = 0
    for rp, version in versions.items():
        if find_cached_phone_file(PULLED_PHONE_DIR, req.serial, rp, version) is not None:
            cached_count += 1
            cached_bytes += version.size_bytes
    return {
        "file_count": len(dedup),
        "total_bytes": total_bytes,
        "cached_count": cached_count,
        "cached_bytes": cached_bytes,
    }


def _usb_pull_worker(serial: str, remote_paths: list[str], remote_dirs: list[str], recursive: bool) -> None:
    try:
        dedup, versions = _resolve_usb_targets(serial, remote_paths, remote_dirs, recursive)
        if STATE.pull_cancel_event.is_set():
            raise InterruptedError("用户已取消 USB 拉取")

        total_bytes = sum(version.size_bytes for version in versions.values())
        with STATE.lock:
            STATE.pull_total = len(dedup)
            STATE.pull_bytes_total = total_bytes
            STATE.pull_stage = "正在经 USB 拉取..." if dedup else "未找到可拉取媒体"

        if not dedup:
            return

        def on_file_done(
            local_path: Path,
            rpath: str,
            done_cnt: int,
            total_cnt: int,
            b_done: int,
            b_total: int,
            reused: bool,
        ) -> None:
            clean_name = posixpath.basename(rpath.strip()) or local_path.name
            album_name = _infer_phone_album_name(rpath)
            with STATE.lock:
                before = len(STATE.queue)
                item = _enqueue_path(
                    local_path,
                    "phone_usb",
                    extra_meta={"displayName": clean_name, "albumName": album_name},
                )
                was_added = item is not None and len(STATE.queue) > before
                STATE.pull_done = done_cnt
                STATE.pull_total = total_cnt
                STATE.pull_bytes_done = b_done
                STATE.pull_bytes_total = b_total
                STATE.pull_current_name = clean_name
                if reused:
                    STATE.pull_reused += 1
                if was_added:
                    STATE.pull_added += 1

        pulled = pull_files_from_phone(
            serial=serial,
            remote_paths=dedup,
            dest_dir=PULLED_PHONE_DIR,
            remote_versions=versions,
            cancel_event=STATE.pull_cancel_event,
            max_workers=3,
            on_file_done=on_file_done,
        )
        with STATE.lock:
            STATE.pull_stage = "拉取完成"
            reused = STATE.pull_reused
            added = STATE.pull_added
        STATE.append_log(f"USB 零流量拉取完成：共 {len(pulled)} 项（复用缓存 {reused} 项，新增入队 {added} 项）")
    except InterruptedError:
        with STATE.lock:
            STATE.pull_cancelled = True
            STATE.pull_stage = "已取消"
            added = STATE.pull_added
        STATE.append_log(f"用户已取消 USB 拉取（已保留入队 {added} 项）")
    except Exception as exc:
        with STATE.lock:
            STATE.pull_error = str(exc)
            STATE.pull_stage = "出错"
        STATE.append_log(f"USB 拉取失败: {exc}")
    finally:
        with STATE.lock:
            STATE.pull_running = False


@app.post("/api/usb/pull")
def api_usb_pull(req: UsbPullRequest) -> dict[str, Any]:
    with STATE.lock:
        if STATE.pull_running:
            raise HTTPException(status_code=409, detail="正在执行手机 USB 拉取，请先等待完成或点击取消")
        if not req.remote_paths and not req.remote_dirs:
            return {"started": False, "added": 0, "pulled_files": 0}
        STATE.pull_running = True
        STATE.pull_cancel_event.clear()
        STATE.pull_stage = "正在清点手机目录文件..."
        STATE.pull_done = 0
        STATE.pull_total = 0
        STATE.pull_bytes_done = 0
        STATE.pull_bytes_total = 0
        STATE.pull_current_name = ""
        STATE.pull_added = 0
        STATE.pull_reused = 0
        STATE.pull_error = ""
        STATE.pull_cancelled = False
        t = threading.Thread(
            target=_usb_pull_worker,
            args=(req.serial, list(req.remote_paths), list(req.remote_dirs), req.recursive),
            daemon=True,
        )
        STATE.pull_thread = t
    t.start()
    return {"started": True}


@app.get("/api/usb/pull/status")
def api_usb_pull_status() -> dict[str, Any]:
    with STATE.lock:
        return {
            "running": STATE.pull_running,
            "stage": STATE.pull_stage,
            "done": STATE.pull_done,
            "total": STATE.pull_total,
            "bytes_done": STATE.pull_bytes_done,
            "bytes_total": STATE.pull_bytes_total,
            "current_name": STATE.pull_current_name,
            "added": STATE.pull_added,
            "reused": STATE.pull_reused,
            "cancelled": STATE.pull_cancelled,
            "error": STATE.pull_error,
            "queue_count": len(STATE.queue),
        }


@app.post("/api/usb/pull/cancel")
def api_usb_pull_cancel() -> dict[str, Any]:
    STATE.pull_cancel_event.set()
    with STATE.lock:
        STATE.pull_stage = "正在中止..."
    return {"cancelling": True}


@app.get("/api/cache/info")
def api_cache_info() -> dict[str, Any]:
    with STATE.lock:
        active_paths = {it.file_path.resolve() for it in STATE.queue.values()}
        pulled, _ = _scan_media_cache(PULLED_PHONE_DIR)
        unpacked, _ = _scan_media_cache(UNPACKED_VAULT_DIR)
        pulled_bytes = sum(pulled.values())
        unpacked_bytes = sum(unpacked.values())
        return {
            "pulled_count": len(pulled),
            "pulled_bytes": pulled_bytes,
            "unpacked_count": len(unpacked),
            "unpacked_bytes": unpacked_bytes,
            "total_bytes": pulled_bytes + unpacked_bytes,
            "protected_count": sum(path in active_paths for path in pulled.keys() | unpacked.keys()),
        }


def _scan_media_cache(cache_dir: Path) -> tuple[dict[Path, int], list[Path]]:
    root = cache_dir.resolve()
    files: dict[Path, int] = {}
    directories: list[Path] = []
    for current, dirnames, filenames in os.walk(root):
        directory = Path(current)
        dirnames[:] = [
            name for name in dirnames
            if (directory / name).resolve().parent == directory and not (directory / name).is_symlink()
        ]
        directories.extend(directory / name for name in dirnames)
        for name in filenames:
            path = directory / name
            try:
                if not path.is_symlink() and path.is_file():
                    files[path] = path.stat().st_size
            except FileNotFoundError:
                continue
    return files, directories


@app.post("/api/cache/clear")
def api_cache_clear() -> dict[str, Any]:
    with STATE.lock:
        if STATE.running or STATE.pull_running or _cache_users:
            raise HTTPException(status_code=409, detail="打标、导入或导出任务正在使用暂存文件，请完成后再清理")
        active_paths = {it.file_path.resolve() for it in STATE.queue.values()}

        removed_files = 0
        freed_bytes = 0
        skipped_active = 0
        failed_files = 0
        for cache_dir in (PULLED_PHONE_DIR, UNPACKED_VAULT_DIR):
            files, directories = _scan_media_cache(cache_dir)
            for path, size in files.items():
                if path in active_paths:
                    skipped_active += 1
                    continue
                try:
                    path.unlink()
                except FileNotFoundError:
                    continue
                except OSError:
                    failed_files += 1
                    continue
                removed_files += 1
                freed_bytes += size
            for directory in reversed(directories):
                try:
                    directory.rmdir()
                except OSError:
                    continue
    STATE.append_log(f"已清理 USB 和备份解包暂存 {removed_files} 项（释放 {freed_bytes / 1048576:.1f} MB）")
    return {
        "removed_files": removed_files, "freed_bytes": freed_bytes,
        "skipped_active": skipped_active, "failed_files": failed_files,
    }


@app.post("/api/usb/pull_ptvault")
@_using_media_cache
def api_usb_pull_ptvault(req: UsbPullVaultRequest) -> dict[str, Any]:
    try:
        pulled = pull_files_from_phone(req.serial, [req.remote_path], PULLED_PHONE_DIR)
    except Exception as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    return _load_ptvault_into_queue(pulled[0], req.password)


def _save_tagging_outcome(item_id: str, result: TaggedItemResult | None, error: str) -> None:
    with STATE.lock:
        item = STATE.queue[item_id]
        if result is None:
            STATE.save_item_locked(replace(item, status="error", error=error), "error")
        else:
            thumb_path = THUMBS_DIR / f"{item.item_id}.jpg"
            thumb_tmp = thumb_path.with_suffix(".tmp")
            try:
                thumb_tmp.write_bytes(result.thumb_jpeg)
                thumb_tmp.replace(thumb_path)
            except OSError:
                thumb_path = item.thumb_path
            suppressed = set(item.suppressed_tags)
            tags = list(dict.fromkeys(tag for tag in item.manual_tags + result.tags if tag not in suppressed))
            manual = set(item.manual_tags)
            tagged = replace(
                item,
                status="done", error="", thumb_path=thumb_path,
                size_bytes=result.size_bytes, width=result.width, height=result.height,
                duration_ms=result.duration_ms, is_animated_gif=result.is_animated_gif,
                content_hash=result.content_hash, perceptual_hash=result.perceptual_hash,
                block_hash=result.block_hash, siglip_vec=result.siglip_vec, dinov2_vec=result.dinov2_vec,
                aesthetic_score=result.aesthetic_score, face_center_x=result.face_center_x,
                face_center_y=result.face_center_y, face_box_norm=result.face_box_norm,
                face_count=result.face_count, person_count=result.person_count,
                text_ratio=result.text_ratio, ocr_text=result.ocr_text,
                low_confidence=result.low_confidence, models_used=result.models_used,
                tags=tags,
                tag_confidences={tag: 1.0 if tag in manual else result.tag_confidences.get(tag, 1.0) for tag in tags},
                is_r18=item.manual_r18 if item.manual_r18 is not None else (result.is_r18 or item.is_r18),
            )
            STATE.save_item_locked(tagged, "success")


def _tagging_worker(item_ids: list[str], cfg: EngineConfig) -> None:
    stage, status, error = "完成", "complete", ""
    try:
        with STATE.lock:
            paths = {STATE.queue[item_id].file_path: item_id for item_id in item_ids}
            offset = STATE.job_succeeded + STATE.job_failed
            total = STATE.total

        def on_prog(label: str, done: int, _total: int, cur: str, vram_mb: int, log_msg: str | None) -> None:
            with STATE.lock:
                STATE.stage = label
                STATE.done = max(STATE.done, done)
                STATE.current_name = cur
                STATE.vram_used_mb = vram_mb
                STATE.vram_peak_mb = max(STATE.vram_peak_mb, vram_mb)
            if log_msg:
                STATE.append_log(log_msg)

        def on_item(path: Path, result: TaggedItemResult | None, reason: str) -> None:
            _save_tagging_outcome(paths[path], result, reason)

        pending_paths = list(paths)
        n_chunks = (len(pending_paths) + TAG_CHUNK_SIZE - 1) // TAG_CHUNK_SIZE
        for chunk_idx in range(n_chunks):
            if STATE.cancel_event.is_set():
                raise InterruptedError
            start = chunk_idx * TAG_CHUNK_SIZE
            chunk_paths = pending_paths[start : start + TAG_CHUNK_SIZE]
            chunk_label = f"第 {chunk_idx + 1}/{n_chunks} 批" if n_chunks > 1 else ""
            STATE.engine.run_batch(
                paths=chunk_paths,
                config=cfg,
                on_progress=on_prog,
                cancel_event=STATE.cancel_event,
                chunk_label=chunk_label,
                global_offset=offset + start,
                global_total=total,
                on_item=on_item,
            )
            gc.collect()

        if STATE.job_failed:
            stage, status = "完成，部分失败", "partial"
        STATE.append_log(f"打标结束：成功 {STATE.job_succeeded} 项，失败 {STATE.job_failed} 项")
    except InterruptedError:
        stage, status = "已停止", "stopped"
        STATE.append_log("用户已停止打标任务，已保存完成项")
    except Exception as exc:
        stage, status, error = "出错", "failed", str(exc) or type(exc).__name__
        STATE.append_log(f"打标失败：{error}")
    finally:
        with STATE.lock:
            STATE.running = False
            STATE.stage = stage
            STATE.current_name = ""
            STATE.done = STATE.job_succeeded + STATE.job_failed
            try:
                STATE.save_job_locked(status, error=error)
            except Exception as exc:
                STATE.job_status = "failed"
                STATE.stage = "保存任务状态失败"
                STATE.last_error = str(exc) or type(exc).__name__


def _launch_tagging_locked(targets: list[str]) -> None:
    STATE.running = True
    STATE.cancel_event.clear()
    STATE.stage = "准备中"
    STATE.current_name = ""
    STATE.vram_peak_mb = 0
    cfg = EngineConfig(**STATE.job_options)
    saved_settings = STATE.store.load_meta("settings", {})
    if isinstance(saved_settings, dict):
        cfg.tier = str(saved_settings.get("performance_tier") or "auto")
        cfg.suppressed_tags = set(saved_settings.get("suppressed_tags") or [])
    thread = threading.Thread(target=_tagging_worker, args=(targets, cfg), daemon=True)
    STATE.worker_thread = thread
    thread.start()


@app.post("/api/tag/start")
def api_tag_start(req: TagStartRequest) -> dict[str, Any]:
    with STATE.lock:
        if STATE.running:
            raise HTTPException(status_code=409, detail="已有打标任务在运行中")
        if req.failed_only:
            targets = [item.item_id for item in STATE.queue.values() if item.status == "error"]
        else:
            targets = [item.item_id for item in STATE.queue.values() if req.retag_all or item.status != "done"]
        if not targets:
            detail = "没有失败项需要重试" if req.failed_only else "没有待打标媒体，可勾选「重打全部」或添加文件"
            raise HTTPException(status_code=400, detail=detail)
        options = req.model_dump(exclude={"retag_all", "failed_only"})
        STATE.save_job_locked("running", options=options, targets=targets)
        STATE.append_log(f"开始打标：{len(targets)} 项 · {req.sensitivity} · 标签上限 {req.max_tags}")
        _launch_tagging_locked(targets)
    return {"started": len(targets)}


@app.post("/api/tag/resume")
def api_tag_resume() -> dict[str, Any]:
    with STATE.lock:
        if STATE.running:
            raise HTTPException(status_code=409, detail="已有打标任务在运行中")
        targets = [item_id for item_id, outcome in STATE.job_outcomes.items() if outcome == "pending"]
        if not targets:
            raise HTTPException(status_code=400, detail="没有未完成项")
        STATE.save_job_locked("running")
        STATE.append_log(f"继续上次任务：{len(targets)} 项")
        _launch_tagging_locked(targets)
    return {"started": len(targets)}


@app.post("/api/tag/cancel")
def api_tag_cancel() -> dict[str, Any]:
    STATE.cancel_event.set()
    return {"cancelling": True}


@app.get("/api/progress")
def api_progress() -> dict[str, Any]:
    used_mb, total_mb = query_gpu_memory_mb()
    with STATE.lock:
        return {
            "running": STATE.running,
            "job_status": STATE.job_status,
            "succeeded": STATE.job_succeeded,
            "failed": STATE.job_failed,
            "remaining": STATE.total - STATE.job_succeeded - STATE.job_failed,
            "stage": STATE.stage,
            "done": STATE.done,
            "total": STATE.total,
            "current_name": STATE.current_name,
            "vram_used_mb": used_mb or STATE.vram_used_mb,
            "vram_total_mb": total_mb,
            "vram_peak_mb": STATE.vram_peak_mb,
            "last_error": STATE.last_error,
            "logs": list(STATE.logs[-40:]),
        }


def _build_vault_records(only_done: bool, auto_folder_albums: bool = True) -> tuple[list[VaultItemRecord], dict[str, Any]]:
    with STATE.lock:
        selected = [
            it for it in STATE.queue.values()
            if (not only_done or it.status == "done") and it.file_path.is_file()
        ]
        vault_meta = json.loads(json.dumps(STATE.vault_meta))

    if not selected:
        raise HTTPException(status_code=400, detail="没有可同步的已打标媒体，请先添加媒体并完成打标")

    records: list[VaultItemRecord] = []
    record_pairs: list[tuple[VaultItemRecord, QueueItem]] = []
    now_ms = int(time.time() * 1000)
    for idx, it in enumerate(selected):
        chash = it.content_hash or sha256_file(it.file_path)
        thumb_bytes = it.thumb_path.read_bytes() if (it.thumb_path and it.thumb_path.is_file()) else None
        if thumb_bytes is None:
            try:
                dec = decode_media(it.file_path)
                thumb_bytes = make_thumbnail_jpeg(dec.rep_image)
                if it.width <= 0:
                    it.width = dec.width
                    it.height = dec.height
            except Exception:
                thumb_bytes = None
        rec = VaultItemRecord(
            entry_key=it.entry_key or f"pc_{idx + 1}",
            media_path=it.file_path,
            display_name=it.display_name,
            mime_type=it.mime_type,
            media_type=it.media_type,
            size_bytes=it.size_bytes,
            width=it.width,
            height=it.height,
            duration_ms=it.duration_ms,
            taken_at=it.taken_at or now_ms,
            imported_at=it.imported_at or now_ms,
            is_r18=it.is_r18,
            favorite=it.favorite,
            tags=it.tags,
            manual_tags=it.manual_tags,
            suppressed_tags=it.suppressed_tags,
            tag_status="done" if it.status == "done" else "pending",
            content_hash=chash,
            tags_updated_at=now_ms,
            trashed_at=0,
            perceptual_hash=it.perceptual_hash or None,
            thumb_jpeg=thumb_bytes,
            siglip_vec=it.siglip_vec,
            block_hash=it.block_hash,
            face_center_x=it.face_center_x,
            face_center_y=it.face_center_y,
            face_box_norm=it.face_box_norm,
            face_count=it.face_count,
            aesthetic_score=it.aesthetic_score,
            text_ratio=it.text_ratio,
            ocr_text=it.ocr_text,
        )
        records.append(rec)
        record_pairs.append((rec, it))

    if auto_folder_albums:
        album_map: dict[str, dict[str, Any]] = {}
        for alb in vault_meta.get("albums") or []:
            aname = str(alb.get("name") or "").strip()
            if not aname:
                continue
            alb_copy = dict(alb)
            alb_copy["members"] = list(dict.fromkeys(str(m) for m in (alb.get("members") or []) if m))
            album_map[aname] = alb_copy

        folder_groups: dict[str, list[tuple[VaultItemRecord, QueueItem]]] = {}
        for rec, it in record_pairs:
            aname = it.album_name.strip()
            if aname:
                folder_groups.setdefault(aname, []).append((rec, it))

        for aname, pairs in folder_groups.items():
            pairs_sorted = sorted(
                pairs,
                key=lambda pair: (_natural_sort_key(pair[1].display_name), pair[1].taken_at, pair[0].entry_key),
            )
            new_keys = [rec.entry_key for rec, _ in pairs_sorted]
            best_rec = max(pairs_sorted, key=lambda pair: float(pair[1].aesthetic_score))[0]
            if aname in album_map:
                existing_members = album_map[aname]["members"]
                seen_members = set(existing_members)
                for k in new_keys:
                    if k not in seen_members:
                        existing_members.append(k)
                        seen_members.add(k)
                if not album_map[aname].get("coverEntryKey"):
                    album_map[aname]["coverEntryKey"] = best_rec.entry_key
            else:
                album_map[aname] = {
                    "name": aname,
                    "createdAt": now_ms,
                    "sortMode": "natural",
                    "coverEntryKey": best_rec.entry_key,
                    "members": new_keys,
                }
        vault_meta["albums"] = list(album_map.values())

    return records, vault_meta


@app.post("/api/sync/export")
@_using_media_cache
def api_sync_export(req: SyncRequest) -> dict[str, Any]:
    records, vmeta = _build_vault_records(req.only_done, auto_folder_albums=req.auto_folder_albums)
    out_file: Path
    if req.out_path:
        out_file = Path(req.out_path)
    else:
        ts = time.strftime("%Y%m%d_%H%M%S")
        out_file = EXPORTS_DIR / f"PicTag_PC同步_{ts}.ptvault"

    try:
        pack_ptvault(
            records,
            out_file,
            req.password,
            favorite_tags=vmeta.get("favoriteTags"),
            tag_thresholds=vmeta.get("tagThresholds"),
            albums=vmeta.get("albums"),
            smart_albums=vmeta.get("smartAlbums"),
            pbkdf2_iterations=req.pbkdf2_iterations,
        )
    except VaultCodecError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc

    albums_count = len(vmeta.get("albums") or [])
    with STATE.lock:
        STATE.last_export_path = str(out_file)
    STATE.append_log(f"已加密打包 {len(records)} 项（含 {albums_count} 个收藏夹）-> {out_file.name}")

    bt_info: dict[str, str] | None = None
    if req.open_bluetooth:
        bt_info = open_bluetooth_sender(out_file)
        STATE.append_log("已启动 Windows 蓝牙文件发送向导")
    return {
        "ok": True,
        "count": len(records),
        "albums_count": albums_count,
        "path": str(out_file),
        "size_bytes": out_file.stat().st_size,
        "bluetooth": bt_info,
    }


@app.post("/api/sync/usb")
@_using_media_cache
def api_sync_usb(req: SyncRequest) -> dict[str, Any]:
    if not req.serial:
        raise HTTPException(status_code=400, detail="请先在顶部选择已连接的 USB 手机")
    records, vmeta = _build_vault_records(req.only_done, auto_folder_albums=req.auto_folder_albums)
    ts = time.strftime("%Y%m%d_%H%M%S")
    out_file = EXPORTS_DIR / f"PicTag_USB同步_{ts}.ptvault"
    try:
        pack_ptvault(
            records,
            out_file,
            req.password,
            favorite_tags=vmeta.get("favoriteTags"),
            tag_thresholds=vmeta.get("tagThresholds"),
            albums=vmeta.get("albums"),
            smart_albums=vmeta.get("smartAlbums"),
            pbkdf2_iterations=req.pbkdf2_iterations,
        )
        remote_path = push_ptvault_to_phone(
            serial=req.serial,
            local_ptvault=out_file,
            launch_app=req.launch_app,
        )
    except VaultCodecError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    except Exception as exc:
        raise HTTPException(status_code=500, detail=str(exc)) from exc

    albums_count = len(vmeta.get("albums") or [])
    with STATE.lock:
        STATE.last_export_path = str(out_file)
    STATE.append_log(f"USB 零流量推送完成（{len(records)} 项 / {albums_count} 个收藏夹）-> 手机路径: {remote_path}")
    return {
        "ok": True,
        "count": len(records),
        "albums_count": albums_count,
        "local_path": str(out_file),
        "remote_path": remote_path,
        "size_bytes": out_file.stat().st_size,
    }


from .v1_routes import attach_v1_routes, set_exit_handler  # noqa: E402

attach_v1_routes(app, STATE)
