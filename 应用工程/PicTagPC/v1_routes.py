"""ArcanaTag PC v1.0.0 full desktop gallery, search, albums, dedup, series, translation, depth & lock routes."""

import base64
import mimetypes
import random
import threading
import time
import uuid
import webbrowser
from pathlib import Path
from typing import Any, Callable

import numpy as np
from fastapi import APIRouter, FastAPI, HTTPException, Request, Response
from fastapi.responses import FileResponse, JSONResponse, StreamingResponse
from pydantic import BaseModel

from .arcana_engine import ArcanaMagoTextEncoder, DepthEstimator
from .config import APP_NAME, APP_VERSION, GITHUB_MODELS_URL, GITHUB_REPO_URL, audit_environment
from .dedup import backfill_missing_pixel_hashes, scan_exact_duplicates, scan_visual_near_duplicates
from .pinyin_search import matches_query, rank_tags
from .security import FULL_DISCLAIMER_TEXT, LockManager
from .series import scan_series_clusters
from .taxonomy_mapper import TaxonomyMapper
from .translator import (
    cache_stats,
    clear_cache,
    get_cached_translation,
    get_vault_key,
    list_presets,
    query_balance,
    save_cached_translation,
    set_vault_key,
    test_connection,
    translate_offline_ocr,
    translate_online_vlm,
)

_EXIT_HANDLER: Callable[[], None] | None = None
_LOCK_MANAGER: LockManager | None = None
_MAGO_ENCODER: ArcanaMagoTextEncoder | None = None
_DEPTH_ESTIMATOR: DepthEstimator | None = None
_MAPPER: TaxonomyMapper | None = None
_BACKFILL_STATUS: dict[str, Any] = {"running": False, "done": 0, "total": 0}


def set_exit_handler(fn: Callable[[], None] | None) -> None:
    global _EXIT_HANDLER
    _EXIT_HANDLER = fn


def _default_settings() -> dict[str, Any]:
    return {
        "theme": "dark",
        "performance_tier": "auto",
        "models_dir": "",
        "translate_mode": "auto",
        "vlm_preset": "deepseek",
        "vlm_base_url": "https://api.deepseek.com/v1",
        "vlm_model": "deepseek-chat",
        "vlm_api_key": "",
        "api_key_vault": {},
        "disclaimer_accepted": False,
        "favorite_tags": [],
        "suppressed_tags": [],
        "tag_thresholds": {},
    }


def _decode_f16_vec(raw: bytes) -> list[float] | None:
    if not raw:
        return None
    try:
        return np.frombuffer(raw, dtype="<f2").astype(np.float32).tolist()
    except Exception:
        return None


def _item_to_dict(it: Any, include_vecs: bool = False) -> dict[str, Any]:
    d = it.to_api()
    d["source_path"] = str(it.file_path)
    d["block_hash_b64"] = base64.b64encode(it.block_hash).decode("ascii") if it.block_hash else ""
    if include_vecs:
        d["emb_sem"] = _decode_f16_vec(it.siglip_vec)
        d["emb_vis"] = _decode_f16_vec(it.dinov2_vec)
    return d


