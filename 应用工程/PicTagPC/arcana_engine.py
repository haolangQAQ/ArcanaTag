"""Unified zero-GPL Arcana ONNX inference engine for ArcanaTag PC v1.0.0."""

from __future__ import annotations

import io
import json
import threading
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import cv2
import numpy as np
from PIL import Image

from .config import DEPTH_CACHE_DIR, ensure_cuda_dlls, ensure_data_dirs, resolve_model_file
from .taxonomy_mapper import TaxonomyMapper

_IMAGENET_MEAN = np.array([0.485, 0.456, 0.406], dtype=np.float32).reshape(1, 3, 1, 1)
_IMAGENET_STD = np.array([0.229, 0.224, 0.225], dtype=np.float32).reshape(1, 3, 1, 1)


def _sigmoid(x: np.ndarray) -> np.ndarray:
    x_clip = np.clip(x, -40.0, 40.0)
    return 1.0 / (1.0 + np.exp(-x_clip))


def _l2_normalize(v: np.ndarray) -> np.ndarray:
    v = np.asarray(v, dtype=np.float32).reshape(-1)
    n = float(np.linalg.norm(v.astype(np.float64)))
    if n > 1e-8:
        v = v / n
    return v


def _create_ort_session(model_path: Path):
    ensure_cuda_dlls()
    import onnxruntime as ort

    ort.set_default_logger_severity(3)
    opts = ort.SessionOptions()
    opts.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_ALL
    available = ort.get_available_providers()
    if "CUDAExecutionProvider" in available:
        providers: list[Any] = [
            ("CUDAExecutionProvider", {"arena_extend_strategy": "kSameAsRequested", "cudnn_conv_algo_search": "HEURISTIC"}),
            "CPUExecutionProvider",
        ]
    else:
        providers = ["CPUExecutionProvider"]
    try:
        return ort.InferenceSession(str(model_path), sess_options=opts, providers=providers)
    except Exception:
        return ort.InferenceSession(str(model_path), sess_options=opts, providers=["CPUExecutionProvider"])


def _preprocess_imagenet_nchw(images: list[Image.Image], size: int) -> np.ndarray:
    batch = np.empty((len(images), 3, size, size), dtype=np.float32)
    for i, im in enumerate(images):
        rgb = im.convert("RGB") if im.mode != "RGB" else im
        arr = np.asarray(rgb, dtype=np.uint8)
        if arr.shape[0] != size or arr.shape[1] != size:
            arr = cv2.resize(arr, (size, size), interpolation=cv2.INTER_AREA if max(arr.shape[:2]) > size else cv2.INTER_CUBIC)
        chw = arr.transpose(2, 0, 1).astype(np.float32) / 255.0
        batch[i] = chw
    return (batch - _IMAGENET_MEAN[0]) / _IMAGENET_STD[0]


@dataclass
class ArcanaTagIndex:
    wd_tags: list[tuple[str, bool, int]]  # (name, enabled, category)
    wd_r18_indices: list[int]
    jtp_tags: list[tuple[str, str]]  # (name, category)


