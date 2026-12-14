"""Series / 套图 & 差分 clustering detector (parity with Android SeriesClusterDetector.kt)."""

from __future__ import annotations

import re
from collections import defaultdict
from pathlib import Path
from typing import Any

_PIXIV_RE = re.compile(r"^(\d+)_p\d+.*$", re.IGNORECASE)
_SEQ_RE = re.compile(r"^(.+?)[_\-\s]*(?:\(\d+\)|\[\d+\]|p\d+|diff\d+|v\d+|\d{1,3})$", re.IGNORECASE)


def _extract_stem_key(filename: str) -> tuple[str, str] | None:
    stem = Path(filename).stem
    m = _PIXIV_RE.match(stem)
    if m:
        return f"pixiv:{m.group(1)}", f"Pixiv #{m.group(1)}"
    m2 = _SEQ_RE.match(stem)
    if m2:
        base = m2.group(1).strip("_- ")
        if len(base) >= 3:
            return f"seq:{base.lower()}", base
    return None


def scan_series_clusters(
    items: list[dict[str, Any]],
    dismissed_ids: set[str] | None = None,
) -> list[dict[str, Any]]:
    """Group un-trashed items into candidate Series / 套图 clusters."""
    dismissed = dismissed_ids or set()
    active = [x for x in items if not x.get("trashed_at") and not x.get("deleted")]

    buckets: dict[str, dict[str, Any]] = {}
    for it in active:
        name = str(it.get("display_name") or it.get("source_path") or "")
        ext = _extract_stem_key(name)
        if not ext:
            continue
        key, label = ext
        folder = str(Path(str(it.get("source_path") or "")).parent).lower()
        cid = f"{key}@{hash(folder) & 0xFFFF:04x}"
        if cid in dismissed:
            continue
        if cid not in buckets:
            buckets[cid] = {
                "cluster_id": cid,
                "suggested_name": label,
                "reason": "文件名序号 / Pixiv 套图匹配",
                "items": [],
            }
        buckets[cid]["items"].append(it)

    clusters: list[dict[str, Any]] = []
    for c in buckets.values():
        if len(c["items"]) < 2:
            continue
        c["items"].sort(key=lambda x: str(x.get("display_name") or ""))
        clusters.append({
            "cluster_id": c["cluster_id"],
            "suggested_name": c["suggested_name"],
            "reason": c["reason"],
            "count": len(c["items"]),
            "cover_item_id": c["items"][0]["item_id"],
            "item_ids": [x["item_id"] for x in c["items"]],
        })

    clusters.sort(key=lambda x: (-x["count"], x["suggested_name"]))
    return clusters
