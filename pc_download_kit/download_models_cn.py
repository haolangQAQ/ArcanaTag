#!/usr/bin/env python3
"""
PicTag PC 端打标模型国内免梯子智能下载与验收脚本。
强制走 hf-mirror.com 与 ModelScope 国内源，按白名单精确拉取所需文件，不整仓盲下。
"""

from __future__ import annotations

import os

# 必须在导入 huggingface_hub 之前设置国内镜像环境变量
os.environ["HF_ENDPOINT"] = "https://hf-mirror.com"
os.environ["HF_HUB_ENABLE_HF_TRANSFER"] = "0"
os.environ.setdefault("HF_HUB_DISABLE_SYMLINKS_WARNING", "1")

import argparse
import importlib.util
import json
import re
import sys
import time
from pathlib import Path
from typing import Any


def parse_args() -> argparse.Namespace:
    script_dir = Path(__file__).resolve().parent
    parser = argparse.ArgumentParser(description="PicTag PC 模型国内免梯子下载器")
    parser.add_argument(
        "--target-dir",
        default=r"C:\Users\chx27\Desktop\pictag\pc_models",
        help="模型本地保存根目录（默认 C:\\Users\\chx27\\Desktop\\pictag\\pc_models）",
    )
    parser.add_argument(
        "--manifest",
        default=str(script_dir / "models_manifest.json"),
        help="模型清单 JSON 路径",
    )
    parser.add_argument(
        "--include-optional",
        action="store_true",
        help="同时下载可选模型（如 siglip2-so400m-patch16-naflex）",
    )
    parser.add_argument(
        "--only",
        default="",
        help="仅下载指定 id（英文逗号分隔，例如 cl_tagger_v2,jtp3_hydra）",
    )
    parser.add_argument(
        "--dry-run",
        action="store_true",
        help="只探测并打印将下载的文件列表，不实际下载",
    )
    return parser.parse_args()


def require_hf_api():
    try:
        from huggingface_hub import HfApi, hf_hub_download
    except ImportError as exc:
        raise RuntimeError(
            "未安装 huggingface_hub，请先执行：\n"
            "pip install -r requirements-cn.txt -i https://pypi.tuna.tsinghua.edu.cn/simple"
        ) from exc
    return HfApi(endpoint="https://hf-mirror.com"), hf_hub_download


def natural_version_key(text: str) -> list[Any]:
    return [int(tok) if tok.isdigit() else tok.lower() for tok in re.split(r"(\d+)", text)]


def with_onnx_sidecars(selected: list[str], all_files: list[str]) -> list[str]:
    file_set = set(all_files)
    out = list(selected)
    for rel in selected:
        if rel.endswith(".onnx"):
            for suffix in (".data", "_data"):
                sidecar = rel + suffix
                if sidecar in file_set and sidecar not in out:
                    out.append(sidecar)
            data_alt = rel[:-5] + ".onnx.data"
            if data_alt in file_set and data_alt not in out:
                out.append(data_alt)
    return list(dict.fromkeys(out))