class ArcanaVisualEngine:
    """Runs Arcana-Mondo (512), Arcana-Matto (448), or Arcana-Matto Lite (384) + optional Fortuna & Marqo NSFW."""

    TIER_CONFIGS: dict[str, tuple[tuple[str, ...], int, str]] = {
        "mondo": (("arcana_mondo_v2_q8.onnx", "Arcana-Mondo-v2-512-Q8.onnx"), 512, "arcana-mondo-v2-512"),
        "matto": (("Arcana-Matto-v1-448-Q8.onnx", "arcana_matto_v1_448_q8.onnx"), 448, "arcana-matto-v1-448"),
        "matto_fortuna": (("Arcana-Matto-v1-448-Q8.onnx", "arcana_matto_v1_448_q8.onnx"), 448, "arcana-matto-v1-448+fortuna"),
        "matto_lite": (("Arcana-Matto-Lite-v2.1-384-Q8.onnx",), 384, "arcana-matto-lite-384"),
    }

    def __init__(self, mapper: TaxonomyMapper | None = None, extra_dirs: list[str | Path] | None = None) -> None:
        self.mapper = mapper or TaxonomyMapper()
        self.extra_dirs = extra_dirs or []
        self._lock = threading.Lock()
        self._sessions: dict[str, Any] = {}
        self._tag_index: ArcanaTagIndex | None = None

    def _load_tag_index(self) -> ArcanaTagIndex:
        if self._tag_index is not None:
            return self._tag_index
        wd_path = resolve_model_file(("pictag_v322_wd_tags.json",), extra_dirs=self.extra_dirs)
        jtp_path = resolve_model_file(("pictag_v322_jtp_tags.json",), extra_dirs=self.extra_dirs)
        wd_tags: list[tuple[str, bool, int]] = []
        wd_r18: list[int] = []
        if wd_path and wd_path.is_file():
            data = json.loads(wd_path.read_text(encoding="utf-8"))
            wd_r18 = [int(x) for x in (data.get("r18") or [])]
            for row in data.get("tags") or []:
                if isinstance(row, list) and len(row) >= 3:
                    wd_tags.append((str(row[0]), bool(row[1]), int(row[2])))
        jtp_tags: list[tuple[str, str]] = []
        if jtp_path and jtp_path.is_file():
            data = json.loads(jtp_path.read_text(encoding="utf-8"))
            for row in data.get("tags") or []:
                if isinstance(row, list) and len(row) >= 2:
                    jtp_tags.append((str(row[0]), str(row[1])))
        self._tag_index = ArcanaTagIndex(wd_tags=wd_tags, wd_r18_indices=wd_r18, jtp_tags=jtp_tags)
        return self._tag_index

    def resolve_tier(self, tier: str = "auto") -> tuple[str, Path, int, str]:
        order = (
            ["mondo", "matto", "matto_lite"]
            if tier in ("auto", "", None)
            else [tier, "mondo", "matto", "matto_lite"]
        )
        for key in order:
            cfg = self.TIER_CONFIGS.get(key)
            if not cfg:
                continue
            cands, size, engine_id = cfg
            fp = resolve_model_file(cands, extra_dirs=self.extra_dirs)
            if fp is not None:
                return key, fp, size, engine_id
        raise FileNotFoundError("未找到任何可用的 Arcana 视觉模型（Arcana-Mondo / Arcana-Matto / Arcana-Matto Lite）")

    def _get_session(self, key: str, path: Path):
        with self._lock:
            if key not in self._sessions:
                self._sessions[key] = _create_ort_session(path)
            return self._sessions[key]

    def _run_marqo_nsfw(self, images: list[Image.Image]) -> list[float]:
        fp = resolve_model_file(("marqo_nsfw_384_q8.onnx",), extra_dirs=self.extra_dirs)
        if fp is None or not images:
            return [0.0] * len(images)
        sess = self._get_session("marqo_nsfw", fp)
        inp_name = sess.get_inputs()[0].name
        batch_nchw = np.empty((len(images), 3, 384, 384), dtype=np.float32)
        for i, im in enumerate(images):
            rgb = im.convert("RGB") if im.mode != "RGB" else im
            arr = np.asarray(rgb.resize((384, 384), Image.Resampling.BILINEAR), dtype=np.float32).transpose(2, 0, 1)
            batch_nchw[i] = ((arr / 255.0) - 0.5) / 0.5
        logits = sess.run(None, {inp_name: batch_nchw})[0]
        # index 0 = NSFW, index 1 = SFW
        exps = np.exp(logits - np.max(logits, axis=1, keepdims=True))
        probs = exps / np.sum(exps, axis=1, keepdims=True)
        return [float(p[0]) for p in probs]

    def infer_images(
        self,
        images: list[Image.Image],
        tier: str = "auto",
        wd_threshold: float = 0.36,
        jtp_threshold: float = 0.42,
        enable_fortuna: bool = False,
        enable_marqo_nsfw: bool = True,
        suppressed_tags: set[str] | None = None,
        file_name: str = "",
        is_animated_gif: bool = False,
        profile: str = "AUTO",
        sensitivity: str = "BALANCED",
        max_tags: int = 24,
    ) -> dict[str, Any]:
        """Run visual inference over a list of views/frames for one media item and fuse outputs."""
        if not images:
            raise ValueError("images must not be empty")
        resolved_tier, model_path, input_size, engine_id = self.resolve_tier(tier)
        sess = self._get_session(f"visual:{resolved_tier}", model_path)
        tag_idx = self._load_tag_index()
        inp_name = sess.get_inputs()[0].name
        x = _preprocess_imagenet_nchw(images, input_size)
        out_names = [o.name for o in sess.get_outputs()]
        outs = sess.run(out_names, {inp_name: x})
        out_map = dict(zip(out_names, outs))

        logits_d = np.max(_sigmoid(out_map["logits_d"]), axis=0)
        logits_j = np.max(_sigmoid(out_map["logits_j"]), axis=0) if "logits_j" in out_map else np.zeros((0,), dtype=np.float32)
        if "aes" in out_map:
            raw_aes = float(np.mean(out_map["aes"]))
            aes_val = raw_aes if 1.0 <= raw_aes <= 10.0 else (1.0 + 9.0 * float(_sigmoid(np.array([raw_aes]))[0]))
        else:
            aes_val = 5.5
        emb_sem = _l2_normalize(np.mean(out_map["emb_sem"], axis=0)) if "emb_sem" in out_map else np.zeros((768,), dtype=np.float32)
        emb_vis = _l2_normalize(np.mean(out_map["emb_vis"], axis=0)) if "emb_vis" in out_map else np.zeros((1024,), dtype=np.float32)

        # Optional Fortuna decoupled adapter on Matto 448
        char_emb: list[float] | None = None
        if (enable_fortuna or resolved_tier == "matto_fortuna") and all(
            k in out_map for k in (
                "/stages/stages.2/downsample/downsample.0/Transpose_1_output_0",
                "/stages/stages.3/downsample/downsample.0/Transpose_1_output_0",
                "/stages/stages.3/blocks/blocks.2/Add_output_0",
                "/head/flatten/Flatten_output_0",
            )
        ):
            fortuna_fp = resolve_model_file(("Arcana-Fortuna-v1-Adapter-Q8.onnx",), extra_dirs=self.extra_dirs)
            if fortuna_fp is not None:
                fsess = self._get_session("fortuna", fortuna_fp)
                finps = {
                    "s2": np.mean(out_map["/stages/stages.2/downsample/downsample.0/Transpose_1_output_0"], axis=0, keepdims=True),
                    "s3": np.mean(out_map["/stages/stages.3/downsample/downsample.0/Transpose_1_output_0"], axis=0, keepdims=True),
                    "s4": np.mean(out_map["/stages/stages.3/blocks/blocks.2/Add_output_0"], axis=0, keepdims=True),
                    "pooled": np.mean(out_map["/head/flatten/Flatten_output_0"], axis=0, keepdims=True),
                }
                fouts = dict(zip([o.name for o in fsess.get_outputs()], fsess.run(None, finps)))
                if "emb_char" in fouts:
                    char_emb = _l2_normalize(fouts["emb_char"][0]).tolist()

        # Decode WD + JTP tags
        wd_scores: dict[str, float] = {}
        jtp_scores: dict[str, float] = {}
        wd_r18_prob = 0.0
        for idx in tag_idx.wd_r18_indices:
            if 0 <= idx < logits_d.shape[0]:
                wd_r18_prob = max(wd_r18_prob, float(logits_d[idx]))
        for idx, (name, enabled, _cat) in enumerate(tag_idx.wd_tags):
            if idx >= logits_d.shape[0] or not enabled:
                continue
            sc = float(logits_d[idx])
            if sc >= 0.10:
                wd_scores[name] = max(wd_scores.get(name, 0.0), sc)
        for idx, (name, _cat) in enumerate(tag_idx.jtp_tags):
            if idx >= logits_j.shape[0]:
                continue
            sc = float(logits_j[idx])
            if sc >= 0.10:
                jtp_scores[name] = max(jtp_scores.get(name, 0.0), sc)

        # Dual-path R18 fusion
        marqo_prob = max(self._run_marqo_nsfw(images)) if enable_marqo_nsfw else 0.0
        explicit_wd = max(
            wd_scores.get("explicit", 0.0),
            wd_scores.get("rating:explicit", 0.0),
            wd_r18_prob,
        )
        if explicit_wd > wd_scores.get("explicit", 0.0):
            wd_scores["explicit"] = explicit_wd
        nsfw_score = max(marqo_prob, explicit_wd)

        # Map through Chinese TaxonomyMapper
        suppressed = suppressed_tags or set()
        mapped = self.mapper.map_scores(
            wd_scores,
            jtp_scores,
            file_name=file_name,
            is_animated_gif=is_animated_gif,
            nude_explicit_max=marqo_prob,
            profile=profile,
            sensitivity=sensitivity,
            max_tags=max_tags,
        )
        is_r18 = bool(mapped.is_r18 or (nsfw_score >= 0.50))
        tags_cn = [t for t in mapped.tags if t not in suppressed]
        tag_scores = {t: round(mapped.tag_confidences.get(t, 0.5), 4) for t in tags_cn}

        return {
            "engine_id": engine_id,
            "tags": tags_cn,
            "tag_scores": tag_scores,
            "is_r18": is_r18,
            "nsfw_score": round(nsfw_score, 4),
            "aesthetic_score": round(aes_val, 4),
            "emb_sem": emb_sem.tolist(),
            "emb_vis": emb_vis.tolist(),
            "char_emb": char_emb,
        }


