"""Offline media decoding, GIF/video keyframe sampling, and Android-parity hashes/codecs."""

from __future__ import annotations

import hashlib
import math
from dataclasses import dataclass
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


def _decode_gif(path: Path, max_frames: int = 5) -> DecodedMedia:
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

        sample_total = min(n_frames, max_frames)
        # Iterate sequentially so Pillow properly composites partial/disposal GIF frames,
        # stopping early if huge (>240 frames) by keeping uniform stride.
        target_indices = {int((i + 0.5) * min(n_frames, 240) / sample_total) for i in range(sample_total)}
        frames: list[Image.Image] = []
        total_dur = 0
        last_sig: np.ndarray | None = None
        for idx, frame in enumerate(ImageSequence.Iterator(im)):
            dur = int(frame.info.get("duration", 100) or 100)
            total_dur += dur if dur >= 20 else 100
            if idx in target_indices:
                rgb = _limit_image(_to_rgb_white(frame), 1024)
                sig = _compute_frame_sig(rgb)
                if frames and last_sig is not None and float(np.mean(np.abs(sig - last_sig))) < 2.5 and len(target_indices) > 1:
                    continue
                frames.append(rgb)
                last_sig = sig
            if idx >= 240 and frames:
                break
        if not frames:
            im.seek(0)
            frames = [_limit_image(_to_rgb_white(im), 1024)]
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
        )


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

        if duration_ms > 0 and duration_ms < 15_000:
            target = 3
        elif duration_ms >= 90_000:
            target = 5
        else:
            target = 4

        if total_frames > 0:
            sample_indices = [min(total_frames - 1, max(0, int((i + 0.5) * total_frames / target))) for i in range(target)]
        else:
            sample_indices = [0]

        frames: list[Image.Image] = []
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
            last_resort = (idx_pos == len(sample_indices) - 1) and len(frames) == 0
            if (is_flat or is_dup) and not last_resort:
                continue
            frames.append(limited)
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
        )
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
