import hashlib
import mimetypes
import threading
import time
from pathlib import Path

import cv2
import numpy as np
from PIL import Image, ImageOps

from . import config, db
from .tagger import get_tagger
from .taxonomy import TAG_DEFS


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def _video_id(path: Path) -> str:
    """Metadata-based id: avoids hashing multi-gigabyte video files."""
    stat = path.stat()
    h = hashlib.sha256()
    h.update(str(path.resolve()).encode("utf-8"))
    h.update(str(stat.st_size).encode("ascii"))
    h.update(str(int(stat.st_mtime)).encode("ascii"))
    return h.hexdigest()


def iter_media_files() -> list[tuple[Path, str]]:
    roots = [root for root in config.SCAN_ROOTS if root.exists()]
    if not roots:
        raise FileNotFoundError("扫描目录不存在")

    files: list[tuple[Path, str]] = []
    seen: set[str] = set()
    for root in roots:
        for path in root.rglob("*"):
            if not path.is_file():
                continue
            resolved = str(path.resolve())
            if resolved in seen:
                continue
            seen.add(resolved)
            suffix = path.suffix.lower()
            if suffix in config.SUPPORTED_IMAGE_EXTS:
                files.append((path, "image"))
            elif suffix in config.SUPPORTED_VIDEO_EXTS:
                files.append((path, "video"))

    # Small files first makes samples fast and gives quick feedback.
    files.sort(key=lambda item: item[0].stat().st_size)
    return files


def _read_dimensions(path: Path) -> tuple[int, int]:
    with Image.open(path) as im:
        im.seek(0)
        return im.size


def _make_thumb(path: Path, dest: Path) -> None:
    dest.parent.mkdir(parents=True, exist_ok=True)
    with Image.open(path) as im:
        im.seek(0)
        im = ImageOps.exif_transpose(im).convert("RGB")
        im.thumbnail((config.THUMB_SIZE, config.THUMB_SIZE), Image.LANCZOS)
        im.save(dest, "WEBP", quality=82, method=4)


def _save_frame_thumb(frame_bgr: np.ndarray, dest: Path) -> None:
    dest.parent.mkdir(parents=True, exist_ok=True)
    rgb = np.ascontiguousarray(frame_bgr[:, :, ::-1])
    im = Image.fromarray(rgb)
    im.thumbnail((config.THUMB_SIZE, config.THUMB_SIZE), Image.LANCZOS)
    im.save(dest, "WEBP", quality=82, method=4)


def _video_metadata(path: Path) -> tuple[int, int, float, int]:
    cap = cv2.VideoCapture(str(path))
    if not cap.isOpened():
        raise RuntimeError("无法打开视频")
    width = int(cap.get(cv2.CAP_PROP_FRAME_WIDTH) or 0)
    height = int(cap.get(cv2.CAP_PROP_FRAME_HEIGHT) or 0)
    fps = float(cap.get(cv2.CAP_PROP_FPS) or 0.0)
    frame_count = int(cap.get(cv2.CAP_PROP_FRAME_COUNT) or 0)
    cap.release()
    return width, height, fps, frame_count