class ArcanaMagoTextEncoder:
    """Offline 768-d multilingual semantic query encoder using Arcana-Mago-v1-Q8.onnx."""

    def __init__(self, extra_dirs: list[str | Path] | None = None) -> None:
        self.extra_dirs = extra_dirs or []
        self._lock = threading.Lock()
        self._session: Any = None
        self._tokenizer: Any = None

    def is_available(self) -> bool:
        return (
            resolve_model_file(("Arcana-Mago-v1-Q8.onnx",), extra_dirs=self.extra_dirs) is not None
            and resolve_model_file(("tokenizer.json",), extra_dirs=self.extra_dirs) is not None
        )

    def encode_query(self, query: str) -> np.ndarray | None:
        q = (query or "").strip()
        if not q:
            return None
        with self._lock:
            if self._session is None:
                m_fp = resolve_model_file(("Arcana-Mago-v1-Q8.onnx",), extra_dirs=self.extra_dirs)
                t_fp = resolve_model_file(("tokenizer.json",), extra_dirs=self.extra_dirs)
                if m_fp is None or t_fp is None:
                    return None
                from tokenizers import Tokenizer

                tok = Tokenizer.from_file(str(t_fp))
                tok.enable_truncation(max_length=64)
                self._tokenizer = tok
                self._session = _create_ort_session(m_fp)
        prefixed = f"query: {q}" if not q.startswith("query:") else q
        enc = self._tokenizer.encode(prefixed)
        input_ids = np.asarray([enc.ids], dtype=np.int64)
        attn = np.asarray([enc.attention_mask], dtype=np.int64)
        out = self._session.run(None, {"input_ids": input_ids, "attention_mask": attn})[0]
        return _l2_normalize(out[0])


