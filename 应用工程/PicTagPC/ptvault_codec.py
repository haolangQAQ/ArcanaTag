"""Byte-compatible reader/writer for PicTag Android PTVB (.ptvault) encrypted archives."""

from __future__ import annotations

import base64
import io
import json
import os
import re
import shutil
import struct
import tempfile
import time
import zipfile
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Callable

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.pbkdf2 import PBKDF2HMAC

PTVB_MAGIC = b"PTVB"
PTVB_VERSION = 1
SALT_BYTES = 16
IV_BYTES = 12
GCM_TAG_BYTES = 16
DEFAULT_CHUNK_SIZE = 512 * 1024
MIN_CHUNK_SIZE = 4 * 1024
MAX_CHUNK_SIZE = 4 * 1024 * 1024
DEFAULT_ITERATIONS = 210_000


class VaultCodecError(ValueError):
    """Raised when a .ptvault password is incorrect or the archive is corrupted."""


@dataclass
class VaultItemRecord:
    entry_key: str
    media_path: Path
    display_name: str
    mime_type: str
    media_type: str
    size_bytes: int
    width: int
    height: int
    duration_ms: int | None = None
    taken_at: int = 0
    imported_at: int = 0
    is_r18: bool = False
    favorite: bool = False
    tags: list[str] = field(default_factory=list)
    suppressed_tags: list[str] = field(default_factory=list)
    tag_status: str = "done"
    content_hash: str | None = None
    tags_updated_at: int = 0
    trashed_at: int = 0
    perceptual_hash: str | None = None
    thumb_jpeg: bytes | None = None
    siglip_vec: bytes = b""
    block_hash: bytes = b""
    face_center_x: float | None = None
    face_center_y: float | None = None
    face_box_norm: str | None = None
    face_count: int = 0
    aesthetic_score: float = 0.0
    text_ratio: float = 0.0
    ocr_text: str = ""
    manual_tags: list[str] | None = None
    manual_r18: bool | None = None
    rating_review: bool = False
    sampled_ms: list[int] = field(default_factory=list)
    timed_tags: list[dict] = field(default_factory=list)
    concepts: list[dict] = field(default_factory=list)
    model_r18: bool | None = None
    rating_edited_at: int = 0
    engine_id: str = ""
    dinov2_vec: bytes = b""
    tagged_at: int = 0
    scene_vectors: bytes = b""


def _derive_key(password: str, salt: bytes, iterations: int) -> bytes:
    kdf = PBKDF2HMAC(
        algorithm=hashes.SHA256(),
        length=32,
        salt=salt,
        iterations=iterations,
    )
    return kdf.derive(password.encode("utf-8"))


def _build_aad(chunk_index: int, plain_len: int) -> bytes:
    return struct.pack(">4sQI", PTVB_MAGIC, chunk_index, plain_len)


def _encrypt_stream_to_ptvb(
    plain_stream: io.BufferedIOBase | io.RawIOBase,
    out_path: Path,
    password: str,
    iterations: int = DEFAULT_ITERATIONS,
    chunk_size: int = DEFAULT_CHUNK_SIZE,
) -> None:
    if len(password) < 4:
        raise VaultCodecError("迁移密码至少需要 4 位字符")
    salt = os.urandom(SALT_BYTES)
    key = _derive_key(password, salt, iterations)
    aes = AESGCM(key)

    out_path.parent.mkdir(parents=True, exist_ok=True)
    tmp_path: Path | None = None
    chunk_index = 0
    try:
        with tempfile.NamedTemporaryFile(mode="wb", dir=out_path.parent, suffix=".ptvault.tmp", delete=False) as fout:
            tmp_path = Path(fout.name)
            fout.write(struct.pack(">4sBI16sI", PTVB_MAGIC, PTVB_VERSION, iterations, salt, chunk_size))
            while True:
                buf = plain_stream.read(chunk_size)
                if not buf:
                    break
                plain_len = len(buf)
                iv = os.urandom(IV_BYTES)
                ct = aes.encrypt(iv, buf, _build_aad(chunk_index, plain_len))
                fout.write(struct.pack(">I", plain_len))
                fout.write(iv)
                fout.write(ct)
                chunk_index += 1
            # 0-byte authenticated EOF sentinel
            eof_iv = os.urandom(IV_BYTES)
            eof_ct = aes.encrypt(eof_iv, b"", _build_aad(chunk_index, 0))
            fout.write(struct.pack(">I", 0))
            fout.write(eof_iv)
            fout.write(eof_ct)
        tmp_path.replace(out_path)
    finally:
        if tmp_path is not None:
            tmp_path.unlink(missing_ok=True)


