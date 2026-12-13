#!/usr/bin/env python3
"""PicTag / Arcana Wave1 资产校验器.

用途:
  1. 递归扫描本目录, 定位 6 个目标文件 (平铺或保持子目录结构均可)
  2. 逐个核对文件大小 (期望值 ±8% 容差)
  3. 计算 SHA256 并生成 SHA256SUMS.json
  4. 打印缺失 / 尺寸异常 / 齐全 的结论

用法:
  python verify_sha256.py            # 校验并写 SHA256SUMS.json
  python verify_sha256.py --strict   # 尺寸超出容差即视为失败 (退出码 1)
"""
from __future__ import annotations

import hashlib
import json
import sys
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parent

# (相对路径, 期望字节数, 说明)
# 期望值 = Drive 下载产物的真实字节数 (2026-12-12 基准), 非四舍五入的 "约 X MB"
EXPECTED = [
    ("exports/arcana_p0/arcana_binary_512_proj.onnx", 3_674_676, "P0 二值投影头"),
    ("exports/arcana_p0/idf_weights_22k.npy", 88_128, "P0 IDF 权重 (22k)"),
    ("exports/arcana_aux/marqo_nsfw_384_q8.onnx", 6_823_013, "AUX NSFW 分类器 (q8)"),
    ("exports/arcana_fortuna/fortuna_side_adapter_q8.onnx", 13_990_158, "Fortuna side adapter (q8)"),
    ("exports/arcana_fortuna/W_char_128x128_fp16.npy", 32_896, "Fortuna char embedding (fp16)"),
    ("exports/arcana_fortuna/fortuna_compose_head.onnx", 5_922_753, "Fortuna compose head"),
]

# 白名单之外的已知可选产物 (存在则记录, 不参与合格判定)
OPTIONAL = [
    "arcana_binary_512_proj.pt",
    "top8k_tag_text_int8.npz",
    "fortuna_side_adapter_fp32.onnx",
]

EXCLUDED = ["fg_clip2_text_q8.onnx"]  # 833 MB, 已淘汰, 不应出现
TOLERANCE = 0.02
MIN_TOL_BYTES = 0


def sha256_of(path: Path, chunk: int = 1 << 20) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for block in iter(lambda: f.read(chunk), b""):
            h.update(block)
    return h.hexdigest()


def find_file(name: str) -> Path | None:
    direct = ROOT / name
    if direct.is_file():
        return direct
    base = Path(name).name
    hits = [p for p in ROOT.rglob(base) if p.is_file()]
    if not hits:
        return None
    # 优先选择路径尾部与期望相对路径最匹配的一个
    want = Path(name).parts
    hits.sort(key=lambda p: sum(1 for a, b in zip(reversed(p.parts), reversed(want)) if a == b), reverse=True)
    return hits[0]


def size_ok(actual: int, expected: int) -> bool:
    tol = max(int(expected * TOLERANCE), MIN_TOL_BYTES)
    return abs(actual - expected) <= tol


def human(n: int) -> str:
    for unit in ("B", "KB", "MB", "GB"):
        if n < 1024 or unit == "GB":
            return f"{n:.2f} {unit}" if unit != "B" else f"{n} B"
        n /= 1024
    return f"{n:.2f} GB"


def main() -> int:
    strict = "--strict" in sys.argv
    entries, missing, bad_size = [], [], []

    for rel, exp, desc in EXPECTED:
        hit = find_file(rel)
        if hit is None:
            missing.append(rel)
            entries.append(
                {"path": rel, "status": "MISSING", "expected_size": exp, "description": desc}
            )
            continue

        size = hit.stat().st_size
        ok = size_ok(size, exp)
        if not ok:
            bad_size.append((rel, size, exp))
        entries.append(
            {
                "path": rel,
                "local_path": str(hit.relative_to(ROOT)).replace("\\", "/"),
                "status": "OK" if ok else "SIZE_MISMATCH",
                "size_bytes": size,
                "size_human": human(size),
                "expected_size": exp,
                "description": desc,
                "sha256": sha256_of(hit),
            }
        )

    # 淘汰文件 / 可选附件检查
    excluded_found = [
        str(p.relative_to(ROOT)).replace("\\", "/")
        for name in EXCLUDED
        for p in ROOT.rglob(name)
    ]
    optional_found = []
    for name in OPTIONAL:
        for p in ROOT.rglob(name):
            optional_found.append(
                {
                    "name": name,
                    "local_path": str(p.relative_to(ROOT)).replace("\\", "/"),
                    "size_bytes": p.stat().st_size,
                    "sha256": sha256_of(p),
                }
            )

    total = sum(e.get("size_bytes", 0) for e in entries)
    all_ok = not missing and not bad_size

    manifest = {
        "manifest_version": 1,
        "generated_at": datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds"),
        "root": str(ROOT),
        "algorithm": "sha256",
        "summary": {
            "expected_files": len(EXPECTED),
            "present_files": len(EXPECTED) - len(missing),
            "total_bytes": total,
            "total_human": human(total),
            "all_ok": all_ok,
            "missing": missing,
            "size_mismatch": [m[0] for m in bad_size],
            "excluded_files_found": excluded_found,
        },
        "files": entries,
        "optional_extras": optional_found,
    }

    out = ROOT / "SHA256SUMS.json"
    out.write_text(json.dumps(manifest, indent=2, ensure_ascii=False), encoding="utf-8")

    # ---- 报告 ----
    print(f"root: {ROOT}")
    print(f"{'status':<14}{'size':>12}  {'expected':>12}  file")
    print("-" * 78)
    for e in entries:
        if e["status"] == "MISSING":
            print(f"{'MISSING':<14}{'-':>12}  {human(e['expected_size']):>12}  {e['path']}")
        else:
            print(
                f"{e['status']:<14}{e['size_human']:>12}  {human(e['expected_size']):>12}  {e['local_path']}"
            )
    print("-" * 78)
    print(f"present {len(EXPECTED) - len(missing)}/{len(EXPECTED)}   total {human(total)}")

    if excluded_found:
        print(f"[WARN] 发现已淘汰文件, 建议删除: {', '.join(excluded_found)}")

    if all_ok:
        print(f"[OK] 6/6 文件齐全, 尺寸全部在容差内 -> {out.name}")
        return 0

    if missing:
        print(f"[FAIL] 缺失 {len(missing)} 个文件:")
        for m in missing:
            print(f"       - {m}")
    if bad_size:
        print("[FAIL] 尺寸异常:")
        for rel, size, exp in bad_size:
            print(f"       - {rel}: 实际 {human(size)} / 期望 {human(exp)}")
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