class DepthEstimator:
    """Offline monocular depth estimator using depth_anything_v2_small_q8.onnx."""

    def __init__(self, extra_dirs: list[str | Path] | None = None) -> None:
        self.extra_dirs = extra_dirs or []
        self._lock = threading.Lock()
        self._session: Any = None

    def is_available(self) -> bool:
        return resolve_model_file(("depth_anything_v2_small_q8.onnx",), extra_dirs=self.extra_dirs) is not None

    def get_or_create_depth_png(self, item_id: str, media_path: Path) -> bytes:
        ensure_data_dirs()
        cache_fp = DEPTH_CACHE_DIR / f"{item_id}.png"
        if cache_fp.is_file() and cache_fp.stat().st_size > 0:
            return cache_fp.read_bytes()

        with self._lock:
            if self._session is None:
                fp = resolve_model_file(("depth_anything_v2_small_q8.onnx",), extra_dirs=self.extra_dirs)
                if fp is None:
                    raise FileNotFoundError("未找到 Depth Anything V2 Small 模型 (depth_anything_v2_small_q8.onnx)")
                self._session = _create_ort_session(fp)

        with Image.open(media_path) as im:
            rgb = im.convert("RGB")
            orig_w, orig_h = rgb.size
            scale = 392.0 / float(max(orig_w, orig_h))
            nw = max(14, int(round(orig_w * scale / 14.0)) * 14)
            nh = max(14, int(round(orig_h * scale / 14.0)) * 14)
            resized = rgb.resize((nw, nh), Image.Resampling.BILINEAR)
            arr = np.asarray(resized, dtype=np.float32).transpose(2, 0, 1) / 255.0
            x = ((arr[None, ...] - _IMAGENET_MEAN) / _IMAGENET_STD).astype(np.float32)

        depth = self._session.run(None, {self._session.get_inputs()[0].name: x})[0][0]
        p2, p98 = np.percentile(depth, [2, 98])
        denom = max(1e-5, float(p98 - p2))
        norm = np.clip((depth - p2) / denom, 0.0, 1.0)
        u8 = (norm * 255.0).astype(np.uint8)
        out_im = Image.fromarray(u8, mode="L")
        max_out = 768
        if max(orig_w, orig_h) > max_out:
            s = max_out / float(max(orig_w, orig_h))
            out_w, out_h = max(1, int(round(orig_w * s))), max(1, int(round(orig_h * s)))
        else:
            out_w, out_h = orig_w, orig_h
        out_im = out_im.resize((out_w, out_h), Image.Resampling.BILINEAR)
        buf = io.BytesIO()
        out_im.save(buf, format="PNG")
        png_bytes = buf.getvalue()
        cache_fp.write_bytes(png_bytes)
        return png_bytes