def _decrypt_ptvb_to_stream(
    in_path: Path,
    plain_stream: io.BufferedIOBase | io.RawIOBase,
    password: str,
) -> None:
    if not password:
        raise VaultCodecError("请输入迁移密码")
    with in_path.open("rb") as fin:
        header = fin.read(29)
        if len(header) < 29:
            raise VaultCodecError("归档文件头部不完整")
        magic, version, iterations, salt, max_chunk = struct.unpack(">4sBI16sI", header)
        if magic != PTVB_MAGIC:
            raise VaultCodecError("不是有效的 PicTag 加密归档文件")
        if version != PTVB_VERSION:
            raise VaultCodecError(f"不支持的归档版本: {version}")
        if not (1_000 <= iterations <= 1_000_000):
            raise VaultCodecError("归档密钥迭代次数异常")
        if not (MIN_CHUNK_SIZE <= max_chunk <= MAX_CHUNK_SIZE):
            raise VaultCodecError("归档分块大小异常")

        key = _derive_key(password, salt, iterations)
        aes = AESGCM(key)
        chunk_index = 0
        eof_seen = False

        while not eof_seen:
            len_bytes = fin.read(4)
            if len(len_bytes) < 4:
                raise VaultCodecError("归档文件不完整或意外截断")
            (plain_len,) = struct.unpack(">I", len_bytes)
            if plain_len < 0 or plain_len > max_chunk:
                raise VaultCodecError("归档数据块长度无效")
            iv = fin.read(IV_BYTES)
            if len(iv) < IV_BYTES:
                raise VaultCodecError("归档 IV 数据截断")
            ct_len = plain_len + GCM_TAG_BYTES
            ct = fin.read(ct_len)
            if len(ct) < ct_len:
                raise VaultCodecError("归档密文数据不完整")
            try:
                plain = aes.decrypt(iv, ct, _build_aad(chunk_index, plain_len))
            except InvalidTag as exc:
                raise VaultCodecError("迁移密码不正确或归档数据已被篡改") from exc
            chunk_index += 1
            if plain_len == 0:
                eof_seen = True
                break
            plain_stream.write(plain)