def _sample_video_ffmpeg(path: Path, max_frames: int):
    import subprocess

    import imageio_ffmpeg

    width, height, fps, frame_count = _video_metadata(path)
    if width <= 0 or height <= 0:
        raise RuntimeError("无法获取视频尺寸")
    duration = frame_count / fps if fps > 0 else 0.0

    out_width = max(2, min(640, width) // 2 * 2)
    out_height = max(2, int(round(height * out_width / width / 2)) * 2)
    rate = (max_frames / duration) if duration > 0 else 0.5
    vf = f"fps={rate:.6f},scale={out_width}:-2"

    cmd = [
        imageio_ffmpeg.get_ffmpeg_exe(),
        "-v", "error",
        "-i", str(path),
        "-an",
        "-vf", vf,
        "-frames:v", str(max_frames),
        "-f", "rawvideo",
        "-pix_fmt", "bgr24",
        "-",
    ]
    proc = subprocess.run(
        cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=120
    )
    if proc.returncode != 0:
        message = proc.stderr.decode("utf-8", "ignore").strip()
        raise RuntimeError(message[:300] or "ffmpeg 抽帧失败")

    frame_bytes = out_width * out_height * 3
    data = proc.stdout
    frames = []
    for offset in range(0, len(data) - frame_bytes + 1, frame_bytes):
        frames.append(
            np.frombuffer(
                data[offset : offset + frame_bytes], dtype=np.uint8
            ).reshape(out_height, out_width, 3)
        )
    if not frames:
        raise RuntimeError("ffmpeg 未输出帧")
    return frames, duration, frame_count


def _sample_video_opencv(path: Path, max_frames: int):
    width, height, fps, frame_count = _video_metadata(path)
    duration = frame_count / fps if fps > 0 else 0.0

    cap = cv2.VideoCapture(str(path))
    if not cap.isOpened():
        raise RuntimeError("无法打开视频")
    frames: list[np.ndarray] = []
    step = (
        max(1, frame_count // max_frames)
        if frame_count > 0
        else max(1, int(fps * 2)) if fps > 0 else 30
    )
    index = 0
    while len(frames) < max_frames:
        ok, frame = cap.read()
        if not ok:
            break
        if index % step == 0:
            frames.append(frame)
        index += 1
    cap.release()
    if not frames:
        raise RuntimeError("无法读取视频帧")
    return frames, duration, frame_count


def _filename_tags(path: Path) -> list[tuple[str, float]]:
    name = path.name.lower()
    tags: list[tuple[str, float]] = []
    for definition in TAG_DEFS:
        for keyword in definition.get("filename_keywords", []):
            if keyword.lower() in name:
                tags.append((definition["id"], 0.95))
                break
    return tags


def _merge_tags(*groups) -> list[tuple[str, float]]:
    merged: dict[str, float] = {}
    for group in groups:
        for tag_id, confidence in group:
            merged[tag_id] = max(merged.get(tag_id, 0.0), confidence)
    # White pantyhose and high-stretch sports pants must be mutually exclusive.
    if "white_pantyhose" in merged and "sport_leggings" in merged:
        merged.pop("white_pantyhose", None)
    return sorted(merged.items(), key=lambda item: item[1], reverse=True)


def _sample_video_frames(path: Path, max_frames: int):
    try:
        return _sample_video_ffmpeg(path, max_frames)
    except Exception:
        return _sample_video_opencv(path, max_frames)


def _process_video(path: Path, tagger) -> tuple:
    frames, duration, frame_count = _sample_video_frames(
        path, config.VIDEO_SAMPLE_FRAMES
    )

    tag_scores: dict[str, float] = {}
    tag_hits: dict[str, int] = {}
    r18_any = False
    r18_score = 0.0

    for index, frame in enumerate(frames):
        tags, is_r18, score, _ = tagger.predict_frame(
            frame, with_nudenet=(index % 3 == 0 or index == len(frames) - 1)
        )
        for tag_id, confidence in tags:
            tag_scores[tag_id] = max(tag_scores.get(tag_id, 0.0), confidence)
            tag_hits[tag_id] = tag_hits.get(tag_id, 0) + 1
        if is_r18:
            r18_any = True
        r18_score = max(r18_score, score)

    # A tag seen in only one frame is usually a false positive; keep it only
    # when the model is very confident.
    min_hits = 2 if len(frames) >= 4 else 1
    auto_tags = [
        (tag_id, confidence)
        for tag_id, confidence in tag_scores.items()
        if tag_hits.get(tag_id, 0) >= min_hits or confidence >= 0.75
    ]
    auto_tags.sort(key=lambda item: item[1], reverse=True)
    height, width = frames[0].shape[:2]
    source = "video"
    return (
        auto_tags,
        r18_any,
        r18_score,
        source,
        duration,
        frame_count,
        len(frames),
        width,
        height,
        frames[0],
    )


class ScanJob:
    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._status = self._idle_status()

    @staticmethod
    def _idle_status() -> dict:
        return {
            "running": False,
            "phase": "idle",
            "total": 0,
            "processed": 0,
            "tagged": 0,
            "skipped": 0,
            "errors": 0,
            "current": "",
            "started_at": None,
            "finished_at": None,
            "error": None,
            "limit": None,
        }

    def status(self) -> dict:
        with self._lock:
            return dict(self._status)

    def _update(self, **kwargs) -> None:
        with self._lock:
            self._status.update(kwargs)

    def start(self, limit: int | None = None, force: bool = False) -> bool:
        with self._lock:
            if self._status["running"]:
                return False
            self._status = self._idle_status()
            self._status.update(
                {
                    "running": True,
                    "phase": "scanning",
                    "started_at": time.time(),
                    "limit": limit,
                }
            )
        threading.Thread(target=self._run, args=(limit, force), daemon=True).start()
        return True

    def _run(self, limit: int | None, force: bool) -> None:
        try:
            files = iter_media_files()
            if limit:
                files = files[:limit]
            self._update(total=len(files))

            tagger = None
            tagger_error = None
            try:
                tagger = get_tagger()
            except Exception as exc:
                tagger_error = str(exc)
                self._update(error=f"打标模型加载失败: {exc}")

            processed = tagged = skipped = errors = 0
            self._update(phase="importing")

            for path, media_type in files:
                self._update(current=path.name)
                image_id = None
                try:
                    stat = path.stat()
                    image_id = (
                        _video_id(path) if media_type == "video" else _sha256(path)
                    )
                    existing = db.get_image_by_id(image_id)
                    if existing and not force:
                        skipped += 1
                        processed += 1
                        self._update(processed=processed, skipped=skipped)
                        continue

                    if media_type == "image":
                        conflict = db.get_image_by_path(str(path.resolve()))
                        if conflict and conflict["id"] != image_id:
                            errors += 1
                            processed += 1
                            self._update(processed=processed, errors=errors)
                            continue

                        width, height = _read_dimensions(path)
                        thumb_path = config.THUMB_DIR / f"{image_id}.webp"
                        if not thumb_path.exists():
                            _make_thumb(path, thumb_path)

                        db.upsert_image(
                            image_id=image_id,
                            path=str(path.resolve()),
                            filename=path.name,
                            mime=mimetypes.guess_type(path.name)[0]
                            or "application/octet-stream",
                            width=width,
                            height=height,
                            size_bytes=stat.st_size,
                            thumb_path=str(thumb_path),
                            media_type="image",
                        )

                        if tagger is None:
                            db.set_tag_status(image_id, "error", tagger_error)
                            errors += 1
                        else:
                            self._update(phase="tagging")
                            auto_tags, is_r18, r18_score, source = tagger.predict(path)
                            auto_tags = _merge_tags(auto_tags, _filename_tags(path))
                            db.replace_auto_tags(image_id, auto_tags)
                            db.set_r18(image_id, is_r18, r18_score, source)
                            db.set_tag_status(image_id, "done")
                            tagged += 1
                    else:
                        self._update(phase="tagging")
                        conflict = db.get_image_by_path(str(path.resolve()))
                        if conflict and conflict["id"] != image_id:
                            db.delete_image(conflict["id"])
                        thumb_path = config.THUMB_DIR / f"{image_id}.webp"
                        if tagger is None:
                            raise RuntimeError(tagger_error or "模型未加载")

                        (
                            auto_tags,
                            is_r18,
                            r18_score,
                            source,
                            duration,
                            frame_count,
                            samples,
                            width,
                            height,
                            first_frame,
                        ) = _process_video(path, tagger)
                        auto_tags = _merge_tags(auto_tags, _filename_tags(path))

                        if not thumb_path.exists():
                            _save_frame_thumb(first_frame, thumb_path)

                        db.upsert_image(
                            image_id=image_id,
                            path=str(path.resolve()),
                            filename=path.name,
                            mime=mimetypes.guess_type(path.name)[0]
                            or "video/mp4",
                            width=width,
                            height=height,
                            size_bytes=stat.st_size,
                            thumb_path=str(thumb_path),
                            media_type="video",
                            duration=duration,
                            frame_samples=samples,
                        )
                        db.replace_auto_tags(image_id, auto_tags)
                        db.set_r18(image_id, is_r18, r18_score, source)
                        db.set_tag_status(image_id, "done")
                        tagged += 1

                    processed += 1
                    self._update(processed=processed, tagged=tagged, errors=errors)
                except Exception as exc:
                    errors += 1
                    processed += 1
                    self._update(processed=processed, errors=errors)
                    if image_id:
                        try:
                            db.set_tag_status(image_id, "error", str(exc))
                        except Exception:
                            pass

            self._update(phase="done", finished_at=time.time(), current="")
        except Exception as exc:
            self._update(phase="error", error=str(exc), finished_at=time.time())
        finally:
            self._update(running=False)


job = ScanJob()
