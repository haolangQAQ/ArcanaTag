"""Exact (byte + EXIF-normalized pixel) & visual-near duplicate detection for ArcanaTag PC."""

from __future__ import annotations

from collections import defaultdict
from pathlib import Path
from typing import Any, Callable

import numpy as np
from PIL import Image

from .media_utils import (
    block_hash_distance,
    compute_block_hash_b64,
    compute_normalized_pixel_hash,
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


def scan_exact_duplicates(items: list[dict[str, Any]]) -> list[dict[str, Any]]:
    """Return BYTE_IDENTICAL and NORMALIZED_PIXEL_IDENTICAL duplicate groups."""
    active = [x for x in items if not x.get("trashed_at") and not x.get("deleted")]
    groups: list[dict[str, Any]] = []
    paired_ids: set[str] = set()

    by_sha: dict[str, list[dict[str, Any]]] = defaultdict(list)
    for it in active:
        ch = (it.get("content_hash") or "").strip().lower()
        if ch:
            by_sha[ch].append(it)

    for ch, grp in by_sha.items():
        if len(grp) >= 2:
            keep_id = _pick_best_keep_id(grp)
            for g in grp:
                paired_ids.add(str(g["item_id"]))
            groups.append({
                "group_id": f"byte:{ch[:12]}",
                "kind": "BYTE_IDENTICAL",
                "label": "字节完全一致",
                "similarity": 100,
                "recommended_keep_id": keep_id,
                "items": grp,
            })

    by_px: dict[str, list[dict[str, Any]]] = defaultdict(list)
    for it in active:
        if str(it["item_id"]) in paired_ids:
            continue
        px = (it.get("pixel_hash") or "").strip().lower()
        if px:
            by_px[px].append(it)

    for px, grp in by_px.items():
        if len(grp) >= 2:
            keep_id = _pick_best_keep_id(grp)
            groups.append({
                "group_id": f"pixel:{px[:12]}",
                "kind": "NORMALIZED_PIXEL_IDENTICAL",
                "label": "像素完全一致",
                "similarity": 100,
                "recommended_keep_id": keep_id,
                "items": grp,
            })

    return groups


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

    n = len(candidates)
    parent = list(range(n))

    def find(i: int) -> int:
        while parent[i] != i:
            parent[i] = parent[parent[i]]
            i = parent[i]
        return i

    def union(i: int, j: int) -> None:
        ri, rj = find(i), find(j)
        if ri != rj:
            parent[rj] = ri

    best_sim: dict[tuple[int, int], int] = {}
    for i in range(n):
        a = candidates[i]
        wa, ha = max(1, int(a.get("width") or 1)), max(1, int(a.get("height") or 1))
        ar_a = wa / float(ha)
        ph_a = str(a.get("perceptual_hash") or "")
        bh_a = str(a.get("block_hash_b64") or "")
        ev_a = a.get("emb_vis")

        for j in range(i + 1, n):
            b = candidates[j]
            wb, hb = max(1, int(b.get("width") or 1)), max(1, int(b.get("height") or 1))
            ar_b = wb / float(hb)
            if max(ar_a / ar_b, ar_b / ar_a) > 1.15:
                continue

            ph_b = str(b.get("perceptual_hash") or "")
            hdist = _phash_hamming(ph_a, ph_b)
            cos = _cosine(ev_a, b.get("emb_vis")) if (ev_a and b.get("emb_vis")) else None

            matched = False
            sim = 0
            if cos is not None and cos >= min_emb_cos and hdist <= 10:
                matched = True
                sim = int(round(cos * 100))
            elif hdist <= max_phash_dist:
                bh_b = str(b.get("block_hash_b64") or "")
                if bh_a and bh_b:
                    bdist = block_hash_distance(bh_a, bh_b)
                    if bdist <= max_block_dist:
                        matched = True
                        sim = max(80, 100 - hdist * 3)
                elif hdist <= 4:
                    matched = True
                    sim = max(82, 100 - hdist * 3)

            if matched:
                union(i, j)
                best_sim[(i, j)] = sim

    buckets: dict[int, list[int]] = defaultdict(list)
    for i in range(n):
        buckets[find(i)].append(i)

    groups: list[dict[str, Any]] = []
    for root, idxs in buckets.items():
        if len(idxs) < 2:
            continue
        grp_items = [candidates[i] for i in idxs]
        sims = [best_sim[(min(i, j), max(i, j))] for i in idxs for j in idxs if i < j and (i, j) in best_sim]
        avg_sim = int(round(sum(sims) / len(sims))) if sims else 90
        groups.append({
            "group_id": f"near:{candidates[root]['item_id'][:10]}",
            "kind": "VISUAL_NEAR",
            "label": "视觉近似 / 差分",
            "similarity": avg_sim,
            "recommended_keep_id": _pick_best_keep_id(grp_items),
            "items": grp_items,
        })
    return groups


def backfill_missing_pixel_hashes(
    items: list[dict[str, Any]],
    on_progress: Callable[[int, int], None] | None = None,
) -> int:
    """Compute missing `pixel_hash` and `block_hash_b64` for existing image items."""
    todo = [
        it for it in items
        if not it.get("trashed_at")
        and not it.get("deleted")
        and (it.get("media_type") or "image") == "image"
        and (not it.get("pixel_hash") or not it.get("block_hash_b64"))
        and it.get("source_path")
        and Path(str(it["source_path"])).is_file()
    ]
    total = len(todo)
    updated = 0
    for idx, it in enumerate(todo):
        try:
            with Image.open(Path(str(it["source_path"]))) as im:
                rgb = im.convert("RGB")
                if not it.get("pixel_hash"):
                    it["pixel_hash"] = compute_normalized_pixel_hash(rgb)
                if not it.get("block_hash_b64"):
                    it["block_hash_b64"] = compute_block_hash_b64(rgb)
                updated += 1
        except Exception:
            pass
        if on_progress is not None:
            on_progress(idx + 1, total)
    return updated