def pack_ptvault(
    items: list[VaultItemRecord],
    out_path: Path,
    password: str,
    *,
    favorite_tags: list[str] | None = None,
    tag_thresholds: dict[str, float] | None = None,
    albums: list[dict[str, Any]] | None = None,
    smart_albums: list[dict[str, Any]] | None = None,
    pbkdf2_iterations: int = DEFAULT_ITERATIONS,
    on_progress: Callable[[int, int, str], None] | None = None,
) -> Path:
    """Create a VaultArchiveManager-compatible encrypted `.ptvault` archive."""
    if not items:
        raise ValueError("没有可打包的媒体条目")
    if len(password) < 4:
        raise VaultCodecError("迁移密码至少需要 4 位字符")

    now_ms = int(time.time() * 1000)
    manifest_items: list[dict[str, Any]] = []
    for it in items:
        stat = it.media_path.stat()
        taken_at = it.taken_at if it.taken_at > 0 else int(stat.st_mtime * 1000)
        imported_at = it.imported_at if it.imported_at > 0 else now_ms
        tags_updated = it.tags_updated_at if it.tags_updated_at > 0 else now_ms

        entry: dict[str, Any] = {
            "entryKey": it.entry_key,
            "hasThumb": bool(it.thumb_jpeg),
            "displayName": it.display_name,
            "mimeType": it.mime_type,
            "mediaType": it.media_type,
            "sizeBytes": int(it.size_bytes or stat.st_size),
            "width": int(it.width),
            "height": int(it.height),
            "takenAt": int(taken_at),
            "importedAt": int(imported_at),
            "isR18": bool(it.is_r18),
            "favorite": bool(it.favorite),
            "tags": list(dict.fromkeys(it.tags)),
            "suppressedTags": list(dict.fromkeys(it.suppressed_tags)),
            "tagStatus": it.tag_status or "done",
            "tagsUpdatedAt": int(tags_updated),
            "trashedAt": int(it.trashed_at),
        }
        if it.duration_ms is not None:
            entry["durationMs"] = int(it.duration_ms)
        entry["conceptVersion"] = 1
        entry["concepts"] = it.concepts
        entry["ratingEditedAt"] = it.rating_edited_at
        entry["taggedAt"] = it.tagged_at
        if it.model_r18 is not None:
            entry["modelR18"] = it.model_r18
        if it.timed_tags:
            entry["timedTags"] = it.timed_tags
        if it.manual_r18 is not None:
            entry["manualR18"] = it.manual_r18
        if it.rating_review:
            entry["ratingReview"] = True
        if it.sampled_ms:
            entry["sampledMs"] = it.sampled_ms
        if it.manual_tags is not None:
            entry["manualTags"] = list(dict.fromkeys(it.manual_tags))
        if it.content_hash:
            entry["contentHash"] = it.content_hash
        if it.perceptual_hash:
            entry["perceptualHash"] = it.perceptual_hash

        # Optional PC AI sidecar metadata (safely ignored by existing v1.2.2 Android restoreArchive)
        ai_meta: dict[str, Any] = {}
        if it.engine_id:
            ai_meta["engineId"] = it.engine_id
        if it.dinov2_vec:
            ai_meta["dinov2VecB64"] = base64.b64encode(it.dinov2_vec).decode("ascii")
        if it.scene_vectors:
            ai_meta["sceneVectorsB64"] = base64.b64encode(it.scene_vectors).decode("ascii")
        if it.siglip_vec:
            ai_meta["siglipVecB64"] = base64.b64encode(it.siglip_vec).decode("ascii")
        if it.block_hash:
            ai_meta["blockHashB64"] = base64.b64encode(it.block_hash).decode("ascii")
        if it.face_center_x is not None:
            ai_meta["faceCenterX"] = it.face_center_x
        if it.face_center_y is not None:
            ai_meta["faceCenterY"] = it.face_center_y
        if it.face_box_norm:
            ai_meta["faceBoxNorm"] = it.face_box_norm
        if it.face_count:
            ai_meta["faceCount"] = it.face_count
        if it.aesthetic_score:
            ai_meta["aestheticScore"] = it.aesthetic_score
        if it.text_ratio:
            ai_meta["textRatio"] = it.text_ratio
        if it.ocr_text:
            ai_meta["ocrText"] = it.ocr_text
        if ai_meta:
            entry["pcAiFeatures"] = ai_meta

        manifest_items.append(entry)

    manifest = {
        "formatVersion": 1,
        "exportedAt": now_ms,
        "favoriteTags": sorted(set(favorite_tags or [])),
        "tagThresholds": tag_thresholds or {},
        "albums": albums or [],
        "smartAlbums": smart_albums or [],
        "items": manifest_items,
    }

    out_path.parent.mkdir(parents=True, exist_ok=True)
    total = len(items)
    with tempfile.TemporaryFile(mode="w+b", dir=out_path.parent) as tmp_zip:
        with zipfile.ZipFile(tmp_zip, "w") as zf:
            zf.writestr(
                "manifest.json",
                json.dumps(manifest, ensure_ascii=False).encode("utf-8"),
                compress_type=zipfile.ZIP_DEFLATED,
            )
            for idx, it in enumerate(items):
                if on_progress is not None:
                    on_progress(idx, total, f"写入归档 {idx + 1}/{total}: {it.display_name}")
                zf.write(it.media_path, arcname=f"media/{it.entry_key}.bin", compress_type=zipfile.ZIP_STORED)
                if it.thumb_jpeg:
                    zf.writestr(f"thumbs/{it.entry_key}.jpg", it.thumb_jpeg, compress_type=zipfile.ZIP_STORED)

        if on_progress is not None:
            on_progress(total, total, "AES-256-GCM 流式加密 .ptvault...")
        tmp_zip.seek(0)
        _encrypt_stream_to_ptvb(tmp_zip, out_path, password, iterations=pbkdf2_iterations)
    return out_path


