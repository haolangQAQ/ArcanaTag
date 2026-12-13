#!/usr/bin/env python3
"""PicTag v3.2.2 Phase 2 (Stage 4): Calibration, Mask-Aware Sparse Fusion, PHI-S & Verification.

Runs strictly on val_calib (1,877 images) for temperature/weight calibration,
never touches val_test during calibration or PHI-S statistics, fuses all 8 teachers
over 46 shards into compact caches, and verifies all deliverables before cleanup.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import shutil
import time
from pathlib import Path
from typing import Any


DANBOORU_TEACHERS = ("wd_eva02_2026", "kagami_24k", "haruka_tagger", "pixai_v1")
ALL_TEACHERS = (
    "waifu_scorer_v4",
    "dinov2_large",
    "fg_clip2_base",
    "wd_eva02_2026",
    "kagami_24k",
    "haruka_tagger",
    "jtp3_hydra",
    "pixai_v1",
)
SPLIT_TO_CODE = {"train": 0, "val_calib": 1, "val_test": 2}
CAT_TO_ID = {"general": 0, "character": 1, "rating": 2}


def norm_tag(name: str) -> str:
    return name.strip().lower().replace(" ", "_")


def atomic_write_bytes(path: Path, data: bytes) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(f".{path.name}.tmp.{os.getpid()}")
    tmp.write_bytes(data)
    os.replace(tmp, path)


def atomic_write_json(path: Path, payload: Any, indent: int = 2) -> None:
    atomic_write_bytes(path, json.dumps(payload, ensure_ascii=False, indent=indent).encode("utf-8"))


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


def load_taxonomy_and_manifest(base_dir: Path) -> tuple[dict[str, Any], list[dict[str, Any]], list[str], dict[str, list[dict[str, Any]]]]:
    tax = json.loads((base_dir / "config" / "taxonomy.json").read_text(encoding="utf-8"))
    rows: list[dict[str, Any]] = []
    by_shard: dict[str, list[dict[str, Any]]] = {}
    with (base_dir / "config" / "split_manifest.jsonl").open("r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            rec = json.loads(line)
            rows.append(rec)
            by_shard.setdefault(rec["shard"], []).append(rec)

    expected_shards = ["val_calib", "val_test"] + [
        f"train_{i:02d}" for i in range(44) if f"train_{i:02d}" in by_shard
    ]
    if "train_overflow" in by_shard:
        expected_shards.append("train_overflow")
    for s in by_shard:
        if s not in expected_shards:
            expected_shards.append(s)

    # Canonical manifest order follows expected_shards concatenation
    ordered_rows: list[dict[str, Any]] = []
    for s in expected_shards:
        ordered_rows.extend(by_shard[s])
    return tax, ordered_rows, expected_shards, by_shard


def build_vocab_arrays(tax: dict[str, Any]):
    import numpy as np

    v_d = int(tax["v_d"])
    mask_d = np.asarray(tax["mask_d"], dtype=np.uint8)
    r18_idx = np.asarray(tax.get("r18_blacklist_indices", []), dtype=np.int64)
    cat_ids = np.zeros(v_d, dtype=np.int64)
    name_to_idx: dict[str, int] = {}
    cov = np.zeros((4, v_d), dtype=np.bool_)
    t_keys = ("eva02_idx", "kagami_idx", "haruka_idx", "pixai_idx")

    for t in tax["tags"]:
        idx = int(t["idx"])
        name_to_idx[t["name"]] = idx
        cat_ids[idx] = CAT_TO_ID.get(t.get("category", "general"), 0)
        for k_i, key in enumerate(t_keys):
            if t.get(key) is not None:
                cov[k_i, idx] = True

    active_mask = (mask_d == 1).copy()
    if len(r18_idx) > 0:
        active_mask[r18_idx] = False

    return {
        "v_d": v_d,
        "mask_d": mask_d,
        "r18_idx": r18_idx,
        "cat_ids": cat_ids,
        "name_to_idx": name_to_idx,
        "cov": cov,
        "active_mask": active_mask,
    }


def eval_calib_metrics(
    probs: Any,
    gt_y: Any,
    calib_recs: list[dict[str, Any]],
    vocab: dict[str, Any],
    thr: float = 0.35,
) -> dict[str, Any]:
    import numpy as np

    eval_cols = np.where(vocab["active_mask"] & (vocab["cat_ids"] != 2))[0]
    p_sub = probs[:, eval_cols] >= thr
    y_sub = gt_y[:, eval_cols] > 0.5
    tp = int(np.logical_and(p_sub, y_sub).sum())
    fp = int(np.logical_and(p_sub, ~y_sub).sum())
    fn = int(np.logical_and(~p_sub, y_sub).sum())
    prec = tp / max(1, tp + fp)
    rec = tp / max(1, tp + fn)
    f1 = (2 * prec * rec) / max(1e-12, prec + rec)
    avg_n = float((probs[:, eval_cols] > thr).sum(axis=1).mean())

    # Check best global threshold on grid
    best_f1 = f1
    best_thr = thr
    for g_thr in np.linspace(0.25, 0.55, 13):
        ps = probs[:, eval_cols] >= g_thr
        tp_g = int(np.logical_and(ps, y_sub).sum())
        fp_g = int(np.logical_and(ps, ~y_sub).sum())
        fn_g = int(np.logical_and(~ps, y_sub).sum())
        pr_g = tp_g / max(1, tp_g + fp_g)
        rc_g = tp_g / max(1, tp_g + fn_g)
        f1_g = (2 * pr_g * rc_g) / max(1e-12, pr_g + rc_g)
        if f1_g > best_f1:
            best_f1 = f1_g
            best_thr = float(g_thr)

    idx_1girl = vocab["name_to_idx"].get("1girl")
    idx_poke = vocab["name_to_idx"].get("pokemon_(creature)")
    male_den = male_fp = poke_den = poke_fp = 0
    for i, r in enumerate(calib_recs):
        tags = {norm_tag(x) for x in r.get("tag_string", "").split()}
        bkt = r.get("bucket")
        if bkt == "male_confusion" and ("1boy" in tags or "male_focus" in tags) and ("1girl" not in tags):
            male_den += 1
            if idx_1girl is not None and probs[i, idx_1girl] > thr:
                male_fp += 1
        if bkt == "pokemon_mix" and ("pokemon_(creature)" not in tags):
            poke_den += 1
            if idx_poke is not None and probs[i, idx_poke] > thr:
                poke_fp += 1

    return {
        "micro_f1_035": round(float(f1), 5),
        "best_micro_f1": round(float(best_f1), 5),
        "best_thr": round(float(best_thr), 3),
        "avg_n_gt_035": round(avg_n, 2),
        "male_to_female_pct": round(100.0 * male_fp / max(1, male_den), 2) if male_den else None,
        "male_den": male_den,
        "non_pokemon_fp_pct": round(100.0 * poke_fp / max(1, poke_den), 2) if poke_den else None,
        "poke_den": poke_den,
    }


def _logit_bce(logits_mat: Any, y_mat: Any, temp: float) -> float:
    import numpy as np

    x = logits_mat / float(temp)
    # Numerically stable BCE with logits: max(x, 0) - x * y + log1p(exp(-abs(x)))
    loss = np.maximum(x, 0.0) - x * y_mat + np.log1p(np.exp(-np.abs(x)))
    return float(loss.mean())


def run_calibrate_mode(base_dir: Path, top_k_danbooru: int) -> None:
    import numpy as np
    from scipy.optimize import minimize_scalar

    tax, _, _, by_shard = load_taxonomy_and_manifest(base_dir)
    calib_recs = by_shard["val_calib"]
    n_calib = len(calib_recs)
    calib_pids = np.asarray([int(r["id"]) for r in calib_recs], dtype=np.int64)
    vocab = build_vocab_arrays(tax)
    v_d = vocab["v_d"]

    # Build val_calib ground-truth matrix Y (never touches val_test)
    gt_y = np.zeros((n_calib, v_d), dtype=np.float32)
    for i, r in enumerate(calib_recs):
        for raw_t in r.get("tag_string", "").split():
            idx = vocab["name_to_idx"].get(norm_tag(raw_t))
            if idx is not None:
                gt_y[i, idx] = 1.0
    if len(vocab["r18_idx"]) > 0:
        gt_y[:, vocab["r18_idx"]] = 0.0

    logits_dir = base_dir / "cache" / "val_calib_logits"
    calibrated_probs = np.zeros((4, n_calib, v_d), dtype=np.float32)
    teacher_cal: dict[str, Any] = {}

    for k_i, teacher in enumerate(DANBOORU_TEACHERS):
        npz_path = logits_dir / f"{teacher}.npz"
        if not npz_path.is_file():
            raise FileNotFoundError(f"Missing {npz_path}. Run phase2_infer.py --mode val_calib first.")
        with np.load(npz_path) as data:
            pids = data["pids"].astype(np.int64)
            if not np.array_equal(pids, calib_pids):
                raise RuntimeError(f"val_calib pid mismatch in {npz_path}")
            dst_idx = data["dst_idx"].astype(np.int64)
            lg_f16 = data["logits"]

        dense_lg = np.full((n_calib, v_d), -100.0, dtype=np.float32)
        dense_lg[:, dst_idx] = lg_f16.astype(np.float32)

        temps = {"general": 1.0, "character": 1.0, "rating": 1.0}
        bces = {}
        for cat_name, cid in (("general", 0), ("character", 1)):
            cols = np.where(vocab["cov"][k_i] & vocab["active_mask"] & (vocab["cat_ids"] == cid))[0]
            if len(cols) == 0:
                continue
            lg_sub = np.ascontiguousarray(dense_lg[:, cols])
            y_sub = np.ascontiguousarray(gt_y[:, cols])
            bce_raw = _logit_bce(lg_sub, y_sub, 1.0)
            res = minimize_scalar(
                lambda t: _logit_bce(lg_sub, y_sub, t),
                bounds=(0.5, 2.5),
                method="bounded",
                options={"xatol": 1e-3, "maxiter": 25},
            )
            best_t = float(np.clip(res.x, 0.5, 2.5))
            temps[cat_name] = round(best_t, 5)
            bces[cat_name] = {"raw_bce": round(bce_raw, 6), "cal_bce": round(float(res.fun), 6)}

        # Compute calibrated probabilities for teacher k_i
        t_vec = np.ones(v_d, dtype=np.float32)
        t_vec[vocab["cat_ids"] == 0] = temps["general"]
        t_vec[vocab["cat_ids"] == 1] = temps["character"]
        t_vec[vocab["cat_ids"] == 2] = temps["rating"]
        scaled = np.clip(dense_lg[:, dst_idx] / t_vec[dst_idx], -40.0, 40.0)
        p_cols = 1.0 / (1.0 + np.exp(-scaled))
        calibrated_probs[k_i][:, dst_idx] = p_cols.astype(np.float32)
        # Mask invalid/R18
        calibrated_probs[k_i][:, ~vocab["active_mask"]] = 0.0

        metrics = eval_calib_metrics(calibrated_probs[k_i], gt_y, calib_recs, vocab, thr=0.35)
        teacher_cal[teacher] = {
            "temperatures": temps,
            "bce": bces,
            "val_calib_metrics": metrics,
        }
        print(
            f"[TEMP {teacher:14s}] T_gen={temps['general']:.4f} T_char={temps['character']:.4f} | "
            f"F1@0.35={metrics['micro_f1_035']:.5f} (best={metrics['best_micro_f1']:.5f}@{metrics['best_thr']}) | "
            f"n>0.35={metrics['avg_n_gt_035']:.1f} | m2f={metrics['male_to_female_pct']}% | poke_fp={metrics['non_pokemon_fp_pct']}%"
        )

    # Fit per-category constrained simplex fusion weights (w_k >= 0.10, sum == 1.0)
    fusion_weights: dict[str, list[float]] = {
        "general": [0.25, 0.25, 0.25, 0.25],
        "character": [0.25, 0.25, 0.25, 0.25],
        "rating": [0.25, 0.25, 0.25, 0.25],
    }

    def fused_bce_for_cols(cols: Any, cov_sub: Any, p_sub: Any, y_sub: Any, w: Any) -> float:
        w_arr = np.asarray(w, dtype=np.float32)
        # w_cov: (4, C)
        w_cov = cov_sub.astype(np.float32) * w_arr[:, None]
        denom = np.maximum(w_cov.sum(axis=0), 1e-6)
        p_mix = np.tensordot(w_arr, p_sub, axes=(0, 0)) / denom[None, :]
        p_mix = np.clip(p_mix, 1e-6, 1.0 - 1e-6)
        bce = -(y_sub * np.log(p_mix) + (1.0 - y_sub) * np.log(1.0 - p_mix))
        return float(bce.mean())

    for cat_name, cid in (("general", 0), ("character", 1)):
        cols = np.where(vocab["active_mask"] & (vocab["cat_ids"] == cid))[0]
        cov_sub = vocab["cov"][:, cols]
        p_sub = np.ascontiguousarray(calibrated_probs[:, :, cols])
        y_sub = np.ascontiguousarray(gt_y[:, cols])

        eq_w = [0.25, 0.25, 0.25, 0.25]
        eq_bce = fused_bce_for_cols(cols, cov_sub, p_sub, y_sub, eq_w)

        # Coarse step 0.10 grid: each w_i = 0.10 + 0.10 * a_i with sum(a_i) = 6 (84 points)
        candidates = []
        for a0 in range(7):
            for a1 in range(7 - a0):
                for a2 in range(7 - a0 - a1):
                    a3 = 6 - a0 - a1 - a2
                    w = [0.10 + 0.10 * a0, 0.10 + 0.10 * a1, 0.10 + 0.10 * a2, 0.10 + 0.10 * a3]
                    candidates.append((fused_bce_for_cols(cols, cov_sub, p_sub, y_sub, w), w))
        candidates.sort(key=lambda x: x[0])

        # Local refinement step 0.025 around top-3 coarse candidates
        best_bce, best_w = candidates[0]
        seen_w = set()
        for _, base_w in candidates[:3]:
            for d0 in (-0.05, -0.025, 0.0, 0.025, 0.05):
                for d1 in (-0.05, -0.025, 0.0, 0.025, 0.05):
                    for d2 in (-0.05, -0.025, 0.0, 0.025, 0.05):
                        d3 = -(d0 + d1 + d2)
                        w = [round(base_w[0] + d0, 4), round(base_w[1] + d1, 4), round(base_w[2] + d2, 4), round(base_w[3] + d3, 4)]
                        if min(w) < 0.0999:
                            continue
                        key = tuple(w)
                        if key in seen_w:
                            continue
                        seen_w.add(key)
                        b = fused_bce_for_cols(cols, cov_sub, p_sub, y_sub, w)
                        if b < best_bce:
                            best_bce, best_w = b, w

        if (eq_bce - best_bce) < 1e-5:
            fusion_weights[cat_name] = eq_w
            print(f"[WEIGHTS {cat_name:9s}] Fallback equal [0.25, 0.25, 0.25, 0.25] (gain={eq_bce - best_bce:.2e} < 1e-5)")
        else:
            s = sum(best_w)
            fusion_weights[cat_name] = [round(x / s, 5) for x in best_w]
            print(f"[WEIGHTS {cat_name:9s}] Fitted={fusion_weights[cat_name]} | eq_bce={eq_bce:.6f} -> best_bce={best_bce:.6f}")

    # Dense Mask-Aware Fusion vs Sparse Top-K Simulated Fusion Parity Check
    w_mat = np.zeros((4, v_d), dtype=np.float32)
    for cid, cname in ((0, "general"), (1, "character"), (2, "rating")):
        mask_c = (vocab["cat_ids"] == cid)
        for k_i in range(4):
            w_mat[k_i, mask_c] = float(fusion_weights[cname][k_i])
    w_cov = w_mat * vocab["cov"].astype(np.float32)
    denom_w = np.maximum(w_cov.sum(axis=0), 1e-6)

    num_dense = np.zeros((n_calib, v_d), dtype=np.float32)
    num_sparse = np.zeros((n_calib, v_d), dtype=np.float32)
    cons_dense = np.zeros((n_calib, v_d), dtype=np.uint8)
    cons_sparse = np.zeros((n_calib, v_d), dtype=np.uint8)

    rows_ar = np.arange(n_calib)[:, None]
    for k_i in range(4):
        pk = calibrated_probs[k_i]
        num_dense += pk * w_cov[k_i][None, :]
        cons_dense += (pk > 0.85).astype(np.uint8)

        # Simulate Top-K sparse save (FP16 quantized as in run_all)
        top_pos = np.argpartition(-pk, top_k_danbooru, axis=1)[:, :top_k_danbooru]
        top_vals = pk[rows_ar, top_pos].astype(np.float16).astype(np.float32)
        pk_sp = np.zeros((n_calib, v_d), dtype=np.float32)
        pk_sp[rows_ar, top_pos] = top_vals
        num_sparse += pk_sp * w_cov[k_i][None, :]
        cons_sparse += (pk_sp > 0.85).astype(np.uint8)

    p_dense = (num_dense / denom_w[None, :]) * vocab["active_mask"][None, :]
    p_sparse = (num_sparse / denom_w[None, :]) * vocab["active_mask"][None, :]

    # Extract Top-256 reconstructions for exact comparison
    top256_d = np.argpartition(-p_dense, 256, axis=1)[:, :256]
    rec_dense = np.zeros((n_calib, v_d), dtype=np.float32)
    rec_dense[rows_ar, top256_d] = p_dense[rows_ar, top256_d].astype(np.float16).astype(np.float32)

    top256_s = np.argpartition(-p_sparse, 256, axis=1)[:, :256]
    rec_sparse = np.zeros((n_calib, v_d), dtype=np.float32)
    rec_sparse[rows_ar, top256_s] = p_sparse[rows_ar, top256_s].astype(np.float16).astype(np.float32)

    abs_diff = np.abs(rec_dense - rec_sparse)
    max_abs_diff = float(abs_diff.max())
    mean_abs_diff = float(abs_diff.mean())
    cd_256 = cons_dense[rows_ar, top256_d] >= 3
    cs_256 = cons_sparse[rows_ar, top256_d] >= 3
    cons_match_rate = float((cd_256 == cs_256).mean())

    m_dense = eval_calib_metrics(rec_dense, gt_y, calib_recs, vocab, thr=0.35)
    m_sparse = eval_calib_metrics(rec_sparse, gt_y, calib_recs, vocab, thr=0.35)
    f1_diff = abs(m_dense["micro_f1_035"] - m_sparse["micro_f1_035"])
    print(f"[FUSED VAL_CALIB] {m_dense}")
    print(
        f"[SPARSE_TOP{top_k_danbooru} vs DENSE] max_abs_diff={max_abs_diff:.5f} | "
        f"mean_abs_diff={mean_abs_diff:.6e} | cons_match={cons_match_rate:.6f} | f1_diff={f1_diff:.6f}"
    )

    assert cons_match_rate == 1.0, f"Consensus mismatch between sparse Top-{top_k_danbooru} and dense: {cons_match_rate}"
    assert f1_diff < 0.0005, f"F1 diff too large: {f1_diff}"
    assert mean_abs_diff < 2e-4, f"Mean abs diff too large: {mean_abs_diff}"
    assert max_abs_diff < 2e-3, f"Max abs diff {max_abs_diff:.5f} >= 2e-3; increase --top-k-danbooru beyond {top_k_danbooru}"

    payload = {
        "version": "v3.2.2",
        "calib_split": "val_calib",
        "num_calib_images": n_calib,
        "top_k_danbooru": top_k_danbooru,
        "teachers": teacher_cal,
        "fusion_weights": fusion_weights,
        "fused_val_calib_metrics": m_dense,
        "sparse_vs_dense": {
            "max_abs_diff": max_abs_diff,
            "mean_abs_diff": mean_abs_diff,
            "consensus_match_rate": cons_match_rate,
            "f1_diff": f1_diff,
        },
    }
    atomic_write_json(base_dir / "config" / "phase2_calibration.json", payload)
    print("PHASE2_CALIBRATE_OK")


def _finalize_phis_entry(partials_dir: Path, train_shards: list[str], dim: int) -> dict[str, Any]:
    import numpy as np
    import torch

    total_imgs = 0
    total_toks = 0
    sum_c = np.zeros(dim, dtype=np.float64)
    sum_sq_c = np.zeros(dim, dtype=np.float64)
    xtx = np.zeros((dim, dim), dtype=np.float64)

    for sname in train_shards:
        p = partials_dir / f"{sname}.pt"
        if not p.is_file():
            raise FileNotFoundError(f"Missing PHI-S partial: {p}")
        d = torch.load(p, map_location="cpu", weights_only=False)
        total_imgs += int(d["n_images"])
        total_toks += int(d["n_tokens"])
        sum_c += np.asarray(d["sum_c"], dtype=np.float64)
        sum_sq_c += np.asarray(d["sum_sq_c"], dtype=np.float64)
        xtx += np.asarray(d["xtx"], dtype=np.float64)

    if total_imgs < 10000:
        raise RuntimeError(f"Expected >= 10000 PHI-S train images in {partials_dir}, got {total_imgs}")

    mean = sum_c / float(total_toks)
    var = np.maximum((sum_sq_c / float(total_toks)) - np.square(mean), 1e-10)
    std = np.sqrt(var)
    rms = np.sqrt(np.maximum(sum_sq_c / float(total_toks), 1e-10))
    cov = (xtx / float(total_toks)) - np.outer(mean, mean)
    cov = 0.5 * (cov + cov.T)
    eigvals, eigvecs = np.linalg.eigh(cov)
    # Sort descending
    order = np.argsort(-eigvals)
    eigvals = np.maximum(eigvals[order], 0.0)
    eigvecs = eigvecs[:, order]

    return {
        "dim": dim,
        "n_images": total_imgs,
        "n_tokens": total_toks,
        "mean": torch.from_numpy(mean.astype(np.float32)),
        "std": torch.from_numpy(std.astype(np.float32)),
        "rms": torch.from_numpy(rms.astype(np.float32)),
        "eigvals": torch.from_numpy(eigvals.astype(np.float32)),
        "eigvecs": torch.from_numpy(eigvecs.astype(np.float32)),
    }


def run_fuse_mode(base_dir: Path) -> None:
    import numpy as np

    cal = json.loads((base_dir / "config" / "phase2_calibration.json").read_text(encoding="utf-8"))
    tax, ordered_rows, expected_shards, by_shard = load_taxonomy_and_manifest(base_dir)
    vocab = build_vocab_arrays(tax)
    v_d = vocab["v_d"]
    n_total = len(ordered_rows)
    raw_root = base_dir / "cache" / "raw_teachers"
    tmp_dir = Path("/tmp/phase2_tmp")

    # Verify completeness of all 8 teachers x 46 shards before allocating
    missing = []
    for t in ALL_TEACHERS:
        for s in expected_shards:
            if not ((raw_root / t / f"{s}.done").is_file() and (raw_root / t / f"{s}.npz").is_file()):
                missing.append(f"{t}/{s}")
    train_shards = [s for s in expected_shards if s.startswith("train_")]
    for pd, s in (("phis_dinov2", s) for s in train_shards):
        if not (raw_root / pd / f"{s}.pt").is_file():
            missing.append(f"{pd}/{s}")
    for pd, s in (("phis_fgclip2", s) for s in train_shards):
        if not (raw_root / pd / f"{s}.pt").is_file():
            missing.append(f"{pd}/{s}")
    if missing:
        raise RuntimeError(f"Cannot fuse; {len(missing)} missing items (first 10): {missing[:10]}")

    pids_all = np.asarray([int(r["id"]) for r in ordered_rows], dtype=np.int64)
    splits_all = np.asarray([SPLIT_TO_CODE[r["split"]] for r in ordered_rows], dtype=np.uint8)
    d_idx = np.zeros((n_total, 256), dtype=np.uint16)
    d_prob = np.zeros((n_total, 256), dtype=np.float16)
    d_cons_mask = np.zeros((n_total, 32), dtype=np.uint8)
    j_idx = np.zeros((n_total, 128), dtype=np.uint16)
    j_prob = np.zeros((n_total, 128), dtype=np.float16)
    fgclip2_global = np.zeros((n_total, 768), dtype=np.float16)
    dinov2_global = np.zeros((n_total, 1024), dtype=np.float16)
    aesthetic_scores = np.zeros((n_total,), dtype=np.float32)

    # Static fusion weights & denominator
    fw = cal["fusion_weights"]
    w_mat = np.zeros((4, v_d), dtype=np.float32)
    for cid, cname in ((0, "general"), (1, "character"), (2, "rating")):
        mask_c = (vocab["cat_ids"] == cid)
        for k_i in range(4):
            w_mat[k_i, mask_c] = float(fw[cname][k_i])
    w_cov = w_mat * vocab["cov"].astype(np.float32)
    denom_w = np.maximum(w_cov.sum(axis=0), 1e-6)

    t0 = time.time()
    offset = 0
    total_cons_hits = 0

    for s_i, sname in enumerate(expected_shards, 1):
        recs = by_shard[sname]
        m = len(recs)
        exp_pids = np.asarray([int(r["id"]) for r in recs], dtype=np.int64)
        sl = slice(offset, offset + m)
        assert np.array_equal(pids_all[sl], exp_pids)

        # 1. Fuse 4 Danbooru tag teachers for shard
        num_sh = np.zeros((m, v_d), dtype=np.float32)
        cons_cnt = np.zeros((m, v_d), dtype=np.uint8)
        rows_ar = np.arange(m)[:, None]

        for k_i, tname in enumerate(DANBOORU_TEACHERS):
            with np.load(raw_root / tname / f"{sname}.npz") as z:
                if not np.array_equal(z["pids"].astype(np.int64), exp_pids):
                    raise RuntimeError(f"pid mismatch in {tname}/{sname}")
                idx_sp = z["idx"].astype(np.int64)
                prob_sp = z["prob"].astype(np.float32)
            # Note: idx_sp is within covered cols; duplicate cols within same row would overwrite identically, but topk never duplicates
            num_sh[rows_ar, idx_sp] += prob_sp * w_cov[k_i][idx_sp]
            cons_cnt[rows_ar, idx_sp] += (prob_sp > 0.85).astype(np.uint8)

        p_fused = (num_sh / denom_w[None, :]) * vocab["active_mask"][None, :]
        # Deterministic Top-256 selection (sorted descending by prob, break ties by smaller tag idx)
        top_part = np.argpartition(-p_fused, 256, axis=1)[:, :256]
        top_p_unsorted = p_fused[rows_ar, top_part]
        order = np.argsort(-top_p_unsorted, axis=1, kind="stable")
        top256_i = np.take_along_axis(top_part, order, axis=1)
        top256_p = np.take_along_axis(top_p_unsorted, order, axis=1)
        cons_flags = cons_cnt[rows_ar, top256_i] >= 3
        total_cons_hits += int(cons_flags.sum())

        d_idx[sl] = top256_i.astype(np.uint16)
        d_prob[sl] = top256_p.astype(np.float16)
        d_cons_mask[sl] = np.packbits(cons_flags, axis=1, bitorder="little")

        # 2. JTP-3
        with np.load(raw_root / "jtp3_hydra" / f"{sname}.npz") as z:
            if not np.array_equal(z["pids"].astype(np.int64), exp_pids):
                raise RuntimeError(f"pid mismatch in jtp3_hydra/{sname}")
            j_idx[sl] = z["idx"].astype(np.uint16)
            j_prob[sl] = z["prob"].astype(np.float16)

        # 3. FG-CLIP2 global
        with np.load(raw_root / "fg_clip2_base" / f"{sname}.npz") as z:
            if not np.array_equal(z["pids"].astype(np.int64), exp_pids):
                raise RuntimeError(f"pid mismatch in fg_clip2_base/{sname}")
            fgclip2_global[sl] = z["embs"].astype(np.float16)

        # 4. DINOv2-Large global
        with np.load(raw_root / "dinov2_large" / f"{sname}.npz") as z:
            if not np.array_equal(z["pids"].astype(np.int64), exp_pids):
                raise RuntimeError(f"pid mismatch in dinov2_large/{sname}")
            dinov2_global[sl] = z["embs"].astype(np.float16)

        # 5. Waifu Scorer v4 aesthetic score
        with np.load(raw_root / "waifu_scorer_v4" / f"{sname}.npz") as z:
            if not np.array_equal(z["pids"].astype(np.int64), exp_pids):
                raise RuntimeError(f"pid mismatch in waifu_scorer_v4/{sname}")
            aesthetic_scores[sl] = z["scores"].astype(np.float32)

        offset += m
        if s_i % 10 == 0 or s_i == len(expected_shards):
            print(f"[FUSE] {s_i:02d}/{len(expected_shards)} shards | rows={offset:,}/{n_total:,} | elapsed={time.time() - t0:.1f}s", flush=True)

    assert offset == n_total

    # Save final caches atomically
    cache_dir = base_dir / "cache"
    mask_d_arr = vocab["mask_d"].astype(np.uint8)
    print("[SAVE] Writing fused_top256.npz, jtp_top128.npz, global_embs.npz, phis_stats.pt ...", flush=True)
    atomic_save_npz(
        cache_dir / "fused_top256.npz",
        tmp_dir,
        pids=pids_all,
        splits=splits_all,
        d_idx=d_idx,
        d_prob=d_prob,
        d_cons_mask=d_cons_mask,
        mask_d=mask_d_arr,
    )
    atomic_save_npz(
        cache_dir / "jtp_top128.npz",
        tmp_dir,
        pids=pids_all,
        splits=splits_all,
        j_idx=j_idx,
        j_prob=j_prob,
    )
    atomic_save_npz(
        cache_dir / "global_embs.npz",
        tmp_dir,
        pids=pids_all,
        splits=splits_all,
        fgclip2_global=fgclip2_global,
        dinov2_global=dinov2_global,
        aesthetic_scores=aesthetic_scores,
    )

    phis_payload = {
        "version": "v3.2.2",
        "split": "train_only",
        "dinov2": _finalize_phis_entry(raw_root / "phis_dinov2", train_shards, 1024),
        "fgclip2": _finalize_phis_entry(raw_root / "phis_fgclip2", train_shards, 768),
    }
    atomic_save_pt(cache_dir / "phis_stats.pt", tmp_dir, phis_payload)

    summary = {
        "version": "v3.2.2",
        "total_images": n_total,
        "train_images": int((splits_all == 0).sum()),
        "val_calib_images": int((splits_all == 1).sum()),
        "val_test_images": int((splits_all == 2).sum()),
        "avg_consensus_tags_per_img": round(total_cons_hits / max(1, n_total), 2),
        "phis_dinov2_images": int(phis_payload["dinov2"]["n_images"]),
        "phis_fgclip2_images": int(phis_payload["fgclip2"]["n_images"]),
        "file_sizes_mb": {
            fn: round((cache_dir / fn).stat().st_size / 1024**2, 2)
            for fn in ("fused_top256.npz", "jtp_top128.npz", "global_embs.npz", "phis_stats.pt")
        },
        "fused_val_calib_metrics": cal["fused_val_calib_metrics"],
    }
    atomic_write_json(cache_dir / "phase2_summary.json", summary)
    print(json.dumps(summary, ensure_ascii=False, indent=2))
    print("PHASE2_FUSE_OK")


def run_verify_mode(base_dir: Path, cleanup_raw: bool) -> None:
    import numpy as np
    import torch

    cache_dir = base_dir / "cache"
    tax, ordered_rows, _, by_shard = load_taxonomy_and_manifest(base_dir)
    vocab = build_vocab_arrays(tax)
    cal = json.loads((base_dir / "config" / "phase2_calibration.json").read_text(encoding="utf-8"))
    summary = json.loads((cache_dir / "phase2_summary.json").read_text(encoding="utf-8"))

    exp_pids = np.asarray([int(r["id"]) for r in ordered_rows], dtype=np.int64)
    exp_splits = np.asarray([SPLIT_TO_CODE[r["split"]] for r in ordered_rows], dtype=np.uint8)
    n_total = len(exp_pids)
    r18_set = set(int(x) for x in vocab["r18_idx"])
    jtp_r18_set = set(int(t["idx"]) for t in tax["jtp_tags"] if t.get("is_r18_blacklist"))

    # 1. Verify fused_top256.npz
    with np.load(cache_dir / "fused_top256.npz") as z:
        assert np.array_equal(z["pids"], exp_pids), "fused_top256 pids mismatch"
        assert np.array_equal(z["splits"], exp_splits), "fused_top256 splits mismatch"
        d_idx = z["d_idx"]
        d_prob = z["d_prob"]
        d_cons = z["d_cons_mask"]
        mask_d = z["mask_d"]
        assert d_idx.shape == (n_total, 256) and d_prob.shape == (n_total, 256) and d_cons.shape == (n_total, 32)
        assert np.isfinite(d_prob).all() and (d_prob >= 0).all() and (d_prob <= 1).all()
        assert int(mask_d.sum()) == int(vocab["mask_d"].sum())
        if r18_set:
            is_r18 = np.isin(d_idx, list(r18_set))
            nonzero_r18 = int(np.logical_and(is_r18, d_prob > 0).sum())
            assert nonzero_r18 == 0, f"Found {nonzero_r18} nonzero R18 Danbooru tags in fused_top256.npz!"

        # Verify val_calib metrics directly from fused_top256.npz
        calib_mask = (exp_splits == 1)
        calib_recs = by_shard["val_calib"]
        c_idx = d_idx[calib_mask].astype(np.int64)
        c_prb = d_prob[calib_mask].astype(np.float32)
        c_dense = np.zeros((len(calib_recs), vocab["v_d"]), dtype=np.float32)
        rows_ar = np.arange(len(calib_recs))[:, None]
        c_dense[rows_ar, c_idx] = c_prb
        gt_y = np.zeros((len(calib_recs), vocab["v_d"]), dtype=np.float32)
        for i, r in enumerate(calib_recs):
            for raw_t in r.get("tag_string", "").split():
                idx = vocab["name_to_idx"].get(norm_tag(raw_t))
                if idx is not None:
                    gt_y[i, idx] = 1.0
        if len(vocab["r18_idx"]) > 0:
            gt_y[:, vocab["r18_idx"]] = 0.0
        re_metrics = eval_calib_metrics(c_dense, gt_y, calib_recs, vocab, thr=0.35)
        f1_gap = abs(re_metrics["micro_f1_035"] - cal["fused_val_calib_metrics"]["micro_f1_035"])
        assert f1_gap < 5e-4, f"Recomputed val_calib F1 gap {f1_gap} >= 5e-4"
        cons_bits = np.unpackbits(d_cons, axis=1, bitorder="little")
        avg_cons = float(cons_bits.sum(axis=1).mean())
        print(f"[VERIFY fused_top256] rows={n_total:,} | val_calib F1@0.35={re_metrics['micro_f1_035']:.5f} (cal={cal['fused_val_calib_metrics']['micro_f1_035']:.5f}) | avg_cons={avg_cons:.2f}")

    # 2. Verify jtp_top128.npz
    with np.load(cache_dir / "jtp_top128.npz") as z:
        assert np.array_equal(z["pids"], exp_pids), "jtp_top128 pids mismatch"
        assert np.array_equal(z["splits"], exp_splits), "jtp_top128 splits mismatch"
        j_idx = z["j_idx"]
        j_prob = z["j_prob"]
        assert j_idx.shape == (n_total, 128) and j_prob.shape == (n_total, 128)
        assert np.isfinite(j_prob).all() and (j_prob >= 0).all() and (j_prob <= 1).all()
        if jtp_r18_set:
            is_jr18 = np.isin(j_idx, list(jtp_r18_set))
            nonzero_jr18 = int(np.logical_and(is_jr18, j_prob > 0).sum())
            assert nonzero_jr18 == 0, f"Found {nonzero_jr18} nonzero R18 JTP tags in jtp_top128.npz!"
        print(f"[VERIFY jtp_top128] rows={n_total:,} | 0 R18 leakage")

    # 3. Verify global_embs.npz
    with np.load(cache_dir / "global_embs.npz") as z:
        assert np.array_equal(z["pids"], exp_pids), "global_embs pids mismatch"
        fg = z["fgclip2_global"]
        dv = z["dinov2_global"]
        ae = z["aesthetic_scores"]
        assert fg.shape == (n_total, 768) and dv.shape == (n_total, 1024) and ae.shape == (n_total,)
        assert np.isfinite(fg).all() and np.isfinite(dv).all() and np.isfinite(ae).all()
        fg_norms = np.linalg.norm(fg[:1000].astype(np.float32), axis=1)
        dv_norms = np.linalg.norm(dv[:1000].astype(np.float32), axis=1)
        assert (fg_norms >= 0.99).all() and (fg_norms <= 1.01).all(), f"fg norm range {(fg_norms.min(), fg_norms.max())}"
        assert (dv_norms >= 0.99).all() and (dv_norms <= 1.01).all(), f"dv norm range {(dv_norms.min(), dv_norms.max())}"
        assert (ae >= 1.0).all() and (ae <= 10.0).all(), f"aesthetic range {(ae.min(), ae.max())}"
        print(f"[VERIFY global_embs] fg_norm=[{fg_norms.min():.4f},{fg_norms.max():.4f}] | dv_norm=[{dv_norms.min():.4f},{dv_norms.max():.4f}] | aes=[{ae.min():.2f},{ae.max():.2f}]")

    # 4. Verify phis_stats.pt
    phis = torch.load(cache_dir / "phis_stats.pt", map_location="cpu", weights_only=False)
    assert phis["split"] == "train_only"
    for key, dim in (("dinov2", 1024), ("fgclip2", 768)):
        e = phis[key]
        assert e["n_images"] >= 10000 and e["dim"] == dim
        for fld in ("mean", "std", "rms", "eigvals", "eigvecs"):
            assert torch.isfinite(e[fld]).all(), f"Non-finite in phis_stats[{key}][{fld}]"
        assert (e["std"] >= 1e-6).all()
        print(f"[VERIFY phis_stats.{key}] n_images={e['n_images']:,} | n_tokens={e['n_tokens']:,} | top3_eig={e['eigvals'][:3].tolist()}")

    # Compute SHA256 digests of final deliverables
    hashes = {}
    for fn in ("fused_top256.npz", "jtp_top128.npz", "global_embs.npz", "phis_stats.pt", "phase2_summary.json"):
        p = cache_dir / fn
        h = hashlib.sha256()
        with p.open("rb") as f:
            while True:
                blk = f.read(8 * 1024 * 1024)
                if not blk:
                    break
                h.update(blk)
        hashes[fn] = {"mb": round(p.stat().st_size / 1024**2, 2), "sha256": h.hexdigest()}
    print(f"[VERIFY HASHES] {json.dumps(hashes, ensure_ascii=False)}")

    if cleanup_raw:
        freed = 0
        for sub in ("raw_teachers", "val_calib_logits"):
            dp = cache_dir / sub
            if dp.is_dir():
                sz = sum(f.stat().st_size for f in dp.rglob("*") if f.is_file())
                shutil.rmtree(dp)
                freed += sz
        free_gb = shutil.disk_usage("/content/drive/MyDrive").free / (1024 ** 3)
        print(f"[CLEANUP_RAW] Freed {freed / 1024**3:.2f} GB | Drive_free={free_gb:.1f} GB")

    print("ALL_PHASE2_FILES_VERIFIED_OK")


def parse_args() -> argparse.Namespace:
    ap = argparse.ArgumentParser(description="PicTag v3.2.2 Phase 2 Calibration, Fusion & Verification")
    ap.add_argument("--base-dir", type=Path, default=Path("/content/drive/MyDrive/PicTag_v3_2_2"))
    ap.add_argument("--mode", required=True, choices=["calibrate", "fuse", "verify"])
    ap.add_argument("--top-k-danbooru", type=int, default=384)
    ap.add_argument("--cleanup-raw", action="store_true", help="Remove raw_teachers & val_calib_logits after verify passes")
    return ap.parse_args()


def main() -> None:
    args = parse_args()
    if args.mode == "calibrate":
        run_calibrate_mode(args.base_dir, args.top_k_danbooru)
    elif args.mode == "fuse":
        run_fuse_mode(args.base_dir)
    elif args.mode == "verify":
        run_verify_mode(args.base_dir, args.cleanup_raw)


if __name__ == "__main__":
    main()
