"""3-stage VRAM-isolated GPU/CPU inference engine for RTX 4060 (8 GB) & desktop PCs."""

from __future__ import annotations

import base64
import csv
import gc
import json
import os
import subprocess
import threading
import time
import urllib.request
from collections import deque
from concurrent.futures import ThreadPoolExecutor, as_completed
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Callable

import cv2
import numpy as np
from PIL import Image

from .config import (
    FP16_CACHE_DIR,
    MODELS_DIR,
    check_ollama_alive,
    ensure_cuda_dlls,
    ensure_data_dirs,
    find_llama_server,
    query_gpu_memory_mb,
)
from .media_utils import (
    DecodedMedia,
    compute_block_signature,
    compute_perceptual_hash,
    decode_media,
    encode_float16_vector,
    extract_detail_crops,
    make_thumbnail_jpeg,
    sha256_file,
)
from .taxonomy_mapper import (
    TaxonomyMapper,
    get_runtime_mapper,
    apply_nude_detections,
    fuse_danbooru_scores,
    merge_multi_crop_scores,
)

ProgressCallback = Callable[[str, int, int, str, int, str | None], None]


@dataclass
class EngineConfig:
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
    profile: str = "AUTO"          # AUTO | FURRY | ANIME
    sensitivity: str = "BALANCED"  # CONCISE | BALANCED | RICH
    max_tags: int = 0
    include_character_tags: bool = False
    vlm_endpoint: str = ""
    llama_server_path: str = ""
    tier: str = "auto"             # auto | mondo | matto | matto_lite | matto_fortuna
    enable_fortuna: bool = False
    enable_marqo_nsfw: bool = True  # Older saved profiles use this key for the content rating toggle.
    suppressed_tags: set[str] | None = None
    extra_model_dirs: list[str] | None = None


@dataclass
class TaggedItemResult:
    file_path: Path
    display_name: str
    media_type: str
    mime_type: str
    size_bytes: int
    width: int
    height: int
    duration_ms: int | None
    is_animated_gif: bool
    content_hash: str
    perceptual_hash: str
    thumb_jpeg: bytes
    tags: list[str]
    tag_confidences: dict[str, float]
    borderline_tags: list[tuple[str, float]]
    is_r18: bool
    furry_context: bool
    low_confidence: bool
    aesthetic_score: float = 0.0
    face_center_x: float | None = None
    face_center_y: float | None = None
    face_box_norm: str | None = None
    face_count: int = 0
    person_count: int = 0
    text_ratio: float = 0.0
    ocr_text: str = ""
    block_hash: bytes = b""
    siglip_vec: bytes = b""
    scene_vectors: bytes = b""
    dinov2_vec: bytes = b""
    vlm_used: bool = False
    models_used: list[str] = field(default_factory=list)
    raw_top_scores: list[tuple[str, float]] = field(default_factory=list)
    pixel_hash: str = ""
    pixel_hash_algorithm: str = ""
    pixel_hash_version: int = 0
    pixel_hash_content_hash: str = ""
    source_revision: str = ""
    emb_sem: list[float] | None = None
    emb_vis: list[float] | None = None
    char_emb: list[float] | None = None
    engine_id: str = ""
    nsfw_score: float = 0.0
    rating_review: bool = False
    sampled_ms: list[int] = field(default_factory=list)
    concepts: list[dict] = field(default_factory=list)
    timed_tags: list[dict] = field(default_factory=list)


def _sigmoid(x: np.ndarray) -> np.ndarray:
    return 1.0 / (1.0 + np.exp(-np.clip(x, -40.0, 40.0)))