def attach_v1_routes(app: FastAPI, state: Any) -> None:
    global _LOCK_MANAGER, _MAGO_ENCODER, _DEPTH_ESTIMATOR, _MAPPER
    store = state.store
    sec_cfg = store.load_meta("security", {})
    _LOCK_MANAGER = LockManager(sec_cfg)
    _MAGO_ENCODER = ArcanaMagoTextEncoder()
    _DEPTH_ESTIMATOR = DepthEstimator()
    _MAPPER = TaxonomyMapper()

    def _get_settings() -> dict[str, Any]:
        s = _default_settings()
        saved = store.load_meta("settings", {})
        if isinstance(saved, dict):
            s.update(saved)
        return s

    def _save_settings(s: dict[str, Any]) -> None:
        store.save_meta("settings", s)

    def _is_decoy() -> bool:
        return _LOCK_MANAGER is not None and _LOCK_MANAGER.session_mode == "decoy"

    @app.middleware("http")
    async def lock_guard_middleware(request: Request, call_next):
        path = request.url.path
        if _LOCK_MANAGER is not None and _LOCK_MANAGER.session_mode == "locked":
            if path not in ("/", "/api/health", "/api/app/exit") and not any(
                path.startswith(p) for p in ("/static/", "/api/disclaimer", "/api/lock")
            ):
                return JSONResponse(status_code=423, content={"detail": "应用已锁定，请输入密码解锁", "locked": True})
        if _is_decoy():
            if path == "/api/queue":
                return JSONResponse(status_code=200, content={"items": [], "count": 0, "done": 0, "pending": 0, "decoy": True})
            if path.startswith("/api/thumb/"):
                return JSONResponse(status_code=404, content={"detail": "Not found"})
        return await call_next(request)

    router = APIRouter(prefix="/api")

    @router.get("/env")
    def api_env() -> dict[str, Any]:
        s = _get_settings()
        extra = [s["models_dir"]] if s.get("models_dir") else None
        return audit_environment(extra_model_dirs=extra)

    # ---- Disclaimer & App Exit & External URL ----
    @router.get("/disclaimer")
    def api_get_disclaimer() -> dict[str, Any]:
        s = _get_settings()
        return {
            "accepted": bool(s.get("disclaimer_accepted", False)),
            "text": FULL_DISCLAIMER_TEXT,
            "app_name": APP_NAME,
            "app_version": APP_VERSION,
        }

    @router.post("/disclaimer/accept")
    def api_accept_disclaimer() -> dict[str, Any]:
        s = _get_settings()
        s["disclaimer_accepted"] = True
        _save_settings(s)
        return {"ok": True, "accepted": True}

    @router.post("/app/exit")
    def api_app_exit() -> dict[str, Any]:
        if _EXIT_HANDLER is not None:
            threading.Timer(0.15, _EXIT_HANDLER).start()
        return {"ok": True}

    class OpenUrlReq(BaseModel):
        url: str

    @router.post("/system/open-url")
    def api_open_url(req: OpenUrlReq) -> dict[str, Any]:
        u = req.url.strip()
        if not (u.startswith("https://github.com/haolangQAQ/") or u in (GITHUB_REPO_URL, GITHUB_MODELS_URL)):
            raise HTTPException(status_code=400, detail="仅允许打开受信任的 ArcanaTag GitHub 链接")
        webbrowser.open(u)
        return {"ok": True, "url": u}

    # ---- Lock & Decoy PIN ----
    @router.get("/lock/status")
    def api_lock_status() -> dict[str, Any]:
        assert _LOCK_MANAGER is not None
        return _LOCK_MANAGER.status()

    class LockConfigReq(BaseModel):
        pin: str | None = None
        decoy_pin: str | None = None
        disable: bool = False

    @router.post("/lock/configure")
    def api_lock_configure(req: LockConfigReq) -> dict[str, Any]:
        assert _LOCK_MANAGER is not None
        try:
            st = _LOCK_MANAGER.configure(req.pin, req.decoy_pin, disable=req.disable)
            store.save_meta("security", _LOCK_MANAGER.to_dict())
            return {"ok": True, **st}
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc)) from exc

    class UnlockReq(BaseModel):
        pin: str

    @router.post("/lock/unlock")
    def api_lock_unlock(req: UnlockReq) -> dict[str, Any]:
        assert _LOCK_MANAGER is not None
        return _LOCK_MANAGER.unlock(req.pin)

    @router.post("/lock/lock")
    def api_lock_now() -> dict[str, Any]:
        assert _LOCK_MANAGER is not None
        return _LOCK_MANAGER.lock()

    # ---- Full Media Streaming with HTTP Range ----
    @router.get("/media/{item_id}")
    def api_media(item_id: str, request: Request):
        if _is_decoy():
            raise HTTPException(status_code=404, detail="Not found")
        with state.lock:
            it = state.queue.get(item_id)
        if not it:
            raise HTTPException(status_code=404, detail="找不到该媒体项")
        fp = Path(it.file_path)
        if not fp.is_file():
            raise HTTPException(status_code=404, detail="原文件不存在或已移动")
        mime = str(it.mime_type or mimetypes.guess_type(fp.name)[0] or "application/octet-stream")
        file_size = fp.stat().st_size
        range_hdr = request.headers.get("range")
        if not range_hdr or not range_hdr.startswith("bytes="):
            return FileResponse(fp, media_type=mime, headers={"Accept-Ranges": "bytes"})

        spec = range_hdr.replace("bytes=", "", 1).split(",")[0].strip()
        start_s, end_s = (spec.split("-", 1) + [""])[:2]
        start = int(start_s) if start_s else 0
        end = int(end_s) if end_s else file_size - 1
        end = min(end, file_size - 1)
        if start > end or start >= file_size:
            raise HTTPException(status_code=416, detail="Range Not Satisfiable")
        length = end - start + 1

        def _iter_file():
            with open(fp, "rb") as f:
                f.seek(start)
                rem = length
                while rem > 0:
                    chunk = f.read(min(65536, rem))
                    if not chunk:
                        break
                    rem -= len(chunk)
                    yield chunk

        headers = {
            "Content-Range": f"bytes {start}-{end}/{file_size}",
            "Accept-Ranges": "bytes",
            "Content-Length": str(length),
        }
        return StreamingResponse(_iter_file(), status_code=206, media_type=mime, headers=headers)

    # ---- Gallery Query (Boolean AND/OR/NOT, Pinyin, Semantic, Sort, Trash, Favorites) ----
    class GalleryQueryReq(BaseModel):
        view: str = "all"
        album_id: str = ""
        smart_album_id: str = ""
        search: str = ""
        semantic_query: str = ""
        include_tags: list[str] = []
        any_tags: list[str] = []
        exclude_tags: list[str] = []
        media_type: str = "all"
        r18_filter: str = "all"
        tag_status: str = "all"
        sort: str = "imported_desc"
        offset: int = 0
        limit: int = 120

    @router.post("/gallery/query")
    def api_gallery_query(req: GalleryQueryReq) -> dict[str, Any]:
        if _is_decoy():
            return {"items": [], "total": 0, "semantic_active": False, "decoy": True}

        with state.lock:
            all_items = list(state.queue.values())

        inc = set(t.strip() for t in req.include_tags if t.strip())
        any_t = set(t.strip() for t in req.any_tags if t.strip())
        exc = set(t.strip() for t in req.exclude_tags if t.strip())
        media_type = req.media_type
        r18_filter = req.r18_filter
        fav_only = req.view == "favorites"

        if req.view == "smart_album" and req.smart_album_id:
            smarts = store.load_meta("smart_albums", [])
            sa = next((x for x in smarts if x.get("id") == req.smart_album_id), None)
            if sa:
                inc.update(sa.get("include_tags") or [])
                any_t.update(sa.get("any_tags") or [])
                exc.update(sa.get("exclude_tags") or [])
                if sa.get("media_type") and sa["media_type"] != "all":
                    media_type = sa["media_type"]
                if sa.get("r18_filter") and sa["r18_filter"] != "all":
                    r18_filter = sa["r18_filter"]
                if sa.get("favorites_only"):
                    fav_only = True

        filtered: list[Any] = []
        for it in all_items:
            is_trashed = bool(it.trashed_at)
            if req.view == "trash":
                if not is_trashed:
                    continue
            elif is_trashed:
                continue

            if fav_only and not it.favorite:
                continue
            if req.view == "album" and req.album_id:
                if req.album_id not in (it.album_ids or []):
                    continue

            mt = str(it.media_type or "image")
            is_gif = bool(it.is_animated_gif)
            if media_type == "gif" and not is_gif:
                continue
            if media_type == "video" and mt != "video":
                continue
            if media_type == "image" and (mt != "image" or is_gif):
                continue

            if r18_filter == "sfw" and it.is_r18:
                continue
            if r18_filter == "r18" and not it.is_r18:
                continue

            tags = [str(t) for t in (it.tags or [])]
            tag_set = set(tags)
            if req.tag_status == "untagged" and len(tags) > 0:
                continue
            if req.tag_status == "few_tags" and len(tags) >= 2:
                continue
            if req.tag_status == "tagged" and len(tags) == 0:
                continue

            if inc and not inc.issubset(tag_set):
                continue
            if any_t and not (any_t & tag_set):
                continue
            if exc and (exc & tag_set):
                continue

            if req.search.strip():
                q = req.search.strip()
                if not (matches_query(it.display_name, q) or any(matches_query(t, q) for t in tags)):
                    continue

            filtered.append(it)

        sem_active = False
        sem_scores: dict[str, float] = {}
        if req.semantic_query.strip() and _MAGO_ENCODER is not None:
            qvec = _MAGO_ENCODER.encode_query(req.semantic_query.strip())
            if qvec is not None:
                sem_active = True
                scored: list[tuple[float, Any]] = []
                for it in filtered:
                    ev = _decode_f16_vec(it.siglip_vec)
                    if ev and len(ev) == len(qvec):
                        sim = float(np.dot(np.asarray(ev, dtype=np.float32), qvec))
                        sem_scores[it.item_id] = round(sim, 4)
                        scored.append((sim, it))
                scored.sort(key=lambda x: -x[0])
                filtered = [x[1] for x in scored]

        if not sem_active:
            if req.sort == "random":
                random.shuffle(filtered)
            elif req.sort == "aesthetic_desc":
                filtered.sort(key=lambda x: float(x.aesthetic_score or 0.0), reverse=True)
            elif req.sort == "size_desc":
                filtered.sort(key=lambda x: int(x.size_bytes or 0), reverse=True)
            elif req.sort == "name_asc":
                filtered.sort(key=lambda x: str(x.display_name or "").lower())
            elif req.sort == "tagged_desc":
                filtered.sort(key=lambda x: float(x.tagged_at or 0.0), reverse=True)
            else:
                filtered.sort(key=lambda x: float(x.imported_at or 0.0), reverse=True)

        total = len(filtered)
        page = filtered[req.offset : req.offset + req.limit]
        lite_items = []
        for it in page:
            d = _item_to_dict(it, include_vecs=False)
            if it.item_id in sem_scores:
                d["semantic_score"] = sem_scores[it.item_id]
            lite_items.append(d)
        return {"items": lite_items, "total": total, "semantic_active": sem_active}

    @router.get("/tags/suggest")
    def api_tags_suggest(q: str = "", limit: int = 30) -> dict[str, Any]:
        if _is_decoy():
            return {"tags": []}
        s = _get_settings()
        favs = set(s.get("favorite_tags") or [])
        counts: dict[str, int] = {}
        with state.lock:
            for it in state.queue.values():
                if it.trashed_at:
                    continue
                for t in it.tags or []:
                    counts[t] = counts.get(t, 0) + 1
        assert _MAPPER is not None
        ranked = rank_tags(q, _MAPPER, corpus_counts=counts, favorite_tags=favs, limit=limit)
        return {"tags": ranked}

    # ---- Item & Batch Operations & Trash ----
    class ItemUpdateReq(BaseModel):
        tags: list[str] | None = None
        suppress_tag: str | None = None
        favorite: bool | None = None
        is_r18: bool | None = None
        album_ids: list[str] | None = None

    @router.post("/items/{item_id}/update")
    def api_item_update(item_id: str, req: ItemUpdateReq) -> dict[str, Any]:
        with state.lock:
            it = state.queue.get(item_id)
            if not it:
                raise HTTPException(status_code=404, detail="找不到该媒体项")
            if req.tags is not None:
                it.tags = list(dict.fromkeys([t.strip() for t in req.tags if t.strip()]))
                it.manual_tags = list(it.tags)
            if req.suppress_tag:
                st = req.suppress_tag.strip()
                it.tags = [t for t in (it.tags or []) if t != st]
                it.manual_tags = list(it.tags)
                if st not in it.suppressed_tags:
                    it.suppressed_tags.append(st)
                s = _get_settings()
                sup = set(s.get("suppressed_tags") or [])
                sup.add(st)
                s["suppressed_tags"] = sorted(sup)
                _save_settings(s)
            if req.favorite is not None:
                it.favorite = bool(req.favorite)
            if req.is_r18 is not None:
                it.is_r18 = bool(req.is_r18)
                it.manual_r18 = bool(req.is_r18)
            if req.album_ids is not None:
                it.album_ids = list(dict.fromkeys(req.album_ids))
            store.save(entries=(it.to_storage(),))
            res_item = _item_to_dict(it)
        return {"ok": True, "item": res_item}

    class BatchReq(BaseModel):
        item_ids: list[str]
        action: str
        tags: list[str] = []
        value: Any = None
        album_id: str = ""

    @router.post("/items/batch")
    def api_items_batch(req: BatchReq) -> dict[str, Any]:
        updated: list[dict[str, Any]] = []
        removed: list[str] = []
        now = time.time()
        with state.lock:
            for iid in req.item_ids:
                it = state.queue.get(iid)
                if not it:
                    continue
                if req.action == "add_tags":
                    cur = list(it.tags or [])
                    for t in req.tags:
                        if t.strip() and t.strip() not in cur:
                            cur.append(t.strip())
                    it.tags = cur
                    it.manual_tags = list(cur)
                elif req.action == "remove_tags":
                    rem = set(req.tags)
                    it.tags = [t for t in (it.tags or []) if t not in rem]
                    it.manual_tags = list(it.tags)
                elif req.action == "set_r18":
                    it.is_r18 = bool(req.value)
                elif req.action == "set_favorite":
                    it.favorite = bool(req.value)
                elif req.action == "add_to_album" and req.album_id:
                    if req.album_id not in it.album_ids:
                        it.album_ids.append(req.album_id)
                elif req.action == "trash":
                    it.trashed_at = now
                elif req.action == "restore":
                    it.trashed_at = None
                elif req.action == "permanent_delete":
                    state.queue.pop(iid, None)
                    removed.append(iid)
                    continue
                updated.append(it.to_storage())
            if updated or removed:
                store.save(entries=tuple(updated), removed=tuple(removed))
        return {"ok": True, "updated": len(updated), "removed": len(removed)}

    @router.post("/trash/empty")
    def api_trash_empty() -> dict[str, Any]:
        removed: list[str] = []
        with state.lock:
            for iid, it in list(state.queue.items()):
                if it.trashed_at:
                    state.queue.pop(iid, None)
                    removed.append(iid)
            if removed:
                store.save(removed=tuple(removed))
        return {"ok": True, "removed": len(removed)}

    # ---- Albums & Smart Albums ----
    @router.get("/albums")
    def api_list_albums() -> dict[str, Any]:
        if _is_decoy():
            return {"albums": [], "smart_albums": []}
        return {
            "albums": store.load_meta("albums", []),
            "smart_albums": store.load_meta("smart_albums", []),
        }

    class AlbumCreateReq(BaseModel):
        name: str
        item_ids: list[str] = []

    @router.post("/albums")
    def api_create_album(req: AlbumCreateReq) -> dict[str, Any]:
        name = req.name.strip()
        if not name:
            raise HTTPException(status_code=400, detail="相册名称不能为空")
        albums = store.load_meta("albums", [])
        alb = {"id": f"alb_{uuid.uuid4().hex[:10]}", "name": name, "created_at": time.time()}
        albums.append(alb)
        store.save_meta("albums", albums)
        if req.item_ids:
            updated = []
            with state.lock:
                for iid in req.item_ids:
                    it = state.queue.get(iid)
                    if it:
                        if alb["id"] not in it.album_ids:
                            it.album_ids.append(alb["id"])
                        updated.append(it.to_storage())
                if updated:
                    store.save(entries=tuple(updated))
        return {"ok": True, "album": alb}

    @router.delete("/albums/{album_id}")
    def api_delete_album(album_id: str) -> dict[str, Any]:
        albums = [a for a in store.load_meta("albums", []) if a.get("id") != album_id]
        store.save_meta("albums", albums)
        return {"ok": True}

    class SmartAlbumReq(BaseModel):
        name: str
        include_tags: list[str] = []
        any_tags: list[str] = []
        exclude_tags: list[str] = []
        media_type: str = "all"
        r18_filter: str = "all"
        favorites_only: bool = False

    @router.post("/smart-albums")
    def api_create_smart_album(req: SmartAlbumReq) -> dict[str, Any]:
        name = req.name.strip()
        if not name:
            raise HTTPException(status_code=400, detail="智能相册名称不能为空")
        smarts = store.load_meta("smart_albums", [])
        sa = {"id": f"sa_{uuid.uuid4().hex[:10]}", **req.model_dump(), "created_at": time.time()}
        smarts.append(sa)
        store.save_meta("smart_albums", smarts)
        return {"ok": True, "smart_album": sa}

    @router.delete("/smart-albums/{smart_id}")
    def api_delete_smart_album(smart_id: str) -> dict[str, Any]:
        smarts = [a for a in store.load_meta("smart_albums", []) if a.get("id") != smart_id]
        store.save_meta("smart_albums", smarts)
        return {"ok": True}

    # ---- Dedup & Series ----
    @router.get("/dedup/scan")
    def api_dedup_scan() -> dict[str, Any]:
        if _is_decoy():
            return {"exact_groups": [], "near_groups": [], "missing_pixel_hash_count": 0, "backfill": _BACKFILL_STATUS}
        with state.lock:
            items = [_item_to_dict(it, include_vecs=True) for it in state.queue.values()]
        exact = scan_exact_duplicates(items)
        near = scan_visual_near_duplicates(items, exact_groups=exact)
        missing_px = sum(
            1 for it in items
            if not it.get("trashed_at")
            and (it.get("media_type") or "image") == "image"
            and not it.get("pixel_hash")
        )
        return {
            "exact_groups": exact,
            "near_groups": near,
            "missing_pixel_hash_count": missing_px,
            "backfill": _BACKFILL_STATUS,
        }

    @router.post("/dedup/backfill")
    def api_dedup_backfill() -> dict[str, Any]:
        if _BACKFILL_STATUS["running"]:
            return {"ok": True, "already_running": True, "backfill": _BACKFILL_STATUS}

        def _worker():
            _BACKFILL_STATUS.update({"running": True, "done": 0, "total": 0})
            try:
                with state.lock:
                    q_items = list(state.queue.values())
                    dicts = [_item_to_dict(it) for it in q_items]

                def _cb(done: int, total: int):
                    _BACKFILL_STATUS["done"] = done
                    _BACKFILL_STATUS["total"] = total

                backfill_missing_pixel_hashes(dicts, on_progress=_cb)
                updated = []
                with state.lock:
                    for it, d in zip(q_items, dicts):
                        if d.get("pixel_hash") and d["pixel_hash"] != it.pixel_hash:
                            it.pixel_hash = d["pixel_hash"]
                            updated.append(it.to_storage())
                    if updated:
                        store.save(entries=tuple(updated))
            finally:
                _BACKFILL_STATUS["running"] = False

        threading.Thread(target=_worker, daemon=True).start()
        return {"ok": True, "started": True}

    @router.get("/series/scan")
    def api_series_scan() -> dict[str, Any]:
        if _is_decoy():
            return {"clusters": []}
        dismissed = set(store.load_meta("dismissed_series", []))
        with state.lock:
            items = [_item_to_dict(it) for it in state.queue.values()]
        return {"clusters": scan_series_clusters(items, dismissed_ids=dismissed)}

    class SeriesActionReq(BaseModel):
        cluster_id: str
        name: str = ""
        item_ids: list[str] = []

    @router.post("/series/accept")
    def api_series_accept(req: SeriesActionReq) -> dict[str, Any]:
        res = api_create_album(AlbumCreateReq(name=req.name or "新套图", item_ids=req.item_ids))
        dismissed = set(store.load_meta("dismissed_series", []))
        dismissed.add(req.cluster_id)
        store.save_meta("dismissed_series", sorted(dismissed))
        return res

    @router.post("/series/dismiss")
    def api_series_dismiss(req: SeriesActionReq) -> dict[str, Any]:
        dismissed = set(store.load_meta("dismissed_series", []))
        dismissed.add(req.cluster_id)
        store.save_meta("dismissed_series", sorted(dismissed))
        return {"ok": True}

    # ---- Manga Translation & Depth Map ----
    @router.get("/translate/presets")
    def api_translate_presets() -> dict[str, Any]:
        return {"presets": list_presets()}

    class TranslateTestReq(BaseModel):
        base_url: str
        model: str
        api_key: str = ""

    @router.post("/translate/test")
    def api_translate_test(req: TranslateTestReq) -> dict[str, Any]:
        return test_connection(req.base_url, req.model, req.api_key)

    class BalanceReq(BaseModel):
        preset_id: str
        base_url: str
        api_key: str = ""

    @router.post("/translate/balance")
    def api_translate_balance(req: BalanceReq) -> dict[str, Any]:
        return query_balance(req.preset_id, req.base_url, req.api_key)

    @router.get("/translate/cache")
    def api_translate_cache_stats() -> dict[str, Any]:
        return cache_stats()

    @router.delete("/translate/cache")
    def api_translate_cache_clear() -> dict[str, Any]:
        return clear_cache()

    class TranslateItemReq(BaseModel):
        mode: str = "auto"
        force: bool = False

    @router.post("/translate/{item_id}")
    def api_translate_item(item_id: str, req: TranslateItemReq) -> dict[str, Any]:
        if _is_decoy():
            raise HTTPException(status_code=404, detail="Not found")
        with state.lock:
            it = state.queue.get(item_id)
        if not it:
            raise HTTPException(status_code=404, detail="找不到该媒体项")
        fp = Path(it.file_path)
        if not fp.is_file():
            raise HTTPException(status_code=404, detail="原文件不存在")

        if not req.force:
            cached = get_cached_translation(item_id)
            if cached is not None:
                return cached

        s = _get_settings()
        use_online = req.mode == "online" or (req.mode == "auto" and s.get("translate_mode") == "online")
        if use_online:
            base_url = str(s.get("vlm_base_url") or "")
            model = str(s.get("vlm_model") or "")
            preset = str(s.get("vlm_preset") or "")
            key = str(s.get("vlm_api_key") or "") or get_vault_key(s.get("api_key_vault") or {}, preset, base_url)
            if not base_url or not model:
                raise HTTPException(status_code=400, detail="请先在设置页配置在线视觉 API 地址与模型")
            res = translate_online_vlm(fp, base_url, model, key)
        else:
            res = translate_offline_ocr(fp)

        res["cached"] = False
        save_cached_translation(item_id, res)
        return res

    @router.get("/depth/{item_id}")
    def api_depth_map(item_id: str):
        if _is_decoy():
            raise HTTPException(status_code=404, detail="Not found")
        with state.lock:
            it = state.queue.get(item_id)
        if not it:
            raise HTTPException(status_code=404, detail="找不到该媒体项")
        fp = Path(it.file_path)
        if not fp.is_file():
            raise HTTPException(status_code=404, detail="原文件不存在")
        assert _DEPTH_ESTIMATOR is not None
        try:
            png = _DEPTH_ESTIMATOR.get_or_create_depth_png(item_id, fp)
            return Response(content=png, media_type="image/png")
        except FileNotFoundError as exc:
            raise HTTPException(status_code=503, detail=str(exc)) from exc

    # ---- Settings ----
    @router.get("/settings")
    def api_get_settings() -> dict[str, Any]:
        return _get_settings()

    @router.post("/settings")
    def api_save_settings(payload: dict[str, Any]) -> dict[str, Any]:
        s = _get_settings()
        for k in (
            "theme", "performance_tier", "models_dir", "translate_mode",
            "vlm_preset", "vlm_base_url", "vlm_model", "vlm_api_key",
            "favorite_tags", "suppressed_tags", "tag_thresholds",
        ):
            if k in payload:
                s[k] = payload[k]
        if "vlm_api_key" in payload or "vlm_preset" in payload:
            vault = set_vault_key(
                s.get("api_key_vault") or {},
                str(s.get("vlm_preset") or ""),
                str(s.get("vlm_api_key") or ""),
                str(s.get("vlm_base_url") or ""),
            )
            s["api_key_vault"] = vault
        _save_settings(s)
        return {"ok": True, "settings": s}

    app.include_router(router)
