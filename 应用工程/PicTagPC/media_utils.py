"""Offline media decoding, GIF/video keyframe sampling, and Android-parity hashes/codecs."""

from __future__ import annotations

import hashlib
import math
import struct
from dataclasses import dataclass, field
from pathlib import Path
from typing import Iterable

import cv2
import numpy as np
from PIL import Image, ImageOps, ImageSequence

IMAGE_EXTS = frozenset({".jpg", ".jpeg", ".png", ".webp", ".bmp", ".jfif", ".tif", ".tiff", ".gif"})
VIDEO_EXTS = frozenset({".mp4", ".mkv", ".webm", ".mov", ".avi", ".m4v", ".3gp", ".flv", ".ts", ".mpeg", ".mpg"})
MEDIA_EXTS = IMAGE_EXTS | VIDEO_EXTS

_DCT_SIZE = 32
_DCT_LOW = 8
_COS_TABLE = np.array(
    [
        [math.cos(((2.0 * x + 1.0) * u * math.pi) / (2.0 * _DCT_SIZE)) for x in range(_DCT_SIZE)]
        for u in range(_DCT_LOW)
    ],
    dtype=np.float64,
)
_ALPHA = np.array(
    [math.sqrt(1.0 / _DCT_SIZE) if k == 0 else math.sqrt(2.0 / _DCT_SIZE) for k in range(_DCT_LOW)],
    dtype=np.float64,
)


@dataclass
class DecodedMedia:
    frames: list[Image.Image]
    rep_image: Image.Image
    width: int
    height: int
    duration_ms: int | None
    is_animated_gif: bool
    media_type: str  # "image" | "video"
    mime_type: str
    sampled_ms: list[int] = field(default_factory=list)


_SCENE_RECORD = 8 + 768 * 2
_SCENE_LIMIT = 4


def encode_scene_vectors(times: list[int], embeddings: np.ndarray) -> bytes:
    """Use the same timestamp and normalized FP16 representation as Android."""
    samples = {}
    for time_ms, raw in zip(times, embeddings):
        vector = np.asarray(raw, dtype=np.float32).reshape(-1)
        length = np.linalg.norm(vector)
        if time_ms < 0 or len(vector) != 768 or not np.isfinite(length) or length <= 1e-8:
            continue
        unit = vector / length
        if any(np.dot(unit, other) >= 0.985 for other in samples.values()):
            continue
        samples[int(time_ms)] = unit
        if len(samples) > _SCENE_LIMIT:
            interior = sorted(samples)[1:-1]
            nearest = {
                t: max(float(np.dot(samples[t], v)) for other, v in samples.items() if t != other)
                for t in interior
            }
            del samples[max(interior, key=nearest.get)]
    if not samples:
        return b""
    payload = bytearray(struct.pack("<i", 1))
    for time_ms, vector in sorted(samples.items()):
        payload.extend(struct.pack("<q", time_ms))
        payload.extend(vector.astype("<f2").tobytes())
    return bytes(payload)


def decode_scene_vectors(payload: bytes, duration_ms: int | None = None) -> list[tuple[int, np.ndarray]]:
    if not payload:
        return []
    count, remainder = divmod(len(payload) - 4, _SCENE_RECORD)
    if remainder or not 1 <= count <= _SCENE_LIMIT or struct.unpack_from("<i", payload)[0] != 1:
        return []
    result = []
    last = -1
    for index in range(count):
        offset = 4 + index * _SCENE_RECORD
        time_ms = struct.unpack_from("<q", payload, offset)[0]
        if time_ms <= last or (duration_ms and duration_ms > 0 and time_ms > duration_ms):
            return []
        vector = np.frombuffer(payload, dtype="<f2", count=768, offset=offset + 8).astype(np.float32)
        norm2 = np.dot(vector, vector)
        if not 0.98 <= norm2 <= 1.02:
            return []
        result.append((time_ms, vector / np.sqrt(norm2)))
        last = time_ms
    return result