def _pad_square(im: Image.Image, size: int, bg: tuple[int, int, int], resample: Image.Resampling) -> Image.Image:
    w, h = im.size
    side = max(w, h, 1)
    canvas = Image.new("RGB", (side, side), bg)
    canvas.paste(im, ((side - w) // 2, (side - h) // 2))
    return canvas.resize((size, size), resample)


def _letterbox_top_left(
    im: Image.Image,
    size: int,
    bg: tuple[int, int, int],
    resample: Image.Resampling = Image.Resampling.BILINEAR,
) -> tuple[np.ndarray, int, int, int, int]:
    w, h = max(1, im.width), max(1, im.height)
    side = max(w, h)
    canvas = Image.new("RGB", (side, side), bg)
    canvas.paste(im, (0, 0))
    scaled = canvas.resize((size, size), resample)
    nw = max(1, int(round(w * size / float(side))))
    nh = max(1, int(round(h * size / float(side))))
    arr = np.asarray(scaled, dtype=np.float32) / 255.0
    tensor = np.ascontiguousarray(arr.transpose(2, 0, 1)[None])
    return tensor, w, h, nw, nh


def _nms_boxes(boxes: list[tuple[float, float, float, float, float]], iou_thr: float = 0.45) -> list[tuple[float, float, float, float, float]]:
    if not boxes:
        return []
    boxes = sorted(boxes, key=lambda b: b[4], reverse=True)
    kept: list[tuple[float, float, float, float, float]] = []
    for cand in boxes:
        cx1, cy1, cx2, cy2, _ = cand
        c_area = max(0.0, cx2 - cx1) * max(0.0, cy2 - cy1)
        overlap = False
        for prev in kept:
            px1, py1, px2, py2, _ = prev
            ix1, iy1 = max(cx1, px1), max(cy1, py1)
            ix2, iy2 = min(cx2, px2), min(cy2, py2)
            inter = max(0.0, ix2 - ix1) * max(0.0, iy2 - iy1)
            p_area = max(0.0, px2 - px1) * max(0.0, py2 - py1)
            union = c_area + p_area - inter
            if union > 1e-8 and inter / union > iou_thr:
                overlap = True
                break
        if not overlap:
            kept.append(cand)
    return kept


def _decode_yolo5(
    raw_out: np.ndarray,
    orig_w: int,
    orig_h: int,
    input_size: int,
    conf_thr: float,
) -> list[tuple[float, float, float, float, float]]:
    """Decode `[1, 5, N]` or `[1, N, 5]` YOLOv8/YOLOv11 single-class detections into normalized xyxy + conf."""
    arr = np.squeeze(raw_out, axis=0)
    if arr.ndim != 2:
        return []
    if arr.shape[0] == 5:
        preds = arr.T  # [N, 5]
    elif arr.shape[1] == 5:
        preds = arr
    else:
        return []
    mask = (preds[:, 4] >= conf_thr) & (preds[:, 2] > 2.0) & (preds[:, 3] > 2.0)
    if not np.any(mask):
        return []
    sel = preds[mask]
    side = float(max(orig_w, orig_h))
    scale = side / float(input_size)
    # Handle edge case if normalized coords [0..1] vs pixel coords [0..input_size]
    if float(sel[:, :4].max()) <= 1.5:
        scale = side
    boxes: list[tuple[float, float, float, float, float]] = []
    for cx, cy, bw, bh, score in sel:
        x1 = max(0.0, min(1.0, ((float(cx) - float(bw) * 0.5) * scale) / orig_w))
        y1 = max(0.0, min(1.0, ((float(cy) - float(bh) * 0.5) * scale) / orig_h))
        x2 = max(0.0, min(1.0, ((float(cx) + float(bw) * 0.5) * scale) / orig_w))
        y2 = max(0.0, min(1.0, ((float(cy) + float(bh) * 0.5) * scale) / orig_h))
        if x2 > x1 + 0.01 and y2 > y1 + 0.01:
            boxes.append((x1, y1, x2, y2, float(score)))
    return _nms_boxes(boxes, iou_thr=0.45)


def _cv2_pad_square(im: Image.Image, size: int, bg_rgb: tuple[int, int, int]) -> np.ndarray:
    arr = np.asarray(im)
    if arr.ndim == 2:
        arr = cv2.cvtColor(arr, cv2.COLOR_GRAY2RGB)
    elif arr.shape[2] == 4:
        arr = arr[:, :, :3]
    h, w = arr.shape[:2]
    side = max(w, h, 1)
    scale = size / float(side)
    nw = max(1, min(size, int(round(w * scale))))
    nh = max(1, min(size, int(round(h * scale))))
    resized = arr if (nw == w and nh == h) else cv2.resize(arr, (nw, nh), interpolation=cv2.INTER_LINEAR)
    canvas = np.empty((size, size, 3), dtype=np.uint8)
    canvas[:] = bg_rgb
    y0 = (size - nh) // 2
    x0 = (size - nw) // 2
    canvas[y0 : y0 + nh, x0 : x0 + nw] = resized
    return canvas


def _cv2_letterbox_top_left(
    im: Image.Image,
    size: int,
    bg_rgb: tuple[int, int, int],
) -> tuple[np.ndarray, int, int, int, int]:
    arr = np.asarray(im)
    if arr.ndim == 2:
        arr = cv2.cvtColor(arr, cv2.COLOR_GRAY2RGB)
    elif arr.shape[2] == 4:
        arr = arr[:, :, :3]
    oh, ow = max(1, arr.shape[0]), max(1, arr.shape[1])
    side = max(ow, oh)
    scale = size / float(side)
    nw = max(1, min(size, int(round(ow * scale))))
    nh = max(1, min(size, int(round(oh * scale))))
    resized = arr if (nw == ow and nh == oh) else cv2.resize(arr, (nw, nh), interpolation=cv2.INTER_LINEAR)
    canvas = np.empty((size, size, 3), dtype=np.uint8)
    canvas[:] = bg_rgb
    canvas[:nh, :nw] = resized
    return canvas, ow, oh, nw, nh


def _cv2_shortest_crop(im: Image.Image, shortest_edge: int, crop_size: int) -> np.ndarray:
    arr = np.asarray(im)
    if arr.ndim == 2:
        arr = cv2.cvtColor(arr, cv2.COLOR_GRAY2RGB)
    elif arr.shape[2] == 4:
        arr = arr[:, :, :3]
    h, w = arr.shape[:2]
    if h <= w:
        nh = shortest_edge
        nw = max(crop_size, int(round(w * (shortest_edge / float(max(1, h))))))
    else:
        nw = shortest_edge
        nh = max(crop_size, int(round(h * (shortest_edge / float(max(1, w))))))
    resized = arr if (nw == w and nh == h) else cv2.resize(arr, (nw, nh), interpolation=cv2.INTER_CUBIC)
    y0 = max(0, (nh - crop_size) // 2)
    x0 = max(0, (nw - crop_size) // 2)
    return resized[y0 : y0 + crop_size, x0 : x0 + crop_size]


def _iter_prefetched(items: list[Any], batch_sz: int, prep_fn: Callable[[list[Any]], Any], workers: int = 6):
    batches = [items[s : s + batch_sz] for s in range(0, len(items), batch_sz)]
    if not batches:
        return
    if len(batches) == 1:
        yield prep_fn(batches[0])
        return
    ex = ThreadPoolExecutor(max_workers=workers)
    pending: deque[Any] = deque()
    it = iter(batches)
    for _ in range(min(2, len(batches))):
        pending.append(ex.submit(prep_fn, next(it)))
    try:
        while pending:
            fut = pending.popleft()
            nxt = next(it, None)
            if nxt is not None:
                pending.append(ex.submit(prep_fn, nxt))
            yield fut.result()
    finally:
        ex.shutdown(wait=False, cancel_futures=True)


def _create_ort_session(model_path: Path, disable_mem_pattern: bool = False):
    ensure_cuda_dlls()
    import onnxruntime as ort

    ort.set_default_logger_severity(3)
    opts = ort.SessionOptions()
    opts.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_ALL
    opts.enable_mem_pattern = not disable_mem_pattern
    available = ort.get_available_providers()
    if "CUDAExecutionProvider" in available:
        cuda_opts = {
            "arena_extend_strategy": "kSameAsRequested",
            "cudnn_conv_algo_search": "HEURISTIC",
        }
        providers: list[Any] = [("CUDAExecutionProvider", cuda_opts), "CPUExecutionProvider"]
    else:
        providers = ["CPUExecutionProvider"]
    return ort.InferenceSession(str(model_path), sess_options=opts, providers=providers)


def _get_fp16_onnx_path(fp32_path: Path, cache_key: str) -> Path:
    """Convert FP32 ONNX once into cached Pure-FP16 Tensor-Core graph under data/fp16_cache/."""
    ensure_data_dirs()
    ensure_cuda_dlls()
    try:
        import onnxruntime as ort

        if "CUDAExecutionProvider" not in ort.get_available_providers():
            return fp32_path
        dst = FP16_CACHE_DIR / f"{cache_key}_fp16_v2.onnx"
        if dst.is_file() and dst.stat().st_size > 0:
            return dst
        import onnx
        from onnxruntime.transformers import float16 as ort_fp16

        m = onnx.load(str(fp32_path))
        m16 = ort_fp16.convert_float_to_float16(
            m,
            keep_io_types=True,
            op_block_list=set(ort_fp16.DEFAULT_OP_BLOCK_LIST),
        )
        tmp = dst.with_suffix(".onnx.tmp")
        tmp.unlink(missing_ok=True)
        save_ext = m16.ByteSize() > 1_800_000_000
        onnx.save(m16, str(tmp), save_as_external_data=save_ext)
        tmp.replace(dst)
        return dst
    except Exception:
        return fp32_path


def _create_ort_session_fp16(fp32_path: Path, cache_key: str, disable_mem_pattern: bool = False):
    """Try cached Pure-FP16 ORT CUDA session; fall back cleanly to FP32 on any load failure."""
    fp16_path = _get_fp16_onnx_path(fp32_path, cache_key)
    if fp16_path != fp32_path:
        try:
            return _create_ort_session(fp16_path, disable_mem_pattern=disable_mem_pattern), True
        except Exception:
            pass
    return _create_ort_session(fp32_path, disable_mem_pattern=disable_mem_pattern), False


def _cleanup_gpu() -> None:
    gc.collect()
    try:
        import torch

        if torch.cuda.is_available():
            torch.cuda.empty_cache()
            torch.cuda.ipc_collect()
    except Exception:
        pass


class PicTagEngine:
    """Runs 3-stage VRAM-safe multi-model inference on a batch of media files."""

    @property
    def mapper(self) -> TaxonomyMapper:
        return self._mapper if self._mapper is not None else get_runtime_mapper()

    def __init__(self, mapper: TaxonomyMapper | None = None) -> None:
        self._mapper = mapper
        self.peak_vram_mb = 0
        self._last_vram_ts = 0.0
        self._last_vram_mb = 0
        self._last_cb_ts = 0.0
        self._last_stage = ""
        self._chunk_label = ""
        self._chunk_items = 0
        self._global_offset = 0
        self._global_total: int | None = None

    def _report(
        self,
        cb: ProgressCallback | None,
        stage: str,
        done: int,
        total: int,
        item_name: str,
        log_msg: str | None = None,
    ) -> int:
        now = time.monotonic()
        stage_changed = stage != self._last_stage
        is_important = (log_msg is not None) or stage_changed or (total > 0 and done >= total)
        if is_important or (now - self._last_vram_ts >= 0.5):
            used_mb, _ = query_gpu_memory_mb()
            self._last_vram_ts = now
            self._last_vram_mb = used_mb
            if used_mb > self.peak_vram_mb:
                self.peak_vram_mb = used_mb
        else:
            used_mb = self._last_vram_mb

        if cb is not None and (is_important or (now - self._last_cb_ts >= 0.2)):
            self._last_cb_ts = now
            self._last_stage = stage
            display_stage = f"{self._chunk_label} · {stage}" if self._chunk_label else stage
            if self._global_total is not None and total > 0 and self._chunk_items > 0:
                if stage == "完成":
                    mapped_done = min(self._global_total, self._global_offset + self._chunk_items)
                else:
                    frac = max(0.0, min(1.0, done / float(total)))
                    mapped_done = min(self._global_total, self._global_offset + int(round(frac * self._chunk_items)))
                cb(display_stage, mapped_done, self._global_total, item_name, used_mb, log_msg)
            else:
                cb(display_stage, done, total, item_name, used_mb, log_msg)
        elif stage_changed:
            self._last_stage = stage
        return used_mb

    @staticmethod
    def _check_cancel(cancel_event: threading.Event | None) -> None:
        if cancel_event is not None and cancel_event.is_set():
            raise InterruptedError("用户已停止打标任务")

    @staticmethod
    def _decode_one_media(idx: int, p: Path) -> tuple[int, Path, DecodedMedia | None, str, str, bytes, str | None]:
        try:
            dec = decode_media(p)
            chash = sha256_file(p)
            phash = compute_perceptual_hash(dec.rep_image)
            thumb = make_thumbnail_jpeg(dec.rep_image)
            return (idx, p, dec, chash, phash, thumb, None)
        except Exception as exc:
            return (idx, p, None, "", "", b"", str(exc))

    def run_batch(
        self,
        paths: list[Path],
        config: EngineConfig | None = None,
        on_progress: ProgressCallback | None = None,
        cancel_event: threading.Event | None = None,
        chunk_label: str = "",
        global_offset: int = 0,
        global_total: int | None = None,
        on_item: Callable[[Path, TaggedItemResult | None, str], None] | None = None,
    ) -> list[TaggedItemResult]:
        cfg = config or EngineConfig()
        if not paths:
            return []

        self.peak_vram_mb = 0
        self._last_vram_ts = 0.0
        self._last_vram_mb = 0
        self._last_cb_ts = 0.0
        self._last_stage = ""
        self._chunk_label = chunk_label
        self._chunk_items = len(paths)
        self._global_offset = global_offset
        self._global_total = global_total
        try:
            return self._run_arcana_batch(paths, cfg, on_progress, cancel_event, on_item)
        finally:
            self._chunk_label = ""
            self._chunk_items = 0
            self._global_offset = 0
            self._global_total = None

    def _run_arcana_batch(
        self,
        paths: list[Path],
        cfg: EngineConfig,
        on_progress: ProgressCallback | None,
        cancel_event: threading.Event | None,
        on_item: Callable[[Path, TaggedItemResult | None, str], None] | None,
    ) -> list[TaggedItemResult]:
        from .arcana_engine import ArcanaVisualEngine
        from .media_utils import PIXEL_HASH_ALGORITHM, PIXEL_HASH_VERSION, file_revision, read_exact_evidence

        engine = ArcanaVisualEngine(mapper=self.mapper, extra_dirs=cfg.extra_model_dirs)
        total = len(paths)
        results: list[TaggedItemResult] = []
        wd_thresh = 0.28 if cfg.sensitivity == "RICH" else (0.44 if cfg.sensitivity == "CONCISE" else 0.36)
        jtp_thresh = 0.34 if cfg.sensitivity == "RICH" else (0.50 if cfg.sensitivity == "CONCISE" else 0.42)

        for idx, p in enumerate(paths):
            self._check_cancel(cancel_event)
            self._report(on_progress, "Arcana 视觉打标", idx, total, p.name)
            try:
                before = file_revision(p)
                dec = decode_media(p)
                chash, px_hash, revision = read_exact_evidence(
                    p, pixel=dec.media_type == "image" and not dec.is_animated_gif,
                )
                if revision != before:
                    raise OSError("Source changed while opening media")
                phash = compute_perceptual_hash(dec.rep_image)
                thumb = make_thumbnail_jpeg(dec.rep_image)
                b_sig = compute_block_signature(dec.rep_image)

                views = list(dec.frames)
                if cfg.long_image_crops and dec.media_type == "image" and not dec.is_animated_gif:
                    crops = extract_detail_crops(dec.rep_image)
                    if crops:
                        views.extend(crops[:3])

                inf = engine.infer_images(
                    views,
                    tier=cfg.tier,
                    wd_threshold=wd_thresh,
                    jtp_threshold=jtp_thresh,
                    enable_fortuna=cfg.enable_fortuna,
                    enable_marqo_nsfw=cfg.enable_marqo_nsfw,
                    suppressed_tags=cfg.suppressed_tags,
                    file_name=p.name,
                    is_animated_gif=dec.is_animated_gif,
                    profile=cfg.profile,
                    sensitivity=cfg.sensitivity,
                    max_tags=cfg.max_tags,
                    sampled_ms=dec.sampled_ms,
                    duration_ms=dec.duration_ms or 0,
                    source_path=p,
                )
                tags = inf["tags"]
                item_res = TaggedItemResult(
                    file_path=p,
                    display_name=p.name,
                    media_type=dec.media_type,
                    mime_type=dec.mime_type,
                    size_bytes=p.stat().st_size,
                    width=dec.width,
                    height=dec.height,
                    duration_ms=dec.duration_ms,
                    is_animated_gif=dec.is_animated_gif,
                    content_hash=chash,
                    perceptual_hash=phash,
                    thumb_jpeg=thumb,
                    tags=tags,
                    tag_confidences=inf["tag_scores"],
                    borderline_tags=[],
                    is_r18=bool(inf["is_r18"]),
                    furry_context=any(t in ("兽人", "furry", "kemono", "福瑞") for t in tags),
                    low_confidence=len(tags) < 2,
                    aesthetic_score=float(inf["aesthetic_score"]),
                    block_hash=b_sig,
                    siglip_vec=encode_float16_vector(np.asarray(inf["emb_sem"], dtype=np.float32)),
                    dinov2_vec=encode_float16_vector(np.asarray(inf["emb_vis"], dtype=np.float32)),
                    models_used=[inf["engine_id"]],
                    pixel_hash=px_hash,
                    pixel_hash_algorithm=PIXEL_HASH_ALGORITHM if px_hash else "",
                    pixel_hash_version=PIXEL_HASH_VERSION if px_hash else 0,
                    pixel_hash_content_hash=chash if px_hash else "",
                    source_revision=revision,
                    emb_sem=inf["emb_sem"],
                    emb_vis=inf["emb_vis"],
                    char_emb=inf["char_emb"],
                    engine_id=inf["engine_id"],
                    nsfw_score=float(inf["nsfw_score"]),
                    rating_review=bool(inf.get("rating_review", False)),
                    sampled_ms=inf.get("sampled_ms", dec.sampled_ms),
                    concepts=inf.get("concepts", []),
                    timed_tags=inf.get("timed_tags", []),
                    scene_vectors=inf.get("scene_vectors", b""),
                )
                results.append(item_res)
                if on_item is not None:
                    on_item(p, item_res, "")
            except InterruptedError:
                raise
            except Exception as exc:
                if on_item is not None:
                    on_item(p, None, str(exc))
        self._report(on_progress, "完成", total, total, "", log_msg=f"Arcana 打标完成：{len(results)}/{total}")
        return results

    def _run_batch_inner(
        self,
        paths: list[Path],
        cfg: EngineConfig,
        on_progress: ProgressCallback | None,
        cancel_event: threading.Event | None,
        on_item: Callable[[Path, TaggedItemResult | None, str], None] | None,
    ) -> list[TaggedItemResult]:
        total = len(paths)
        results: list[TaggedItemResult] = []

        # Step 0: Parallel decode media & compute file SHA256 / pHash / thumbnails
        max_workers = min(12, os.cpu_count() or 8, max(1, total))
        self._report(on_progress, "预处理解码", 0, total, f"并发 {max_workers} 线程...", f"并发预处理解码 ({total} 项，{max_workers} 线程)...")
        decoded_map: dict[int, tuple[Path, DecodedMedia, str, str, bytes]] = {}
        t0 = time.monotonic()
        completed = 0
        last_log_ts = t0
        executor = ThreadPoolExecutor(max_workers=max_workers)
        futures = [executor.submit(self._decode_one_media, idx, p) for idx, p in enumerate(paths)]
        try:
            for fut in as_completed(futures):
                self._check_cancel(cancel_event)
                idx, p, dec, chash, phash, thumb, err = fut.result()
                completed += 1
                if dec is None:
                    self._report(on_progress, "预处理解码", completed, total, p.name, f"跳过无法解码文件 {p.name}: {err}")
                    if on_item is not None:
                        on_item(p, None, err or "媒体解码失败")
                    continue
                decoded_map[idx] = (p, dec, chash, phash, thumb)
                now = time.monotonic()
                if completed == total or (now - last_log_ts >= 2.0):
                    last_log_ts = now
                    elapsed = max(0.01, now - t0)
                    rate = completed / elapsed
                    self._report(
                        on_progress,
                        "预处理解码",
                        completed,
                        total,
                        p.name,
                        f"预处理解码 ({completed}/{total} · {rate:.1f} 张/秒): {p.name}",
                    )
                elif completed % 20 == 0:
                    self._report(on_progress, "预处理解码", completed, total, p.name)
        except Exception:
            executor.shutdown(wait=False, cancel_futures=True)
            raise
        else:
            executor.shutdown(wait=True)

        decoded_items: list[tuple[Path, DecodedMedia, str, str, bytes]] = [decoded_map[i] for i in sorted(decoded_map)]
        if not decoded_items:
            return []

        n = len(decoded_items)
        cl_scores_all: list[dict[str, float] | None] = [None] * n
        camie_scores_all: list[dict[str, float] | None] = [None] * n
        jtp_scores_all: list[dict[str, float] | None] = [None] * n
        nude_all: list[dict[str, float]] = [{} for _ in range(n)]
        face_all: list[dict[str, Any]] = [{} for _ in range(n)]
        person_all: list[int] = [0] * n
        text_all: list[dict[str, Any]] = [{"text_ratio": 0.0, "norm_boxes": [], "pixel_boxes": []} for _ in range(n)]
        ocr_all: list[str] = [""] * n
        aes_all: list[float] = [0.0] * n
        siglip_all: list[bytes] = [b""] * n
        dinov2_all: list[bytes] = [b""] * n
        models_used_all: list[list[str]] = [[] for _ in range(n)]

        needed_dan = self.mapper.needed_danbooru
        needed_jtp = self.mapper.needed_jtp

        # Precompute crop lists for long/animated items when needed
        views_per_item: list[list[tuple[Image.Image, bool]]] = []
        for _, dec, _, _, _ in decoded_items:
            views: list[tuple[Image.Image, bool]] = [(fr, False) for fr in dec.frames]
            if cfg.long_image_crops and dec.media_type == "image" and not dec.is_animated_gif:
                w, h = dec.rep_image.size
                if max(w, h) / max(1, min(w, h)) >= 2.2:
                    for crop in extract_detail_crops(dec.rep_image):
                        views.append((crop, True))
            views_per_item.append(views)

        # ==================== STAGE 1: Main 3 Taggers (Pure-FP16 + Batched GPU Isolation) ====================
        cl_vocab: frozenset[str] | None = None
        if cfg.use_cl:
            self._check_cancel(cancel_event)
            self._report(on_progress, "Stage 1 · CL Tagger v2", 0, n, "加载模型...", "加载 CL Tagger v2 (Pure-FP16 CUDA)...")
            cl_map_path = MODELS_DIR / "cl_tagger_v2/cl_tagger_1_02/tag_mapping.json"
            cl_onnx = MODELS_DIR / "cl_tagger_v2/cl_tagger_1_02/model_optimized.onnx"
            cl_raw = json.loads(cl_map_path.read_text(encoding="utf-8"))
            cl_names = [cl_raw[str(i)]["tag"] for i in range(len(cl_raw))]
            cl_vocab = frozenset(cl_names)
            cl_keep_idx = [idx for idx, t in enumerate(cl_names) if t in needed_dan]
            cl_keep_arr = np.asarray(cl_keep_idx, dtype=np.int32)
            cl_keep_names = [cl_names[idx] for idx in cl_keep_idx]

            sess, is_fp16 = _create_ort_session_fp16(cl_onnx, "cl_v2")
            inp_name = sess.get_inputs()[0].name
            self._report(
                on_progress,
                "Stage 1 · CL Tagger v2",
                0,
                n,
                "就绪",
                f"CL Tagger v2 Provider: {sess.get_providers()[0]} ({'FP16' if is_fp16 else 'FP32'} B=4)",
            )
            cl_tasks = [
                (i, is_crop, view_im, decoded_items[i][0].name)
                for i in range(n)
                for (view_im, is_crop) in views_per_item[i]
            ]

            def _prep_cl(batch: list[Any]) -> tuple[list[tuple[int, bool, str]], np.ndarray]:
                imgs_bgr = [
                    _cv2_pad_square(v_im, 448, (255, 255, 255))[:, :, ::-1]
                    for _, _, v_im, _ in batch
                ]
                arr = np.stack(imgs_bgr, axis=0).astype(np.float32)
                arr *= np.float32(1.0 / 127.5)
                arr -= np.float32(1.0)
                x = np.ascontiguousarray(arr.transpose(0, 3, 1, 2))
                return [(idx, is_c, nm) for idx, is_c, _, nm in batch], x

            cl_full_list: list[dict[str, float]] = [{} for _ in range(n)]
            cl_crops_list: list[list[dict[str, float]]] = [[] for _ in range(n)]
            try:
                done_views = 0
                total_views = max(1, len(cl_tasks))
                for meta_batch, x_batch in _iter_prefetched(cl_tasks, 4, _prep_cl, workers=6):
                    self._check_cancel(cancel_event)
                    logits = sess.run(None, {inp_name: x_batch})[0]
                    probs = _sigmoid(logits)
                    sub = probs[:, cl_keep_arr]
                    for b, (item_i, is_crop, _) in enumerate(meta_batch):
                        row = sub[b]
                        nz = np.flatnonzero(row >= 0.04)
                        sc = {cl_keep_names[int(j)]: float(row[int(j)]) for j in nz}
                        if is_crop:
                            cl_crops_list[item_i].append(sc)
                        else:
                            dst = cl_full_list[item_i]
                            for k, v in sc.items():
                                if v > dst.get(k, 0.0):
                                    dst[k] = v
                    done_views += len(meta_batch)
                    approx_done = min(n, int(round(done_views * n / float(total_views))))
                    self._report(on_progress, "Stage 1 · CL Tagger v2", approx_done, n, meta_batch[-1][2])
                for i in range(n):
                    fs = cl_full_list[i]
                    if cl_crops_list[i]:
                        fs = merge_multi_crop_scores(fs, cl_crops_list[i])
                    cl_scores_all[i] = fs
                    models_used_all[i].append("CL_v2")
            finally:
                del sess
                _cleanup_gpu()
                self._report(on_progress, "Stage 1 · CL Tagger v2", n, n, "已释放显存")

        camie_vocab: frozenset[str] | None = None
        if cfg.use_camie:
            self._check_cancel(cancel_event)
            self._report(on_progress, "Stage 1 · Camie Tagger v2", 0, n, "加载模型...", "加载 Camie Tagger v2 (Pure-FP16 CUDA)...")
            cm_path = MODELS_DIR / "camie_tagger_v2/camie-tagger-v2-metadata.json"
            cm_onnx = MODELS_DIR / "camie_tagger_v2/camie-tagger-v2.onnx"
            cm = json.loads(cm_path.read_text(encoding="utf-8"))
            idx2tag = cm["dataset_info"]["tag_mapping"]["idx_to_tag"]
            camie_names = [idx2tag[str(i)] for i in range(len(idx2tag))]
            camie_vocab = frozenset(camie_names)
            camie_keep_idx = [idx for idx, t in enumerate(camie_names) if t in needed_dan]
            camie_keep_arr = np.asarray(camie_keep_idx, dtype=np.int32)
            camie_keep_names = [camie_names[idx] for idx in camie_keep_idx]
            mean_cm = np.array([0.485, 0.456, 0.406], dtype=np.float32) * np.float32(255.0)
            inv_std_cm = np.float32(1.0) / (np.array([0.229, 0.224, 0.225], dtype=np.float32) * np.float32(255.0))

            sess, is_fp16 = _create_ort_session_fp16(cm_onnx, "camie_v2")
            inp_name = sess.get_inputs()[0].name
            self._report(
                on_progress,
                "Stage 1 · Camie Tagger v2",
                0,
                n,
                "就绪",
                f"Camie Tagger v2 Provider: {sess.get_providers()[0]} ({'FP16' if is_fp16 else 'FP32'} B=4)",
            )
            cm_tasks = [
                (i, is_crop, view_im, decoded_items[i][0].name)
                for i in range(n)
                for (view_im, is_crop) in views_per_item[i]
            ]

            def _prep_camie(batch: list[Any]) -> tuple[list[tuple[int, bool, str]], np.ndarray]:
                imgs_rgb = [_cv2_pad_square(v_im, 512, (124, 116, 104)) for _, _, v_im, _ in batch]
                arr = np.stack(imgs_rgb, axis=0).astype(np.float32)
                arr -= mean_cm
                arr *= inv_std_cm
                x = np.ascontiguousarray(arr.transpose(0, 3, 1, 2))
                return [(idx, is_c, nm) for idx, is_c, _, nm in batch], x

            cm_full_list: list[dict[str, float]] = [{} for _ in range(n)]
            cm_crops_list: list[list[dict[str, float]]] = [[] for _ in range(n)]
            try:
                done_views = 0
                total_views = max(1, len(cm_tasks))
                for meta_batch, x_batch in _iter_prefetched(cm_tasks, 4, _prep_camie, workers=6):
                    self._check_cancel(cancel_event)
                    refined_logits = sess.run(["refined_predictions"], {inp_name: x_batch})[0]
                    probs = _sigmoid(refined_logits)
                    sub = probs[:, camie_keep_arr]
                    for b, (item_i, is_crop, _) in enumerate(meta_batch):
                        row = sub[b]
                        nz = np.flatnonzero(row >= 0.04)
                        sc = {camie_keep_names[int(j)]: float(row[int(j)]) for j in nz}
                        if is_crop:
                            cm_crops_list[item_i].append(sc)
                        else:
                            dst = cm_full_list[item_i]
                            for k, v in sc.items():
                                if v > dst.get(k, 0.0):
                                    dst[k] = v
                    done_views += len(meta_batch)
                    approx_done = min(n, int(round(done_views * n / float(total_views))))
                    self._report(on_progress, "Stage 1 · Camie Tagger v2", approx_done, n, meta_batch[-1][2])
                for i in range(n):
                    fs = cm_full_list[i]
                    if cm_crops_list[i]:
                        fs = merge_multi_crop_scores(fs, cm_crops_list[i])
                    camie_scores_all[i] = fs
                    models_used_all[i].append("Camie_v2")
            finally:
                del sess
                _cleanup_gpu()
                self._report(on_progress, "Stage 1 · Camie Tagger v2", n, n, "已释放显存")

        if cfg.use_jtp3:
            self._check_cancel(cancel_event)
            self._report(on_progress, "Stage 1 · JTP-3 Hydra", 0, n, "加载模型...", "加载 JTP-3 Hydra (Pure-FP16 CUDA)...")
            import torch
            from safetensors import safe_open

            jtp_dir = MODELS_DIR / "jtp3_hydra"
            jtp_tags: list[str] = []
            jtp_imps: list[list[str]] = []
            with (jtp_dir / "tags.csv").open("r", encoding="utf-8") as f:
                for row in csv.DictReader(f):
                    jtp_tags.append(row["tag"])
                    jtp_imps.append(row["implications"].split() if row.get("implications") else [])
            jtp_keep_idx = [idx for idx, t in enumerate(jtp_tags) if t in needed_jtp]
            jtp_keep_arr = np.asarray(jtp_keep_idx, dtype=np.int32)
            jtp_keep_names = [jtp_tags[idx] for idx in jtp_keep_idx]
            jtp_keep_imps = [
                [imp for imp in imps if imp in needed_jtp]
                for imps in jtp_imps
            ]

            with safe_open(str(jtp_dir / "pos_embed.safetensors"), framework="pt", device="cpu") as sf:
                pe_raw = sf.get_tensor("pos_embed").float()
            grid = 24  # 384 / 16
            pe = torch.nn.functional.interpolate(pe_raw.permute(0, 3, 1, 2), (grid, grid), mode="bilinear", antialias=True)
            pos_embed_padded = np.ascontiguousarray(pe.permute(0, 2, 3, 1).reshape(1, grid * grid, 1152).numpy(), dtype=np.float32)
            patch_valid = np.ones((1, grid * grid), dtype=bool)
            del pe_raw, pe

            sess, is_fp16 = _create_ort_session_fp16(jtp_dir / "jtp-3-hydra-fp32.onnx", "jtp3_hydra", disable_mem_pattern=False)
            self._report(
                on_progress,
                "Stage 1 · JTP-3 Hydra",
                0,
                n,
                "就绪",
                f"JTP-3 Hydra Provider: {sess.get_providers()[0]} ({'FP16' if is_fp16 else 'FP32'} B=1)",
            )
            jtp_tasks = [
                (i, view_im, decoded_items[i][0].name)
                for i in range(n)
                for (view_im, is_crop) in views_per_item[i]
                if not (is_crop and len(views_per_item[i]) > 2)
            ]

            def _prep_jtp(batch: list[Any]) -> tuple[int, str, np.ndarray]:
                idx, v_im, nm = batch[0]
                arr_u8 = _cv2_pad_square(v_im, 384, (0, 0, 0))
                patches = np.ascontiguousarray(
                    arr_u8.reshape(grid, 16, grid, 16, 3).transpose(0, 2, 1, 3, 4).reshape(1, grid * grid, 768)
                )
                return idx, nm, patches

            jtp_aggs: list[dict[str, float]] = [{} for _ in range(n)]
            try:
                done_views = 0
                total_views = max(1, len(jtp_tasks))
                for item_i, nm, patches in _iter_prefetched(jtp_tasks, 1, _prep_jtp, workers=4):
                    self._check_cancel(cancel_event)
                    logits = sess.run(
                        None,
                        {
                            "patches": patches,
                            "patch_valid": patch_valid,
                            "pos_embed_padded": pos_embed_padded,
                        },
                    )[0][0]
                    probs = _sigmoid(logits)
                    agg = jtp_aggs[item_i]
                    sub = probs[jtp_keep_arr]
                    for j in np.flatnonzero(sub > 0.05):
                        t_name = jtp_keep_names[int(j)]
                        val = float(sub[int(j)])
                        if val > agg.get(t_name, 0.0):
                            agg[t_name] = val
                    for hidx in np.flatnonzero(probs >= 0.35):
                        imps = jtp_keep_imps[int(hidx)]
                        if imps:
                            cand = float(probs[int(hidx)]) * 0.92
                            for imp in imps:
                                if cand > agg.get(imp, 0.0):
                                    agg[imp] = cand
                    done_views += 1
                    approx_done = min(n, int(round(done_views * n / float(total_views))))
                    self._report(on_progress, "Stage 1 · JTP-3 Hydra", approx_done, n, nm)
                for i in range(n):
                    jtp_scores_all[i] = jtp_aggs[i]
                    models_used_all[i].append("JTP-3")
            finally:
                del sess
                _cleanup_gpu()
                self._report(on_progress, "Stage 1 · JTP-3 Hydra", n, n, "已释放显存")

        # ==================== STAGE 2A: Light ONNX Detectors (Pure-FP16 + Batched CUDA) ====================
        if cfg.use_nudenet:
            self._check_cancel(cancel_event)
            self._report(on_progress, "Stage 2A · NudeNet 640m", 0, n, "加载模型...", "加载 NudeNet 640m (FP16 CUDA)...")
            sess, _ = _create_ort_session_fp16(MODELS_DIR / "nudenet/640m.onnx", "nudenet")
            inp_name = sess.get_inputs()[0].name
            explicit_idx = [7, 8, 10, 18]  # FEMALE_BREAST/GENITALIA_EXPOSED, ANUS_EXPOSED, MALE_GENITALIA_EXPOSED
            nude_tasks = [
                (i, fr, decoded_items[i][0].name)
                for i in range(n)
                for fr in decoded_items[i][1].frames
            ]

            def _prep_nude(batch: list[Any]) -> tuple[list[tuple[int, str]], np.ndarray]:
                canvases = [_cv2_letterbox_top_left(fr, 640, (114, 114, 114))[0] for _, fr, _ in batch]
                arr = np.stack(canvases, axis=0).astype(np.float32)
                arr *= np.float32(1.0 / 255.0)
                return [(idx, nm) for idx, _, nm in batch], np.ascontiguousarray(arr.transpose(0, 3, 1, 2))

            nude_accum = [
                {"explicit_max": 0.0, "feet_exposed_max": 0.0, "buttocks_exposed_max": 0.0, "armpits_exposed_max": 0.0, "belly_exposed_max": 0.0}
                for _ in range(n)
            ]
            try:
                done_fr = 0
                total_fr = max(1, len(nude_tasks))
                for meta_batch, x_batch in _iter_prefetched(nude_tasks, 8, _prep_nude, workers=4):
                    self._check_cancel(cancel_event)
                    outs = sess.run(None, {inp_name: x_batch})[0]  # [B, 22, 8400]
                    for b, (item_i, _) in enumerate(meta_batch):
                        out_b = outs[b]
                        acc = nude_accum[item_i]
                        acc["explicit_max"] = max(acc["explicit_max"], float(out_b[explicit_idx, :].max()))
                        acc["feet_exposed_max"] = max(acc["feet_exposed_max"], float(out_b[11, :].max()))
                        acc["buttocks_exposed_max"] = max(acc["buttocks_exposed_max"], float(out_b[6, :].max()))
                        acc["armpits_exposed_max"] = max(acc["armpits_exposed_max"], float(out_b[15, :].max()))
                        acc["belly_exposed_max"] = max(acc["belly_exposed_max"], float(out_b[17, :].max()))
                    done_fr += len(meta_batch)
                    approx_done = min(n, int(round(done_fr * n / float(total_fr))))
                    self._report(on_progress, "Stage 2A · NudeNet 640m", approx_done, n, meta_batch[-1][1])
                for i in range(n):
                    nude_all[i] = nude_accum[i]
                    models_used_all[i].append("NudeNet")
            finally:
                del sess
                _cleanup_gpu()

        if cfg.use_face_person:
            self._check_cancel(cancel_event)
            self._report(on_progress, "Stage 2A · 人脸与人物检测", 0, n, "加载模型...", "加载 anime_head_detect + anime_person_detect (FP16 CUDA)...")
            head_dir = MODELS_DIR / "anime_head_detect/head_detect_v2.0_s_yv11"
            head_thr = float(json.loads((head_dir / "threshold.json").read_text(encoding="utf-8"))["threshold"])
            head_sess, _ = _create_ort_session_fp16(head_dir / "model.onnx", "headdet")
            head_inp = head_sess.get_inputs()[0].name

            person_dir = MODELS_DIR / "anime_person_detect/person_detect_v1_m"
            person_thr = float(json.loads((person_dir / "threshold.json").read_text(encoding="utf-8"))["threshold"])
            person_sess, _ = _create_ort_session_fp16(person_dir / "model.onnx", "persondet")
            person_inp = person_sess.get_inputs()[0].name

            fp_tasks = [(i, decoded_items[i][1].rep_image, decoded_items[i][0].name) for i in range(n)]

            def _prep_fp(batch: list[Any]) -> tuple[list[tuple[int, int, int, str]], np.ndarray]:
                canvases = []
                metas = []
                for idx, rep, nm in batch:
                    cv_img, ow, oh, _, _ = _cv2_letterbox_top_left(rep, 640, (114, 114, 114))
                    canvases.append(cv_img)
                    metas.append((idx, ow, oh, nm))
                arr = np.stack(canvases, axis=0).astype(np.float32)
                arr *= np.float32(1.0 / 255.0)
                return metas, np.ascontiguousarray(arr.transpose(0, 3, 1, 2))

            try:
                done_fp = 0
                for meta_batch, x_batch in _iter_prefetched(fp_tasks, 8, _prep_fp, workers=4):
                    self._check_cancel(cancel_event)
                    h_outs = head_sess.run(None, {head_inp: x_batch})[0]
                    p_outs = person_sess.run(None, {person_inp: x_batch})[0]
                    for b, (item_i, ow, oh, _) in enumerate(meta_batch):
                        faces = _decode_yolo5(h_outs[b : b + 1], ow, oh, 640, head_thr)
                        if faces:
                            primary = max(faces, key=lambda bx: bx[4] * (0.7 + 0.3 * min(1.0, ((bx[2] - bx[0]) * (bx[3] - bx[1])) * 12.0)))
                            face_all[item_i] = {
                                "center_x": round((primary[0] + primary[2]) * 0.5, 4),
                                "center_y": round((primary[1] + primary[3]) * 0.5, 4),
                                "box_norm": f"{primary[0]:.4f},{primary[1]:.4f},{primary[2]:.4f},{primary[3]:.4f}",
                                "count": len(faces),
                            }
                        else:
                            face_all[item_i] = {"center_x": None, "center_y": None, "box_norm": None, "count": 0}
                        persons = _decode_yolo5(p_outs[b : b + 1], ow, oh, 640, person_thr)
                        person_all[item_i] = len(persons)
                        models_used_all[item_i].extend(["HeadDet", "PersonDet"])
                    done_fp += len(meta_batch)
                    self._report(on_progress, "Stage 2A · 人脸与人物检测", done_fp, n, meta_batch[-1][3])
            finally:
                del head_sess, person_sess
                _cleanup_gpu()

        if cfg.use_text_ocr:
            self._check_cancel(cancel_event)
            self._report(on_progress, "Stage 2A · 漫画文字区域检测", 0, n, "加载模型...", "加载 comic-text-detector (FP16 CUDA)...")
            ctd_sess, _ = _create_ort_session_fp16(MODELS_DIR / "comic_text_detector/comic-text-detector.onnx", "comic_text_det")
            ctd_inp = ctd_sess.get_inputs()[0].name
            ctd_tasks = [(i, decoded_items[i][1].rep_image, decoded_items[i][0].name) for i in range(n)]

            def _prep_ctd(batch: list[Any]) -> tuple[int, int, int, int, int, str, np.ndarray]:
                idx, rep, nm = batch[0]
                cv_img, ow, oh, nw, nh = _cv2_letterbox_top_left(rep, 1024, (0, 0, 0))
                arr = cv_img.astype(np.float32)
                arr *= np.float32(1.0 / 255.0)
                return idx, ow, oh, nw, nh, nm, np.ascontiguousarray(arr.transpose(2, 0, 1)[None])

            kernel7 = np.ones((7, 7), np.uint8)
            try:
                done_ctd = 0
                for item_i, ow, oh, nw, nh, nm, x_ctd in _iter_prefetched(ctd_tasks, 1, _prep_ctd, workers=4):
                    self._check_cancel(cancel_event)
                    _, seg, _ = ctd_sess.run(None, {ctd_inp: x_ctd})
                    seg_crop = seg[0, 0, :nh, :nw]
                    text_ratio = float((seg_crop > 0.30).mean()) if seg_crop.size > 0 else 0.0

                    norm_boxes: list[tuple[float, float, float, float]] = []
                    pixel_boxes: list[tuple[int, int, int, int]] = []
                    if text_ratio >= 0.002:
                        mask_u8 = (seg_crop > 0.35).astype(np.uint8)
                        mask_u8 = cv2.dilate(mask_u8, kernel7, iterations=1)
                        num_labels, _, stats, _ = cv2.connectedComponentsWithStats(mask_u8)
                        for lbl in range(1, num_labels):
                            bx, by, bw, bh, area = [int(v) for v in stats[lbl]]
                            if area < 180 or bw < 14 or bh < 14:
                                continue
                            x1n, y1n = max(0.0, bx / float(nw)), max(0.0, by / float(nh))
                            x2n, y2n = min(1.0, (bx + bw) / float(nw)), min(1.0, (by + bh) / float(nh))
                            norm_boxes.append((x1n, y1n, x2n, y2n))
                            px1 = max(0, int(x1n * ow) - 4)
                            py1 = max(0, int(y1n * oh) - 4)
                            px2 = min(ow, int(x2n * ow) + 4)
                            py2 = min(oh, int(y2n * oh) + 4)
                            pixel_boxes.append((px1, py1, px2, py2))

                    text_all[item_i] = {
                        "text_ratio": max(0.0, min(1.0, text_ratio)),
                        "norm_boxes": norm_boxes[:24],
                        "pixel_boxes": pixel_boxes[:12],
                    }
                    models_used_all[item_i].append("ComicTextDet")
                    done_ctd += 1
                    self._report(on_progress, "Stage 2A · 漫画文字区域检测", done_ctd, n, nm)
            finally:
                del ctd_sess
                _cleanup_gpu()

            # ==================== STAGE 2B: Fast OCR (RapidOCR CUDA + Batched FP16 Manga-OCR) ====================
            ocr_candidates: list[int] = []
            for i, (_, dec, _, _, _) in enumerate(decoded_items):
                tr = float(text_all[i]["text_ratio"])
                nb = len(text_all[i]["pixel_boxes"])
                cl_s = cl_scores_all[i] or {}
                cm_s = camie_scores_all[i] or {}
                text_cue = max(
                    cl_s.get("comic", 0.0), cl_s.get("speech_bubble", 0.0), cl_s.get("text_focus", 0.0),
                    cl_s.get("japanese_text", 0.0), cl_s.get("english_text", 0.0), cl_s.get("chinese_text", 0.0),
                    cm_s.get("comic", 0.0), cm_s.get("speech_bubble", 0.0), cm_s.get("japanese_text", 0.0),
                    cm_s.get("english_text", 0.0), cm_s.get("chinese_text", 0.0),
                )
                w_im, h_im = dec.rep_image.size
                aspect = max(w_im, h_im) / max(1, min(w_im, h_im))
                if (
                    tr >= 0.012
                    or (tr >= 0.005 and nb >= 2)
                    or (nb >= 1 and text_cue >= 0.35)
                    or (aspect >= 2.2 and tr >= 0.004)
                ):
                    ocr_candidates.append(i)

            if ocr_candidates:
                self._check_cancel(cancel_event)
                self._report(
                    on_progress,
                    "Stage 2B · 中日英 OCR",
                    0,
                    len(ocr_candidates),
                    "初始化 RapidOCR (CUDA)...",
                    f"命中 {len(ocr_candidates)}/{n} 张含文字图片，启动 RapidOCR CUDA...",
                )
                from rapidocr_onnxruntime import RapidOCR

                try:
                    rocr = RapidOCR(use_cls=False, det_use_cuda=True, rec_use_cuda=True, rec_batch_num=32)
                except Exception:
                    rocr = RapidOCR(use_cls=False)
                vertical_crops: list[tuple[int, Image.Image]] = []
                try:
                    for pos, idx in enumerate(ocr_candidates):
                        self._check_cancel(cancel_event)
                        p, dec, _, _, _ = decoded_items[idx]
                        self._report(on_progress, "Stage 2B · RapidOCR", pos, len(ocr_candidates), p.name)
                        rep = dec.rep_image
                        res, _ = rocr(np.asarray(rep))
                        lines: list[str] = []
                        if res:
                            for det_item in res:
                                txt = str(det_item[1]).strip()
                                score = float(det_item[2]) if len(det_item) > 2 else 1.0
                                if txt and score >= 0.55 and txt not in lines:
                                    lines.append(txt)
                            models_used_all[idx].append("RapidOCR")
                        ocr_all[idx] = " | ".join(lines)[:400]

                        cl_s = cl_scores_all[idx] or {}
                        cm_s = camie_scores_all[idx] or {}
                        has_jp_comic = (
                            max(cl_s.get("japanese_text", 0.0), cm_s.get("japanese_text", 0.0)) >= 0.30
                            or max(cl_s.get("comic", 0.0), cm_s.get("comic", 0.0)) >= 0.40
                            or max(cl_s.get("monochrome", 0.0), cm_s.get("monochrome", 0.0)) >= 0.50
                            or max(cl_s.get("speech_bubble", 0.0), cm_s.get("speech_bubble", 0.0)) >= 0.35
                        )
                        added_v = 0
                        for px1, py1, px2, py2 in text_all[idx]["pixel_boxes"]:
                            bw_box = px2 - px1
                            bh_box = py2 - py1
                            area_box = bw_box * bh_box
                            if bw_box < 18 or area_box < 500 or bh_box <= bw_box * 1.2:
                                continue
                            if has_jp_comic or (len(ocr_all[idx]) < 3 and bh_box > bw_box * 1.35 and area_box >= 800):
                                vertical_crops.append((idx, rep.crop((px1, py1, px2, py2))))
                                added_v += 1
                                if added_v >= 4:
                                    break
                finally:
                    del rocr
                    _cleanup_gpu()

                if vertical_crops:
                    self._check_cancel(cancel_event)
                    self._report(
                        on_progress,
                        "Stage 2B · Manga-OCR",
                        0,
                        len(vertical_crops),
                        "加载 Manga-OCR (FP16 CUDA)...",
                        f"检测到 {len(vertical_crops)} 处漫画竖排对白框，批量 FP16 Manga-OCR...",
                    )
                    import torch
                    from transformers import AutoTokenizer, ViTImageProcessor
                    from manga_ocr.ocr import MangaOcrModel, post_process

                    m_dir = str(MODELS_DIR / "manga_ocr")
                    device = "cuda" if torch.cuda.is_available() else "cpu"
                    m_dtype = torch.float16 if device == "cuda" else torch.float32
                    m_proc = ViTImageProcessor.from_pretrained(m_dir)
                    m_tok = AutoTokenizer.from_pretrained(m_dir, tokenizer_type="bert-japanese")
                    m_model = MangaOcrModel.from_pretrained(m_dir).to(device=device, dtype=m_dtype).eval()
                    try:
                        manga_lines_by_item: dict[int, list[str]] = {}
                        mbatch_sz = 32
                        for start in range(0, len(vertical_crops), mbatch_sz):
                            self._check_cancel(cancel_event)
                            end = min(len(vertical_crops), start + mbatch_sz)
                            self._report(
                                on_progress,
                                "Stage 2B · Manga-OCR",
                                start,
                                len(vertical_crops),
                                decoded_items[vertical_crops[start][0]][0].name,
                            )
                            batch_crops = [vertical_crops[k][1].convert("L").convert("RGB") for k in range(start, end)]
                            with torch.inference_mode():
                                pv = m_proc(images=batch_crops, return_tensors="pt").pixel_values.to(device=device, dtype=m_dtype)
                                gen_ids = m_model.generate(pv, max_length=64)
                            raw_texts = m_tok.batch_decode(gen_ids, skip_special_tokens=True)
                            for off, raw_t in enumerate(raw_texts):
                                idx_item = vertical_crops[start + off][0]
                                txt = post_process(str(raw_t)).strip()
                                if txt and len(txt) >= 2:
                                    bucket = manga_lines_by_item.setdefault(idx_item, [])
                                    if txt not in bucket:
                                        bucket.append(txt)
                        for idx_item, mlines in manga_lines_by_item.items():
                            merged = " | ".join(mlines)
                            if ocr_all[idx_item]:
                                ocr_all[idx_item] = f"{merged} // {ocr_all[idx_item]}"[:400]
                            else:
                                ocr_all[idx_item] = merged[:400]
                            models_used_all[idx_item].append("Manga-OCR")
                    finally:
                        del m_model, m_proc, m_tok
                        _cleanup_gpu()

        # ==================== STAGE 2C: Waifu Scorer v4 (Fast GPU FP16 B=32) ====================
        if cfg.use_waifu:
            self._check_cancel(cancel_event)
            self._report(on_progress, "Stage 2C · Waifu Scorer v4", 0, n, "加载模型...", "加载 Waifu Scorer v4 (FP16 CUDA B=32)...")
            import torch
            import torch.nn as nn
            from safetensors import safe_open
            from transformers import CLIPModel

            device = "cuda" if torch.cuda.is_available() else "cpu"
            clip_dtype = torch.float16 if device == "cuda" else torch.float32
            w_dir = MODELS_DIR / "waifu_scorer_v4"
            clip_dir = str(w_dir / "backbone")
            clip_model = CLIPModel.from_pretrained(clip_dir, local_files_only=True, torch_dtype=clip_dtype).to(device).eval()

            sd = {}
            with safe_open(str(w_dir / "model.safetensors"), framework="pt", device="cpu") as sf:
                for k in sf.keys():
                    sd[k] = sf.get_tensor(k)
            mlp = nn.Sequential(
                nn.Linear(768, 2048), nn.ReLU(), nn.BatchNorm1d(2048), nn.Dropout(0.2),
                nn.Linear(2048, 512), nn.ReLU(), nn.BatchNorm1d(512), nn.Dropout(0.2),
                nn.Linear(512, 256), nn.ReLU(), nn.BatchNorm1d(256), nn.Dropout(0.2),
                nn.Linear(256, 128), nn.ReLU(), nn.BatchNorm1d(128), nn.Dropout(0.2),
                nn.Linear(128, 32), nn.ReLU(),
                nn.Linear(32, 1),
            )
            mlp.load_state_dict({k.replace("layers.", ""): v for k, v in sd.items()})
            mlp.to(device).eval()
            mean_w = torch.tensor([0.48145466, 0.4578275, 0.40821073], device=device, dtype=clip_dtype).view(1, 3, 1, 1) * 255.0
            std_w = torch.tensor([0.26862954, 0.26130258, 0.27577711], device=device, dtype=clip_dtype).view(1, 3, 1, 1) * 255.0
            w_tasks = [(i, decoded_items[i][1].rep_image, decoded_items[i][0].name) for i in range(n)]

            def _prep_waifu(batch: list[Any]) -> tuple[list[int], str, np.ndarray]:
                arr = np.stack([_cv2_shortest_crop(rep, 224, 224) for _, rep, _ in batch], axis=0)
                return [idx for idx, _, _ in batch], batch[-1][2], np.ascontiguousarray(arr)

            try:
                done_w = 0
                for idxs, last_nm, batch_u8 in _iter_prefetched(w_tasks, 32, _prep_waifu, workers=4):
                    self._check_cancel(cancel_event)
                    with torch.inference_mode():
                        px = torch.from_numpy(batch_u8).to(device=device, dtype=clip_dtype).permute(0, 3, 1, 2)
                        px = (px - mean_w) / std_w
                        feats = clip_model.get_image_features(pixel_values=px).float()
                        feats = feats / feats.norm(dim=-1, keepdim=True).clamp_min(1e-8)
                        logits = mlp(feats).squeeze(-1)
                        scores = (torch.sigmoid(logits) * 9.0 + 1.0).clamp(1.0, 10.0).tolist()
                    for item_i, sc_val in zip(idxs, scores):
                        aes_all[item_i] = round(float(sc_val), 3)
                        models_used_all[item_i].append("WaifuScorerV4")
                    done_w += len(idxs)
                    self._report(on_progress, "Stage 2C · Waifu Scorer v4", done_w, n, last_nm)
            finally:
                del clip_model, mlp, sd
                _cleanup_gpu()

        # ==================== STAGE 2D: SigLIP 2 & DINOv2 (Fast GPU FP16 B=32) ====================
        if cfg.use_siglip2:
            self._check_cancel(cancel_event)
            self._report(on_progress, "Stage 2D · SigLIP 2 语义向量", 0, n, "加载模型...", "加载 SigLIP 2 Base 256 (FP16 CUDA B=32)...")
            import torch
            from transformers import AutoModel

            device = "cuda" if torch.cuda.is_available() else "cpu"
            s_dtype = torch.float16 if device == "cuda" else torch.float32
            s_dir = str(MODELS_DIR / "siglip2_base_256")
            sig_model = AutoModel.from_pretrained(s_dir, local_files_only=True, torch_dtype=s_dtype).to(device).eval()
            s_tasks = [(i, decoded_items[i][1].rep_image, decoded_items[i][0].name) for i in range(n)]

            def _prep_siglip(batch: list[Any]) -> tuple[list[int], str, np.ndarray]:
                imgs = []
                for _, rep, _ in batch:
                    a = np.asarray(rep)
                    if a.ndim == 2:
                        a = cv2.cvtColor(a, cv2.COLOR_GRAY2RGB)
                    elif a.shape[2] == 4:
                        a = a[:, :, :3]
                    imgs.append(a if (a.shape[0] == 256 and a.shape[1] == 256) else cv2.resize(a, (256, 256), interpolation=cv2.INTER_LINEAR))
                return [idx for idx, _, _ in batch], batch[-1][2], np.ascontiguousarray(np.stack(imgs, axis=0))

            try:
                done_s = 0
                for idxs, last_nm, batch_u8 in _iter_prefetched(s_tasks, 32, _prep_siglip, workers=4):
                    self._check_cancel(cancel_event)
                    with torch.inference_mode():
                        px = torch.from_numpy(batch_u8).to(device=device, dtype=s_dtype).permute(0, 3, 1, 2)
                        px = px * (1.0 / 127.5) - 1.0
                        vecs = sig_model.get_image_features(pixel_values=px).float().cpu().numpy()
                    for off, item_i in enumerate(idxs):
                        siglip_all[item_i] = encode_float16_vector(vecs[off], normalize=True)
                        models_used_all[item_i].append("SigLIP2")
                    done_s += len(idxs)
                    self._report(on_progress, "Stage 2D · SigLIP 2 语义向量", done_s, n, last_nm)
            finally:
                del sig_model
                _cleanup_gpu()

        if cfg.use_dinov2:
            self._check_cancel(cancel_event)
            self._report(on_progress, "Stage 2D · DINOv2 视觉指纹", 0, n, "加载模型...", "加载 DINOv2 Base (FP16 CUDA B=32)...")
            import torch
            from transformers import AutoModel

            device = "cuda" if torch.cuda.is_available() else "cpu"
            d_dtype = torch.float16 if device == "cuda" else torch.float32
            d_dir = str(MODELS_DIR / "dinov2_base")
            dino_model = AutoModel.from_pretrained(d_dir, local_files_only=True, torch_dtype=d_dtype).to(device).eval()
            mean_d = torch.tensor([0.485, 0.456, 0.406], device=device, dtype=d_dtype).view(1, 3, 1, 1) * 255.0
            std_d = torch.tensor([0.229, 0.224, 0.225], device=device, dtype=d_dtype).view(1, 3, 1, 1) * 255.0
            d_tasks = [(i, decoded_items[i][1].rep_image, decoded_items[i][0].name) for i in range(n)]

            def _prep_dino(batch: list[Any]) -> tuple[list[int], str, np.ndarray]:
                arr = np.stack([_cv2_shortest_crop(rep, 256, 224) for _, rep, _ in batch], axis=0)
                return [idx for idx, _, _ in batch], batch[-1][2], np.ascontiguousarray(arr)

            try:
                done_d = 0
                for idxs, last_nm, batch_u8 in _iter_prefetched(d_tasks, 32, _prep_dino, workers=4):
                    self._check_cancel(cancel_event)
                    with torch.inference_mode():
                        px = torch.from_numpy(batch_u8).to(device=device, dtype=d_dtype).permute(0, 3, 1, 2)
                        px = (px - mean_d) / std_d
                        vecs = dino_model(pixel_values=px).last_hidden_state[:, 0].float().cpu().numpy()
                    for off, item_i in enumerate(idxs):
                        dinov2_all[item_i] = encode_float16_vector(vecs[off], normalize=True)
                        models_used_all[item_i].append("DINOv2")
                    done_d += len(idxs)
                    self._report(on_progress, "Stage 2D · DINOv2 视觉指纹", done_d, n, last_nm)
            finally:
                del dino_model
                _cleanup_gpu()

        # ==================== FUSE STAGE 1+2 SCORES INTO PURE-CHINESE TAGS ====================
        prelim_maps = []
        low_conf_indices: list[int] = []
        for i, (p, dec, _, _, _) in enumerate(decoded_items):
            fused = fuse_danbooru_scores(
                cl_scores_all[i],
                camie_scores_all[i],
                cl_vocab=cl_vocab,
                camie_vocab=camie_vocab,
            )
            apply_nude_detections(fused, nude_all[i])
            res = self.mapper.map_scores(
                scores=fused,
                jtp_scores=jtp_scores_all[i],
                file_name=p.name,
                is_animated_gif=dec.is_animated_gif,
                nude_explicit_max=float(nude_all[i].get("explicit_max", 0.0)),
                profile=cfg.profile,
                sensitivity=cfg.sensitivity,
                max_tags=cfg.max_tags,
                include_character_tags=cfg.include_character_tags,
            )
            prelim_maps.append((fused, res))
            w, h = dec.rep_image.size
            is_long = max(w, h) / max(1, min(w, h)) >= 2.2
            if res.low_confidence or is_long:
                low_conf_indices.append(i)

        # ==================== STAGE 3: Optional Qwen3-VL-4B GGUF Fallback ====================
        vlm_extra_tags: dict[int, list[str]] = {}
        if cfg.use_vlm_fallback and low_conf_indices:
            self._check_cancel(cancel_event)
            vlm_extra_tags = self._run_optional_vlm(
                indices=low_conf_indices,
                decoded_items=decoded_items,
                cfg=cfg,
                on_progress=on_progress,
                cancel_event=cancel_event,
            )

        # ==================== FINAL ASSEMBLY ====================
        for i, (p, dec, chash, phash, thumb) in enumerate(decoded_items):
            self._check_cancel(cancel_event)
            fused, res = prelim_maps[i]
            extra_vlm = vlm_extra_tags.get(i, [])
            vlm_used = bool(extra_vlm)
            if extra_vlm:
                res = self.mapper.map_scores(
                    scores=fused,
                    jtp_scores=jtp_scores_all[i],
                    file_name=p.name,
                    is_animated_gif=dec.is_animated_gif,
                    nude_explicit_max=float(nude_all[i].get("explicit_max", 0.0)),
                    profile=cfg.profile,
                    sensitivity=cfg.sensitivity,
                    max_tags=cfg.max_tags,
                    include_character_tags=cfg.include_character_tags,
                    extra_vlm_tags=extra_vlm,
                )
                models_used_all[i].append("Qwen3-VL-4B")

            blk_hash = compute_block_signature(dec.rep_image, text_all[i]["norm_boxes"])
            finfo = face_all[i]
            try:
                file_size = p.stat().st_size
            except OSError as exc:
                if on_item is not None:
                    on_item(p, None, f"源文件无法读取：{exc}")
                continue
            item_result = TaggedItemResult(
                file_path=p,
                display_name=p.name,
                media_type=dec.media_type,
                mime_type=dec.mime_type,
                size_bytes=file_size,
                width=dec.width,
                height=dec.height,
                duration_ms=dec.duration_ms,
                is_animated_gif=dec.is_animated_gif,
                content_hash=chash,
                perceptual_hash=phash,
                thumb_jpeg=thumb,
                tags=res.tags,
                tag_confidences=res.tag_confidences,
                borderline_tags=res.borderline,
                is_r18=res.is_r18,
                furry_context=res.furry_context,
                low_confidence=res.low_confidence,
                aesthetic_score=aes_all[i],
                face_center_x=finfo.get("center_x"),
                face_center_y=finfo.get("center_y"),
                face_box_norm=finfo.get("box_norm"),
                face_count=int(finfo.get("count") or 0),
                person_count=person_all[i],
                text_ratio=float(text_all[i]["text_ratio"]),
                ocr_text=ocr_all[i],
                block_hash=blk_hash,
                siglip_vec=siglip_all[i],
                dinov2_vec=dinov2_all[i],
                vlm_used=vlm_used,
                models_used=models_used_all[i],
                raw_top_scores=res.raw_top_scores,
                concepts=res.concepts,
                sampled_ms=dec.sampled_ms,
            )
            results.append(item_result)
            if on_item is not None:
                on_item(p, item_result, "")

        self._report(on_progress, "完成", total, total, "全部完成", f"打标完成：共 {total} 项，峰值显存 {self.peak_vram_mb} MB")
        return results

    def _run_optional_vlm(
        self,
        indices: list[int],
        decoded_items: list[tuple[Path, DecodedMedia, str, str, bytes]],
        cfg: EngineConfig,
        on_progress: ProgressCallback | None,
        cancel_event: threading.Event | None,
    ) -> dict[int, list[str]]:
        """Run Qwen3-VL-4B-Instruct GGUF only if a local runtime (`llama-server` or Ollama) exists."""
        endpoint = cfg.vlm_endpoint.strip()
        proc: subprocess.Popen[str] | None = None
        model_name = "qwen3-vl-4b"

        if not endpoint:
            llama_bin = cfg.llama_server_path.strip() or find_llama_server()
            gguf = MODELS_DIR / "qwen3_vl_4b_gguf/Qwen3VL-4B-Instruct-Q4_K_M.gguf"
            mmproj = MODELS_DIR / "qwen3_vl_4b_gguf/mmproj-Qwen3VL-4B-Instruct-F16.gguf"
            if llama_bin and Path(llama_bin).is_file() and gguf.is_file() and mmproj.is_file():
                self._report(
                    on_progress,
                    "Stage 3 · Qwen3-VL-4B 补标",
                    0,
                    len(indices),
                    "启动 llama-server...",
                    f"启动本地 llama-server 对 {len(indices)} 张长图/低置信度图补标...",
                )
                port = 18766
                proc = subprocess.Popen(
                    [
                        llama_bin,
                        "-m", str(gguf),
                        "--mmproj", str(mmproj),
                        "--host", "127.0.0.1",
                        "--port", str(port),
                        "-ngl", "99",
                        "-c", "2048",
                    ],
                    stdout=subprocess.DEVNULL,
                    stderr=subprocess.DEVNULL,
                    text=True,
                )
                endpoint = f"http://127.0.0.1:{port}/v1/chat/completions"
                for _ in range(45):
                    if cancel_event is not None and cancel_event.is_set():
                        proc.terminate()
                        raise InterruptedError("用户已停止打标任务")
                    try:
                        with urllib.request.urlopen(f"http://127.0.0.1:{port}/health", timeout=0.6) as r:
                            if r.status == 200:
                                break
                    except Exception:
                        time.sleep(0.5)
            elif check_ollama_alive():
                endpoint = "http://127.0.0.1:11434/v1/chat/completions"
                try:
                    with urllib.request.urlopen("http://127.0.0.1:11434/api/tags", timeout=1.0) as r:
                        tags_data = json.loads(r.read().decode("utf-8"))
                    models = [m.get("name", "") for m in tags_data.get("models", [])]
                    match = next((m for m in models if "qwen" in m.lower() and "vl" in m.lower()), None)
                    if match:
                        model_name = match
                    else:
                        endpoint = ""
                except Exception:
                    endpoint = ""

        if not endpoint:
            self._report(
                on_progress,
                "Stage 3 · Qwen3-VL-4B",
                len(indices),
                len(indices),
                "跳过",
                f"Stage 3 Qwen3-VL-4B GGUF 权重已就绪（{len(indices)} 项长图/低置信度图待补标），"
                "但本机未检测到 llama-server.exe 或 Ollama 视觉模型，已优雅跳过。",
            )
            return {}

        out: dict[int, list[str]] = {}
        try:
            prompt = (
                "请仔细观察这张动漫/兽人/插画作品，给出8到14个简洁准确的中文视觉标签（如：兽人、红头发、束缚、白丝、双马尾、户外、夜景），"
                "仅输出JSON数组，例如 [\"标签1\", \"标签2\"]，不要输出解释。"
            )
            for pos, idx in enumerate(indices):
                self._check_cancel(cancel_event)
                p, dec, _, _, _ = decoded_items[idx]
                self._report(on_progress, "Stage 3 · Qwen3-VL-4B", pos, len(indices), p.name)
                jpg = make_thumbnail_jpeg(dec.rep_image, max_side=768, quality=88)
                b64 = base64.b64encode(jpg).decode("ascii")
                payload = json.dumps(
                    {
                        "model": model_name,
                        "messages": [
                            {
                                "role": "user",
                                "content": [
                                    {"type": "text", "text": prompt},
                                    {"type": "image_url", "image_url": {"url": f"data:image/jpeg;base64,{b64}"}},
                                ],
                            }
                        ],
                        "temperature": 0.1,
                        "max_tokens": 180,
                    }
                ).encode("utf-8")
                req = urllib.request.Request(endpoint, data=payload, headers={"Content-Type": "application/json"})
                with urllib.request.urlopen(req, timeout=30.0) as resp:
                    body = json.loads(resp.read().decode("utf-8"))
                content = body["choices"][0]["message"]["content"].strip()
                lbr, rbr = content.find("["), content.rfind("]")
                if lbr != -1 and rbr > lbr:
                    arr = json.loads(content[lbr : rbr + 1])
                    if isinstance(arr, list):
                        out[idx] = [str(x).strip() for x in arr if str(x).strip()]
        except Exception as exc:
            self._report(on_progress, "Stage 3 · Qwen3-VL-4B", len(indices), len(indices), "跳过", f"Stage 3 VLM 调用失败已跳过: {exc}")
        finally:
            if proc is not None:
                proc.terminate()
                try:
                    proc.wait(timeout=3)
                except Exception:
                    proc.kill()
        return out
