"""Exact (byte + EXIF-normalized pixel) & visual-near duplicate detection for ArcanaTag PC."""

from __future__ import annotations

from collections import defaultdict
from pathlib import Path
from typing import Any, Callable

import numpy as np
from PIL import Image, ImageOps

from .media_utils import (
    block_hash_distance,
    compute_block_hash_b64,
    PIXEL_HASH_ALGORITHM,
    PIXEL_HASH_VERSION,
    file_revision,
    read_exact_evidence,
    is_degenerate_phash,
)


def _phash_hamming(a: str, b: str) -> int:
    try:
        return (int(a, 16) ^ int(b, 16)).bit_count()
    except Exception:
        return 64


def _cosine(a: list[float] | None, b: list[float] | None) -> float:
    if not a or not b or len(a) != len(b):
        return 0.0
    va = np.asarray(a, dtype=np.float32)
    vb = np.asarray(b, dtype=np.float32)
    na = float(np.linalg.norm(va))
    nb = float(np.linalg.norm(vb))
    if na < 1e-8 or nb < 1e-8:
        return 0.0
    return float(np.dot(va, vb) / (na * nb))


def _pick_best_keep_id(group: list[dict[str, Any]]) -> str:
    best = max(
        group,
        key=lambda x: (
            int(x.get("width") or 0) * int(x.get("height") or 0),
            int(x.get("size_bytes") or 0),
            str(x.get("item_id") or ""),
        ),
    )
    return str(best["item_id"])


def is_current_pixel_evidence(item: dict[str, Any]) -> bool:
    if (
        item.get("pixel_hash_algorithm") != PIXEL_HASH_ALGORITHM
        or item.get("pixel_hash_version") != PIXEL_HASH_VERSION
        or not item.get("pixel_hash")
        or item.get("pixel_hash_content_hash") != item.get("content_hash")
        or not item.get("content_hash")
        or not item.get("source_revision")
        or item.get("is_animated_gif")
        or item.get("media_type", "image") != "image"
    ):
        return False
    path = item.get("source_path")
    try:
        return not path or file_revision(Path(path)) == item["source_revision"]
    except OSError:
        return False


def _active(item: dict[str, Any]) -> bool:
    return not item.get("trashed_at") and not item.get("deleted")


def _group(kind: str, digest: str, label: str, members: list[dict[str, Any]]) -> dict[str, Any]:
    return {
        "group_id": f"{kind}:{digest}",
        "kind": kind,
        "label": label,
        "similarity": 100,
        "recommended_keep_id": _pick_best_keep_id(members),
        "items": members,
    }


def scan_exact_duplicates(items: list[dict[str, Any]]) -> list[dict[str, Any]]:
    by_sha: dict[str, list[dict[str, Any]]] = defaultdict(list)
    by_px: dict[str, list[dict[str, Any]]] = defaultdict(list)
    active = [item for item in items if _active(item)]
    for item in active:
        digest = (item.get("content_hash") or "").strip().lower()
        if digest:
            by_sha[digest].append(item)
    groups = [
        _group("BYTE_IDENTICAL", digest, "字节完全一致", members)
        for digest, members in by_sha.items() if len(members) > 1
    ]
    # A byte group contributes one verified representative to the pixel groups.
    # Its siblings retain their own direct byte evidence.
    represented: set[str] = set()
    for item in sorted(active, key=lambda member: str(member["item_id"])):
        if not is_current_pixel_evidence(item):
            continue
        digest = item["content_hash"]
        if digest not in represented:
            by_px[item["pixel_hash"]].append(item)
            represented.add(digest)
    groups.extend(
        _group("NORMALIZED_PIXEL_IDENTICAL", digest, "像素完全一致", members)
        for digest, members in by_px.items() if len(members) > 1
    )
    return groups


def has_direct_exact_evidence(keep: dict[str, Any], target: dict[str, Any], kind: str) -> bool:
    if not (_active(keep) and _active(target)) or keep["item_id"] == target["item_id"]:
        return False
    if kind not in {"BYTE_IDENTICAL", "NORMALIZED_PIXEL_IDENTICAL"}:
        return False
    pixel = kind == "NORMALIZED_PIXEL_IDENTICAL"
    if pixel and not (is_current_pixel_evidence(keep) and is_current_pixel_evidence(target)):
        return False
    try:
        a = read_exact_evidence(Path(keep["source_path"]), pixel)
        b = read_exact_evidence(Path(target["source_path"]), pixel)
    except (KeyError, OSError, ValueError):
        return False
    if a[0] != keep.get("content_hash") or b[0] != target.get("content_hash"):
        return False
    if pixel:
        return bool(a[1]) and a[1] == b[1] == keep.get("pixel_hash") == target.get("pixel_hash")
    return a[0] == b[0]