def classify_media_path(path: Path) -> tuple[str, str, bool]:
    """Return `(media_type, mime_type, is_gif)` for supported media files."""
    ext = path.suffix.lower()
    if ext == ".gif":
        return "image", "image/gif", True
    if ext in VIDEO_EXTS:
        mime_map = {
            ".mp4": "video/mp4",
            ".mkv": "video/x-matroska",
            ".webm": "video/webm",
            ".mov": "video/quicktime",
            ".avi": "video/x-msvideo",
            ".m4v": "video/mp4",
            ".3gp": "video/3gpp",
        }
        return "video", mime_map.get(ext, "video/mp4"), False
    if ext in IMAGE_EXTS:
        mime_map = {
            ".jpg": "image/jpeg",
            ".jpeg": "image/jpeg",
            ".jfif": "image/jpeg",
            ".png": "image/png",
            ".webp": "image/webp",
            ".bmp": "image/bmp",
            ".tif": "image/tiff",
            ".tiff": "image/tiff",
        }
        return "image", mime_map.get(ext, "image/jpeg"), False
    raise ValueError(f"不支持的媒体格式: {path.name}")


def _to_rgb_white(im: Image.Image) -> Image.Image:
    im = ImageOps.exif_transpose(im)
    if im.mode in ("RGBA", "LA") or ("transparency" in im.info and im.mode != "RGB"):
        rgba = im.convert("RGBA")
        bg = Image.new("RGBA", rgba.size, (255, 255, 255, 255))
        return Image.alpha_composite(bg, rgba).convert("RGB")
    if im.mode != "RGB":
        return im.convert("RGB")
    return im.copy()


def _limit_image(im: Image.Image, max_side: int = 1024) -> Image.Image:
    w, h = im.size
    m = max(w, h)
    if m <= max_side or m <= 0:
        return im
    scale = max_side / float(m)
    return im.resize((max(1, int(round(w * scale))), max(1, int(round(h * scale)))), Image.Resampling.BILINEAR)


def _compute_frame_sig(im: Image.Image) -> np.ndarray:
    small = im.resize((8, 8), Image.Resampling.BILINEAR).convert("RGB")
    arr = np.asarray(small, dtype=np.int32)
    return (arr[:, :, 0] * 30 + arr[:, :, 1] * 59 + arr[:, :, 2] * 11) // 100


