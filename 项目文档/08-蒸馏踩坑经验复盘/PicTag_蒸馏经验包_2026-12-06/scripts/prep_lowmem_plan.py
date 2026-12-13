#!/usr/bin/env python3
"""PicTag 一次性索引导出器（跑完即退出，释放全部 PyArrow 内存）

产出：
  data/lowmem_plan/order.txt            选中桶的顺序（每行一个 k）
  data/lowmem_plan/bucket_{k:04d}.tsv   每桶目标行：pid \t bucket \t tag_string
  data/lowmem_plan/base_count.txt       起始已有图片总数

设计：
  两遍扫描。第一遍只统计每桶各类别数量（内存极小），据此贪心选桶；
  第二遍只把选中桶的行写出，用「每桶缓冲 500 行再落盘」避免 250 个常开句柄。
"""
from __future__ import annotations

import gc
import json
import os
import re
import sys
from collections import defaultdict
from pathlib import Path

import pyarrow as pa
import pyarrow.compute as pc
import pyarrow.parquet as pq

BASE = Path("/root/autodl-tmp")
DATA = BASE / "data"
SPEC = BASE / "pictag_distill/pk/spec/required_tag_lists.json"
PARQUET = DATA / "metadata.parquet"
PLAN = DATA / "lowmem_plan"

SHARD_MOD = 1000
TARGET_TOTAL = 220_000
QUOTA = {
    "general": 0.50,
    "furry_anthro": 0.23,
    "male_confusion": 0.12,
    "pokemon_mix": 0.08,
    "comic_manga": 0.07,
}
CATS = ("furry_anthro", "male_confusion", "pokemon_mix", "comic_manga")


def compile_word_regex(tags):
    clean = sorted({t.strip().lower().replace("_", " ") for t in tags if t and t.strip()},
                   key=len, reverse=True)
    return re.compile(r"(?<= )(?:" + "|".join(re.escape(t) for t in clean) + r")(?= )")


def load_spec():
    spec = json.loads(SPEC.read_text(encoding="utf-8"))
    bl = compile_word_regex(spec["strict_autodl_sfw_blacklist_tags"])
    b = spec["hard_example_buckets"]
    rx = {
        "furry_anthro": compile_word_regex(b["furry_anthro"]),
        "male_confusion": compile_word_regex(b["male_confusion"]),
        "pokemon_mix": compile_word_regex(b["pokemon_positive"] + b["non_pokemon_creatures"]),
        "comic_manga": compile_word_regex(b["comic_manga"]),
    }
    return bl, rx


def classify(tag_string, bl, rx):
    padded = " " + tag_string.lower().replace("_", " ") + " "
    if bl.search(padded):
        return False, ""
    for name in CATS:
        if rx[name].search(padded):
            return True, name
    return True, "general"


def scan_have():
    have = set()
    n_tr = n_va = 0
    for split in ("train", "val"):
        d = DATA / "images" / split
        if not d.is_dir():
            continue
        c = 0
        with os.scandir(d) as it:
            for e in it:
                if e.name.endswith(".webp"):
                    c += 1
                    try:
                        have.add(int(e.name[:-5]))
                    except ValueError:
                        pass
        if split == "train":
            n_tr = c
        else:
            n_va = c
    return have, n_tr, n_va