def select_files_for_strategy(spec: dict[str, Any], repo_files: list[str]) -> list[str]:
    strategy = spec["strategy"]
    files = sorted(repo_files)

    if strategy == "cl_tagger_latest":
        # 排除分片目录 model_split_files/ 下的 partN.onnx，只取完整 model.onnx
        onnx_files = [
            f for f in files
            if f.endswith(".onnx") and "model_split_files" not in f.lower()
        ]
        if not onnx_files:
            return []
        # 优先选择最新子目录或带 optimized / latest 的 onnx
        preferred_onnx = sorted(
            onnx_files,
            key=lambda p: (
                "opt" in p.lower() or "v2" in p.lower(),
                natural_version_key(p),
            ),
            reverse=True,
        )[0]
        parent = str(Path(preferred_onnx).parent).replace("\\", "/")
        same_dir = [
            f for f in files
            if (parent == "." and "/" not in f) or f.startswith(parent + "/")
        ]
        extras = [
            f for f in same_dir
            if any(
                k in f.lower()
                for k in ("vocab", "tag_mapping", "tags", "label", "selected_tags", "config.json", "meta")
            )
            and (f.endswith(".json") or f.endswith(".csv") or f.endswith(".txt"))
        ]
        if not extras:
            extras = [
                f for f in files
                if any(k in f.lower() for k in ("vocab", "tag_mapping", "tags", "label"))
                and (f.endswith(".json") or f.endswith(".csv"))
            ]
        return with_onnx_sidecars([preferred_onnx, *extras], files)

    if strategy == "camie_v2":
        onnx_files = [f for f in files if f.endswith(".onnx")]
        if not onnx_files:
            return []
        refined = [f for f in onnx_files if "refined" in f.lower()]
        chosen_onnx = sorted(refined or onnx_files, key=natural_version_key, reverse=True)[0]
        stem = Path(chosen_onnx).stem.lower()
        metas = [
            f for f in files
            if f.endswith(".json") and ("metadata" in f.lower() or stem.split("-")[0] in f.lower())
        ]
        refined_metas = [f for f in metas if "refined" in f.lower()]
        chosen_metas = refined_metas or metas
        return with_onnx_sidecars([chosen_onnx, *chosen_metas], files)

    if strategy == "jtp3_onnx_or_safetensors":
        onnx_files = [f for f in files if f.endswith(".onnx")]
        if onnx_files:
            chosen = sorted(onnx_files, key=natural_version_key, reverse=True)[0]
            metas = [
                f for f in files
                if f.endswith((".json", ".csv")) and any(k in f.lower() for k in ("tag", "config", "meta", "label"))
            ]
            return with_onnx_sidecars([chosen, *metas], files)
        st_files = [f for f in files if f.endswith(".safetensors")]
        if st_files:
            metas = [
                f for f in files
                if f.endswith((".json", ".csv", ".txt"))
                and not f.startswith(".")
            ]
            return list(dict.fromkeys(st_files + metas))
        return []

    if strategy == "qwen3_vl_gguf_pair":
        ggufs = [f for f in files if f.lower().endswith(".gguf")]
        q4s = [f for f in ggufs if "q4_k_m" in f.lower() and "mmproj" not in f.lower()]
        if not q4s:
            q4s = [f for f in ggufs if "q4" in f.lower() and "mmproj" not in f.lower()]
        mmprojs = [f for f in ggufs if "mmproj" in f.lower()]
        preferred_mm = [f for f in mmprojs if "f16" in f.lower() or "bf16" in f.lower()]
        if not preferred_mm:
            preferred_mm = [f for f in mmprojs if "q8" in f.lower()]
        selected = []
        if q4s:
            selected.append(sorted(q4s, key=natural_version_key)[0])
        if preferred_mm or mmprojs:
            selected.append(sorted(preferred_mm or mmprojs, key=natural_version_key)[0])
        configs = [f for f in files if f.lower() in ("config.json", "readme.md")]
        return list(dict.fromkeys(selected + configs))

    if strategy == "nudenet_640m":
        exact = [f for f in files if f.lower().endswith("640m.onnx")]
        if not exact:
            exact = [f for f in files if "640m" in f.lower() and f.endswith(".onnx")]
        return with_onnx_sidecars(exact[:1], files)

    if strategy == "deepghs_yolo_latest":
        onnx_files = [f for f in files if f.endswith(".onnx") and "/" in f]
        if not onnx_files:
            onnx_files = [f for f in files if f.endswith(".onnx")]
        if not onnx_files:
            return []
        preferred_tiers = spec.get("preferred_tiers", ["_s", "_m"])
        picked = None
        for tier in preferred_tiers:
            tier_matches = [f for f in onnx_files if tier in f.lower()]
            if tier_matches:
                picked = sorted(tier_matches, key=natural_version_key, reverse=True)[0]
                break
        if picked is None:
            picked = sorted(onnx_files, key=natural_version_key, reverse=True)[0]
        parent = str(Path(picked).parent).replace("\\", "/")
        same_dir_meta = [
            f for f in files
            if ((parent == "." and "/" not in f) or f.startswith(parent + "/"))
            and f.endswith(".json")
        ]
        return with_onnx_sidecars([picked, *same_dir_meta], files)

    if strategy == "comic_text_onnx":
        onnx_files = [f for f in files if f.endswith(".onnx")]
        if not onnx_files:
            return []
        extras = [f for f in files if f.endswith(".json") and "config" in f.lower()]
        return with_onnx_sidecars([sorted(onnx_files, key=natural_version_key)[0], *extras], files)

    if strategy == "waifu_scorer_with_backbone":
        kept = [
            f for f in files
            if not f.startswith(".")
            and f.endswith((".safetensors", ".pth", ".pt", ".onnx", ".json", ".md"))
            and not f.lower().endswith(".png")
            and not f.lower().endswith(".jpg")
        ]
        return kept

    if strategy == "transformers_weights":
        has_safetensors = any(f.endswith(".safetensors") for f in files)
        kept = []
        for f in files:
            if f.startswith("."):
                continue
            low = f.lower()
            if low.endswith(".safetensors"):
                kept.append(f)
            elif not has_safetensors and low.endswith(".bin"):
                kept.append(f)
            elif low.endswith((".json", ".txt", ".model", ".tiktoken")) and "/" not in f:
                kept.append(f)
            elif low == "model.safetensors.index.json":
                kept.append(f)
        return kept

    return []


