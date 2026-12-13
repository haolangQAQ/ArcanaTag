#!/usr/bin/env python3
"""PicTag 极轻下载器（仅标准库 + PIL + wget，常驻内存 < 300 MB）

只依赖标准库与 PIL —— 保持进程极轻，永不触发 exit=137。

输入（由 prep_lowmem_plan.py 生成）：
  data/lowmem_plan/order.txt
  data/lowmem_plan/bucket_{k:04d}.tsv   (pid \t bucket \t tag_string)
  data/lowmem_plan/base_count.txt
输出：
  data/images/train/{pid}.webp
  data/lowmem_added.jsonl
  data/done_buckets.txt
"""
from __future__ import annotations

import argparse
import gc
import io
import json
import os
import shutil
import subprocess
import sys
import tarfile
import threading
import time
from concurrent.futures import FIRST_COMPLETED, ThreadPoolExecutor, wait
from pathlib import Path

from PIL import Image

BASE = Path("/root/autodl-tmp")
DATA = BASE / "data"
IMGS = DATA / "images" / "train"
PLAN = DATA / "lowmem_plan"
JSONL = DATA / "lowmem_added.jsonl"
DONE = DATA / "done_buckets.txt"
LOGS = BASE / "logs"

EP = os.environ.get("HF_ENDPOINT", "https://huggingface.co").rstrip("/")
REPO = f"{EP}/datasets/deepghs/danbooru2024-sfw/resolve/main/images"

TARGET_SIDE = 512
WEBP_Q = 85
DISK_FLOOR = 25 * 1024**3

_lock = threading.Lock()


def vm_rss_mb() -> float:
    try:
        with open("/proc/self/status") as f:
            for line in f:
                if line.startswith("VmRSS:"):
                    return int(line.split()[1]) / 1024.0
    except Exception:
        pass
    return 0.0


def trim():
    try:
        import ctypes
        ctypes.CDLL("libc.so.6").malloc_trim(0)
    except Exception:
        pass
    gc.collect()


def load_want(k: int) -> dict[int, tuple[str, str]]:
    want = {}
    p = PLAN / f"bucket_{k:04d}.tsv"
    if not p.is_file():
        return want
    with open(p, encoding="utf-8") as f:
        for line in f:
            parts = line.rstrip("\n").split("\t", 2)
            if len(parts) < 3:
                continue
            try:
                want[int(parts[0])] = (parts[2], parts[1])
            except ValueError:
                continue
    return want


