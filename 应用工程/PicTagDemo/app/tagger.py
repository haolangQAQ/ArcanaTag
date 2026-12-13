import csv
import os
import threading
from pathlib import Path

import cv2
import numpy as np
import onnxruntime as ort
from PIL import Image, ImageOps

from . import config
from .taxonomy import TAG_DEFS

PROVIDERS = [
    provider
    for provider in ("DmlExecutionProvider", "CPUExecutionProvider")
    if provider in ort.get_available_providers()
]

BDSM_DERIVE_IDS = {
    "bondage", "shibari", "handcuffs", "leash", "gag", "blindfold",
    "training", "petplay", "spanking", "nipple_clamps",
}


class TaggerError(RuntimeError):
    pass


class WD14Tagger:
    def __init__(self) -> None:
        if not config.WD14_MODEL.exists():
            raise TaggerError(f"WD14 模型不存在: {config.WD14_MODEL}")
        if not config.WD14_TAGS.exists():
            raise TaggerError(f"WD14 标签表不存在: {config.WD14_TAGS}")

        options = ort.SessionOptions()
        options.intra_op_num_threads = min(4, os.cpu_count() or 4)
        options.inter_op_num_threads = 1
        self.session = ort.InferenceSession(
            str(config.WD14_MODEL),
            sess_options=options,
            providers=PROVIDERS,
        )
        self.input_name = self.session.get_inputs()[0].name
        self.input_type = self.session.get_inputs()[0].type
        self.output_names = [o.name for o in self.session.get_outputs()]

        self.tags: list[str] = []
        with open(config.WD14_TAGS, newline="", encoding="utf-8") as f:
            for row in csv.DictReader(f):
                self.tags.append(row["name"])

        if not self.tags:
            raise TaggerError("WD14 标签表为空")

    def _cast(self, array: np.ndarray) -> np.ndarray:
        if "uint8" in self.input_type:
            return np.clip(array, 0, 255).astype(np.uint8)
        return array

    def _preprocess(self, path: Path) -> np.ndarray:
        with Image.open(path) as im:
            im.seek(0)
            im = ImageOps.exif_transpose(im).convert("RGBA")
            w, h = im.size
            side = max(w, h)
            canvas = Image.new("RGBA", (side, side), (255, 255, 255, 255))
            canvas.paste(im, ((side - w) // 2, (side - h) // 2), im)
            im = canvas.convert("RGB").resize((448, 448), Image.BICUBIC)

        array = np.asarray(im, dtype=np.float32)
        # WD14 models use BGR channel order and 0-255 float input.
        array = array[:, :, ::-1]
        return self._cast(np.ascontiguousarray(array[None, ...]))

    def _preprocess_frame(self, frame_bgr: np.ndarray) -> np.ndarray:
        if frame_bgr.ndim != 3 or frame_bgr.shape[2] != 3:
            raise ValueError("frame must be HxWx3 BGR")
        h, w = frame_bgr.shape[:2]
        side = max(h, w)
        canvas = np.full((side, side, 3), 255, dtype=np.uint8)
        y = (side - h) // 2
        x = (side - w) // 2
        canvas[y : y + h, x : x + w] = frame_bgr

        rgb = canvas[:, :, ::-1]
        pil = Image.fromarray(rgb).resize((448, 448), Image.BICUBIC)
        array = np.asarray(pil, dtype=np.float32)[:, :, ::-1]
        return self._cast(np.ascontiguousarray(array[None, ...]))

    def _predict_array(self, array: np.ndarray) -> dict[str, float]:
        outputs = self.session.run(self.output_names, {self.input_name: array})

        scores = None
        for out in outputs:
            candidate = np.asarray(out).reshape(-1)
            if candidate.size == len(self.tags):
                scores = candidate.astype(np.float64)
                break
        if scores is None:
            scores = np.asarray(outputs[0]).reshape(-1).astype(np.float64)

        if scores.size != len(self.tags):
            raise TaggerError(
                f"模型输出数量 {scores.size} 与标签表 {len(self.tags)} 不一致"
            )

        # This model outputs probabilities. Tiny floating-point values like
        # -1e-8 must not trigger a sigmoid that would shift every zero to 0.5.
        if scores.min() < -0.01 or scores.max() > 1.01:
            scores = 1.0 / (1.0 + np.exp(-scores))
        else:
            scores = np.clip(scores, 0.0, 1.0)

        return {name: float(scores[i]) for i, name in enumerate(self.tags)}

    def predict(self, path: Path) -> dict[str, float]:
        return self._predict_array(self._preprocess(path))

    def predict_frame(self, frame_bgr: np.ndarray) -> dict[str, float]:
        return self._predict_array(self._preprocess_frame(frame_bgr))


class NudeNetOnnx:
    """Minimal NudeNet 320n inference: only the explicit-class score is needed."""

    INPUT_SIZE = 320
    # Class order from NudeNet's 320n model.
    EXPLICIT_INDICES = (3, 4, 6, 14)
    NUM_CLASSES = 18

    def __init__(self) -> None:
        if not config.NUDENET_MODEL.exists():
            raise TaggerError(f"NudeNet 模型不存在: {config.NUDENET_MODEL}")
        options = ort.SessionOptions()
        options.intra_op_num_threads = min(4, os.cpu_count() or 4)
        options.inter_op_num_threads = 1
        self.session = ort.InferenceSession(
            str(config.NUDENET_MODEL),
            sess_options=options,
            providers=PROVIDERS,
        )
        self.input_name = self.session.get_inputs()[0].name

    def score_bgr(self, frame_bgr: np.ndarray) -> float:
        h, w = frame_bgr.shape[:2]
        side = max(h, w)
        pad = cv2.copyMakeBorder(
            frame_bgr, 0, side - h, 0, side - w, cv2.BORDER_CONSTANT
        )
        blob = cv2.dnn.blobFromImage(
            pad,
            1 / 255.0,
            (self.INPUT_SIZE, self.INPUT_SIZE),
            (0, 0, 0),
            swapRB=True,
            crop=False,
        )
        output = self.session.run(None, {self.input_name: blob})[0]
        array = np.squeeze(np.asarray(output))

        if array.ndim == 1:
            return 0.0
        if array.shape[0] != 4 + self.NUM_CLASSES and array.shape[1] == 4 + self.NUM_CLASSES:
            pass
        elif array.shape[0] == 4 + self.NUM_CLASSES:
            array = array.T
        else:
            return 0.0

        explicit_scores = array[:, 4:][:, list(self.EXPLICIT_INDICES)]
        return float(np.max(explicit_scores)) if explicit_scores.size else 0.0

    def score_rgba(self, rgba: np.ndarray) -> float:
        bgr = cv2.cvtColor(rgba, cv2.COLOR_RGBA2BGR)
        return self.score_bgr(bgr)


class Tagger:
    def __init__(self) -> None:
        self.wd14 = WD14Tagger()
        self.nude = None
        self.nude_error = None
        try:
            self.nude = NudeNetOnnx()
        except Exception as exc:  # pragma: no cover - optional dependency
            self.nude_error = str(exc)

    def _nudenet_r18_bgr(self, frame_bgr: np.ndarray) -> float:
        if self.nude is None:
            return 0.0
        try:
            return self.nude.score_bgr(frame_bgr)
        except Exception:
            return 0.0

    def _nudenet_score(self, path: Path) -> float:
        try:
            with Image.open(path) as im:
                im.seek(0)
                im = ImageOps.exif_transpose(im).convert("RGBA")
                pixels = np.asarray(im)
            return self.nude.score_rgba(pixels) if self.nude else 0.0
        except Exception:
            return 0.0

    def _combine(
        self,
        scores: dict[str, float],
        nude_score: float,
        nudenet_used: bool = True,
    ) -> tuple[list[tuple[str, float]], bool, float, str]:
        auto_tags = self._map_taxonomy(scores)
        wd14_explicit = scores.get("explicit", 0.0)

        is_r18 = (
            wd14_explicit >= config.R18_THRESHOLD
            or nude_score >= config.R18_THRESHOLD
        )
        confidence = max(wd14_explicit, nude_score)

        if nude_score >= config.R18_THRESHOLD:
            source = "nudenet"
        elif wd14_explicit >= config.R18_THRESHOLD:
            source = "wd14"
        else:
            source = (
                "wd14+nudenet"
                if (self.nude is not None and nudenet_used)
                else "wd14"
            )

        return auto_tags, is_r18, confidence, source

    def predict(self, path: Path) -> tuple[list[tuple[str, float]], bool, float, str]:
        return self._combine(self.wd14.predict(path), self._nudenet_score(path))

    def predict_frame(
        self, frame_bgr: np.ndarray, with_nudenet: bool = True
    ) -> tuple[list[tuple[str, float]], bool, float, str]:
        scores = self.wd14.predict_frame(frame_bgr)
        nude = self._nudenet_r18_bgr(frame_bgr) if with_nudenet else 0.0
        return self._combine(scores, nude, nudenet_used=with_nudenet)

    @staticmethod
    def _map_taxonomy(scores: dict[str, float]) -> list[tuple[str, float]]:
        matched: list[tuple[str, float]] = []
        for definition in TAG_DEFS:
            rules = definition.get("rules") or []
            if not rules:
                continue
            threshold = float(definition.get("threshold", config.WD14_THRESHOLD))

            exclude_threshold = float(
                definition.get("exclude_threshold", 0.4)
            )
            excluded = False
            for alternative in definition.get("exclude_tags") or []:
                values = [scores.get(tag, 0.0) for tag in alternative]
                if values and all(value >= exclude_threshold for value in values):
                    excluded = True
                    break
            if excluded:
                continue

            best = 0.0
            for alternative in rules:
                values = [scores.get(tag, 0.0) for tag in alternative]
                if values and all(value >= threshold for value in values):
                    best = max(best, min(values))
            if best >= threshold:
                matched.append((definition["id"], best))

        matched.sort(key=lambda item: item[1], reverse=True)

        # Generic BDSM tag derived from any strong BDSM sub-tag.
        matched_ids = {tag_id for tag_id, _ in matched}
        if "bdsm" not in matched_ids and matched_ids & BDSM_DERIVE_IDS:
            bdsm_confidence = max(
                confidence
                for tag_id, confidence in matched
                if tag_id in BDSM_DERIVE_IDS
            )
            matched.append(("bdsm", bdsm_confidence))
            matched.sort(key=lambda item: item[1], reverse=True)

        return matched[:60]


_tagger: Tagger | None = None
_lock = threading.Lock()


def get_tagger() -> Tagger:
    global _tagger
    if _tagger is None:
        with _lock:
            if _tagger is None:
                _tagger = Tagger()
    return _tagger
