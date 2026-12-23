"""Offline inventory for reviewed labels. No image, network, model or third-party dependency."""
import argparse
import json
from collections import defaultdict
from pathlib import Path

ASSETS = Path(__file__).resolve().parents[2] / "应用工程/PicTagAndroid/app/src/main/assets"
SPLITS = ("train", "dev", "calib", "test")
MINIMUM = {"train": 150, "dev": 20, "calib": 30, "test": 50}


def load(name):
    return json.loads((ASSETS / name).read_text(encoding="utf-8-sig"))


def inventory():
    entries = load("action_concepts.json")["entries"]
    taxonomy = {row["id"]: row for row in load("taxonomy.json")}
    wd = load("models/pictag_v322_wd_tags.json")
    blocked = set(wd["r18"])
    available = {row[0] for i, row in enumerate(wd["tags"]) if row[1] and i not in blocked}
    jtp = {row[0] for row in load("models/pictag_v322_jtp_tags.json")["tags"]}
    labels = {}
    for row in entries:
        key = row["id"]
        assert key not in labels and key in taxonomy and set(row["parents"]) <= taxonomy.keys()
        rule = taxonomy[key]
        def usable(groups, columns):
            return [group for group in groups if group and set(group) <= columns]
        labels[key] = dict(name=row["name"], parents=row["parents"],
                           wd=usable(rule.get("rules", []), available),
                           jtp=usable(rule.get("jtp_rules", []), jtp))
    assert 16 <= len(labels) <= 32
    return labels


def analyze(rows, labels):
    seen, split_of = set(), {}
    counts = defaultdict(set)
    def note(concept, label, group, split):
        counts[concept, split, label].add(group)

    for number, row in enumerate(rows, 1):
        key, group, split = row["id"], row["group"], row["split"]
        if not isinstance(key, str) or not key.strip() or not isinstance(group, str) or not group.strip():
            raise ValueError(f"第 {number} 行缺少唯一图片 ID 或作品组")
        if key in seen or split not in SPLITS or split_of.setdefault(group, split) != split:
            raise ValueError(f"第 {number} 行重复、跨分区或分区无效")
        seen.add(key)
        rating = row.get("r18")
        if rating is not None:
            if type(rating) is not int or rating not in (0, 1):
                raise ValueError(f"第 {number} 行的 r18 必须为 0、1 或 null")
            note("r18", rating, group, split)
        pos, neg = row.get("positive", []), row.get("hard_negative", [])
        if not isinstance(pos, list) or not isinstance(neg, list):
            raise ValueError(f"第 {number} 行应使用标签数组")
        pos, neg = set(pos), set(neg)
        if pos & neg or (pos | neg) - labels.keys():
            raise ValueError(f"第 {number} 行存在冲突或未知概念")
        for name in pos:
            note(name, 1, group, split)
        for name in neg:
            note(name, 0, group, split)

    def report(name):
        # A group with different frames showing both labels counts only once per concept.
        result = {}
        for split in SPLITS:
            positive = counts[name, split, 1]
            negative = counts[name, split, 0] - positive
            result[split] = [len(positive), len(negative)]
        return result

    stats = {name: report(name) for name in labels}
    qualified = [name for name in labels if all(
        min(stats[name][s]) >= MINIMUM[s] for s in SPLITS)]
    # Freeze by training frequency. Never choose thresholds from test predictions.
    qualified.sort(key=lambda name: (-stats[name]["train"][0], name))
    return dict(images=len(seen), groups=len(split_of), rating=report("r18"),
                counts_positive_negative=stats, qualified=qualified,
                first_batch=qualified[:24] if len(qualified) >= 16 else [])


def self_test(labels):
    first = list(labels)[:16]
    rows = [dict(id=f"{s}.{i}.{y}", group=f"{s}.{i}.{y}", split=s, r18=y,
                 positive=first if y else [], hard_negative=[] if y else first)
            for s in SPLITS for i in range(MINIMUM[s]) for y in (0, 1)]
    assert set(analyze(rows, labels)["first_batch"]) == set(first)
    assert not analyze(rows[:-1], labels)["first_batch"]
    for invalid in (rows[0], dict(rows[0], id="other", split="test"),
                    dict(rows[0], id="bad", positive=first), dict(rows[0], id="bad", r18=2)):
        try:
            analyze([rows[0], invalid], labels)
        except ValueError:
            continue
        raise AssertionError("invalid input accepted")
    print("OK")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest", nargs="?", type=Path)
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()
    labels = inventory()
    if args.self_test:
        self_test(labels)
    elif args.manifest:
        with args.manifest.open(encoding="utf-8-sig") as stream:
            print(json.dumps(analyze((json.loads(line) for line in stream if line.strip()), labels),
                             ensure_ascii=False, indent=2))
    else:
        print(json.dumps(labels, ensure_ascii=False, indent=2))