def try_modelscope_download(repo_id: str, target_dir: Path, allow_patterns: list[str] | None = None) -> list[Path] | None:
    try:
        from modelscope.hub.snapshot_download import snapshot_download as ms_snapshot_download
    except ImportError:
        return None
    try:
        print(f"  -> 尝试 ModelScope 国内 CDN: {repo_id}")
        kwargs: dict[str, Any] = {
            "model_id": repo_id,
            "local_dir": str(target_dir),
        }
        if allow_patterns:
            kwargs["allow_patterns"] = allow_patterns
        ms_snapshot_download(**kwargs)
        downloaded = [p for p in target_dir.rglob("*") if p.is_file() and p.stat().st_size > 0]
        return downloaded if downloaded else None
    except Exception as exc:
        print(f"  [提示] ModelScope 拉取 {repo_id} 跳过，改用 hf-mirror: {exc}")
        return None


def download_hf_files(
    hf_hub_download,
    repo_id: str,
    rel_files: list[str],
    target_dir: Path,
) -> list[Path]:
    target_dir.mkdir(parents=True, exist_ok=True)
    saved: list[Path] = []
    for rel in rel_files:
        print(f"     下载: {repo_id} :: {rel}")
        local_path = Path(
            hf_hub_download(
                repo_id=repo_id,
                filename=rel,
                local_dir=str(target_dir),
            )
        )
        if not local_path.exists() or local_path.stat().st_size <= 0:
            raise RuntimeError(f"下载结果为空或缺失: {local_path}")
        saved.append(local_path)
    return saved


def detect_waifu_backbone_repo(waifu_dir: Path, default_repo: str) -> str:
    for cfg_name in ("config.json", "README.md"):
        p = waifu_dir / cfg_name
        if not p.exists():
            continue
        text = p.read_text(encoding="utf-8", errors="ignore")
        m = re.search(r"((?:openai|google|laion)/[A-Za-z0-9_.\-]+)", text)
        if m:
            return m.group(1)
    return default_repo


def verify_directory(target_dir: Path) -> tuple[list[dict[str, Any]], list[str]]:
    records = []
    issues = []
    for p in sorted(target_dir.rglob("*")):
        if not p.is_file():
            continue
        if p.name == "download_manifest.json":
            continue
        size = p.stat().st_size
        rel = str(p.relative_to(target_dir)).replace("\\", "/")
        if p.name.endswith(".incomplete") or p.name.endswith(".tmp"):
            issues.append(f"存在未完成残留文件: {rel}")
        elif size <= 0:
            issues.append(f"存在 0 字节文件: {rel}")
        records.append({"file": rel, "bytes": size})
    return records, issues