def main() -> int:
    PLAN.mkdir(parents=True, exist_ok=True)
    for old in PLAN.glob("*"):
        if old.is_file():
            old.unlink()

    have, n_tr, n_va = scan_have()
    base_total = n_tr + n_va
    (PLAN / "base_count.txt").write_text(str(base_total))
    print(f"[起始] 磁盘已有 train={n_tr:,} val={n_va:,} 合计={base_total:,}", flush=True)
    if base_total >= TARGET_TOTAL:
        print("PLAN_DONE (已达目标，无需下载)")
        return 0

    bl, rx = load_spec()
    need_n = TARGET_TOTAL - base_total
    print(f"[目标] 还需 {need_n:,} 张", flush=True)

    # ---------- 第一遍：统计每桶各类别数量 ----------
    pf = pq.ParquetFile(PARQUET)
    tally = defaultdict(lambda: defaultdict(int))
    nb = 0
    for batch in pf.iter_batches(batch_size=30000, columns=["id", "rating", "tag_string"]):
        t = pa.Table.from_batches([batch])
        del batch
        t = t.filter(pc.equal(t.column("rating"), "g"))
        if t.num_rows:
            for pid, ts in zip(t.column("id").to_pylist(), t.column("tag_string").to_pylist()):
                if pid in have:
                    continue
                ok, cat = classify(ts, bl, rx)
                if ok:
                    tally[pid % SHARD_MOD][cat] += 1
        del t
        nb += 1
        if nb % 10 == 0:
            pa.default_memory_pool().release_unused()
            gc.collect()
            print(f"  [统计] 批次 {nb} 桶数 {len(tally)}", flush=True)
    pa.default_memory_pool().release_unused()
    gc.collect()
    print(f"[统计] 完成，共 {len(tally)} 个可用桶", flush=True)

    # ---------- 贪心选桶 ----------
    need = {c: int(need_n * f) for c, f in QUOTA.items()}
    chosen, cur = [], dict(need)
    pool = list(tally.keys())
    while len(chosen) < 400:
        best_k, best_gain = None, -1
        for k in pool:
            if k in chosen:
                continue
            gain = sum(min(cur.get(c, 0), tally[k].get(c, 0)) for c in cur)
            if gain > best_gain:
                best_gain, best_k = gain, k
        if best_k is None or best_gain <= 0:
            break
        chosen.append(best_k)
        for c in cur:
            cur[c] = max(0, cur[c] - tally[best_k].get(c, 0))
        if sum(cur.values()) == 0:
            break
    print(f"[选桶] 选中 {len(chosen)} 个，配额剩余 {cur}", flush=True)

    # ---------- 第二遍：只导出选中桶 ----------
    sel = set(chosen)
    bufs = defaultdict(list)
    written = defaultdict(int)

    def flush(k):
        if not bufs[k]:
            return
        with open(PLAN / f"bucket_{k:04d}.tsv", "a", encoding="utf-8") as f:
            for pid, cat, ts in bufs[k]:
                f.write(f"{pid}\t{cat}\t{ts}\n")
        written[k] += len(bufs[k])
        bufs[k].clear()

    pf = pq.ParquetFile(PARQUET)
    nb = 0
    for batch in pf.iter_batches(batch_size=30000, columns=["id", "rating", "tag_string"]):
        t = pa.Table.from_batches([batch])
        del batch
        t = t.filter(pc.equal(t.column("rating"), "g"))
        if t.num_rows:
            for pid, ts in zip(t.column("id").to_pylist(), t.column("tag_string").to_pylist()):
                if pid in have:
                    continue
                k = pid % SHARD_MOD
                if k not in sel:
                    continue
                ok, cat = classify(ts, bl, rx)
                if not ok:
                    continue
                bufs[k].append((pid, cat, ts))
                if len(bufs[k]) >= 500:
                    flush(k)
        del t
        nb += 1
        if nb % 10 == 0:
            for k in list(bufs.keys()):
                flush(k)
            pa.default_memory_pool().release_unused()
            gc.collect()
            print(f"  [导出] 批次 {nb}", flush=True)
    for k in list(bufs.keys()):
        flush(k)
    pa.default_memory_pool().release_unused()
    gc.collect()

    # ---------- 写 order.txt（按产出量降序）----------
    order = [k for k in chosen if written.get(k, 0) > 0]
    order.sort(key=lambda k: -written[k])
    (PLAN / "order.txt").write_text("\n".join(str(k) for k in order) + "\n")
    total_planned = sum(written.values())
    print(f"[完成] {len(order)} 个桶，计划 {total_planned:,} 张", flush=True)
    print("PLAN_DONE")
    return 0


if __name__ == "__main__":
    sys.exit(main())