def unpack_ptvault(
    archive_path: Path,
    password: str,
    extract_dir: Path,
) -> dict[str, Any]:
    """Decrypt a `.ptvault` archive and extract media + manifest metadata to `extract_dir`."""
    created_dirs: list[Path] = []
    created_files: list[Path] = []
    media_out_dir = extract_dir / "media"
    try:
        for directory in (extract_dir, media_out_dir):
            if not directory.exists():
                directory.mkdir(parents=True)
                created_dirs.append(directory)
        with tempfile.TemporaryFile(mode="w+b", dir=extract_dir) as tmp_zip:
            _decrypt_ptvb_to_stream(archive_path, tmp_zip, password)
            tmp_zip.seek(0)
            with zipfile.ZipFile(tmp_zip, "r") as zf:
                if "manifest.json" not in zf.namelist():
                    raise VaultCodecError("归档缺少 manifest.json")
                manifest = json.loads(zf.read("manifest.json").decode("utf-8"))
                items_by_key = {it["entryKey"]: it for it in manifest.get("items", [])}
                extracted_items: list[dict[str, Any]] = []

                # Android streams feature records as separate ZIP entries to keep the manifest small.
                for entry in zf.infolist():
                    name = entry.filename
                    if not name.startswith("features/") or not name.endswith(".json") or entry.file_size > 20 * 1024:
                        continue
                    meta = items_by_key.get(name[len("features/"):-len(".json")])
                    if meta is None or "pcAiFeatures" in meta:
                        continue
                    try:
                        features = json.loads(zf.read(entry).decode("utf-8"))
                    except (ValueError, UnicodeError):
                        continue
                    if isinstance(features, dict):
                        meta["pcAiFeatures"] = features

                for index, entry in enumerate(zf.infolist()):
                    name = entry.filename
                    if not (name.startswith("media/") and name.endswith(".bin")):
                        continue
                    key = name[len("media/") : -len(".bin")]
                    meta = items_by_key.get(key)
                    if meta is None:
                        continue
                    suffix = Path(str(meta.get("displayName") or "")).suffix.lower()
                    if not re.fullmatch(r"\.[a-z0-9]{1,12}", suffix):
                        suffix = ".bin"
                    dest = media_out_dir / f"{index:06d}{suffix}"
                    with zf.open(entry, "r") as src, dest.open("xb") as dst:
                        created_files.append(dest)
                        shutil.copyfileobj(src, dst, length=256 * 1024)
                    if dest.stat().st_size == 0:
                        dest.unlink()
                        continue
                    extracted_items.append({"meta": meta, "local_path": dest})

        return {
            "manifest": manifest,
            "items": extracted_items,
        }
    except BaseException:
        for dest in reversed(created_files):
            try:
                dest.unlink(missing_ok=True)
            except OSError:
                continue
        for directory in reversed(created_dirs):
            try:
                directory.rmdir()
            except OSError:
                continue
        raise