def _decode_gif(path: Path, max_frames: int = 8) -> DecodedMedia:
    with Image.open(path) as im:
        w, h = im.size
        n_frames = int(getattr(im, "n_frames", 1) or 1)
        is_anim = bool(getattr(im, "is_animated", False)) and n_frames > 1
        if not is_anim:
            rgb = _limit_image(_to_rgb_white(im), 1024)
            return DecodedMedia(
                frames=[rgb],
                rep_image=rgb,
                width=w,
                height=h,
                duration_ms=None,
                is_animated_gif=False,
                media_type="image",
                mime_type="image/gif",
            )

        delays = []
        for idx in range(n_frames):
            im.seek(idx)
            delays.append(max(20, int(im.info.get("duration", 100) or 100)))
        total_dur = sum(delays)
        sample_total = min(n_frames, max_frames)
        sample_times = [round((total_dur - 1) * idx / max(1, sample_total - 1)) for idx in range(sample_total)]
        target_indices = {}
        end_time = 0
        for idx, delay in enumerate(delays):
            end_time += delay
            while sample_times and sample_times[0] < end_time:
                target_indices.setdefault(idx, sample_times.pop(0))
            if not sample_times:
                break
        frames: list[Image.Image] = []
        sampled_ms: list[int] = []
        last_sig: np.ndarray | None = None
        for idx, offset in target_indices.items():
            im.seek(idx)
            rgb = _limit_image(_to_rgb_white(im), 1024)
            sig = _compute_frame_sig(rgb)
            if last_sig is not None and np.array_equal(sig, last_sig) and idx != n_frames - 1:
                continue
            frames.append(rgb)
            sampled_ms.append(offset)
            last_sig = sig
        if not frames:
            im.seek(0)
            frames = [_limit_image(_to_rgb_white(im), 1024)]
            sampled_ms = [0]
        rep = frames[len(frames) // 2] if len(frames) > 1 else frames[0]
        return DecodedMedia(
            frames=frames,
            rep_image=rep,
            width=w,
            height=h,
            duration_ms=total_dur if total_dur > 0 else None,
            is_animated_gif=True,
            media_type="image",
            mime_type="image/gif",
            sampled_ms=sampled_ms,
        )


def _scene_samples(cap, uniform: list[int]) -> list[int]:
    """Reserve the uniform spine including the last frame. Probe changes at reduced resolution."""
    probes = (len(uniform) - 1) * 3
    if not probes:
        return uniform
    changes = []
    previous = None
    for index in range(probes + 1):
        position = round(uniform[-1] * index / probes)
        cap.set(cv2.CAP_PROP_POS_FRAMES, position)
        ok, frame = cap.read()
        if not ok or frame is None:
            continue
        small = cv2.resize(frame, (8, 8), interpolation=cv2.INTER_AREA)
        signature = cv2.cvtColor(small, cv2.COLOR_BGR2GRAY).astype(np.int16)
        if previous is not None and position not in uniform:
            distance = float(np.abs(previous - signature).mean())
            if distance > 3:
                changes.append((distance, position))
        previous = signature
    changes.sort(key=lambda pair: -pair[0])
    extra = {position for _, position in changes[:len(uniform) // 2]}
    return sorted(set(uniform) | extra)


def _decode_video(path: Path) -> DecodedMedia:
    cap = cv2.VideoCapture(str(path))
    if not cap.isOpened():
        raise RuntimeError(f"无法打开视频文件: {path.name}")
    try:
        w = int(cap.get(cv2.CAP_PROP_FRAME_WIDTH) or 0)
        h = int(cap.get(cv2.CAP_PROP_FRAME_HEIGHT) or 0)
        fps = float(cap.get(cv2.CAP_PROP_FPS) or 0.0)
        total_frames = int(cap.get(cv2.CAP_PROP_FRAME_COUNT) or 0)
        duration_ms = int((total_frames / fps) * 1000) if (fps > 0.1 and total_frames > 0) else 0

        target = 8
        if total_frames > 0:
            sample_indices = sorted({round((total_frames - 1) * i / (target - 1)) for i in range(target)})
            if duration_ms >= 300_000:
                sample_indices = _scene_samples(cap, sample_indices)
        else:
            sample_indices = [0]

        frames: list[Image.Image] = []
        sampled_ms: list[int] = []
        last_sig: np.ndarray | None = None
        for idx_pos, frame_idx in enumerate(sample_indices):
            cap.set(cv2.CAP_PROP_POS_FRAMES, frame_idx)
            ok, bgr = cap.read()
            if not ok or bgr is None:
                continue
            rgb = Image.fromarray(cv2.cvtColor(bgr, cv2.COLOR_BGR2RGB))
            if w <= 0 or h <= 0:
                w, h = rgb.size
            limited = _limit_image(rgb, 1024)
            sig = _compute_frame_sig(limited)
            is_flat = int(sig.max() - sig.min()) < 10
            is_dup = len(frames) > 0 and last_sig is not None and float(np.mean(np.abs(sig - last_sig))) < 3.0
            required = idx_pos in (0, len(sample_indices) - 1)
            if (is_flat or is_dup) and not required:
                continue
            frames.append(limited)
            sampled_ms.append(int(cap.get(cv2.CAP_PROP_POS_MSEC) or (1000 * frame_idx / fps if fps > 0 else 0)))
            last_sig = sig

        if not frames:
            cap.set(cv2.CAP_PROP_POS_FRAMES, 0)
            ok, bgr = cap.read()
            if not ok or bgr is None:
                raise RuntimeError(f"视频未解码到有效画面: {path.name}")
            rgb = Image.fromarray(cv2.cvtColor(bgr, cv2.COLOR_BGR2RGB))
            if w <= 0 or h <= 0:
                w, h = rgb.size
            frames = [_limit_image(rgb, 1024)]
            sampled_ms = [0]

        # Representative frame: highest spatial edge energy
        rep = frames[0]
        best_score = -1.0
        for fr in frames:
            gray = np.asarray(fr.resize((96, 96)).convert("L"), dtype=np.float32)
            gx = np.abs(np.diff(gray, axis=1)).mean()
            gy = np.abs(np.diff(gray, axis=0)).mean()
            score = float(gx + gy)
            if score > best_score:
                best_score = score
                rep = fr

        return DecodedMedia(
            frames=frames,
            rep_image=rep,
            width=w,
            height=h,
            duration_ms=duration_ms if duration_ms > 0 else None,
            is_animated_gif=False,
            media_type="video",
            mime_type=classify_media_path(path)[1],
            sampled_ms=sampled_ms,
        )
    finally:
        cap.release()


def rating_neighbors(path: Path, peak_ms: int, sampled: list[int]) -> list[tuple[int, Image.Image]]:
    """Decode the two adjacent source frames, skipping frames already evaluated."""
    result = []
    if path.suffix.lower() == ".gif":
        with Image.open(path) as image:
            starts = []
            offset = 0
            for index in range(image.n_frames):
                image.seek(index)
                starts.append(offset)
                offset += max(20, int(image.info.get("duration", 100) or 100))
            ends = starts[1:] + [offset]
            peak = next((i for i, end in enumerate(ends) if peak_ms < end), None)
            if peak is None:
                return []
            for index in (peak - 1, peak + 1):
                if not 0 <= index < len(starts):
                    continue
                if any(starts[index] <= t < ends[index] for t in sampled):
                    continue
                image.seek(index)
                result.append((starts[index], _limit_image(_to_rgb_white(image))))
        return result

    cap = cv2.VideoCapture(str(path))
    try:
        fps = float(cap.get(cv2.CAP_PROP_FPS))
        if not math.isfinite(fps) or fps <= 0.1:
            return []
        peak = round(peak_ms * fps / 1000)
        seen = {round(t * fps / 1000) for t in sampled}
        for index in (peak - 1, peak + 1):
            if index < 0 or index in seen or not cap.set(cv2.CAP_PROP_POS_FRAMES, index):
                continue
            ok, frame = cap.read()
            if not ok or frame is None:
                continue
            time_ms = int(cap.get(cv2.CAP_PROP_POS_MSEC) or 1000 * index / fps)
            if time_ms not in sampled:
                rgb = Image.fromarray(cv2.cvtColor(frame, cv2.COLOR_BGR2RGB))
                result.append((time_ms, _limit_image(rgb)))
        return result
    finally:
        cap.release()


def decode_media(path: Path) -> DecodedMedia:
    """Decode any supported image, animated GIF, or video cleanly offline."""
    media_type, mime_type, is_gif = classify_media_path(path)
    if is_gif:
        return _decode_gif(path)
    if media_type == "video":
        return _decode_video(path)
    with Image.open(path) as im:
        raw_w, raw_h = im.size
        orient = 1
        try:
            orient = int(im.getexif().get(274, 1) or 1)
        except Exception:
            orient = 1
        orig_w, orig_h = (raw_h, raw_w) if orient in (5, 6, 7, 8) else (raw_w, raw_h)
        aspect = max(orig_w, orig_h) / max(1, min(orig_w, orig_h))
        target_max = 1024 if aspect >= 2.0 else 768
        if im.format == "JPEG" and max(raw_w, raw_h) > target_max:
            try:
                im.draft("RGB", (target_max, target_max))
            except Exception:
                pass
        rgb = _to_rgb_white(im)
        limited = _limit_image(rgb, target_max)
        return DecodedMedia(
            frames=[limited],
            rep_image=limited,
            width=orig_w,
            height=orig_h,
            duration_ms=None,
            is_animated_gif=False,
            media_type="image",
            mime_type=mime_type,
        )


def extract_detail_crops(im: Image.Image) -> list[Image.Image]:
    """Extract multi-view / long-strip crops mirroring AutoTagger.extractDetailCrops."""
    w, h = im.size
    min_side = min(w, h)
    if min_side < 220:
        return []
    crops: list[Image.Image] = []
    if h > w * 1.28:
        side = min(w, h)
        if h > w * 2.2:
            steps = min(4, max(3, int(round(h / float(side)))))
            for i in range(steps):
                y = int(round(i * (h - side) / max(1, steps - 1)))
                crops.append(im.crop((0, y, side, y + side)))
        else:
            crops.append(im.crop((0, 0, side, side)))
            crops.append(im.crop((0, max(0, h - side), side, h)))
            if h > w * 1.9:
                mid = max(0, (h - side) // 2)
                crops.append(im.crop((0, mid, side, mid + side)))
    elif w > h * 1.28:
        side = min(w, h)
        crops.append(im.crop((0, 0, side, side)))
        crops.append(im.crop((max(0, w - side), 0, w, side)))
        if w > h * 2.2:
            mid = max(0, (w - side) // 2)
            crops.append(im.crop((mid, 0, mid + side, side)))
    else:
        side = max(160, int(min_side * 0.72))
        x = max(0, (w - side) // 2)
        y = max(0, (h - side) // 2)
        crops.append(im.crop((x, y, x + side, y + side)))
    return crops


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        while chunk := f.read(256 * 1024):
            h.update(chunk)
    return h.hexdigest().lower()


def compute_perceptual_hash(im: Image.Image) -> str:
    """Exact 64-bit 2D-DCT pHash matching PicTagAndroid PerceptualHash.kt."""
    scaled = im.resize((_DCT_SIZE, _DCT_SIZE), Image.Resampling.BILINEAR).convert("RGB")
    arr = np.asarray(scaled, dtype=np.float64)
    luma = 0.299 * arr[:, :, 0] + 0.587 * arr[:, :, 1] + 0.114 * arr[:, :, 2]  # [32, 32]
    row_dct = (luma @ _COS_TABLE.T) * _ALPHA[None, :]  # [32, 8]
    coeffs = (_COS_TABLE @ row_dct) * _ALPHA[:, None]   # [8, 8]
    flat = coeffs.reshape(-1)
    ac = flat[1:]
    median = float(np.sort(ac)[len(ac) // 2])
    h = 0
    for i in range(63):
        if float(flat[i + 1]) > median:
            h |= 1 << i
    return f"{h:016x}"


def _rgb_to_hsv_saturation(r: int, g: int, b: int) -> float:
    mx = max(r, g, b)
    mn = min(r, g, b)
    if mx <= 0:
        return 0.0
    return (mx - mn) / float(mx)


def compute_block_signature(im: Image.Image, text_boxes_norm: Iterable[tuple[float, float, float, float]] = ()) -> bytes:
    """Exact 76-byte C2-masked 4x4 grid + dHash signature matching AiFeatureCodec.kt."""
    boxes = list(text_boxes_norm)
    sample_size = 64
    scaled = im.resize((sample_size, sample_size), Image.Resampling.BILINEAR).convert("RGB")
    arr = np.asarray(scaled, dtype=np.int32)  # [64, 64, 3]

    text_mask = 0
    for by in range(4):
        for bx in range(4):
            cell_idx = by * 4 + bx
            cx1, cy1 = bx * 0.25, by * 0.25
            cx2, cy2 = cx1 + 0.25, cy1 + 0.25
            covered = 0.0
            for bx1, by1, bx2, by2 in boxes:
                ix1 = max(cx1, bx1)
                iy1 = max(cy1, by1)
                ix2 = min(cx2, bx2)
                iy2 = min(cy2, by2)
                if ix2 > ix1 and iy2 > iy1:
                    covered += (ix2 - ix1) * (iy2 - iy1)
            if covered / (0.25 * 0.25) >= 0.45:
                text_mask |= 1 << cell_idx

    out = bytearray(76)
    out[0] = text_mask & 0xFF
    out[1] = (text_mask >> 8) & 0xFF

    cell_size = sample_size // 4
    n_px = cell_size * cell_size
    sat_sum = 0.0
    hue_weight_sum = 0.0
    for by in range(4):
        for bx in range(4):
            cell_idx = by * 4 + bx
            block = arr[by * cell_size : (by + 1) * cell_size, bx * cell_size : (bx + 1) * cell_size]
            r_avg = max(0, min(255, int(block[:, :, 0].sum() // n_px)))
            g_avg = max(0, min(255, int(block[:, :, 1].sum() // n_px)))
            b_avg = max(0, min(255, int(block[:, :, 2].sum() // n_px)))
            luma_block = (299 * block[:, :, 0] + 587 * block[:, :, 1] + 114 * block[:, :, 2]) // 1000
            l_avg = max(0, min(255, int(luma_block.sum() // n_px)))
            out[2 + cell_idx] = l_avg
            rgb_base = 18 + cell_idx * 3
            out[rgb_base] = r_avg
            out[rgb_base + 1] = g_avg
            out[rgb_base + 2] = b_avg
            if (text_mask & (1 << cell_idx)) == 0:
                sat_sum += _rgb_to_hsv_saturation(r_avg, g_avg, b_avg)
                hue_weight_sum += 1.0

    def luma_at(sy: int, sx: int) -> int:
        r, g, b = int(arr[sy, sx, 0]), int(arr[sy, sx, 1]), int(arr[sy, sx, 2])
        return (299 * r + 587 * g + 114 * b) // 1000

    d_hash = 0
    for row in range(8):
        sy = row * 8 + 4
        prev = luma_at(sy, 3)
        for col in range(8):
            sx = (col + 1) * 7 + 4
            cur = luma_at(sy, sx)
            if cur > prev:
                d_hash |= 1 << (row * 8 + col)
            prev = cur

    out[66:74] = d_hash.to_bytes(8, byteorder="little", signed=False)
    out[74] = max(0, min(255, int((sat_sum / hue_weight_sum) * 255.0))) if hue_weight_sum > 0 else 0
    out[75] = text_mask.bit_count() & 0xFF
    return bytes(out)


def encode_float16_vector(vec: np.ndarray, normalize: bool = True) -> bytes:
    """L2-normalize and pack little-endian IEEE-754 float16 matching AiFeatureCodec.kt."""
    v = np.asarray(vec, dtype=np.float32).reshape(-1)
    if normalize:
        norm = float(np.linalg.norm(v.astype(np.float64)))
        if norm > 1e-8:
            v = v / norm
    return np.asarray(v, dtype="<f2").tobytes()


def make_thumbnail_jpeg(im: Image.Image, max_side: int = 512, quality: int = 84) -> bytes:
    """Encode an RGB thumbnail JPEG suitable for local preview and .ptvault storage."""
    import io

    w, h = im.size
    m = max(w, h)
    if m > max_side and m > 0:
        s = max_side / float(m)
        thumb = im.resize((max(1, int(round(w * s))), max(1, int(round(h * s)))), Image.Resampling.BILINEAR)
    else:
        thumb = im
    if thumb.mode != "RGB":
        thumb = thumb.convert("RGB")
    buf = io.BytesIO()
    thumb.save(buf, format="JPEG", quality=quality)
    return buf.getvalue()


def compute_normalized_pixel_hash(im: Image.Image) -> str:
    """Compute SHA-256 of EXIF-normalized RGB pixels (`WxH:` + RGB bytes) for exact pixel dedup."""
    rgb = im.convert("RGB") if im.mode != "RGB" else im
    w, h = rgb.size
    h_obj = hashlib.sha256()
    h_obj.update(f"{w}x{h}:".encode("ascii"))
    h_obj.update(rgb.tobytes())
    return h_obj.hexdigest()


PIXEL_HASH_ALGORITHM = "pc-exif-rgba8-sha256"
PIXEL_HASH_VERSION = 1


def file_revision(path: Path) -> str:
    st = path.stat()
    return f"{st.st_dev}:{st.st_ino}:{st.st_size}:{st.st_mtime_ns}:{st.st_ctime_ns}"


def hash_full_resolution_pixels(path: Path) -> str:
    # Read the original static image, including EXIF orientation and alpha.
    with Image.open(path) as original:
        if getattr(original, "n_frames", 1) != 1:
            return ""
        if original.format not in {"BMP", "GIF", "JPEG", "PNG", "WEBP"}:
            return ""
        if original.format == "PNG":
            # Pillow can represent some 16-bit PNGs as 8-bit RGB/RGBA.
            with path.open("rb") as stream:
                header = stream.read(25)
            if len(header) != 25 or header[24] > 8:
                return ""
        if original.mode not in {"1", "L", "LA", "P", "RGB", "RGBA", "RGBX"}:
            return ""
        rgba = ImageOps.exif_transpose(original).convert("RGBA")
        width, height = rgba.size
        digest = hashlib.sha256(f"{PIXEL_HASH_ALGORITHM}:{PIXEL_HASH_VERSION}:{width}x{height}:".encode("ascii"))
        rows = max(1, (1024 * 1024) // (width * 4))
        for top in range(0, height, rows):
            digest.update(rgba.crop((0, top, width, min(height, top + rows))).tobytes())
        return digest.hexdigest()


def read_exact_evidence(path: Path, pixel: bool) -> tuple[str, str, str]:
    revision = file_revision(path)
    content_hash = sha256_file(path)
    pixel_hash = ""
    if pixel:
        try:
            pixel_hash = hash_full_resolution_pixels(path)
        except (OSError, ValueError, Image.DecompressionBombError):
            # The complete byte digest is still available for unsupported/damaged images.
            pass
    if file_revision(path) != revision:
        raise OSError("Source changed while reading exact duplicate evidence")
    return content_hash, pixel_hash, revision


def is_degenerate_phash(phash_hex: str) -> bool:
    """Return True when a 64-bit pHash is empty, constant, or has too few/many set bits."""
    s = (phash_hex or "").strip().lower()
    if len(s) != 16:
        return True
    try:
        val = int(s, 16)
    except ValueError:
        return True
    pop = val.bit_count()
    return pop < 6 or pop > 58


def compute_block_hash_b64(im: Image.Image) -> str:
    """Base64-encoded 76-byte spatial block signature."""
    import base64

    return base64.b64encode(compute_block_signature(im)).decode("ascii")


def block_hash_distance(b64_a: str, b64_b: str) -> float:
    """Compute mean L1 distance over the 64-byte luma/color block portion of two block_hash strings."""
    import base64

    if not b64_a or not b64_b:
        return 999.0
    try:
        raw_a = np.frombuffer(base64.b64decode(b64_a)[:64], dtype=np.uint8).astype(np.float32)
        raw_b = np.frombuffer(base64.b64decode(b64_b)[:64], dtype=np.uint8).astype(np.float32)
        if raw_a.size != 64 or raw_b.size != 64:
            return 999.0
        return float(np.mean(np.abs(raw_a - raw_b)))
    except Exception:
        return 999.0