def main() -> int:
    args = parse_args()
    target_root = Path(args.target_dir)
    manifest_path = Path(args.manifest)
    manifest_data = json.loads(manifest_path.read_text(encoding="utf-8"))

    only_ids = {s.strip() for s in args.only.split(",") if s.strip()}
    api, hf_hub_download = require_hf_api()

    results: list[dict[str, Any]] = []
    overall_ok = True

    print(f"=== PicTag PC 模型国内直连下载器 ===")
    print(f"HF 镜像: {os.environ['HF_ENDPOINT']}")
    print(f"保存目录: {target_root}\n")

    for spec in manifest_data["models"]:
        mid = spec["id"]
        if only_ids and mid not in only_ids:
            continue
        required = spec.get("required", True)
        if not required and not args.include_optional and not only_ids:
            print(f"[跳过可选] {mid} ({spec['display_name']})")
            results.append({"id": mid, "status": "skipped_optional"})
            continue

        print(f"[开始处理] {mid} :: {spec['display_name']}")
        if spec["strategy"] == "pip_bundled":
            pkg = spec["pip_package"]
            installed = importlib.util.find_spec("rapidocr_onnxruntime") is not None
            print(f"  -> 该项通过清华 PyPI 包 `{pkg}` 内置，当前环境检测: {'已安装' if installed else '待执行 pip install'}")
            results.append(
                {
                    "id": mid,
                    "status": "ok" if installed else "needs_pip_install",
                    "pip_package": pkg,
                }
            )
            continue

        model_dir = target_root / spec["target_subdir"]
        source_priority = spec.get("source_priority", ["hf_mirror"])
        repos = spec.get("repos", [])
        done = False
        chosen_repo = ""
        last_error = ""

        # 对于声明 ModelScope 优先的大文件模型（尤其是 Qwen3-VL-4B-Instruct-GGUF），优先尝试 ModelScope
        if not args.dry_run and "modelscope" in source_priority:
            for repo_id in repos:
                patterns = None
                if spec["strategy"] == "qwen3_vl_gguf_pair":
                    patterns = ["*Q4_K_M*.gguf", "*q4_k_m*.gguf", "*mmproj*.gguf", "*MMPROJ*.gguf", "config.json", "README.md"]
                ms_files = try_modelscope_download(repo_id, model_dir, allow_patterns=patterns)
                if ms_files:
                    if spec["strategy"] == "qwen3_vl_gguf_pair":
                        names = [p.name.lower() for p in ms_files]
                        has_q4 = any("q4" in n and "mmproj" not in n and n.endswith(".gguf") for n in names)
                        has_mm = any("mmproj" in n and n.endswith(".gguf") for n in names)
                        if not (has_q4 and has_mm):
                            print("  [提示] ModelScope 匹配文件缺少 Q4_K_M 或 mmproj，继续回退 hf-mirror 补全。")
                            continue
                    done = True
                    chosen_repo = f"modelscope:{repo_id}"
                    break

        if not done:
            for repo_id in repos:
                try:
                    print(f"  -> 列举仓库文件 ({os.environ['HF_ENDPOINT']}): {repo_id}")
                    repo_files = api.list_repo_files(repo_id=repo_id)
                    picked = select_files_for_strategy(spec, repo_files)
                    if not picked:
                        last_error = f"{repo_id} 未匹配到符合规则的目标文件"
                        print(f"  [提示] {last_error}")
                        continue
                    if args.dry_run:
                        print("  [Dry-Run 预计下载]:")
                        for f in picked:
                            print(f"     - {f}")
                        done = True
                        chosen_repo = f"hf-mirror:{repo_id}"
                        break
                    download_hf_files(hf_hub_download, repo_id, picked, model_dir)
                    done = True
                    chosen_repo = f"hf-mirror:{repo_id}"
                    break
                except Exception as exc:
                    last_error = str(exc)
                    print(f"  [警告] {repo_id} 下载失败: {last_error}")

        # 若为 waifu_scorer_v4，自动检查并补下其依赖的 CLIP 视觉骨干
        if done and not args.dry_run and spec["strategy"] == "waifu_scorer_with_backbone":
            backbone_repo = detect_waifu_backbone_repo(
                model_dir,
                spec.get("default_backbone_repo", "openai/clip-vit-large-patch14"),
            )
            backbone_dir = model_dir / "backbone"
            print(f"  -> 检测并拉取美学评分器依赖视觉骨干: {backbone_repo}")
            try:
                b_files = api.list_repo_files(repo_id=backbone_repo)
                b_spec = {"strategy": "transformers_weights"}
                b_picked = select_files_for_strategy(b_spec, b_files)
                download_hf_files(hf_hub_download, backbone_repo, b_picked, backbone_dir)
            except Exception as exc:
                done = False
                last_error = f"视觉骨干 {backbone_repo} 拉取失败: {exc}"

        if args.dry_run:
            results.append({"id": mid, "status": "dry_run_ok" if done else "dry_run_failed", "repo": chosen_repo})
            if not done and required:
                overall_ok = False
            continue

        if done:
            file_records, issues = verify_directory(model_dir)
            if spec["strategy"] == "qwen3_vl_gguf_pair":
                names = [r["file"].lower() for r in file_records]
                if not any("q4" in n and "mmproj" not in n and n.endswith(".gguf") for n in names):
                    issues.append("缺少 Q4_K_M 主语言 GGUF")
                if not any("mmproj" in n and n.endswith(".gguf") for n in names):
                    issues.append("缺少配套 mmproj 视觉投影 GGUF")
            status = "ok" if not issues else "failed_verify"
            if status != "ok" and required:
                overall_ok = False
            results.append(
                {
                    "id": mid,
                    "status": status,
                    "source": chosen_repo,
                    "dir": str(model_dir),
                    "files": file_records,
                    "issues": issues,
                }
            )
        else:
            if required:
                overall_ok = False
            results.append({"id": mid, "status": "failed", "error": last_error})

    if not args.dry_run:
        target_root.mkdir(parents=True, exist_ok=True)
        report_path = target_root / "download_manifest.json"
        report = {
            "generated_at": time.strftime("%Y-%m-%d %H:%M:%S"),
            "hf_endpoint": os.environ["HF_ENDPOINT"],
            "target_root": str(target_root),
            "overall_ok": overall_ok,
            "items": results,
        }
        report_path.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
        print(f"\n=== 验收报告已生成: {report_path} ===")
        print(f"总体状态: {'全部成功' if overall_ok else '存在失败项，请检查 download_manifest.json'}")
    return 0 if overall_ok else 1


if __name__ == "__main__":
    sys.exit(main())
