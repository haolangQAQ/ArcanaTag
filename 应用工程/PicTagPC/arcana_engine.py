"""Unified zero-GPL Arcana ONNX inference engine for ArcanaTag PC v1.1."""

from __future__ import annotations

import io
import json
import threading
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import cv2
import numpy as np
from PIL import Image, ImageOps

from .config import DEPTH_CACHE_DIR, ensure_cuda_dlls, ensure_data_dirs, resolve_model_file
from .media_utils import encode_scene_vectors, rating_neighbors
from .taxonomy_mapper import SUBSET_COUNTS, TOTAL_COUNTS, TaxonomyMapper, dominant_count, resolve_counts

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


def _preprocess_matto_nchw(images: list[Image.Image], side: int) -> np.ndarray:
    batch = np.empty((len(images), 3, side, side), dtype=np.float32)
    for index, image in enumerate(images):
        rgba = image.convert("RGBA")
        rgba = ImageOps.contain(rgba, (side, side), Image.Resampling.BILINEAR)
        white = Image.new("RGB", (side, side), "white")
        white.paste(rgba, ((side - rgba.width) // 2, (side - rgba.height) // 2), rgba.getchannel("A"))
        batch[index] = np.asarray(white, dtype=np.float32)[:, :, ::-1].transpose(2, 0, 1) / 127.5 - 1
    return batch


def _run_views(session, names: list[str] | None, batch: np.ndarray) -> list[np.ndarray]:
    input_info = session.get_inputs()[0]
    if input_info.shape[0] == 1 and len(batch) > 1:
        rows = [session.run(names, {input_info.name: view[None]}) for view in batch]
        return [np.concatenate(parts, axis=0) for parts in zip(*rows)]
    return session.run(names, {input_info.name: batch})


@dataclass
class ArcanaTagIndex:
    wd_tags: list[tuple[str, bool, int]]  # (name, enabled, category)
    wd_r18_indices: list[int]
    jtp_tags: list[tuple[str, str]]  # (name, category)


class ArcanaVisualEngine:
    """Runs Arcana-Mondo (512), Arcana-Matto (448), or Arcana-Matto Lite (384) + optional Fortuna & OwenElliott Safety S."""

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

    def _run_safety_s(self, images: list[Image.Image]) -> list[float]:
        fp = resolve_model_file(("image-safety-classifier-s.onnx",), extra_dirs=self.extra_dirs)
        if fp is None or not images:
            return []
        sess = self._get_session("safety_s", fp)
        batch_nchw = np.empty((len(images), 3, 224, 224), dtype=np.float32)
        for i, im in enumerate(images):
            rgb = im.convert("RGB") if im.mode != "RGB" else im
            batch_nchw[i] = np.asarray(
                rgb.resize((224, 224), Image.Resampling.BILINEAR), dtype=np.float32,
            ).transpose(2, 0, 1)
        # Normalization and softmax are embedded in the official ONNX graph.
        probs = _run_views(sess, None, batch_nchw)[0]
        if (probs.shape != (len(images), 3) or not np.isfinite(probs).all()
                or (probs < 0).any() or (probs > 1).any()
                or not np.allclose(probs.sum(axis=1), 1, atol=0.005)):
            return []
        return probs[:, 1].tolist()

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
        max_tags: int = 0,
        sampled_ms: list[int] | None = None,
        duration_ms: int = 0,
        source_path: Path | None = None,
    ) -> dict[str, Any]:
        """Run visual inference over a list of views/frames for one media item and fuse outputs."""
        if not images:
            raise ValueError("images must not be empty")
        resolved_tier, model_path, input_size, engine_id = self.resolve_tier(tier)
        sess = self._get_session(f"visual:{resolved_tier}", model_path)
        tag_idx = self._load_tag_index()
        preprocess = _preprocess_matto_nchw if resolved_tier.startswith("matto") else _preprocess_imagenet_nchw
        x = preprocess(images, input_size)
        requested = {"logits_d", "logits_j", "aes", "emb_sem", "emb_vis"}
        if enable_fortuna or resolved_tier == "matto_fortuna":
            requested.update({
                "/stages/stages.2/downsample/downsample.0/Transpose_1_output_0",
                "/stages/stages.3/downsample/downsample.0/Transpose_1_output_0",
                "/stages/stages.3/blocks/blocks.2/Add_output_0",
                "/head/flatten/Flatten_output_0",
            })
        out_names = [output.name for output in sess.get_outputs() if output.name in requested]
        outs = _run_views(sess, out_names, x)
        out_map = dict(zip(out_names, outs))

        wd_frames = _sigmoid(out_map["logits_d"])
        jtp_frames = _sigmoid(out_map["logits_j"]) if "logits_j" in out_map else np.empty((len(images), 0))
        timeline = sampled_ms or []
        full_frames = max(1, min(len(images), len(timeline)))
        if "aes" in out_map:
            raw_aes = float(np.mean(out_map["aes"]))
            aes_val = raw_aes if 1.0 <= raw_aes <= 10.0 else (1.0 + 9.0 * float(_sigmoid(np.array([raw_aes]))[0]))
        else:
            aes_val = 5.5
        emb_sem = _l2_normalize(np.mean(out_map["emb_sem"][:full_frames], axis=0)) if "emb_sem" in out_map else np.zeros((768,), dtype=np.float32)
        emb_vis = _l2_normalize(np.mean(out_map["emb_vis"][:full_frames], axis=0)) if "emb_vis" in out_map else np.zeros((1024,), dtype=np.float32)

        scenes = b""
        if len(timeline) > 1 and "emb_sem" in out_map:
            scenes = encode_scene_vectors(timeline, out_map["emb_sem"][:full_frames])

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

        try:
            safety_scores = self._run_safety_s(images[:full_frames]) if enable_marqo_nsfw else []
        except Exception:
            safety_scores = []
        suppressed = suppressed_tags or set()
        timed_tags = []
        tag_scores: dict[str, float] = {}
        concepts: dict[str, dict] = {}
        blocked_columns = set(tag_idx.wd_r18_indices)
        # Apply the rules per frame. A conjunction must hold in the same frame.
        for index, (wd, jtp) in enumerate(zip(wd_frames, jtp_frames)):
            wd_scores = {}
            for column, (name, enabled, _) in enumerate(tag_idx.wd_tags):
                if enabled and column not in blocked_columns and column < len(wd) and wd[column] >= 0.1:
                    wd_scores[name] = max(wd_scores.get(name, 0.0), float(wd[column]))
            jtp_scores = {}
            for column, (name, _) in enumerate(tag_idx.jtp_tags):
                if column < len(jtp) and jtp[column] >= 0.1:
                    jtp_scores[name] = max(jtp_scores.get(name, 0.0), float(jtp[column]))
            mapped = self.mapper.map_scores(
                wd_scores, jtp_scores, file_name=file_name if index == 0 else "",
                is_animated_gif=is_animated_gif and index == 0, profile=profile,
                sensitivity=sensitivity, max_tags=max_tags,
            )
            crop_counts = {
                hit["name"] for hit in mapped.concepts
                if index >= full_frames and (hit["id"] in TOTAL_COUNTS or hit["id"] in SUBSET_COUNTS)
            }
            for tag in mapped.tags:
                if tag not in suppressed and tag not in crop_counts:
                    tag_scores[tag] = max(tag_scores.get(tag, 0.0), mapped.tag_confidences[tag])
            for hit in mapped.concepts:
                if hit["name"] in suppressed or hit["name"] in crop_counts:
                    continue
                key = hit["id"]
                if key not in concepts or concepts[key]["score"] < hit["score"]:
                    concepts[key] = hit
                if index < len(timeline) and key != "animated_gif" and hit["source"] == "auto":
                    timed_tags.append({"id": key, "ms": timeline[index], "score": hit["score"]})
        main_count = dominant_count(timed_tags, duration_ms or max(timeline, default=0))
        conflicts = resolve_counts({key: row["score"] for key, row in concepts.items()}, main_count)
        for key in conflicts:
            tag_scores.pop(concepts.pop(key)["name"], None)
        tags_cn = sorted(tag_scores, key=tag_scores.get, reverse=True)
        nsfw_score = max(safety_scores, default=0.0)
        temporal = is_animated_gif or duration_ms > 0 or len(timeline) > 1
        checked_times = list(timeline)
        positive = sorted(set(t for t, score in zip(timeline, safety_scores) if score >= 0.50))
        confirmed = nsfw_score >= 0.95 or any(0 < b - a <= 500 for a, b in zip(positive, positive[1:]))
        if temporal and positive and not confirmed and source_path is not None:
            for peak in positive[:3]:
                try:
                    neighbors = rating_neighbors(source_path, peak, checked_times)
                    if not neighbors:
                        continue
                    adjacent = self._run_safety_s([image for _, image in neighbors])
                    checked_times.extend(t for (t, _), score in zip(neighbors, adjacent))
                    if any(score >= 0.95 or (score >= 0.50 and 0 < abs(t - peak) <= 500)
                           for (t, _), score in zip(neighbors, adjacent)):
                        confirmed = True
                        break
                except Exception:
                    continue
        is_r18 = confirmed if temporal else nsfw_score >= 0.50
        isolated_peak = temporal and nsfw_score >= 0.50 and not confirmed

        return {
            "engine_id": engine_id,
            "tags": tags_cn,
            "tag_scores": tag_scores,
            "is_r18": is_r18,
            "nsfw_score": round(nsfw_score, 4),
            "rating_review": not safety_scores or isolated_peak,
            "sampled_ms": sorted(set(checked_times)),
            "concepts": list(concepts.values()),
            "timed_tags": timed_tags,
            "aesthetic_score": round(aes_val, 4),
            "emb_sem": emb_sem.tolist(),
            "scene_vectors": scenes,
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
                tok.enable_padding(length=64, pad_id=tok.token_to_id("<pad>") or 0, pad_token="<pad>")
                self._tokenizer = tok
                self._session = _create_ort_session(m_fp)
        enc = self._tokenizer.encode(q)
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