def stream_one(k: int, stop_flag: Path, stats: dict) -> int:
    want = load_want(k)
    if not want:
        return 0
    url = f"{REPO}/{k:04d}.tar"
    cmd = ["wget", "--retry-connrefused", "--tries=2", "--timeout=90",
           "--connect-timeout=20", "--read-timeout=45", "-q", "-O", "-", url]
    proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
    saved = 0
    try:
        with tarfile.open(fileobj=proc.stdout, mode="r|") as tf:
            for m in tf:
                if stop_flag.exists():
                    break
                if not m.isfile():
                    continue
                stem = os.path.splitext(os.path.basename(m.name))[0]
                try:
                    pid = int(stem)
                except ValueError:
                    continue
                info = want.pop(pid, None)   # 命中即释放
                if info is None:
                    continue
                dst = IMGS / f"{pid}.webp"
                if dst.exists():
                    continue
                f = tf.extractfile(m)
                if f is None:
                    continue
                data = f.read()
                try:
                    with Image.open(io.BytesIO(data)) as im:
                        try:
                            im.draft("RGB", (TARGET_SIDE, TARGET_SIDE))
                        except Exception:
                            pass
                        im = im.convert("RGB")
                        w, h = im.size
                        sc = TARGET_SIDE / float(max(w, h, 1))
                        if sc < 1.0:
                            im = im.resize((max(1, int(round(w * sc))),
                                            max(1, int(round(h * sc)))), Image.BILINEAR)
                        im.save(dst, "WEBP", quality=WEBP_Q, method=0)
                        with _lock:
                            with open(JSONL, "a", encoding="utf-8") as jf:
                                jf.write(json.dumps({"id": pid, "bucket": info[1],
                                                     "path": str(dst)}) + "\n")
                                jf.flush()
                except Exception:
                    with _lock:
                        stats["fail_decode"] += 1
                del data
                saved += 1
                if saved % 100 == 0:
                    trim()
                tf.members = []      # 清掉 tarfile 流式模式的隐藏成员列表
    except Exception as exc:
        print(f"  [WARN] bucket {k:04d} 中断（已得 {saved} 张）: "
              f"{type(exc).__name__}: {exc}", flush=True)
    finally:
        try:
            proc.stdout.close()
        except Exception:
            pass
        try:
            proc.terminate()
            proc.wait(timeout=15)
        except Exception:
            try:
                proc.kill()
            except Exception:
                pass

    with _lock:
        with open(DONE, "a") as f:
            f.write(f"{k}\n")
    trim()
    return saved


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--target-total", type=int, default=220000)
    ap.add_argument("--workers", type=int, default=6)
    ap.add_argument("--max-buckets", type=int, default=400)
    a = ap.parse_args()

    IMGS.mkdir(parents=True, exist_ok=True)
    LOGS.mkdir(parents=True, exist_ok=True)
    stop_flag = LOGS / ".lowmem_stop"
    if stop_flag.exists():
        stop_flag.unlink()

    base = int((PLAN / "base_count.txt").read_text().strip() or 0)
    have_new = 0
    if JSONL.is_file():
        with open(JSONL, encoding="utf-8") as f:
            have_new = sum(1 for _ in f)
    done = set()
    if DONE.is_file():
        with open(DONE) as f:
            for line in f:
                s = line.strip()
                if s.isdigit():
                    done.add(int(s))
    order = [int(x) for x in (PLAN / "order.txt").read_text().split() if x.strip().isdigit()]
    todo = [k for k in order if k not in done][: a.max_buckets]

    total = base + have_new
    print(f"[起始] base={base:,} 新增={have_new:,} 合计={total:,} "
          f"目标={a.target_total:,} 待跑桶={len(todo)}", flush=True)

    stats = {"fail_decode": 0}
    t0 = time.time()
    idx = 0
    last_report = 0.0

    def disk_low():
        return shutil.disk_usage(BASE).free < DISK_FLOOR

    # 滚动补位：池内始终维持 max_workers 个活跃任务，谁完成就立刻补下一个
    with ThreadPoolExecutor(max_workers=a.workers) as ex:
        running = set()
        while idx < len(todo) and len(running) < a.workers:
            running.add(ex.submit(stream_one, todo[idx], stop_flag, stats))
            idx += 1
        print(f"[启动] 已提交 {len(running)} 个桶，滚动补位模式", flush=True)

        while running:
            done, running = wait(running, return_when=FIRST_COMPLETED)
            for fu in done:
                try:
                    total += fu.result()
                except Exception as e:
                    print(f"  [WARN] 桶异常: {type(e).__name__}: {e}", flush=True)

            stop_now = (total >= a.target_total) or disk_low() or stop_flag.exists()
            while (not stop_now) and idx < len(todo) and len(running) < a.workers:
                running.add(ex.submit(stream_one, todo[idx], stop_flag, stats))
                idx += 1

            if time.time() - last_report >= 120 or not running:
                last_report = time.time()
                rss = vm_rss_mb()
                el = time.time() - t0
                rate = (total - base - have_new) / el if el > 0 else 0
                print(f"[进度] 总计 {total:,} / {a.target_total:,}  "
                      f"{rate:.2f} 张/秒  剩余约 "
                      f"{(a.target_total - total) / max(rate, 1e-6) / 3600:.1f} 小时  "
                      f"活跃 {len(running)}  磁盘 {shutil.disk_usage(BASE).free / 1024**3:.0f}G  "
                      f"解码失败 {stats['fail_decode']}  RSS {rss:.0f}MB", flush=True)
                if rss > 1100:
                    print(f"[退出] VmRSS={rss:.0f} MB > 1100 MB，主动退出交给 supervisor", flush=True)
                    sys.exit(42)

            if stop_now:
                break

    print(f"[结束] 总计 {total:,}  耗时 {(time.time() - t0) / 3600:.2f} 小时", flush=True)
    print("LOWMEM_DL_DONE")
    return 0


if __name__ == "__main__":
    sys.exit(main())
