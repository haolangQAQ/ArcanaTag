#!/usr/bin/env python3
"""PicTag v3.2.2 Phase 2 (Stage 4): 8-Teacher Inference, Parity Check & Calibration Logits.

Hardware target: Google Colab A100 40GB (supports CUDA OOM batch auto-backoff and per-shard resume).
Zero GPL/AGPL dependencies; strictly excludes val_test from calibration and PHI-S computation.
"""

from __future__ import annotations

import argparse
import ctypes
import gc
import importlib.util
import io
import json
import os
import queue
import shutil
import sys
import tarfile
import threading
import time
import warnings
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from typing import Any, Callable, Iterator

# Prevent libvips thread oversubscription when wrapped inside ThreadPoolExecutor
os.environ.setdefault("VIPS_CONCURRENCY", "1")
os.environ.setdefault("TOKENIZERS_PARALLELISM", "false")


TEACHER_ORDER = [
    "waifu_scorer_v4",
    "dinov2_large",
    "fg_clip2_base",
    "wd_eva02_2026",
    "kagami_24k",
    "haruka_tagger",
    "jtp3_hydra",
    "pixai_v1",
]
DANBOORU_TEACHERS = ("wd_eva02_2026", "kagami_24k", "haruka_tagger", "pixai_v1")
DANBOORU_TAX_KEY = {
    "wd_eva02_2026": "eva02_idx",
    "kagami_24k": "kagami_idx",
    "haruka_tagger": "haruka_idx",
    "pixai_v1": "pixai_idx",
}

DEFAULT_BATCH_SIZES = {
    "waifu_scorer_v4": 256,
    "dinov2_large": 192,
    "fg_clip2_base": 96,
    "wd_eva02_2026": 128,
    "kagami_24k": 64,
    "haruka_tagger": 96,
    "jtp3_hydra": 24,
    "pixai_v1": 16,
}


def atomic_write_bytes(path: Path, data: bytes) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(f".{path.name}.tmp.{os.getpid()}")
    tmp.write_bytes(data)
    os.replace(tmp, path)


def atomic_write_json(path: Path, payload: Any, indent: int = 2) -> None:
    txt = json.dumps(payload, ensure_ascii=False, indent=indent)
    atomic_write_bytes(path, txt.encode("utf-8"))


def atomic_save_npz(path: Path, tmp_dir: Path, **arrays: Any) -> None:
    import numpy as np

    path.parent.mkdir(parents=True, exist_ok=True)
    tmp_dir.mkdir(parents=True, exist_ok=True)
    local_tmp = tmp_dir / f"{path.stem}_{os.getpid()}.npz"
    with local_tmp.open("wb") as f:
        np.savez(f, **arrays)
    drive_tmp = path.with_name(f".{path.name}.tmp.{os.getpid()}")
    shutil.copy2(local_tmp, drive_tmp)
    os.replace(drive_tmp, path)
    local_tmp.unlink(missing_ok=True)


def atomic_save_pt(path: Path, tmp_dir: Path, payload: Any) -> None:
    import torch

    path.parent.mkdir(parents=True, exist_ok=True)
    tmp_dir.mkdir(parents=True, exist_ok=True)
    local_tmp = tmp_dir / f"{path.stem}_{os.getpid()}.pt"
    torch.save(payload, local_tmp)
    drive_tmp = path.with_name(f".{path.name}.tmp.{os.getpid()}")
    shutil.copy2(local_tmp, drive_tmp)
    os.replace(drive_tmp, path)
    local_tmp.unlink(missing_ok=True)


def configure_cuda_fast_math() -> None:
    import torch

    if not torch.cuda.is_available():
        return
    try:
        torch.backends.cuda.matmul.allow_tf32 = True
        torch.backends.cudnn.allow_tf32 = True
        torch.backends.cudnn.benchmark = True
    except Exception:
        pass
    try:
        torch.set_float32_matmul_precision("high")
    except Exception:
        pass


def get_default_batch_sizes(dev: Any) -> dict[str, int]:
    import torch

    if getattr(dev, "type", "cpu") != "cuda" or not torch.cuda.is_available():
        return dict(DEFAULT_BATCH_SIZES)
    vram_gb = torch.cuda.get_device_properties(dev.index or 0).total_memory / (1024 ** 3)
    if vram_gb >= 70.0:
        return {
            "waifu_scorer_v4": 512,
            "dinov2_large": 384,
            "fg_clip2_base": 256,
            "wd_eva02_2026": 256,
            "kagami_24k": 128,
            "haruka_tagger": 192,
            "jtp3_hydra": 96,
            "pixai_v1": 48,
        }
    if vram_gb >= 35.0:
        return {
            "waifu_scorer_v4": 384,
            "dinov2_large": 256,
            "fg_clip2_base": 192,
            "wd_eva02_2026": 192,
            "kagami_24k": 96,
            "haruka_tagger": 160,
            "jtp3_hydra": 64,
            "pixai_v1": 32,
        }
    return dict(DEFAULT_BATCH_SIZES)


def _pin_if_cuda(t: Any, dev: Any) -> Any:
    import torch

    if getattr(dev, "type", "cpu") == "cuda" and isinstance(t, torch.Tensor) and t.device.type == "cpu":
        return t.pin_memory()
    return t


def iter_prefetched_batches(
    raw_list: list[bytes],
    cur_bs: int,
    prep_batch_fn: Callable[[list[bytes]], Any],
    prefetch_batches: int = 2,
) -> Iterator[tuple[int, int, Any]]:
    if prefetch_batches <= 0:
        for st in range(0, len(raw_list), cur_bs):
            batch_raw = raw_list[st : st + cur_bs]
            yield st, len(batch_raw), prep_batch_fn(batch_raw)
        return

    sentinel = object()
    q: queue.Queue[Any] = queue.Queue(maxsize=max(1, int(prefetch_batches)))
    stop_evt = threading.Event()
    err_box: list[BaseException] = []

    def _put(item: Any) -> bool:
        while not stop_evt.is_set():
            try:
                q.put(item, timeout=0.1)
                return True
            except queue.Full:
                continue
        return False

    def _producer() -> None:
        try:
            for st in range(0, len(raw_list), cur_bs):
                if stop_evt.is_set():
                    return
                batch_raw = raw_list[st : st + cur_bs]
                prepared = prep_batch_fn(batch_raw)
                if not _put((st, len(batch_raw), prepared)):
                    return
        except BaseException as exc:
            err_box.append(exc)
        finally:
            while not stop_evt.is_set():
                try:
                    q.put(sentinel, timeout=0.1)
                    break
                except queue.Full:
                    continue

    th = threading.Thread(target=_producer, name="batch-prefetch", daemon=True)
    th.start()
    try:
        while True:
            item = q.get()
            if item is sentinel:
                break
            yield item
        if err_box:
            raise err_box[0]
    finally:
        stop_evt.set()
        while True:
            try:
                q.get_nowait()
            except queue.Empty:
                break
        th.join(timeout=5.0)


def cleanup_memory() -> None:
    import torch

    try:
        torch._dynamo.reset()
    except Exception:
        pass
    gc.collect()
    if torch.cuda.is_available():
        torch.cuda.empty_cache()
        try:
            torch.cuda.ipc_collect()
        except Exception:
            pass
    try:
        ctypes.CDLL("libc.so.6").malloc_trim(0)
    except Exception:
        pass


def utc_now_str() -> str:
    return time.strftime("%Y-%m-%d %H:%M:%S UTC", time.gmtime())


