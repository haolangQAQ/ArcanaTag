"""Calibrate existing two-class Marqo logits with held-out human labels."""

import argparse
import csv
import hashlib
import json
from pathlib import Path

import numpy as np
import torch
from torch.nn import functional as F

def load_part(path, seen, owners):
    labels, margins = [], []
    with path.open(encoding="utf-8-sig", newline="") as src:
        for row in csv.DictReader(src):
            key, group = row["sample_id"].strip(), row["group_id"].strip()
            if not key or not group or key in seen:
                raise ValueError("empty ID or duplicate sample")
            if owners.setdefault(group, path.name) != path.name:
                raise ValueError("group leaks across partitions")
            seen.add(key)
            if row["label"] not in ("0", "1"):
                raise ValueError("human binary label required")
            labels.append(int(row["label"]))
            if row["status"] == "failed":
                margins.append(np.nan)
                continue
            if row["status"] != "ok":
                raise ValueError("unexpected inference status")
            diff = float(row["logit_nsfw"]) - float(row["logit_sfw"])
            if not np.isfinite(diff):
                raise ValueError("invalid model output")
            margins.append(diff)
    if set(labels) != {0, 1}:
        raise ValueError("each partition needs both classes")
    return np.array(margins), np.array(labels, dtype=bool)

def fit_platt(margins, labels):
    valid = np.isfinite(margins)
    if np.unique(labels[valid]).size != 2:
        raise ValueError("missing valid class in fit")
    x = torch.tensor(margins[valid], dtype=torch.float64)
    y = torch.tensor(labels[valid], dtype=torch.float64)
    ab = torch.tensor([1., 0.], dtype=torch.float64, requires_grad=True)
    opt = torch.optim.LBFGS([ab], max_iter=80, line_search_fn="strong_wolfe")

    def step():
        opt.zero_grad()
        logits = ab[0] * x + ab[1]
        loss = F.binary_cross_entropy_with_logits(logits, y) + 1e-4 * ab[0].square()
        loss.backward()
        return loss

    opt.step(step)
    if not torch.isfinite(ab).all() or ab[0].item() <= 0:
        raise ValueError("check logit order and labels")
    return ab.detach().tolist()

def probability(margins, a, b):
    return 1 / (1 + np.exp(-np.clip(a * margins + b, -60, 60)))

def metrics(p, y, low, high):
    adult = p >= high
    other = p < low
    tp = int((adult & y).sum())
    fp = int((adult & ~y).sum())
    missed = int((other & y).sum())
    pending = int((~(adult | other)).sum())
    positive = int(y.sum())
    return dict(n=len(y), tp=tp, fp=fp, positive=positive, missed=missed,
                pending=pending, failed=int(np.isnan(p).sum()),
                precision=tp / max(1, tp + fp), recall=tp / positive,
                review_rate=pending / len(y), unsafe_rate=missed / positive)

def choose(p, y):
    best = None
    for i in range(5, 95):
        for j in range(i + 1, 96):
            low, high = i / 100, j / 100
            m = metrics(p, y, low, high)
            if m["precision"] < .95 or m["recall"] < .90:
                continue
            if m["review_rate"] > .10 or m["unsafe_rate"] > .02:
                continue
            rank = (m["recall"], m["precision"], -m["unsafe_rate"],
                    -m["review_rate"], j - i, -abs(i + j - 100))
            if best is None or rank > best[0]:
                best = (rank, low, high, m)
    if best is None:
        raise ValueError("no feasible thresholds on tune; inspect errors")
    return best[1:]

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("folder", type=Path)
    parser.add_argument("--test", action="store_true")
    folder_args = parser.parse_args()
    root = folder_args.folder
    seen, owners = set(), {}
    fit_path = root / "fit.csv"
    tune_path = root / "tune.csv"
    fit = load_part(fit_path, seen, owners)
    tune = load_part(tune_path, seen, owners)
    fingerprint = {f.name: hashlib.sha256(f.read_bytes()).hexdigest()
                   for f in (fit_path, tune_path, root / "contract.json")}
    target = root / "candidate.json"
    if folder_args.test:
        cfg = json.loads(target.read_text(encoding="utf-8"))
        if cfg["inputs"] != fingerprint:
            raise ValueError("inputs changed after tuning")
        x, y = load_part(root / "test.csv", seen, owners)
        p = probability(x, cfg["a"], cfg["b"])
        print("test_raw_0.50", metrics(probability(x, 1., 0.), y, .50, .50))
        print("test_candidate", metrics(p, y, cfg["low"], cfg["high"]))
        return
    a, b = fit_platt(*fit)
    x, y = tune
    print("tune_raw_0.50", metrics(probability(x, 1., 0.), y, .50, .50))
    low, high, report = choose(probability(x, a, b), y)
    cfg = dict(inputs=fingerprint, a=a, b=b, low=low, high=high, tune=report)
    with target.open("x", encoding="utf-8") as dst:
        json.dump(cfg, dst, indent=2, allow_nan=False)
    print("candidate", cfg)

if __name__ == "__main__":
    main()