def scan_visual_near_duplicates(
    items: list[dict[str, Any]],
    exact_groups: list[dict[str, Any]] | None = None,
    max_phash_dist: int = 6,
    min_emb_cos: float = 0.92,
    max_block_dist: float = 18.0,
) -> list[dict[str, Any]]:
    """Find visually near-duplicate items while rejecting degenerate pHashes & distinct diffs."""
    exact_ids: set[str] = set()
    for g in exact_groups or []:
        for it in g.get("items") or []:
            exact_ids.add(str(it["item_id"]))

    candidates = [
        x for x in items
        if not x.get("trashed_at")
        and not x.get("deleted")
        and str(x["item_id"]) not in exact_ids
        and not is_degenerate_phash(str(x.get("perceptual_hash") or ""))
    ]

    radius = max(10, max_phash_dist)
    bands = radius // 2 + 1
    buckets: list[dict[int, list[int]]] = [defaultdict(list) for _ in range(bands)]
    edges: dict[int, dict[int, int]] = defaultdict(dict)
    for i, a in enumerate(candidates):
        ar_a = int(a.get("width") or 0) / max(1, int(a.get("height") or 0))
        if ar_a <= 0:
            continue
        ph_a = str(a["perceptual_hash"])
        bits = int(ph_a, 16)
        peers = set()
        for band, index in enumerate(buckets):
            offset = band * 64 // bands
            length = (band + 1) * 64 // bands - offset
            key = (bits >> offset) & ((1 << length) - 1)
            peers.update(index[key])
            for bit in range(length):
                peers.update(index.get(key ^ (1 << bit), ()))
            index[key].append(i)
        for j in sorted(peers):
            b = candidates[j]
            ar_b = int(b.get("width") or 0) / max(1, int(b.get("height") or 0))
            if ar_b <= 0 or max(ar_a / ar_b, ar_b / ar_a) > 1.15:
                continue
            hamming = _phash_hamming(ph_a, str(b["perceptual_hash"]))
            if hamming > radius:
                continue
            left = a.get("block_hash_b64")
            right = b.get("block_hash_b64")
            if not left or not right or block_hash_distance(left, right) > max_block_dist:
                continue
            cosine = _cosine(a.get("emb_vis"), b.get("emb_vis"))
            if hamming <= max_phash_dist or (hamming <= 10 and cosine >= min_emb_cos):
                edges[j][i] = max(70, 100 - hamming * 3)

    groups = []
    covered: set[tuple[int, int]] = set()
    for anchor, neighbors in edges.items():
        remaining = [peer for peer in neighbors if (anchor, peer) not in covered]
        while remaining:
            members, deferred = [anchor], []
            samples = []
            for peer in remaining:
                direct = [edges.get(index, {}).get(peer) for index in members]
                if all(score is not None for score in direct):
                    samples.extend(direct)
                    covered.update((index, peer) for index in members)
                    members.append(peer)
                else:
                    deferred.append(peer)
            items_in_group = [candidates[index] for index in members]
            groups.append({
                "group_id": f"near:{items_in_group[0]['item_id']}:{items_in_group[1]['item_id']}",
                "kind": "VISUAL_NEAR",
                "label": "结构相似度",
                "similarity": min(samples),
                "recommended_keep_id": _pick_best_keep_id(items_in_group),
                "items": items_in_group,
            })
            remaining = deferred
    return groups


def backfill_missing_pixel_hashes(
    items: list[dict[str, Any]],
    on_progress: Callable[[int, int], None] | None = None,
) -> int:
    todo = [
        it for it in items
        if _active(it)
        and it.get("media_type", "image") == "image"
        and not it.get("is_animated_gif")
        and (not is_current_pixel_evidence(it) or not it.get("block_hash_b64"))
        and it.get("source_path")
    ]
    updated = 0
    for idx, item in enumerate(todo):
        try:
            path = Path(item["source_path"])
            content_hash, pixels, revision = read_exact_evidence(path, pixel=True)
            if item.get("content_hash") not in (None, "", content_hash):
                continue
            if not pixels:
                continue
            block = item.get("block_hash_b64")
            if not block:
                with Image.open(path) as original:
                    block = compute_block_hash_b64(ImageOps.exif_transpose(original))
            if file_revision(path) != revision:
                continue
            item.update(
                content_hash=content_hash,
                pixel_hash=pixels,
                pixel_hash_algorithm=PIXEL_HASH_ALGORITHM,
                pixel_hash_version=PIXEL_HASH_VERSION,
                pixel_hash_content_hash=content_hash,
                source_revision=revision,
                block_hash_b64=block,
            )
            updated += 1
        except (OSError, ValueError, Image.DecompressionBombError):
            pass
        finally:
            if on_progress is not None:
                on_progress(idx + 1, len(todo))
    return updated