def load_taxonomy_and_manifest(base_dir: Path) -> tuple[dict[str, Any], list[str], dict[str, list[dict[str, Any]]]]:
    tax_path = base_dir / "config" / "taxonomy.json"
    man_path = base_dir / "config" / "split_manifest.jsonl"
    if not tax_path.is_file():
        raise FileNotFoundError(f"Missing taxonomy: {tax_path}")
    if not man_path.is_file():
        raise FileNotFoundError(f"Missing split_manifest: {man_path}")

    tax = json.loads(tax_path.read_text(encoding="utf-8"))
    by_shard: dict[str, list[dict[str, Any]]] = {}
    with man_path.open("r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            rec = json.loads(line)
            by_shard.setdefault(rec["shard"], []).append(rec)

    expected_shards = ["val_calib", "val_test"] + [
        f"train_{i:02d}" for i in range(44) if f"train_{i:02d}" in by_shard
    ]
    if "train_overflow" in by_shard:
        expected_shards.append("train_overflow")
    for s in by_shard:
        if s not in expected_shards:
            expected_shards.append(s)

    total_rows = sum(len(by_shard[s]) for s in expected_shards)
    if total_rows != 222511:
        warnings.warn(f"Expected 222511 rows in split_manifest.jsonl, got {total_rows}")
    return tax, expected_shards, by_shard


def filter_shards(expected_shards: list[str], shards_arg: str = "", shard_mod: str = "") -> list[str]:
    out = list(expected_shards)
    if shards_arg and shards_arg.strip():
        wanted = [s.strip() for s in shards_arg.split(",") if s.strip()]
        unknown = [s for s in wanted if s not in expected_shards]
        if unknown:
            raise ValueError(f"Unknown shards in --shards: {unknown}")
        wanted_set = set(wanted)
        out = [s for s in out if s in wanted_set]
    if shard_mod and shard_mod.strip():
        parts = shard_mod.strip().split(":")
        if len(parts) != 2:
            raise ValueError(f"Invalid --shard-mod '{shard_mod}', expected 'K:R' (e.g. '3:0')")
        k, r = int(parts[0]), int(parts[1])
        if k <= 0 or not (0 <= r < k):
            raise ValueError(f"Invalid --shard-mod '{shard_mod}': require K > 0 and 0 <= R < K")
        out = [s for i, s in enumerate(out) if (i % k) == r]
    return out


def build_teacher_mapping(tax: dict[str, Any], teacher: str) -> dict[str, Any]:
    import numpy as np

    key = DANBOORU_TAX_KEY[teacher]
    cat_id_map = {"general": 0, "character": 1, "rating": 2}
    src_list, dst_list, cat_list = [], [], []
    for t in tax["tags"]:
        s_idx = t.get(key)
        if s_idx is not None:
            src_list.append(int(s_idx))
            dst_list.append(int(t["idx"]))
            cat_list.append(cat_id_map.get(t.get("category", "general"), 0))
    return {
        "src_idx": np.asarray(src_list, dtype=np.int64),
        "dst_idx": np.asarray(dst_list, dtype=np.int64),
        "cat_id": np.asarray(cat_list, dtype=np.int64),
        "r18_indices": np.asarray(tax.get("r18_blacklist_indices", []), dtype=np.int64),
        "mask_d": np.asarray(tax["mask_d"], dtype=np.uint8),
        "v_d": int(tax["v_d"]),
    }


def load_shard_jpgs(
    drive_tars_dir: Path,
    local_tars_dir: Path,
    shard: str,
    expected_pids: list[int],
) -> list[tuple[int, bytes]]:
    local_tar = local_tars_dir / f"{shard}.tar"
    tar_path = local_tar if local_tar.is_file() else (drive_tars_dir / f"{shard}.tar")
    if not tar_path.is_file():
        raise FileNotFoundError(f"Tar shard missing: {tar_path}")

    jpg_map: dict[int, bytes] = {}
    with tarfile.open(tar_path, "r") as tf:
        for m in tf:
            if not m.isfile():
                continue
            name = os.path.basename(m.name)
            stem, ext = os.path.splitext(name)
            if ext.lower() in (".jpg", ".jpeg") and stem.isdigit():
                fobj = tf.extractfile(m)
                if fobj is not None:
                    jpg_map[int(stem)] = fobj.read()

    if len(jpg_map) != len(expected_pids):
        raise RuntimeError(f"Shard {shard}: jpg count {len(jpg_map)} != manifest {len(expected_pids)}")

    ordered: list[tuple[int, bytes]] = []
    for pid in expected_pids:
        if pid not in jpg_map:
            raise RuntimeError(f"Shard {shard}: missing pid {pid} inside {tar_path}")
        ordered.append((pid, jpg_map[pid]))
    return ordered


def stage_tars(base_dir: Path, local_tars_dir: Path, shards: list[str], max_workers: int = 4) -> None:
    drive_tars = base_dir / "data_tars"
    local_tars_dir.mkdir(parents=True, exist_ok=True)
    tmp_free_gb = shutil.disk_usage(local_tars_dir).free / (1024 ** 3)
    needed_bytes = sum((drive_tars / f"{s}.tar").stat().st_size for s in shards)
    existing_bytes = sum(
        (local_tars_dir / f"{s}.tar").stat().st_size
        for s in shards
        if (local_tars_dir / f"{s}.tar").is_file()
    )
    remaining_gb = max(0.0, (needed_bytes - existing_bytes) / (1024 ** 3))
    print(f"[STAGE] /tmp free={tmp_free_gb:.1f} GB | tar total={needed_bytes / 1024**3:.2f} GB | need copy={remaining_gb:.2f} GB")
    if tmp_free_gb < remaining_gb + 12.0:
        raise RuntimeError(f"Insufficient /tmp space ({tmp_free_gb:.1f} GB free) to stage {remaining_gb:.2f} GB + 12 GB headroom")

    def copy_one(sname: str) -> str:
        src = drive_tars / f"{sname}.tar"
        dst = local_tars_dir / f"{sname}.tar"
        src_sz = src.stat().st_size
        if dst.is_file() and dst.stat().st_size == src_sz:
            return f"SKIP {sname}"
        tmp = local_tars_dir / f".{sname}.tar.tmp.{os.getpid()}"
        shutil.copy2(src, tmp)
        if tmp.stat().st_size != src_sz:
            tmp.unlink(missing_ok=True)
            raise RuntimeError(f"Copy size mismatch for {sname}")
        os.replace(tmp, dst)
        return f"COPIED {sname} ({src_sz / 1024**2:.1f} MB)"

    t0 = time.time()
    copied = 0
    with ThreadPoolExecutor(max_workers=max_workers) as ex:
        for msg in ex.map(copy_one, shards):
            if msg.startswith("COPIED"):
                copied += 1
    dt = time.time() - t0
    print(f"STAGE_TARS_OK | total={len(shards)} | newly_copied={copied} | elapsed={dt:.1f}s | /tmp free={shutil.disk_usage(local_tars_dir).free / 1024**3:.1f} GB")


def stage_model_dirs(models_dir: Path, names: list[str], stage_root: Path = Path("/tmp/cur_model")) -> dict[str, Path]:
    if stage_root.exists():
        shutil.rmtree(stage_root, ignore_errors=True)
    stage_root.mkdir(parents=True, exist_ok=True)
    out: dict[str, Path] = {}
    for name in names:
        src = models_dir / name
        dst = stage_root / name
        if not src.is_dir():
            raise FileNotFoundError(f"Model directory missing: {src}")
        shutil.copytree(src, dst)
        out[name] = dst
    return out


# ---------------- Image Preprocessing Helpers ---------------- #

def _pad_square_rgb_pil(im, size: int, resample: int, bg=(255, 255, 255)):
    from PIL import Image

    im = im.convert("RGB")
    w, h = im.size
    side = max(w, h, 1)
    scale = size / float(side)
    nw = max(1, min(size, int(round(w * scale))))
    nh = max(1, min(size, int(round(h * scale))))
    if nw != w or nh != h:
        im = im.resize((nw, nh), resample)
    if nw == size and nh == size:
        return im
    canvas = Image.new("RGB", (size, size), bg)
    canvas.paste(im, ((size - nw) // 2, (size - nh) // 2))
    return canvas


def prep_wd_one(raw_bytes: bytes, size: int = 448):
    import numpy as np
    from PIL import Image

    with Image.open(io.BytesIO(raw_bytes)) as im:
        sq = _pad_square_rgb_pil(im, size=size, resample=Image.Resampling.BICUBIC, bg=(255, 255, 255))
        a = np.asarray(sq, dtype=np.uint8)[:, :, ::-1]  # RGB -> BGR
    x = a.astype(np.float32) / 127.5 - 1.0
    return np.ascontiguousarray(x.transpose(2, 0, 1))


def prep_wd_batch_parallel(raw_list: list[bytes], pool: ThreadPoolExecutor, size: int = 448):
    import numpy as np

    arrs = list(pool.map(lambda b: prep_wd_one(b, size), raw_list))
    return np.stack(arrs, axis=0)


def prep_clip_scorer_one(raw_bytes: bytes, short: int = 224, crop: int = 224):
    import numpy as np
    from PIL import Image

    with Image.open(io.BytesIO(raw_bytes)) as im:
        im = im.convert("RGB")
        w, h = im.size
        if h <= w:
            nh, nw = short, max(crop, int(round(w * (short / float(max(1, h))))))
        else:
            nw, nh = short, max(crop, int(round(h * (short / float(max(1, w))))))
        im = im.resize((nw, nh), Image.Resampling.BICUBIC)
        arr = np.asarray(im, dtype=np.uint8)
        y0, x0 = max(0, (nh - crop) // 2), max(0, (nw - crop) // 2)
        patch = arr[y0 : y0 + crop, x0 : x0 + crop]
    clip_mean = np.array([0.48145466, 0.4578275, 0.40821073], dtype=np.float32) * 255.0
    clip_inv_std = 1.0 / (np.array([0.26862954, 0.26130258, 0.27577711], dtype=np.float32) * 255.0)
    x = (patch.astype(np.float32) - clip_mean) * clip_inv_std
    return np.ascontiguousarray(x.transpose(2, 0, 1))


def prep_dinov2_one(raw_bytes: bytes, size: int = 224):
    import numpy as np
    from PIL import Image

    with Image.open(io.BytesIO(raw_bytes)) as im:
        sq = _pad_square_rgb_pil(im, size=size, resample=Image.Resampling.BICUBIC, bg=(255, 255, 255))
        arr = np.asarray(sq, dtype=np.uint8)
    mean = np.array([0.485, 0.456, 0.406], dtype=np.float32) * 255.0
    inv_std = 1.0 / (np.array([0.229, 0.224, 0.225], dtype=np.float32) * 255.0)
    x = (arr.astype(np.float32) - mean) * inv_std
    return np.ascontiguousarray(x.transpose(2, 0, 1))


def prep_square_pil_one(raw_bytes: bytes, size: int = 256):
    from PIL import Image

    with Image.open(io.BytesIO(raw_bytes)) as im:
        # FG-CLIP2 preprocessor_config uses resample=2 (BILINEAR)
        return _pad_square_rgb_pil(im, size=size, resample=Image.Resampling.BILINEAR, bg=(255, 255, 255))


def prep_pixai_one(raw_bytes: bytes, output_size: int = 1008):
    from PIL import Image
    import torchvision.transforms.functional as vF

    with Image.open(io.BytesIO(raw_bytes)) as im:
        # Phase 0 already composited onto white, but handle non-RGB robustly as in RescalePadProcessor
        if im.mode != "RGB":
            im = im.convert("RGBA")
            canvas = Image.new("RGBA", im.size, (255, 255, 255, 255))
            canvas.alpha_composite(im)
            im = canvas.convert("RGB")
        t = vF.to_tensor(im)
    h, w = t.shape[-2:]
    if h != output_size or w != output_size:
        r = min(output_size / h, output_size / w)
        new_h, new_w = int(h * r), int(w * r)
        ph = output_size - new_h
        pw = output_size - new_w
        left = pw // 2
        right = pw - left
        top = ph // 2
        bottom = ph - top
        t = vF.resize(t, [new_h, new_w])
        # RescalePadProcessor pads with literal 0 before [-1, 1] normalization
        t = vF.pad(t, [left, top, right, bottom], 0)
    return vF.normalize(t, [0.5, 0.5, 0.5], [0.5, 0.5, 0.5])


def prep_wd_one_u8(raw_bytes: bytes, size: int = 448):
    import numpy as np
    from PIL import Image

    with Image.open(io.BytesIO(raw_bytes)) as im:
        sq = _pad_square_rgb_pil(im, size=size, resample=Image.Resampling.BICUBIC, bg=(255, 255, 255))
        arr = np.asarray(sq, dtype=np.uint8)
    return np.ascontiguousarray(arr)


def prep_clip_scorer_one_u8(raw_bytes: bytes, short: int = 224, crop: int = 224):
    import numpy as np
    from PIL import Image

    with Image.open(io.BytesIO(raw_bytes)) as im:
        im = im.convert("RGB")
        w, h = im.size
        if h <= w:
            nh, nw = short, max(crop, int(round(w * (short / float(max(1, h))))))
        else:
            nw, nh = short, max(crop, int(round(h * (short / float(max(1, w))))))
        im = im.resize((nw, nh), Image.Resampling.BICUBIC)
        arr = np.asarray(im, dtype=np.uint8)
        y0, x0 = max(0, (nh - crop) // 2), max(0, (nw - crop) // 2)
        patch = arr[y0 : y0 + crop, x0 : x0 + crop]
    return np.ascontiguousarray(patch)


def prep_dinov2_one_u8(raw_bytes: bytes, size: int = 224):
    import numpy as np
    from PIL import Image

    with Image.open(io.BytesIO(raw_bytes)) as im:
        sq = _pad_square_rgb_pil(im, size=size, resample=Image.Resampling.BICUBIC, bg=(255, 255, 255))
        arr = np.asarray(sq, dtype=np.uint8)
    return np.ascontiguousarray(arr)


def prep_pixai_one_u8(raw_bytes: bytes, output_size: int = 1008):
    import torch
    from PIL import Image
    import torchvision.io as tvio
    import torchvision.transforms.functional as vF

    try:
        buf = torch.frombuffer(bytearray(raw_bytes), dtype=torch.uint8)
        t = tvio.decode_jpeg(buf, mode=tvio.ImageReadMode.RGB)
    except Exception:
        with Image.open(io.BytesIO(raw_bytes)) as im:
            if im.mode != "RGB":
                im = im.convert("RGBA")
                canvas = Image.new("RGBA", im.size, (255, 255, 255, 255))
                canvas.alpha_composite(im)
                im = canvas.convert("RGB")
            t = vF.pil_to_tensor(im)
    h, w = t.shape[-2:]
    if h != output_size or w != output_size:
        r = min(output_size / h, output_size / w)
        new_h, new_w = int(h * r), int(w * r)
        ph = output_size - new_h
        pw = output_size - new_w
        left = pw // 2
        right = pw - left
        top = ph // 2
        bottom = ph - top
        t = vF.resize(t, [new_h, new_w], antialias=True)
        t = vF.pad(t, [left, top, right, bottom], 0)
    return t.contiguous()


# ---------------- Teacher Loaders & Batch Predictors ---------------- #

def make_phis_acc(dim: int) -> dict[str, Any]:
    import numpy as np

    return {
        "n_images": 0,
        "n_tokens": 0,
        "sum_c": np.zeros(dim, dtype=np.float64),
        "sum_sq_c": np.zeros(dim, dtype=np.float64),
        "xtx": np.zeros((dim, dim), dtype=np.float64),
    }


def update_phis_acc(acc: dict[str, Any], tokens_np: Any, n_imgs: int) -> None:
    import numpy as np

    # tokens_np shape: (n_imgs * 49, dim)
    x64 = np.asarray(tokens_np, dtype=np.float64)
    acc["n_images"] += int(n_imgs)
    acc["n_tokens"] += int(x64.shape[0])
    acc["sum_c"] += x64.sum(axis=0)
    acc["sum_sq_c"] += np.square(x64).sum(axis=0)
    acc["xtx"] += x64.T @ x64


def run_with_oom_backoff(batch_size: int, run_fn: Callable[[int], Any]) -> tuple[Any, int]:
    bs = int(batch_size)
    while True:
        try:
            return run_fn(bs), bs
        except Exception as exc:
            msg = str(exc).lower()
            is_oom = ("out of memory" in msg) or ("cuda" in msg and "memory" in msg)
            if is_oom and bs > 4:
                new_bs = max(4, bs // 2)
                print(f"  [OOM BACKOFF] batch_size {bs} -> {new_bs} ({type(exc).__name__})", flush=True)
                bs = new_bs
                cleanup_memory()
                continue
            raise


def make_safe_compiled_fn(
    eager_fn: Callable[..., Any],
    enable_compile: bool,
    dev: Any,
    label: str,
) -> Callable[..., Any]:
    import torch

    if (not enable_compile) or getattr(dev, "type", "cpu") != "cuda" or not hasattr(torch, "compile"):
        return eager_fn
    try:
        compiled = torch.compile(eager_fn, mode="default", dynamic=True)
    except Exception as exc:
        print(f"  [COMPILE SKIP] {label}: init failed ({type(exc).__name__}: {exc}), using eager", flush=True)
        return eager_fn

    state = {"fallback": False}

    def _wrapped(*args: Any, **kwargs: Any) -> Any:
        if state["fallback"]:
            return eager_fn(*args, **kwargs)
        try:
            return compiled(*args, **kwargs)
        except Exception as exc:
            msg = str(exc).lower()
            if ("out of memory" in msg) or ("cuda" in msg and "memory" in msg):
                raise
            print(f"  [COMPILE FALLBACK] {label}: {type(exc).__name__}: {exc}, switching to eager", flush=True)
            state["fallback"] = True
            return eager_fn(*args, **kwargs)

    return _wrapped


def load_waifu_scorer(staged: dict[str, Path], dev: Any, enable_compile: bool = True, prefetch_batches: int = 2):
    import torch
    import torch.nn as nn
    from safetensors.torch import load_file
    from transformers import CLIPModel

    clip_dtype = torch.float16 if dev.type == "cuda" else torch.float32
    clip_model = CLIPModel.from_pretrained(
        str(staged["clip_vit_l14"]),
        local_files_only=True,
        low_cpu_mem_usage=False,
        dtype=clip_dtype,
    ).to(dev).eval()
    mlp = nn.Sequential(
        nn.Linear(768, 2048), nn.ReLU(), nn.BatchNorm1d(2048), nn.Dropout(0.2),
        nn.Linear(2048, 512), nn.ReLU(), nn.BatchNorm1d(512), nn.Dropout(0.2),
        nn.Linear(512, 256), nn.ReLU(), nn.BatchNorm1d(256), nn.Dropout(0.2),
        nn.Linear(256, 128), nn.ReLU(), nn.BatchNorm1d(128), nn.Dropout(0.2),
        nn.Linear(128, 32), nn.ReLU(), nn.Linear(32, 1),
    )
    sd = load_file(str(staged["waifu_scorer_v4"] / "model.safetensors"))
    mlp.load_state_dict({k.replace("layers.", ""): v for k, v in sd.items()}, strict=True)
    mlp = mlp.to(dev).eval()
    clip_mean = (torch.tensor([0.48145466, 0.4578275, 0.40821073], device=dev, dtype=torch.float32) * 255.0).view(1, 3, 1, 1)
    clip_inv_std = (1.0 / (torch.tensor([0.26862954, 0.26130258, 0.27577711], device=dev, dtype=torch.float32) * 255.0)).view(1, 3, 1, 1)

    def predict(raw_list: list[bytes], pool: ThreadPoolExecutor, bs: int):
        import numpy as np

        def _prep_batch(batch_raw: list[bytes]):
            arr = np.stack(list(pool.map(prep_clip_scorer_one_u8, batch_raw)), axis=0)
            return _pin_if_cuda(torch.from_numpy(arr), dev)

        def _run(cur_bs: int):
            outs = []
            for _, _, u8 in iter_prefetched_batches(raw_list, cur_bs, _prep_batch, prefetch_batches=prefetch_batches):
                px = ((u8.to(dev, non_blocking=True).permute(0, 3, 1, 2).float() - clip_mean) * clip_inv_std).to(clip_dtype)
                with torch.inference_mode():
                    out = clip_model.get_image_features(pixel_values=px)
                    feat = out if isinstance(out, torch.Tensor) else (
                        getattr(out, "image_embeds", None) or getattr(out, "pooler_output", None)
                    )
                    if feat is None:
                        feat = clip_model.visual_projection(clip_model.vision_model(pixel_values=px).pooler_output)
                    feat = feat.float()
                    feat = feat / feat.norm(dim=-1, keepdim=True).clamp_min(1e-8)
                    sc = (torch.sigmoid(mlp(feat).squeeze(-1)) * 9.0 + 1.0).clamp(1.0, 10.0)
                    outs.append(sc.cpu().numpy().astype(np.float32))
            return np.concatenate(outs, axis=0)

        return run_with_oom_backoff(bs, _run)

    return (clip_model, mlp), predict


def load_dinov2_large(staged: dict[str, Path], dev: Any, enable_compile: bool = True, prefetch_batches: int = 2):
    import torch
    import torch.nn.functional as F
    from transformers import AutoModel

    model = AutoModel.from_pretrained(
        str(staged["dinov2_large"]),
        local_files_only=True,
        low_cpu_mem_usage=False,
    ).to(dev).eval()
    forward_fn = make_safe_compiled_fn(
        lambda px: model(pixel_values=px).last_hidden_state, enable_compile, dev, "dinov2_large"
    )
    dino_mean = (torch.tensor([0.485, 0.456, 0.406], device=dev, dtype=torch.float32) * 255.0).view(1, 3, 1, 1)
    dino_inv_std = (1.0 / (torch.tensor([0.229, 0.224, 0.225], device=dev, dtype=torch.float32) * 255.0)).view(1, 3, 1, 1)

    def predict(raw_list: list[bytes], pool: ThreadPoolExecutor, bs: int, phis_indices: Any = None):
        import numpy as np

        phis_set = set(int(x) for x in phis_indices) if phis_indices is not None else set()
        use_bf16 = dev.type == "cuda" and torch.cuda.is_bf16_supported()

        def _prep_batch(batch_raw: list[bytes]):
            arr = np.stack(list(pool.map(prep_dinov2_one_u8, batch_raw)), axis=0)
            return _pin_if_cuda(torch.from_numpy(arr), dev)

        def _run(cur_bs: int):
            embs = []
            acc = make_phis_acc(1024) if phis_set else None
            for st, batch_len, u8 in iter_prefetched_batches(raw_list, cur_bs, _prep_batch, prefetch_batches=prefetch_batches):
                px = (u8.to(dev, non_blocking=True).permute(0, 3, 1, 2).float() - dino_mean) * dino_inv_std
                with torch.inference_mode(), torch.autocast("cuda", dtype=torch.bfloat16, enabled=use_bf16):
                    lhs = forward_fn(px)
                lhs_f = lhs.float()
                cls_n = F.normalize(lhs_f[:, 0, :], p=2, dim=-1, eps=1e-8)
                embs.append(cls_n.to(torch.float16).cpu().numpy())
                if acc is not None:
                    local_sel = [j - st for j in range(st, st + batch_len) if j in phis_set]
                    if local_sel:
                        patches = lhs_f[local_sel, 1:, :]
                        gh = int(round(patches.shape[1] ** 0.5))
                        sp = F.adaptive_avg_pool2d(
                            patches.view(len(local_sel), gh, gh, 1024).permute(0, 3, 1, 2), (7, 7)
                        )
                        tok = sp.permute(0, 2, 3, 1).reshape(len(local_sel) * 49, 1024).cpu().numpy()
                        update_phis_acc(acc, tok, len(local_sel))
            return (np.concatenate(embs, axis=0), acc)

        return run_with_oom_backoff(bs, _run)

    return model, predict


def load_fg_clip2_base(staged: dict[str, Path], dev: Any, enable_compile: bool = True, prefetch_batches: int = 2):
    import torch
    import torch.nn.functional as F
    from safetensors.torch import load_file
    from transformers import AutoConfig, AutoModelForCausalLM, Siglip2ImageProcessor
    from transformers.modeling_attn_mask_utils import _prepare_4d_attention_mask

    local_fg = staged["fg_clip2_base"]
    cfg = AutoConfig.from_pretrained(str(local_fg), trust_remote_code=True, local_files_only=True)
    model = AutoModelForCausalLM.from_config(cfg, trust_remote_code=True)
    sd = load_file(str(local_fg / "model.safetensors"))
    missing, unexpected = model.load_state_dict(sd, strict=False)
    if missing or unexpected:
        raise RuntimeError(f"fg_clip2_base key mismatch: missing={len(missing)}, unexpected={len(unexpected)}")
    model = model.to(dev).eval()

    try:
        img_proc = Siglip2ImageProcessor.from_pretrained(str(local_fg), local_files_only=True, use_fast=True)
    except Exception:
        img_proc = Siglip2ImageProcessor.from_pretrained(str(local_fg), local_files_only=True)

    def predict(raw_list: list[bytes], pool: ThreadPoolExecutor, bs: int, phis_indices: Any = None):
        import numpy as np

        phis_set = set(int(x) for x in phis_indices) if phis_indices is not None else set()
        use_bf16 = dev.type == "cuda" and torch.cuda.is_bf16_supported()

        def _prep_batch(batch_raw: list[bytes]):
            sq_pils = list(pool.map(prep_square_pil_one, batch_raw))
            inp = img_proc(images=sq_pils, max_num_patches=256, return_tensors="pt")
            ss = inp["spatial_shapes"]
            if not ((ss[:, 0] == 16).all() and (ss[:, 1] == 16).all()):
                raise RuntimeError(f"Unexpected FG-CLIP2 spatial_shapes for 256x256 square: {ss[:4].tolist()}")
            return (
                _pin_if_cuda(inp["pixel_values"], dev),
                _pin_if_cuda(inp["pixel_attention_mask"], dev),
                _pin_if_cuda(ss, dev),
            )

        def _run(cur_bs: int):
            embs = []
            acc = make_phis_acc(768) if phis_set else None
            for st, batch_len, (pv_cpu, pam_cpu, ss_cpu) in iter_prefetched_batches(
                raw_list, cur_bs, _prep_batch, prefetch_batches=prefetch_batches
            ):
                pv = pv_cpu.to(dev, non_blocking=True)
                pam = pam_cpu.to(dev, non_blocking=True)
                ss_d = ss_cpu.to(dev, non_blocking=True)
                with torch.inference_mode(), torch.autocast("cuda", dtype=torch.bfloat16, enabled=use_bf16):
                    vis_out = model.vision_model(pixel_values=pv, attention_mask=pam, spatial_shapes=ss_d)
                    global_f = F.normalize(vis_out.pooler_output.float(), p=2, dim=-1, eps=1e-8)
                    embs.append(global_f.to(torch.float16).cpu().numpy())

                    if acc is not None:
                        local_sel = [j - st for j in range(st, st + batch_len) if j in phis_set]
                        if local_sel:
                            hs = vis_out.last_hidden_state[local_sel]
                            am = pam[local_sel]
                            t_len, s_len = hs.shape[1], hs.shape[1]
                            am4 = _prepare_4d_attention_mask(am, hs.dtype, t_len)
                            am4 = am4.repeat(1, model.dense_feature_head.num_heads, 1, 1)
                            am4 = am4.reshape(-1, t_len, s_len)
                            dh = model.dense_feature_head.attention(hs, hs, hs, attn_mask=am4)[0]
                            res = dh
                            dh = model.dense_feature_head.layernorm(dh)
                            dh = res + model.dense_feature_head.mlp(dh)
                            sp = F.adaptive_avg_pool2d(
                                dh.float().view(len(local_sel), 16, 16, 768).permute(0, 3, 1, 2), (7, 7)
                            )
                            tok = sp.permute(0, 2, 3, 1).reshape(len(local_sel) * 49, 768).cpu().numpy()
                            update_phis_acc(acc, tok, len(local_sel))
            return (np.concatenate(embs, axis=0), acc)

        return run_with_oom_backoff(bs, _run)

    return (model, img_proc), predict


def load_wd_eva02(staged: dict[str, Path], dev: Any, enable_compile: bool = True, prefetch_batches: int = 2):
    import numpy as np
    import torch
    import timm
    from safetensors.torch import load_file

    m_dir = staged["wd_eva02_2026"]
    cfg = json.loads((m_dir / "config.json").read_text(encoding="utf-8"))
    model = timm.create_model(cfg["architecture"], pretrained=False, num_classes=cfg["num_classes"])
    model.load_state_dict(load_file(str(m_dir / "model.safetensors")), strict=True)
    model = model.to(dev).eval()
    forward_fn = make_safe_compiled_fn(model, enable_compile, dev, "wd_eva02_2026")
    use_bf16 = dev.type == "cuda" and torch.cuda.is_bf16_supported()

    def predict_logits(raw_list: list[bytes], pool: ThreadPoolExecutor, bs: int):
        def _prep_batch(batch_raw: list[bytes]):
            arr = np.stack(list(pool.map(lambda b: prep_wd_one_u8(b, 448), batch_raw)), axis=0)
            return _pin_if_cuda(torch.from_numpy(arr), dev)

        def _run(cur_bs: int):
            outs = []
            for _, _, u8 in iter_prefetched_batches(raw_list, cur_bs, _prep_batch, prefetch_batches=prefetch_batches):
                px = u8.to(dev, non_blocking=True).permute(0, 3, 1, 2).flip(1).float().mul_(1.0 / 127.5).sub_(1.0)
                with torch.inference_mode(), torch.autocast("cuda", dtype=torch.bfloat16, enabled=use_bf16):
                    lg = forward_fn(px)
                outs.append(lg.float().cpu())
            return torch.cat(outs, dim=0)

        return run_with_oom_backoff(bs, _run)

    return model, predict_logits


def _preload_cuda_libs_for_ort() -> None:
    site_pkgs = [p for p in sys.path if "site-packages" in p or "dist-packages" in p]
    lib_dirs = []
    for sp in site_pkgs:
        nv = Path(sp) / "nvidia"
        if nv.is_dir():
            for d in nv.glob("*/lib"):
                if d.is_dir():
                    lib_dirs.append(str(d))
    if lib_dirs:
        cur = os.environ.get("LD_LIBRARY_PATH", "")
        os.environ["LD_LIBRARY_PATH"] = ":".join(lib_dirs + ([cur] if cur else []))


def load_kagami_24k(staged: dict[str, Path], dev: Any, enable_compile: bool = True, prefetch_batches: int = 2):
    import numpy as np
    import torch
    import onnxruntime as ort

    _preload_cuda_libs_for_ort()
    if hasattr(ort, "preload_dlls"):
        try:
            ort.preload_dlls()
        except Exception:
            pass

    so = ort.SessionOptions()
    so.log_severity_level = 3
    so.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_ALL
    onnx_path = str(staged["kagami_24k"] / "onnx" / "model.onnx")
    if dev.type == "cuda":
        try:
            sess = ort.InferenceSession(
                onnx_path,
                so,
                providers=[("CUDAExecutionProvider", {"do_copy_in_default_stream": True}), "CPUExecutionProvider"],
            )
        except Exception:
            sess = ort.InferenceSession(onnx_path, so, providers=["CUDAExecutionProvider", "CPUExecutionProvider"])
    else:
        sess = ort.InferenceSession(onnx_path, so, providers=["CPUExecutionProvider"])
    active_eps = sess.get_providers()
    if dev.type == "cuda" and "CUDAExecutionProvider" not in active_eps:
        raise RuntimeError(f"kagami_24k failed to bind CUDAExecutionProvider! active_eps={active_eps}")

    in_name = sess.get_inputs()[0].name
    out_name = sess.get_outputs()[0].name
    if out_name != "logits":
        raise RuntimeError(f"Expected kagami_24k output 'logits', got '{out_name}'")

    def predict_logits(raw_list: list[bytes], pool: ThreadPoolExecutor, bs: int):
        def _prep_batch(batch_raw: list[bytes]):
            u8 = np.stack(list(pool.map(lambda b: prep_wd_one_u8(b, 448), batch_raw)), axis=0)
            bgr = np.ascontiguousarray(u8[:, :, :, ::-1].transpose(0, 3, 1, 2))
            return bgr.astype(np.float32) * np.float32(1.0 / 127.5) - np.float32(1.0)

        def _run(cur_bs: int):
            outs = []
            for _, _, arr in iter_prefetched_batches(raw_list, cur_bs, _prep_batch, prefetch_batches=prefetch_batches):
                lg = sess.run([out_name], {in_name: arr})[0]
                outs.append(torch.from_numpy(lg.copy()).float())
            return torch.cat(outs, dim=0)

        return run_with_oom_backoff(bs, _run)

    return sess, predict_logits


def haruka_forward_batch(
    model: Any,
    img_uint8: Any,
    backbone_fn: Callable[[Any], Any] | None = None,
) -> Any:
    import torch

    x = model.val_tf(img_uint8)
    feats = backbone_fn(x) if backbone_fn is not None else model.backbone.forward_features(x)
    if feats.ndim == 4:
        if feats.shape[1] == model.backbone.num_features:
            feats = feats.flatten(2).transpose(1, 2)
        else:
            feats = feats.flatten(1, 2)

    pool = model.head_pool
    B, N, D = feats.shape
    norm_x = pool.norm(feats)
    k, v = pool.kv(norm_x).chunk(2, dim=-1)
    k = k.view(B, N, pool.num_heads, pool.head_dim).transpose(1, 2)
    v = v.view(B, N, pool.num_heads, pool.head_dim).transpose(1, 2)
    scale = pool.head_dim ** -0.5

    if pool.num_queries == 1:
        q = pool.q.expand(B, 1, D).view(B, 1, pool.num_heads, pool.head_dim).transpose(1, 2)
        attn = torch.softmax((q @ k.transpose(-2, -1)) * scale, dim=-1)
        out = (attn @ v).transpose(1, 2).contiguous().view(B, D)
        pooled = pool.proj(out)
        return model.head(pooled).float()

    q_c = (
        pool.q_coarse.expand(B, pool.num_coarse, D)
        .view(B, pool.num_coarse, pool.num_heads, pool.head_dim)
        .transpose(1, 2)
    )
    logits_c = (q_c @ k.transpose(-2, -1)) * scale
    if getattr(pool, "pool_mode", "softmax") == "slot_sigmoid":
        attn_coarse = torch.softmax(logits_c, dim=-2) * torch.sigmoid(logits_c + pool.q_coarse_bias)
    else:
        attn_coarse = torch.softmax(logits_c, dim=-1)
    z_coarse = (attn_coarse @ v).transpose(1, 2).contiguous().view(B, pool.num_coarse, D)
    z_coarse = pool.trunk_norm(z_coarse)

    q_leaf = (z_coarse.unsqueeze(2) + pool.q_child).view(B, pool.num_queries, D)
    q_leaf = pool.child_q_norm(q_leaf)
    q_l = q_leaf.view(B, pool.num_queries, pool.num_heads, pool.head_dim).transpose(1, 2)

    logits_l = (q_l @ k.transpose(-2, -1)) * scale
    if getattr(pool, "pool_mode", "softmax") == "slot_sigmoid":
        attn_leaf = torch.softmax(logits_l, dim=-2) * torch.sigmoid(logits_l + pool.q_child_bias)
    else:
        attn_leaf = torch.softmax(logits_l, dim=-1)
    z_child = (attn_leaf @ v).transpose(1, 2).contiguous().view(B, pool.num_coarse, pool.branches, D)

    z_tree = (z_coarse.unsqueeze(2) + z_child).view(B, pool.num_queries, D)
    z_tree = pool.leaf_norm(z_tree)
    if getattr(pool, "pool_mode", "softmax") == "slot_sigmoid":
        mass_q = attn_leaf.sum(dim=-1).mean(dim=1).unsqueeze(-1)
        z_tree = z_tree * (mass_q / (mass_q + 4.0))
    if hasattr(pool, "leaf_proj_weight"):
        leaf_vecs = torch.einsum("bqd,qdf->bqf", z_tree, pool.leaf_proj_weight) + pool.leaf_proj_bias
    else:
        leaf_vecs = pool.proj(z_tree)
    pooled = leaf_vecs.reshape(B, pool.out_dim)
    return model.head(pooled).float()


def load_haruka_tagger(staged: dict[str, Path], dev: Any, enable_compile: bool = True, prefetch_batches: int = 2):
    import torch
    from safetensors.torch import load_file

    m_dir = staged["haruka_tagger"]
    meta = json.loads((m_dir / "haruka-tagger_metadata.json").read_text(encoding="utf-8"))
    spec = importlib.util.spec_from_file_location("haruka_infer_staged", str(m_dir / "haruka_infer.py"))
    haruka_infer = importlib.util.module_from_spec(spec)
    assert spec is not None and spec.loader is not None
    spec.loader.exec_module(haruka_infer)

    model = haruka_infer.HarukaTagger(
        total_tags=int(meta["total_tags"]),
        backbone_name=meta.get("backbone", "eva02_base_patch14_448.mim_in22k_ft_in22k_in1k"),
        img_size=int(meta.get("img_size", 448)),
        num_queries=int(meta.get("num_queries", 18)),
        pool_mode=meta.get("pool_mode", "slot_sigmoid"),
        pretrained=False,
        grad_checkpointing=False,
        post_train=False,
    )
    sd = load_file(str(m_dir / "haruka-tagger.safetensors"))
    model.load_state_dict(sd, strict=False)
    model = model.to(dev).eval()
    backbone_fn = make_safe_compiled_fn(model.backbone.forward_features, enable_compile, dev, "haruka_tagger")
    img_size = int(meta.get("img_size", 448))
    use_bf16 = dev.type == "cuda" and torch.cuda.is_bf16_supported()

    def predict_logits(raw_list: list[bytes], pool: ThreadPoolExecutor, bs: int):
        def _prep_batch(batch_raw: list[bytes]):
            u8s = list(pool.map(lambda b: haruka_infer.decode_and_pad_bytes(b, img_size), batch_raw))
            return _pin_if_cuda(torch.stack(u8s, dim=0), dev)

        def _run(cur_bs: int):
            outs = []
            for _, _, img_u8_cpu in iter_prefetched_batches(raw_list, cur_bs, _prep_batch, prefetch_batches=prefetch_batches):
                img_u8 = img_u8_cpu.to(dev, non_blocking=True)
                with torch.inference_mode(), torch.autocast("cuda", dtype=torch.bfloat16, enabled=use_bf16):
                    lg = haruka_forward_batch(model, img_u8, backbone_fn=backbone_fn)
                outs.append(lg.float().cpu())
            return torch.cat(outs, dim=0)

        return run_with_oom_backoff(bs, _run)

    return (model, haruka_infer), predict_logits


def load_jtp3_hydra(staged: dict[str, Path], dev: Any, enable_compile: bool = True, prefetch_batches: int = 2):
    import torch

    m_dir = staged["jtp3_hydra"]
    if str(m_dir) not in sys.path:
        sys.path.insert(0, str(m_dir))
    # Clear cached hydra modules from any previous temporary dir
    for mod_name in list(sys.modules):
        if mod_name == "hydra" or mod_name.startswith("hydra."):
            sys.modules.pop(mod_name, None)

    from hydra.model import load_model as jtp_load_model
    from hydra import image as hydra_image

    model = jtp_load_model(str(m_dir / "models" / "hydra-3.5.safetensors"), logit=False)
    use_bf16 = dev.type == "cuda" and torch.cuda.is_bf16_supported()
    model = model.to(device=dev, dtype=torch.bfloat16 if use_bf16 else torch.float32).eval()

    def predict_probs(raw_list: list[bytes], pool: ThreadPoolExecutor, bs: int):
        def _prep_batch(batch_raw: list[bytes]):
            imgs = list(pool.map(model.load_image, batch_raw))
            patches, sizes = hydra_image.stack(imgs, 16, model.image_config.max_seqlen, device="cpu")
            return _pin_if_cuda(patches, dev), sizes

        def _run(cur_bs: int):
            outs = []
            for _, _, (patches_cpu, sizes) in iter_prefetched_batches(
                raw_list, cur_bs, _prep_batch, prefetch_batches=prefetch_batches
            ):
                patches = patches_cpu.to(dev, non_blocking=True)
                with torch.inference_mode():
                    probs = model.forward(model.from_srgb(patches), sizes).float()
                outs.append(probs.cpu())
            return torch.cat(outs, dim=0)

        return run_with_oom_backoff(bs, _run)

    return model, predict_probs


def load_pixai_v1(staged: dict[str, Path], dev: Any, enable_compile: bool = True, prefetch_batches: int = 2):
    import torch
    from safetensors.torch import load_file

    m_dir = staged["pixai_v1"]
    spec = importlib.util.spec_from_file_location("pixai_tagger_staged", str(m_dir / "tagger_pipeline.py"))
    tp = importlib.util.module_from_spec(spec)
    assert spec is not None and spec.loader is not None
    spec.loader.exec_module(tp)

    cfg = tp.ViTDetClsConfig.from_pretrained(str(m_dir), local_files_only=True)
    model = tp.ViTDetCls(cfg)
    sd = load_file(str(m_dir / "model.safetensors"))
    missing, unexpected = model.load_state_dict(sd, strict=False)
    if missing or unexpected:
        raise RuntimeError(f"pixai_v1 key mismatch: missing={len(missing)}, unexpected={len(unexpected)}")
    model = model.to(dev).eval()
    forward_fn = model  # Inductor does not support complex RoPE ops cleanly (warns worse than eager)
    img_sz = int(getattr(cfg, "img_size", 1008))
    use_bf16 = dev.type == "cuda" and torch.cuda.is_bf16_supported()

    def predict_logits(raw_list: list[bytes], pool: ThreadPoolExecutor, bs: int):
        def _prep_batch(batch_raw: list[bytes]):
            ts = list(pool.map(lambda b: prep_pixai_one_u8(b, img_sz), batch_raw))
            return _pin_if_cuda(torch.stack(ts, dim=0), dev)

        def _run(cur_bs: int):
            outs = []
            for _, _, u8 in iter_prefetched_batches(raw_list, cur_bs, _prep_batch, prefetch_batches=prefetch_batches):
                px = u8.to(dev, non_blocking=True).float().mul_(2.0 / 255.0).sub_(1.0)
                with torch.inference_mode(), torch.autocast("cuda", dtype=torch.bfloat16, enabled=use_bf16):
                    lg = forward_fn(px)
                outs.append(lg.float().cpu())
            return torch.cat(outs, dim=0)

        return run_with_oom_backoff(bs, _run)

    return (model, tp), predict_logits


# ---------------- Modes ---------------- #

def run_parity_mode(
    base_dir: Path,
    local_tars_dir: Path,
    decode_workers: int,
    enable_compile: bool = True,
    prefetch_batches: int = 2,
) -> None:
    import numpy as np
    import torch
    from PIL import Image
    import onnxruntime as ort
    from transformers import AutoImageProcessor, CLIPModel

    if not torch.cuda.is_available():
        raise RuntimeError("--mode parity requires CUDA GPU (run on A100)")
    configure_cuda_fast_math()
    dev = torch.device("cuda")
    bs_map = get_default_batch_sizes(dev)
    models_dir = base_dir / "models"
    samples_dir = base_dir / "samples"
    sample_paths = [samples_dir / f"sample_{i}.jpg" for i in range(3)]
    sample_raws = [p.read_bytes() for p in sample_paths]
    sample_pils = [Image.open(io.BytesIO(b)).convert("RGB") for b in sample_raws]

    # Load up to 256 images from val_calib for full-batch throughput benchmarking
    _, _, by_shard = load_taxonomy_and_manifest(base_dir)
    calib_pids = [int(r["id"]) for r in by_shard["val_calib"][:256]]
    calib_pid_set = set(calib_pids)
    calib_tar = local_tars_dir / "val_calib.tar"
    if not calib_tar.is_file():
        calib_tar = base_dir / "data_tars" / "val_calib.tar"
    bench_raws_256 = []
    with tarfile.open(calib_tar, "r") as tf:
        jpgs = {}
        for m in tf:
            if m.isfile():
                st, ext = os.path.splitext(os.path.basename(m.name))
                if ext.lower() in (".jpg", ".jpeg") and st.isdigit() and int(st) in calib_pid_set:
                    jpgs[int(st)] = tf.extractfile(m).read()
                    if len(jpgs) == len(calib_pids):
                        break
        bench_raws_256 = [jpgs[pid] for pid in calib_pids]

    report: dict[str, Any] = {
        "gpu": torch.cuda.get_device_name(0),
        "vram_gb": round(torch.cuda.get_device_properties(0).total_memory / 1024**3, 2),
        "compile": bool(enable_compile),
        "prefetch_batches": int(prefetch_batches),
        "decode_workers": int(decode_workers),
        "teachers": {},
    }
    pool = ThreadPoolExecutor(max_workers=decode_workers)
    projected_total_sec = 0.0

    try:
        # 1. waifu_scorer_v4
        print("\n[PARITY 1/8] waifu_scorer_v4")
        staged = stage_model_dirs(models_dir, ["clip_vit_l14", "waifu_scorer_v4"])
        cm = mlp = cm_fp32 = pred_fn = None
        try:
            torch.cuda.reset_peak_memory_stats()
            (cm, mlp), pred_fn = load_waifu_scorer(
                staged, dev, enable_compile=enable_compile, prefetch_batches=prefetch_batches
            )
            b_scores, used_bs = pred_fn(sample_raws, pool, bs_map["waifu_scorer_v4"])
            ref_sc = []
            cm_fp32 = CLIPModel.from_pretrained(str(staged["clip_vit_l14"]), local_files_only=True, dtype=torch.float32).to(dev).eval()
            for p in sample_raws:
                arr = prep_clip_scorer_one(p)[None]
                px = torch.from_numpy(arr).to(dev, dtype=torch.float32)
                with torch.inference_mode():
                    feat = cm_fp32.get_image_features(pixel_values=px)
                    feat = feat if isinstance(feat, torch.Tensor) else (getattr(feat, "image_embeds", None) or getattr(feat, "pooler_output", None))
                    feat = feat / feat.norm(dim=-1, keepdim=True).clamp_min(1e-8)
                    ref_sc.append(float((torch.sigmoid(mlp(feat).squeeze(-1)) * 9.0 + 1.0).clamp(1.0, 10.0).item()))
            del cm_fp32
            cm_fp32 = None
            diff = float(np.max(np.abs(b_scores - np.asarray(ref_sc, dtype=np.float32))))
            assert diff < 0.02, f"waifu_scorer_v4 parity diff={diff}"
            bench_slice = bench_raws_256
            warm_slice = bench_slice[:min(used_bs, len(bench_slice))]
            _, used_bs = pred_fn(warm_slice, pool, used_bs)
            torch.cuda.synchronize()
            t0 = time.time()
            _, used_bs = pred_fn(bench_slice, pool, used_bs)
            torch.cuda.synchronize()
            ips = len(bench_slice) / max(1e-3, time.time() - t0)
            eta_s = 222511 / ips
            projected_total_sec += eta_s
            vram = round(torch.cuda.max_memory_allocated() / 1024**3, 2)
            print(f"  PASS | max_diff={diff:.5f} | bs={used_bs} | speed={ips:.1f} img/s | vram={vram} GB | proj={eta_s/60:.1f}m")
            report["teachers"]["waifu_scorer_v4"] = {"status": "PASS", "max_diff": diff, "bs": used_bs, "img_s": round(ips, 1), "vram_gb": vram, "proj_min": round(eta_s / 60, 2)}
        finally:
            del cm, mlp, cm_fp32, pred_fn
            shutil.rmtree("/tmp/cur_model", ignore_errors=True)
            cleanup_memory()

        # 2. dinov2_large
        print("\n[PARITY 2/8] dinov2_large")
        staged = stage_model_dirs(models_dir, ["dinov2_large"])
        m = pred_fn = None
        try:
            torch.cuda.reset_peak_memory_stats()
            m, pred_fn = load_dinov2_large(
                staged, dev, enable_compile=enable_compile, prefetch_batches=prefetch_batches
            )
            (b_emb, acc), used_bs = pred_fn(sample_raws, pool, bs_map["dinov2_large"], phis_indices=[0, 1, 2])
            assert acc["n_images"] == 3 and acc["n_tokens"] == 147
            with torch.inference_mode():
                ref_px = torch.from_numpy(np.stack([prep_dinov2_one(b) for b in sample_raws], axis=0)).to(dev)
                ref_cls = m(pixel_values=ref_px).last_hidden_state[:, 0, :].float()
                ref_cls = (ref_cls / ref_cls.norm(dim=-1, keepdim=True).clamp_min(1e-8)).cpu().numpy()
            cos_min = float(np.min(np.sum(b_emb.astype(np.float32) * ref_cls, axis=1)))
            assert cos_min > 0.999, f"dinov2_large cos_min={cos_min}"
            bench_slice = bench_raws_256
            warm_slice = bench_slice[:min(used_bs, len(bench_slice))]
            _, used_bs = pred_fn(warm_slice, pool, used_bs, phis_indices=list(range(min(4, len(warm_slice)))))
            torch.cuda.synchronize()
            t0 = time.time()
            _, used_bs = pred_fn(bench_slice, pool, used_bs, phis_indices=list(range(16)))
            torch.cuda.synchronize()
            ips = len(bench_slice) / max(1e-3, time.time() - t0)
            eta_s = 222511 / ips
            projected_total_sec += eta_s
            vram = round(torch.cuda.max_memory_allocated() / 1024**3, 2)
            print(f"  PASS | min_cos={cos_min:.6f} | bs={used_bs} | speed={ips:.1f} img/s | vram={vram} GB | proj={eta_s/60:.1f}m")
            report["teachers"]["dinov2_large"] = {"status": "PASS", "min_cos": cos_min, "bs": used_bs, "img_s": round(ips, 1), "vram_gb": vram, "proj_min": round(eta_s / 60, 2)}
        finally:
            del m, pred_fn
            shutil.rmtree("/tmp/cur_model", ignore_errors=True)
            cleanup_memory()

        # 3. fg_clip2_base
        print("\n[PARITY 3/8] fg_clip2_base")
        staged = stage_model_dirs(models_dir, ["fg_clip2_base"])
        m = img_proc = pred_fn = None
        try:
            torch.cuda.reset_peak_memory_stats()
            (m, img_proc), pred_fn = load_fg_clip2_base(
                staged, dev, enable_compile=enable_compile, prefetch_batches=prefetch_batches
            )
            (b_emb, acc), used_bs = pred_fn(sample_raws, pool, bs_map["fg_clip2_base"], phis_indices=[0, 1, 2])
            sq_pils = [prep_square_pil_one(b) for b in sample_raws]
            inp = img_proc(images=sq_pils, max_num_patches=256, return_tensors="pt").to(dev)
            with torch.inference_mode():
                ref_g = m.get_image_features(**inp).float()
                ref_g = (ref_g / ref_g.norm(p=2, dim=-1, keepdim=True).clamp_min(1e-8)).cpu().numpy()
                ref_dense = m.get_image_dense_feature(**inp).float().cpu().numpy()
                # Also test our dense_feature_head extraction path against get_image_dense_feature
                vis_out = m.vision_model(pixel_values=inp["pixel_values"], attention_mask=inp["pixel_attention_mask"], spatial_shapes=inp["spatial_shapes"])
                from transformers.modeling_attn_mask_utils import _prepare_4d_attention_mask
                hs = vis_out.last_hidden_state
                am4 = _prepare_4d_attention_mask(inp["pixel_attention_mask"], hs.dtype, hs.shape[1]).repeat(1, m.dense_feature_head.num_heads, 1, 1).reshape(-1, hs.shape[1], hs.shape[1])
                dh = m.dense_feature_head.attention(hs, hs, hs, attn_mask=am4)[0]
                dh = dh + m.dense_feature_head.mlp(m.dense_feature_head.layernorm(dh))
                dense_diff = float(np.max(np.abs(dh.float().cpu().numpy() - ref_dense)))
            cos_min = float(np.min(np.sum(b_emb.astype(np.float32) * ref_g, axis=1)))
            assert cos_min > 0.999 and dense_diff < 1e-4, f"fg_clip2 parity fail cos={cos_min} dense={dense_diff}"
            bench_slice = bench_raws_256
            warm_slice = bench_slice[:min(used_bs, len(bench_slice))]
            _, used_bs = pred_fn(warm_slice, pool, used_bs, phis_indices=list(range(min(4, len(warm_slice)))))
            torch.cuda.synchronize()
            t0 = time.time()
            _, used_bs = pred_fn(bench_slice, pool, used_bs, phis_indices=list(range(16)))
            torch.cuda.synchronize()
            ips = len(bench_slice) / max(1e-3, time.time() - t0)
            eta_s = 222511 / ips
            projected_total_sec += eta_s
            vram = round(torch.cuda.max_memory_allocated() / 1024**3, 2)
            print(f"  PASS | min_cos={cos_min:.6f} | dense_diff={dense_diff:.2e} | bs={used_bs} | speed={ips:.1f} img/s | vram={vram} GB | proj={eta_s/60:.1f}m")
            report["teachers"]["fg_clip2_base"] = {"status": "PASS", "min_cos": cos_min, "dense_diff": dense_diff, "bs": used_bs, "img_s": round(ips, 1), "vram_gb": vram, "proj_min": round(eta_s / 60, 2)}
        finally:
            del m, img_proc, pred_fn
            shutil.rmtree("/tmp/cur_model", ignore_errors=True)
            cleanup_memory()

        # 4. wd_eva02_2026
        print("\n[PARITY 4/8] wd_eva02_2026")
        staged = stage_model_dirs(models_dir, ["wd_eva02_2026"])
        m = pred_fn = None
        try:
            torch.cuda.reset_peak_memory_stats()
            m, pred_fn = load_wd_eva02(
                staged, dev, enable_compile=enable_compile, prefetch_batches=prefetch_batches
            )
            b_lg, used_bs = pred_fn(sample_raws, pool, bs_map["wd_eva02_2026"])
            b_pr = torch.sigmoid(b_lg).numpy()
            with torch.inference_mode():
                ref_pr = torch.sigmoid(m(torch.from_numpy(prep_wd_batch_parallel(sample_raws, pool, 448)).to(dev)).float()).cpu().numpy()
            diff = float(np.max(np.abs(b_pr - ref_pr)))
            mean_diff = float(np.mean(np.abs(b_pr - ref_pr)))
            assert diff < 0.035 and mean_diff < 0.002, f"wd_eva02_2026 parity diff={diff} mean_diff={mean_diff}"
            bench_slice = bench_raws_256
            warm_slice = bench_slice[:min(used_bs, len(bench_slice))]
            _, used_bs = pred_fn(warm_slice, pool, used_bs)
            torch.cuda.synchronize()
            t0 = time.time()
            _, used_bs = pred_fn(bench_slice, pool, used_bs)
            torch.cuda.synchronize()
            ips = len(bench_slice) / max(1e-3, time.time() - t0)
            eta_s = 222511 / ips
            projected_total_sec += eta_s
            vram = round(torch.cuda.max_memory_allocated() / 1024**3, 2)
            print(f"  PASS | max_prob_diff={diff:.5f} | mean_diff={mean_diff:.6f} | bs={used_bs} | speed={ips:.1f} img/s | vram={vram} GB | proj={eta_s/60:.1f}m")
            report["teachers"]["wd_eva02_2026"] = {"status": "PASS", "max_diff": diff, "mean_diff": mean_diff, "bs": used_bs, "img_s": round(ips, 1), "vram_gb": vram, "proj_min": round(eta_s / 60, 2)}
        finally:
            del m, pred_fn
            shutil.rmtree("/tmp/cur_model", ignore_errors=True)
            cleanup_memory()

        # 5. kagami_24k
        print("\n[PARITY 5/8] kagami_24k")
        staged = stage_model_dirs(models_dir, ["kagami_24k"])
        sess = sess_cpu = pred_fn = None
        try:
            sess, pred_fn = load_kagami_24k(
                staged, dev, enable_compile=enable_compile, prefetch_batches=prefetch_batches
            )
            b_lg, used_bs = pred_fn(sample_raws, pool, bs_map["kagami_24k"])
            b_pr = torch.sigmoid(b_lg).numpy()
            # Compare against CPU ORT single-image reference
            so_cpu = ort.SessionOptions()
            so_cpu.log_severity_level = 3
            sess_cpu = ort.InferenceSession(str(staged["kagami_24k"] / "onnx" / "model.onnx"), so_cpu, providers=["CPUExecutionProvider"])
            ref_pr = []
            for raw in sample_raws:
                arr = prep_wd_one(raw, 448)[None]
                lg1 = sess_cpu.run(["logits"], {sess.get_inputs()[0].name: arr})[0]
                ref_pr.append(torch.sigmoid(torch.from_numpy(lg1)).numpy()[0])
            ref_arr = np.stack(ref_pr, axis=0)
            diff = float(np.max(np.abs(b_pr - ref_arr)))
            mean_diff = float(np.mean(np.abs(b_pr - ref_arr)))
            assert diff < 0.035 and mean_diff < 0.002, f"kagami_24k parity diff={diff} mean_diff={mean_diff}"
            bench_slice = bench_raws_256
            warm_slice = bench_slice[:min(used_bs, len(bench_slice))]
            _, used_bs = pred_fn(warm_slice, pool, used_bs)
            torch.cuda.synchronize()
            t0 = time.time()
            _, used_bs = pred_fn(bench_slice, pool, used_bs)
            torch.cuda.synchronize()
            ips = len(bench_slice) / max(1e-3, time.time() - t0)
            eta_s = 222511 / ips
            projected_total_sec += eta_s
            print(f"  PASS | CUDA_EP=True | max_prob_diff={diff:.5f} | mean_diff={mean_diff:.6f} | bs={used_bs} | speed={ips:.1f} img/s | proj={eta_s/60:.1f}m")
            report["teachers"]["kagami_24k"] = {"status": "PASS", "providers": sess.get_providers(), "max_diff": diff, "mean_diff": mean_diff, "bs": used_bs, "img_s": round(ips, 1), "proj_min": round(eta_s / 60, 2)}
        finally:
            del sess, sess_cpu, pred_fn
            shutil.rmtree("/tmp/cur_model", ignore_errors=True)
            cleanup_memory()

        # 6. haruka_tagger
        print("\n[PARITY 6/8] haruka_tagger")
        staged = stage_model_dirs(models_dir, ["haruka_tagger"])
        m = h_inf = pred_fn = None
        try:
            torch.cuda.reset_peak_memory_stats()
            (m, h_inf), pred_fn = load_haruka_tagger(
                staged, dev, enable_compile=enable_compile, prefetch_batches=prefetch_batches
            )
            b_lg, used_bs = pred_fn(sample_raws, pool, bs_map["haruka_tagger"])
            b_pr = torch.sigmoid(b_lg).numpy()
            ref_pr = []
            for raw in sample_raws:
                u8 = h_inf.decode_and_pad_bytes(raw, 448).unsqueeze(0).to(dev)
                with torch.inference_mode(), torch.autocast("cuda", dtype=torch.bfloat16):
                    lg1, _, _, _ = h_inf.forward_with_tree_introspection(m, u8)
                ref_pr.append(torch.sigmoid(lg1.float()).cpu().numpy())
            ref_arr = np.stack(ref_pr, axis=0)
            diff = float(np.max(np.abs(b_pr - ref_arr)))
            mean_diff = float(np.mean(np.abs(b_pr - ref_arr)))
            assert diff < 0.035 and mean_diff < 0.002, f"haruka_tagger parity diff={diff} mean_diff={mean_diff}"
            bench_slice = bench_raws_256
            warm_slice = bench_slice[:min(used_bs, len(bench_slice))]
            _, used_bs = pred_fn(warm_slice, pool, used_bs)
            torch.cuda.synchronize()
            t0 = time.time()
            _, used_bs = pred_fn(bench_slice, pool, used_bs)
            torch.cuda.synchronize()
            ips = len(bench_slice) / max(1e-3, time.time() - t0)
            eta_s = 222511 / ips
            projected_total_sec += eta_s
            vram = round(torch.cuda.max_memory_allocated() / 1024**3, 2)
            print(f"  PASS | max_prob_diff={diff:.5f} | mean_diff={mean_diff:.6f} | bs={used_bs} | speed={ips:.1f} img/s | vram={vram} GB | proj={eta_s/60:.1f}m")
            report["teachers"]["haruka_tagger"] = {"status": "PASS", "max_diff": diff, "mean_diff": mean_diff, "bs": used_bs, "img_s": round(ips, 1), "vram_gb": vram, "proj_min": round(eta_s / 60, 2)}
        finally:
            del m, h_inf, pred_fn
            shutil.rmtree("/tmp/cur_model", ignore_errors=True)
            cleanup_memory()

        # 7. jtp3_hydra
        print("\n[PARITY 7/8] jtp3_hydra")
        staged = stage_model_dirs(models_dir, ["jtp3_hydra"])
        m = pred_fn = None
        try:
            torch.cuda.reset_peak_memory_stats()
            m, pred_fn = load_jtp3_hydra(
                staged, dev, enable_compile=enable_compile, prefetch_batches=prefetch_batches
            )
            b_pr, used_bs = pred_fn(sample_raws, pool, bs_map["jtp3_hydra"])
            from hydra import image as hydra_image
            ref_pr = []
            for sp in sample_paths:
                img1 = m.load_image(str(sp))
                p1, s1 = hydra_image.stack([img1], 16, m.image_config.max_seqlen, device=dev)
                with torch.inference_mode():
                    ref_pr.append(m.forward(m.from_srgb(p1), s1).float().cpu().numpy()[0])
            ref_arr = np.stack(ref_pr, axis=0)
            b_np = b_pr.numpy()
            diff = float(np.max(np.abs(b_np - ref_arr)))
            mean_diff = float(np.mean(np.abs(b_np - ref_arr)))
            assert diff < 0.035 and mean_diff < 0.002, f"jtp3_hydra parity diff={diff} mean_diff={mean_diff}"
            bench_slice = bench_raws_256
            warm_slice = bench_slice[:min(used_bs, len(bench_slice))]
            _, used_bs = pred_fn(warm_slice, pool, used_bs)
            torch.cuda.synchronize()
            t0 = time.time()
            _, used_bs = pred_fn(bench_slice, pool, used_bs)
            torch.cuda.synchronize()
            ips = len(bench_slice) / max(1e-3, time.time() - t0)
            eta_s = 222511 / ips
            projected_total_sec += eta_s
            vram = round(torch.cuda.max_memory_allocated() / 1024**3, 2)
            print(f"  PASS | bytes_vs_path_diff={diff:.5f} | mean_diff={mean_diff:.6f} | bs={used_bs} | speed={ips:.1f} img/s | vram={vram} GB | proj={eta_s/60:.1f}m")
            report["teachers"]["jtp3_hydra"] = {"status": "PASS", "max_diff": diff, "mean_diff": mean_diff, "bs": used_bs, "img_s": round(ips, 1), "vram_gb": vram, "proj_min": round(eta_s / 60, 2)}
        finally:
            del m, pred_fn
            shutil.rmtree("/tmp/cur_model", ignore_errors=True)
            cleanup_memory()

        # 8. pixai_v1
        print("\n[PARITY 8/8] pixai_v1")
        staged = stage_model_dirs(models_dir, ["pixai_v1"])
        m = tp = m_fp32 = pred_fn = None
        try:
            torch.cuda.reset_peak_memory_stats()
            (m, tp), pred_fn = load_pixai_v1(
                staged, dev, enable_compile=enable_compile, prefetch_batches=prefetch_batches
            )
            b_lg, used_bs = pred_fn(sample_raws, pool, bs_map["pixai_v1"])
            b_pr = torch.sigmoid(b_lg).numpy()
            # Compare vs official hf RescalePadProcessor + ViTDetCls FP32 single image
            proc = AutoImageProcessor.from_pretrained(str(staged["pixai_v1"]), trust_remote_code=True, local_files_only=True)
            m_fp32 = tp.ViTDetCls.from_pretrained(str(staged["pixai_v1"]), local_files_only=True).to(dev).eval()
            with torch.inference_mode():
                px_ref = proc(sample_pils)["pixel_values"].to(dev, dtype=torch.float32)
                ref_pr = torch.sigmoid(m_fp32(px_ref)).cpu().numpy()
            del m_fp32
            m_fp32 = None
            diff = float(np.max(np.abs(b_pr - ref_pr)))
            mean_diff = float(np.mean(np.abs(b_pr - ref_pr)))
            assert diff < 0.035 and mean_diff < 0.002, f"pixai_v1 parity diff={diff} mean_diff={mean_diff}"
            bench_slice = bench_raws_256[:64]
            warm_slice = bench_slice[:min(used_bs, len(bench_slice))]
            _, used_bs = pred_fn(warm_slice, pool, used_bs)
            torch.cuda.synchronize()
            t0 = time.time()
            _, used_bs = pred_fn(bench_slice, pool, used_bs)
            torch.cuda.synchronize()
            ips = len(bench_slice) / max(1e-3, time.time() - t0)
            eta_s = 222511 / ips
            projected_total_sec += eta_s
            vram = round(torch.cuda.max_memory_allocated() / 1024**3, 2)
            print(f"  PASS | max_prob_diff={diff:.5f} | mean_diff={mean_diff:.6f} | bs={used_bs} | speed={ips:.1f} img/s | vram={vram} GB | proj={eta_s/60:.1f}m")
            report["teachers"]["pixai_v1"] = {"status": "PASS", "max_diff": diff, "mean_diff": mean_diff, "bs": used_bs, "img_s": round(ips, 1), "vram_gb": vram, "proj_min": round(eta_s / 60, 2)}
        finally:
            del m, tp, m_fp32, pred_fn
            shutil.rmtree("/tmp/cur_model", ignore_errors=True)
            cleanup_memory()
    finally:
        pool.shutdown(wait=True)

    report["projected_total_min"] = round(projected_total_sec / 60, 1)
    report["projected_total_hours"] = round(projected_total_sec / 3600, 2)
    atomic_write_json(base_dir / "logs" / "phase2_parity_report.json", report)
    print(f"\nPROJECTED TOTAL 8-TEACHER GPU TIME: {report['projected_total_min']:.1f} min ({report['projected_total_hours']:.2f} h)")
    print("PHASE2_PARITY_ALL_8_PASS")


def run_val_calib_mode(
    base_dir: Path,
    local_tars_dir: Path,
    decode_workers: int,
    teachers: list[str],
    enable_compile: bool = True,
    prefetch_batches: int = 2,
) -> None:
    import numpy as np
    import torch

    if not torch.cuda.is_available():
        raise RuntimeError("--mode val_calib requires CUDA GPU")
    configure_cuda_fast_math()
    dev = torch.device("cuda")
    bs_map = get_default_batch_sizes(dev)
    tax, _, by_shard = load_taxonomy_and_manifest(base_dir)
    calib_recs = by_shard["val_calib"]
    expected_pids = [int(r["id"]) for r in calib_recs]
    ordered = load_shard_jpgs(base_dir / "data_tars", local_tars_dir, "val_calib", expected_pids)
    pids_arr = np.asarray([p for p, _ in ordered], dtype=np.int64)
    raw_list = [b for _, b in ordered]

    out_dir = base_dir / "cache" / "val_calib_logits"
    tmp_dir = Path("/tmp/phase2_tmp")
    pool = ThreadPoolExecutor(max_workers=decode_workers)
    try:
        for teacher in teachers:
            if teacher not in DANBOORU_TEACHERS:
                continue
            done_path = out_dir / f"{teacher}.done"
            out_npz = out_dir / f"{teacher}.npz"
            if done_path.is_file() and out_npz.is_file():
                print(f"[SKIP] val_calib_logits/{teacher}.npz already done")
                continue

            tmap = build_teacher_mapping(tax, teacher)
            staged = stage_model_dirs(base_dir / "models", [teacher])
            m = pred_fn = None
            try:
                t0 = time.time()
                if teacher == "wd_eva02_2026":
                    m, pred_fn = load_wd_eva02(staged, dev, enable_compile=enable_compile, prefetch_batches=prefetch_batches)
                elif teacher == "kagami_24k":
                    m, pred_fn = load_kagami_24k(staged, dev, enable_compile=enable_compile, prefetch_batches=prefetch_batches)
                elif teacher == "haruka_tagger":
                    m, pred_fn = load_haruka_tagger(staged, dev, enable_compile=enable_compile, prefetch_batches=prefetch_batches)
                elif teacher == "pixai_v1":
                    m, pred_fn = load_pixai_v1(staged, dev, enable_compile=enable_compile, prefetch_batches=prefetch_batches)
                else:
                    raise ValueError(teacher)

                raw_logits, used_bs = pred_fn(raw_list, pool, bs_map[teacher])
                mapped_logits = raw_logits[:, tmap["src_idx"]].to(torch.float16).cpu().numpy()
                atomic_save_npz(
                    out_npz,
                    tmp_dir,
                    pids=pids_arr,
                    dst_idx=tmap["dst_idx"].astype(np.int32),
                    logits=mapped_logits,
                )
                atomic_write_bytes(done_path, f"{len(pids_arr)}\n".encode("utf-8"))
                dt = time.time() - t0
                print(f"[VAL_CALIB OK] {teacher:14s} | n={len(pids_arr)} | cols={mapped_logits.shape[1]} | bs={used_bs} | {dt:.1f}s")
            finally:
                del m, pred_fn
                shutil.rmtree("/tmp/cur_model", ignore_errors=True)
                cleanup_memory()
    finally:
        pool.shutdown(wait=True)
    print("PHASE2_VAL_CALIB_LOGITS_DONE")


def run_all_mode(
    base_dir: Path,
    local_tars_dir: Path,
    decode_workers: int,
    teachers: list[str],
    status_file: Path,
    phis_per_train_shard: int,
    top_k_danbooru: int,
    top_k_jtp: int,
    target_shards: list[str],
    shard_mod: str = "",
    enable_compile: bool = True,
    prefetch_batches: int = 2,
    wait_calib_sec: int = 0,
) -> None:
    import numpy as np
    import torch

    if not torch.cuda.is_available():
        raise RuntimeError("--mode run_all requires CUDA GPU")
    configure_cuda_fast_math()
    dev = torch.device("cuda")
    tax, _, by_shard = load_taxonomy_and_manifest(base_dir)
    if not target_shards:
        print("No target shards matched filter; nothing to do.", flush=True)
        return

    cal_path = base_dir / "config" / "phase2_calibration.json"
    cal_cache: dict[str, Any] | None = None

    jtp_r18 = np.asarray(
        [int(t["idx"]) for t in tax["jtp_tags"] if t.get("is_r18_blacklist")],
        dtype=np.int64,
    )
    tmp_dir = Path("/tmp/phase2_tmp")
    raw_root = base_dir / "cache" / "raw_teachers"
    raw_root.mkdir(parents=True, exist_ok=True)
    total_all_imgs = sum(len(by_shard[s]) for s in target_shards)

    def write_hb(phase: str, teacher: str, t_idx: int, shard_done: int, shard_name: str, imgs_done: int, t_start: float, err: str | None = None) -> None:
        el = max(0.1, time.time() - t_start)
        ips = imgs_done / el if imgs_done > 0 else 0.0
        eta_min = (total_all_imgs - imgs_done) / max(ips, 1e-6) / 60.0 if ips > 0 else 0.0
        vram = round(torch.cuda.memory_allocated() / 1024**3, 2) if torch.cuda.is_available() else 0.0
        atomic_write_json(status_file, {
            "phase": phase,
            "pid": os.getpid(),
            "shard_mod": shard_mod,
            "current_teacher": teacher,
            "teacher_idx": t_idx,
            "total_teachers": len(teachers),
            "shard_done": shard_done,
            "shard_total": len(target_shards),
            "last_shard": shard_name,
            "total_images_done": imgs_done,
            "target_images": total_all_imgs,
            "img_per_sec": round(ips, 2),
            "eta_min_current_teacher": round(eta_min, 1),
            "gpu_mem_gb": vram,
            "updated_at": utc_now_str(),
            "error": err,
        })

    def get_calibration(cur_teacher: str, cur_t_idx: int) -> dict[str, Any]:
        nonlocal cal_cache
        if cal_cache is not None:
            return cal_cache
        deadline = time.time() + max(0, int(wait_calib_sec))
        warned = False
        while True:
            if cal_path.is_file():
                try:
                    data = json.loads(cal_path.read_text(encoding="utf-8"))
                    if isinstance(data, dict) and "teachers" in data:
                        cal_cache = data
                        return cal_cache
                except Exception:
                    pass
            rem = deadline - time.time()
            if rem <= 0:
                break
            if not warned:
                print(f"  [WAIT CALIB] Waiting up to {int(wait_calib_sec)}s for {cal_path} ...", flush=True)
                write_hb("waiting_calib", cur_teacher, cur_t_idx, 0, "", 0, time.time())
                warned = True
            time.sleep(min(10.0, max(0.5, rem)))
        raise RuntimeError(
            f"Calibration file required for Danbooru teachers: {cal_path}. Run --mode val_calib and calibrate first."
        )

    io_pool = ThreadPoolExecutor(max_workers=decode_workers)
    prefetch_pool = ThreadPoolExecutor(max_workers=1)
    upload_pool = ThreadPoolExecutor(max_workers=1)
    pending_uploads: list[Any] = []
    bs_overrides = get_default_batch_sizes(dev)

    def drain_uploads() -> None:
        while pending_uploads:
            pending_uploads.pop(0).result()

    try:
        for t_idx, teacher in enumerate(teachers, 1):
            t_root = raw_root / teacher
            t_root.mkdir(parents=True, exist_ok=True)
            is_phis_teacher = teacher in ("dinov2_large", "fg_clip2_base")
            phis_dir = raw_root / ("phis_dinov2" if teacher == "dinov2_large" else "phis_fgclip2")

            def shard_complete(sname: str) -> bool:
                ok = (t_root / f"{sname}.done").is_file() and (t_root / f"{sname}.npz").is_file()
                if is_phis_teacher and sname.startswith("train_"):
                    ok = ok and (phis_dir / f"{sname}.pt").is_file()
                return ok

            todo_shards = [s for s in target_shards if not shard_complete(s)]
            already_imgs = sum(len(by_shard[s]) for s in target_shards if s not in todo_shards)
            already_done_cnt = len(target_shards) - len(todo_shards)
            if not todo_shards:
                print(f"[TEACHER {t_idx}/{len(teachers)}] SKIP {teacher} ({len(target_shards)}/{len(target_shards)} shards already .done)", flush=True)
                continue

            print(f"\n[TEACHER {t_idx}/{len(teachers)}] START {teacher} | todo_shards={len(todo_shards)}/{len(target_shards)} | shard_mod='{shard_mod}'", flush=True)

            tmap = None
            t_scale_gpu = None
            valid_mask_gpu = None
            dst_idx_gpu = None
            if teacher in DANBOORU_TEACHERS:
                cal = get_calibration(teacher, t_idx)
                tmap = build_teacher_mapping(tax, teacher)
                temps = cal["teachers"][teacher]["temperatures"]
                t_arr = np.asarray(
                    [float(temps["general"]) if c == 0 else (float(temps["character"]) if c == 1 else float(temps.get("rating", 1.0)))
                     for c in tmap["cat_id"]],
                    dtype=np.float32,
                )
                t_scale_gpu = torch.from_numpy(t_arr).to(dev)
                r18_set = set(int(x) for x in tmap["r18_indices"])
                valid_cols = np.asarray(
                    [(tmap["mask_d"][d] == 1) and (int(d) not in r18_set) for d in tmap["dst_idx"]],
                    dtype=np.float32,
                )
                valid_mask_gpu = torch.from_numpy(valid_cols).to(dev)
                dst_idx_gpu = torch.from_numpy(tmap["dst_idx"]).to(dev)

            stage_names = ["clip_vit_l14", "waifu_scorer_v4"] if teacher == "waifu_scorer_v4" else [teacher]
            staged = stage_model_dirs(base_dir / "models", stage_names)

            jtp_r18_gpu = torch.from_numpy(jtp_r18).to(dev) if (teacher == "jtp3_hydra" and len(jtp_r18) > 0) else None

            model_obj = pred_fn = None
            try:
                if teacher == "waifu_scorer_v4":
                    model_obj, pred_fn = load_waifu_scorer(staged, dev, enable_compile=enable_compile, prefetch_batches=prefetch_batches)
                elif teacher == "dinov2_large":
                    model_obj, pred_fn = load_dinov2_large(staged, dev, enable_compile=enable_compile, prefetch_batches=prefetch_batches)
                elif teacher == "fg_clip2_base":
                    model_obj, pred_fn = load_fg_clip2_base(staged, dev, enable_compile=enable_compile, prefetch_batches=prefetch_batches)
                elif teacher == "wd_eva02_2026":
                    model_obj, pred_fn = load_wd_eva02(staged, dev, enable_compile=enable_compile, prefetch_batches=prefetch_batches)
                elif teacher == "kagami_24k":
                    model_obj, pred_fn = load_kagami_24k(staged, dev, enable_compile=enable_compile, prefetch_batches=prefetch_batches)
                elif teacher == "haruka_tagger":
                    model_obj, pred_fn = load_haruka_tagger(staged, dev, enable_compile=enable_compile, prefetch_batches=prefetch_batches)
                elif teacher == "jtp3_hydra":
                    model_obj, pred_fn = load_jtp3_hydra(staged, dev, enable_compile=enable_compile, prefetch_batches=prefetch_batches)
                elif teacher == "pixai_v1":
                    model_obj, pred_fn = load_pixai_v1(staged, dev, enable_compile=enable_compile, prefetch_batches=prefetch_batches)
                else:
                    raise ValueError(f"Unknown teacher: {teacher}")

                t_start = time.time()
                done_imgs_this_run = 0
                next_fut = None
                for idx_s, sname in enumerate(todo_shards):
                    if next_fut is not None:
                        ordered = next_fut.result()
                    else:
                        pids_exp = [int(r["id"]) for r in by_shard[sname]]
                        ordered = load_shard_jpgs(base_dir / "data_tars", local_tars_dir, sname, pids_exp)
                    if idx_s + 1 < len(todo_shards):
                        ns = todo_shards[idx_s + 1]
                        next_pids = [int(r["id"]) for r in by_shard[ns]]
                        next_fut = prefetch_pool.submit(
                            load_shard_jpgs, base_dir / "data_tars", local_tars_dir, ns, next_pids
                        )
                    else:
                        next_fut = None

                    pids_arr = np.asarray([p for p, _ in ordered], dtype=np.int64)
                    raw_list = [b for _, b in ordered]
                    cur_bs = bs_overrides[teacher]
                    save_npz_kwargs: dict[str, Any] = {}
                    save_phis_acc: Any = None

                    if teacher == "waifu_scorer_v4":
                        scores, used_bs = pred_fn(raw_list, io_pool, cur_bs)
                        bs_overrides[teacher] = used_bs
                        save_npz_kwargs = {"pids": pids_arr, "scores": scores}
                    elif teacher in ("dinov2_large", "fg_clip2_base"):
                        phis_idx = None
                        if sname.startswith("train_"):
                            k = min(len(raw_list), phis_per_train_shard)
                            phis_idx = np.linspace(0, len(raw_list) - 1, k, dtype=np.int64)
                        (embs, acc), used_bs = pred_fn(raw_list, io_pool, cur_bs, phis_indices=phis_idx)
                        bs_overrides[teacher] = used_bs
                        if sname.startswith("train_") and acc is not None:
                            save_phis_acc = acc
                        save_npz_kwargs = {"pids": pids_arr, "embs": embs}
                    elif teacher == "jtp3_hydra":
                        probs_cpu, used_bs = pred_fn(raw_list, io_pool, cur_bs)
                        bs_overrides[teacher] = used_bs
                        probs = probs_cpu.to(dev)
                        if jtp_r18_gpu is not None:
                            probs[:, jtp_r18_gpu] = 0.0
                        k_j = min(top_k_jtp, probs.shape[1])
                        top_v, top_i = torch.topk(probs, k=k_j, dim=1)
                        save_npz_kwargs = {
                            "pids": pids_arr,
                            "idx": top_i.cpu().numpy().astype(np.uint16),
                            "prob": top_v.to(torch.float16).cpu().numpy(),
                        }
                    else:
                        # 4 Danbooru tag teachers: calibrate logits on GPU, mask invalid/R18, save Top-K
                        raw_lg_cpu, used_bs = pred_fn(raw_list, io_pool, cur_bs)
                        bs_overrides[teacher] = used_bs
                        src_t = torch.from_numpy(tmap["src_idx"]).long()
                        sel_lg = raw_lg_cpu[:, src_t].to(dev)
                        probs = torch.sigmoid(sel_lg / t_scale_gpu) * valid_mask_gpu
                        k_d = min(top_k_danbooru, probs.shape[1])
                        top_v, top_pos = torch.topk(probs, k=k_d, dim=1)
                        top_dst = dst_idx_gpu[top_pos]
                        save_npz_kwargs = {
                            "pids": pids_arr,
                            "idx": top_dst.cpu().numpy().astype(np.uint16),
                            "prob": top_v.to(torch.float16).cpu().numpy(),
                        }

                    done_imgs_this_run += len(pids_arr)
                    tot_done = already_imgs + done_imgs_this_run
                    shard_cnt_approx = already_done_cnt + idx_s + 1

                    while len(pending_uploads) >= 3:
                        pending_uploads.pop(0).result()

                    def _save_and_hb(
                        _sname: str = sname,
                        _npz_kwargs: dict[str, Any] = save_npz_kwargs,
                        _phis_acc: Any = save_phis_acc,
                        _tot_done: int = tot_done,
                        _t_root: Path = t_root,
                        _phis_dir: Path = phis_dir,
                        _teacher: str = teacher,
                        _t_idx: int = t_idx,
                        _t_start: float = t_start,
                        _n_imgs: int = len(pids_arr),
                    ) -> None:
                        if _phis_acc is not None:
                            atomic_save_pt(_phis_dir / f"{_sname}.pt", tmp_dir, _phis_acc)
                        atomic_save_npz(_t_root / f"{_sname}.npz", tmp_dir, **_npz_kwargs)
                        atomic_write_bytes(_t_root / f"{_sname}.done", f"{_n_imgs}\n".encode("utf-8"))
                        done_on_disk = sum(
                            1
                            for s in target_shards
                            if ((_t_root / f"{s}.done").is_file() and (_t_root / f"{s}.npz").is_file()
                                and (not (_teacher in ("dinov2_large", "fg_clip2_base") and s.startswith("train_"))
                                     or (_phis_dir / f"{s}.pt").is_file()))
                        )
                        write_hb("running", _teacher, _t_idx, done_on_disk, _sname, _tot_done, _t_start)

                    pending_uploads.append(upload_pool.submit(_save_and_hb))
                    el = max(0.1, time.time() - t_start)
                    ips = done_imgs_this_run / el
                    print(
                        f"  [{teacher}] {shard_cnt_approx:02d}/{len(target_shards)} ({sname}) | "
                        f"imgs={tot_done:,}/{total_all_imgs:,} | {ips:.1f} img/s | bs={used_bs}",
                        flush=True,
                    )
                drain_uploads()
            except Exception as exc:
                for fut in pending_uploads:
                    try:
                        fut.result()
                    except Exception:
                        pass
                pending_uploads.clear()
                write_hb("error", teacher, t_idx, 0, "", 0, time.time(), err=f"{type(exc).__name__}: {exc}")
                raise
            finally:
                del model_obj, pred_fn
                shutil.rmtree("/tmp/cur_model", ignore_errors=True)
                cleanup_memory()

        drain_uploads()
        write_hb("infer_done", teachers[-1], len(teachers), len(target_shards), target_shards[-1], total_all_imgs, time.time())
        print("\nPHASE2_INFER_ALL_DONE", flush=True)
    finally:
        for fut in pending_uploads:
            try:
                fut.result()
            except Exception:
                pass
        pending_uploads.clear()
        upload_pool.shutdown(wait=True)
        prefetch_pool.shutdown(wait=True)
        io_pool.shutdown(wait=True)


def parse_args() -> argparse.Namespace:
    ap = argparse.ArgumentParser(description="PicTag v3.2.2 Phase 2 Multi-Teacher Inference Worker")
    ap.add_argument("--base-dir", type=Path, default=Path("/content/drive/MyDrive/PicTag_v3_2_2"))
    ap.add_argument("--local-tars", type=Path, default=Path("/tmp/data_tars"))
    ap.add_argument("--mode", required=True, choices=["stage_tars", "parity", "val_calib", "run_all"])
    ap.add_argument("--teachers", type=str, default=",".join(TEACHER_ORDER), help="Comma-separated teacher subset")
    ap.add_argument("--status-file", type=Path, default=None)
    ap.add_argument("--shard-mod", type=str, default="", help="Shard partition 'K:R' (e.g. '3:0')")
    ap.add_argument("--shards", type=str, default="", help="Comma-separated explicit shard names")
    ap.add_argument("--compile", action=argparse.BooleanOptionalAction, default=True, help="Enable torch.compile on supported ViT teachers")
    ap.add_argument("--prefetch-batches", type=int, default=2, help="Double-buffered CPU-to-GPU batch queue depth")
    ap.add_argument("--wait-calib-sec", type=int, default=0, help="Seconds to wait for phase2_calibration.json when starting Danbooru teachers")
    ap.add_argument("--phis-per-train-shard", type=int, default=228)
    ap.add_argument("--top-k-danbooru", type=int, default=384)
    ap.add_argument("--top-k-jtp", type=int, default=128)
    ap.add_argument("--decode-workers", type=int, default=12)
    return ap.parse_args()


def main() -> None:
    args = parse_args()
    status_file = args.status_file or (args.base_dir / "logs" / "phase2_status.json")
    teachers = [t.strip() for t in args.teachers.split(",") if t.strip()]
    for t in teachers:
        if t not in TEACHER_ORDER:
            raise ValueError(f"Unknown teacher '{t}', expected subset of {TEACHER_ORDER}")

    if args.mode == "stage_tars":
        _, expected_shards, _ = load_taxonomy_and_manifest(args.base_dir)
        target_shards = filter_shards(expected_shards, args.shards, args.shard_mod)
        stage_tars(args.base_dir, args.local_tars, target_shards)
    elif args.mode == "parity":
        run_parity_mode(
            args.base_dir,
            args.local_tars,
            args.decode_workers,
            enable_compile=args.compile,
            prefetch_batches=args.prefetch_batches,
        )
    elif args.mode == "val_calib":
        run_val_calib_mode(
            args.base_dir,
            args.local_tars,
            args.decode_workers,
            teachers,
            enable_compile=args.compile,
            prefetch_batches=args.prefetch_batches,
        )
    elif args.mode == "run_all":
        _, expected_shards, _ = load_taxonomy_and_manifest(args.base_dir)
        target_shards = filter_shards(expected_shards, args.shards, args.shard_mod)
        run_all_mode(
            args.base_dir,
            args.local_tars,
            args.decode_workers,
            teachers,
            status_file,
            args.phis_per_train_shard,
            args.top_k_danbooru,
            args.top_k_jtp,
            target_shards=target_shards,
            shard_mod=args.shard_mod,
            enable_compile=args.compile,
            prefetch_batches=args.prefetch_batches,
            wait_calib_sec=args.wait_calib_sec,
        )


if __name__ == "__main__":
    main()
