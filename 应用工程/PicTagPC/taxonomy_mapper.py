"""Pure-Chinese taxonomy bridge porting PicTagAndroid TagCatalog + multi-model ensemble."""

from __future__ import annotations

import json
import functools
from collections import Counter
from dataclasses import dataclass, field, replace
from pathlib import Path
from typing import Iterable

from .config import TAXONOMY_PATH

WD14_THRESHOLD = 0.35
R18_THRESHOLD = 0.50
BORDERLINE_MARGIN = 0.12
FURRY_DOMAIN_BONUS = 0.06

SENSITIVITY_PRESETS: dict[str, tuple[float, int]] = {
    "CONCISE": (0.06, 18),   # 精简 / STRICT
    "STRICT": (0.06, 18),
    "BALANCED": (0.0, 24),   # 均衡
    "RICH": (-0.05, 34),     # 丰富 / RECALL
    "RECALL": (-0.05, 34),
}

FURRY_PRIMARY_HINTS = frozenset(
    {
        "furry",
        "furry_male",
        "furry_female",
        "furry_with_non-furry",
        "werewolf",
        "bara",
    }
)

FURRY_SECONDARY_HINTS = frozenset(
    {
        "snout",
        "wolf_tail",
        "fox_tail",
        "shark_tail",
        "scales",
        "animal_ears",
        "sheath",
        "sheathed",
        "muscular_male",
        "collar",
        "leash",
    }
)

FURRY_JTP_HINTS = frozenset(
    {
        "anthro",
        "feral",
        "furry",
        "fur",
        "snout",
        "scalie",
        "canid",
        "felid",
        "digitigrade",
    }
)

GENERIC_FILLER_IDS = frozenset(
    {
        "general",
        "looking_at_viewer",
        "simple_background",
        "white_background",
        "1girl",
        "1boy",
        "solo",
    }
)

BDSM_DERIVE_IDS = frozenset(
    {
        "bondage",
        "shibari",
        "handcuffs",
        "leash",
        "gag",
        "blindfold",
        "training",
        "petplay",
        "spanking",
        "nipple_clamps",
    }
)

GLOBAL_COMPOSITION_KEYS = frozenset(
    {
        "solo",
        "1girl",
        "1boy",
        "2girls",
        "2boys",
        "3girls",
        "3boys",
        "multiple_girls",
        "multiple_boys",
        "group_sex",
        "simple_background",
        "white_background",
        "grey_background",
        "black_background",
        "portrait",
        "upper_body",
        "cowboy_shot",
        "full_body",
        "wide_shot",
        "close-up",
        "no_humans",
        "scenery",
        "general",
        "sensitive",
        "questionable",
        "multiple_views",
        "zoom_layer",
        "lower_body",
        "head_only",
        "headless",
        "faceless",
        "faceless_male",
        "faceless_female",
        "out_of_frame",
        "head_out_of_frame",
        "feet_out_of_frame",
        "foot_out_of_frame",
        "cropped_legs",
        "cropped_torso",
        "cropped_shoulders",
        "cropped_arms",
    }
)


@dataclass(frozen=True)
class TagRule:
    id: str
    zh: str
    en: str
    category: str
    rules: tuple[tuple[str, ...], ...]
    threshold: float
    exclude_tags: tuple[tuple[str, ...], ...]
    exclude_threshold: float
    filename_keywords: tuple[str, ...]
    is_character: bool = False
    is_furry_domain: bool = False
    jtp_rules: tuple[tuple[str, ...], ...] = ()
    tag_type: str = "general"


TOTAL_COUNTS = {
    "no_humans": 0, "solo": 1, "e621_duo": 2, "e621_trio": 3, "multiple": None, "e621_group": None,
}
SUBSET_COUNTS = {
    "1boy": 1, "1girl": 1, "2boys": 2, "2girls": 2, "3boys": 3, "3girls": 3,
    "multiple_boys": 2, "multiple_girls": 2, "4boys": 4, "4girls": 4,
}


def resolve_counts(scores: dict[str, float], preferred: str | None = None) -> set[str]:
    """Return conflicting automatic count IDs. User edits are applied separately."""
    counts = [key for key in scores if key in TOTAL_COUNTS]
    if not counts:
        return set()
    winner = preferred if preferred in counts else max(counts, key=scores.get)
    rejected = set(counts) - {winner}
    total = TOTAL_COUNTS[winner]
    if total is not None:
        subsets = [key for key in scores if key in SUBSET_COUNTS]
        rejected.update(key for key in subsets if SUBSET_COUNTS[key] > total)
        if total == 1 and subsets:
            rejected.update(set(subsets) - {max(subsets, key=scores.get)})
    return rejected


def dominant_count(samples: list[dict], duration_ms: int) -> str | None:
    hits = sorted((hit for hit in samples if hit["id"] in TOTAL_COUNTS), key=lambda hit: hit["ms"])
    coverage: dict[str, int] = {}
    left = 0
    for index, hit in enumerate(hits):
        right = (hit["ms"] + hits[index + 1]["ms"]) // 2 if index + 1 < len(hits) else duration_ms
        key = hit["id"]
        coverage[key] = coverage.get(key, 0) + max(1, right - left)
        left = right
    return max(coverage, key=coverage.get, default=None)


@dataclass
class MapResult:
    tags: list[str]
    tag_confidences: dict[str, float]
    borderline: list[tuple[str, float]]
    is_r18: bool
    furry_context: bool
    low_confidence: bool
    raw_top_scores: list[tuple[str, float]] = field(default_factory=list)
    concepts: list[dict] = field(default_factory=list)


def apply_nude_detections(scores: dict[str, float], nude: dict[str, float]) -> None:
    """Merge NudeNet 640m explicit & body-part detections into Danbooru score dict."""
    explicit_max = float(nude.get("explicit_max", 0.0))
    if explicit_max >= R18_THRESHOLD:
        scores["explicit"] = max(scores.get("explicit", 0.0), min(0.95, explicit_max))
    if float(nude.get("feet_exposed_max", 0.0)) >= 0.48:
        scores["feet"] = max(scores.get("feet", 0.0), min(0.85, float(nude["feet_exposed_max"]) * 0.90))
    if float(nude.get("buttocks_exposed_max", 0.0)) >= 0.55:
        scores["ass"] = max(scores.get("ass", 0.0), min(0.85, float(nude["buttocks_exposed_max"]) * 0.88))
    if float(nude.get("armpits_exposed_max", 0.0)) >= 0.58:
        scores["armpits"] = max(scores.get("armpits", 0.0), min(0.82, float(nude["armpits_exposed_max"]) * 0.85))
    if float(nude.get("belly_exposed_max", 0.0)) >= 0.58:
        scores["belly"] = max(scores.get("belly", 0.0), min(0.82, float(nude["belly_exposed_max"]) * 0.85))


def fuse_danbooru_scores(
    cl_scores: dict[str, float] | None,
    camie_scores: dict[str, float] | None,
    cl_vocab: frozenset[str] | set[str] | None = None,
    camie_vocab: frozenset[str] | set[str] | None = None,
) -> dict[str, float]:
    """Blend CL Tagger v2 and Camie Tagger v2 probabilities when both or either ran."""
    if not cl_scores and not camie_scores:
        return {}
    if cl_scores and not camie_scores:
        return dict(cl_scores)
    if camie_scores and not cl_scores:
        return dict(camie_scores)

    assert cl_scores is not None and camie_scores is not None
    fused: dict[str, float] = {}
    all_keys = set(cl_scores.keys()) | set(camie_scores.keys())
    for k in all_keys:
        c1 = float(cl_scores.get(k, 0.0))
        c2 = float(camie_scores.get(k, 0.0))
        in1 = True if cl_vocab is None else (k in cl_vocab or c1 > 0.0)
        in2 = True if camie_vocab is None else (k in camie_vocab or c2 > 0.0)

        if in1 and in2:
            blend = 0.55 * c1 + 0.45 * c2
            if c1 >= 0.35 and c2 >= 0.35:
                blend = max(blend, min(0.99, max(c1, c2) * 0.95))
            elif min(c1, c2) < 0.05 and max(c1, c2) >= 0.20:
                blend *= 0.78
            val = blend
        elif in1:
            val = c1 * 0.92
        else:
            val = c2 * 0.92

        if val >= 0.04:
            fused[k] = min(0.99, val)
    return fused


def is_full_image_only(tag: str) -> bool:
    return tag in GLOBAL_COMPOSITION_KEYS or (tag.endswith("_focus") and tag != "male_focus")


def merge_multi_crop_scores(
    full_scores: dict[str, float],
    crop_scores_list: Iterable[dict[str, float]],
    attenuation: float = 0.94,
) -> dict[str, float]:
    fused = dict(full_scores)
    for crop_scores in crop_scores_list:
        for tag, score in crop_scores.items():
            if is_full_image_only(tag):
                continue
            att = float(score) * attenuation
            if att > fused.get(tag, 0.0):
                fused[tag] = att
    return fused


class TaxonomyMapper:
    """Maps raw Danbooru + JTP-3 model probabilities into PicTag's pure-Chinese tags."""

    def __init__(self, taxonomy_path: Path = TAXONOMY_PATH) -> None:
        if not taxonomy_path.is_file():
            raise FileNotFoundError(f"缺少 Android 运行时词表: {taxonomy_path}")
        raw = json.loads(taxonomy_path.read_text(encoding="utf-8-sig"))
        if not isinstance(raw, list) or not all(
            isinstance(row, dict) and "id" in row and "zh" in row for row in raw
        ):
            raise ValueError(f"运行时词表格式错误，预期为标签定义数组: {taxonomy_path}")
        defs: list[TagRule] = []
        for obj in raw:
            is_char = bool(obj.get("character", False))
            default_type = "character" if is_char else "general"
            defs.append(
                TagRule(
                    id=str(obj["id"]),
                    zh=str(obj["zh"]),
                    en=str(obj.get("en") or obj["id"]),
                    category=str(obj.get("category") or ""),
                    rules=tuple(tuple(g) for g in (obj.get("rules") or []) if g),
                    threshold=float(obj.get("threshold") or WD14_THRESHOLD),
                    exclude_tags=tuple(tuple(g) for g in (obj.get("exclude_tags") or []) if g),
                    exclude_threshold=float(obj.get("exclude_threshold") or 0.4),
                    filename_keywords=tuple(str(x).lower() for x in (obj.get("filename_keywords") or []) if x),
                    is_character=is_char,
                    is_furry_domain=bool(obj.get("furry_domain", False)),
                    jtp_rules=tuple(tuple(g) for g in (obj.get("jtp_rules") or []) if g),
                    tag_type=str(obj.get("tag_type") or default_type),
                )
            )
        duplicates = Counter(rule.zh for rule in defs)
        labels = {"blindfold": "遮眼布", "eyepatch": "单眼眼罩"}
        defs = [replace(rule, zh=labels.get(rule.id, f"{rule.zh} · {rule.id}"))
                if duplicates[rule.zh] > 1 else rule for rule in defs]
        self.defs: list[TagRule] = defs
        self.by_id: dict[str, TagRule] = {d.id: d for d in defs}
        self.needed_danbooru: set[str] = {"explicit", *FURRY_PRIMARY_HINTS, *FURRY_SECONDARY_HINTS}
        self.needed_jtp: set[str] = {"explicit", *FURRY_JTP_HINTS}
        for d in defs:
            for g in d.rules:
                self.needed_danbooru.update(g)
            for g in d.exclude_tags:
                self.needed_danbooru.update(g)
            for g in d.jtp_rules:
                self.needed_jtp.update(g)

        # Lookup table for normalizing optional VLM-suggested Chinese/English tags
        self.zh_set: set[str] = {d.zh for d in defs}
        self.en_to_zh: dict[str, str] = {}
        for d in defs:
            self.en_to_zh.setdefault(d.id.lower(), d.zh)
            self.en_to_zh.setdefault(d.en.lower(), d.zh)

    def _is_furry_context(self, scores: dict[str, float], jtp_scores: dict[str, float]) -> bool:
        if any(scores.get(k, 0.0) >= 0.14 for k in FURRY_PRIMARY_HINTS):
            return True
        if sum(1 for k in FURRY_SECONDARY_HINTS if scores.get(k, 0.0) >= 0.22) >= 2:
            return True
        if jtp_scores and any(jtp_scores.get(k, 0.0) >= 0.30 for k in FURRY_JTP_HINTS):
            return True
        return False

    @staticmethod
    def _specificity_bonus(rule: TagRule, furry_context: bool) -> float:
        if rule.id in GENERIC_FILLER_IDS:
            return -0.10
        if rule.is_furry_domain and furry_context:
            return 0.10
        if rule.category == "行为与癖好":
            return 0.08
        if rule.category in ("身体与服装", "人物与兽人"):
            return 0.04
        return 0.0

    def filename_tags(self, file_name: str) -> list[tuple[TagRule, float]]:
        low = file_name.lower()
        out: list[tuple[TagRule, float]] = []
        for d in self.defs:
            if d.filename_keywords and any(kw in low for kw in d.filename_keywords):
                out.append((d, 0.95))
        return out

    def normalize_vlm_tags(self, raw_tags: Iterable[str]) -> list[str]:
        """Accept VLM-emitted Chinese/English concepts only if present in taxonomy."""
        accepted: list[str] = []
        for item in raw_tags:
            s = str(item).strip()
            if not s:
                continue
            if s in self.zh_set:
                accepted.append(s)
            else:
                mapped = self.en_to_zh.get(s.lower().replace(" ", "_"))
                if mapped:
                    accepted.append(mapped)
        return accepted

    def map_scores(
        self,
        scores: dict[str, float],
        jtp_scores: dict[str, float] | None = None,
        *,
        file_name: str = "",
        is_animated_gif: bool = False,
        nude_explicit_max: float = 0.0,
        profile: str = "AUTO",
        sensitivity: str = "BALANCED",
        max_tags: int | None = None,
        include_character_tags: bool = False,
        extra_vlm_tags: Iterable[str] = (),
    ) -> MapResult:
        jtp = jtp_scores or {}
        prof = profile.upper()
        if prof == "FURRY":
            furry_context = True
        elif prof == "ANIME":
            furry_context = False
        else:
            furry_context = self._is_furry_context(scores, jtp)

        delta, _ = SENSITIVITY_PRESETS.get(sensitivity.upper(), (0.0, 24))

        matched: list[tuple[TagRule, float]] = []
        borderline: list[tuple[TagRule, float]] = []

        for d in self.defs:
            if not d.rules and not d.jtp_rules:
                continue
            if d.is_character and not include_character_tags:
                continue
            raw_base = d.threshold if d.threshold > 0.0 else WD14_THRESHOLD
            adj = raw_base + delta
            if furry_context:
                if d.is_furry_domain:
                    adj -= FURRY_DOMAIN_BONUS
                elif d.is_character:
                    adj += 0.08
            min_floor = 0.55 if d.is_character else 0.16
            thr = max(min_floor, min(0.92, adj))

            ex_thr = d.exclude_threshold if d.exclude_threshold > 0.0 else 0.40
            excluded = any(
                all(max(scores.get(t, 0.0), jtp.get(t, 0.0)) >= ex_thr for t in alt)
                for alt in d.exclude_tags
            )
            if excluded:
                continue

            wd_best = 0.0
            for alt in d.rules:
                cand = min(scores.get(t, 0.0) for t in alt)
                if cand > wd_best:
                    wd_best = cand

            jtp_best = 0.0
            if jtp and d.jtp_rules:
                for alt in d.jtp_rules:
                    cand = min(jtp.get(t, 0.0) for t in alt)
                    if cand > jtp_best:
                        jtp_best = cand

            if jtp_best <= 0.0:
                best = wd_best
            elif wd_best <= 0.0:
                best = jtp_best
            else:
                dual = min(0.99, wd_best * 0.45 + jtp_best * 0.65) if (wd_best >= 0.18 and jtp_best >= 0.18) else 0.0
                best = max(wd_best, jtp_best, dual)

            if best >= thr:
                matched.append((d, best))
            elif best >= max(0.15, thr - BORDERLINE_MARGIN):
                borderline.append((d, best))

        matched_ids = {d.id for d, _ in matched}
        if "bdsm" not in matched_ids:
            derived = [conf for d, conf in matched if d.id in BDSM_DERIVE_IDS]
            bdsm_rule = self.by_id.get("bdsm")
            if derived and bdsm_rule is not None:
                matched.append((bdsm_rule, max(derived)))
                matched_ids.add("bdsm")

        matched.sort(key=lambda item: item[1] + self._specificity_bonus(item[0], furry_context), reverse=True)
        borderline.sort(key=lambda item: item[1] + self._specificity_bonus(item[0], furry_context) * 0.5, reverse=True)

        combined: list[tuple[TagRule, float]] = []
        if is_animated_gif and "animated_gif" in self.by_id:
            combined.append((self.by_id["animated_gif"], 0.96))
        if file_name:
            combined.extend(self.filename_tags(file_name))
        combined.extend(matched)
        conflicts = resolve_counts({rule.id: score for rule, score in combined})
        combined = [(rule, score) for rule, score in combined if rule.id not in conflicts]

        merged: dict[str, float] = {}
        for d, conf in combined:
            merged[d.zh] = max(merged.get(d.zh, 0.0), float(conf))

        for vlm_zh in self.normalize_vlm_tags(extra_vlm_tags):
            merged[vlm_zh] = max(merged.get(vlm_zh, 0.0), 0.72)

        final_items = list(merged.items())
        final_tags = [k for k, _ in final_items]
        final_conf = {k: round(v, 4) for k, v in final_items}

        border_zh: list[tuple[str, float]] = []
        seen_border: set[str] = set(final_tags)
        for d, conf in borderline:
            if d.zh not in seen_border:
                seen_border.add(d.zh)
                border_zh.append((d.zh, round(conf, 4)))

        explicit_dan = float(scores.get("explicit", 0.0))
        explicit_jtp = float(jtp.get("explicit", 0.0))
        is_r18 = (
            explicit_dan >= R18_THRESHOLD
            or explicit_jtp >= 0.55
            or nude_explicit_max >= R18_THRESHOLD
        )

        # Low-confidence heuristic for optional Stage 3 VLM fallback
        model_tag_confs = [c for _, c in matched]
        peak_conf = max(model_tag_confs) if model_tag_confs else 0.0
        low_confidence = len(matched) < 4 or peak_conf < 0.55

        top_raw = sorted(
            ((k, round(v, 4)) for k, v in scores.items() if k != "general"),
            key=lambda kv: kv[1],
            reverse=True,
        )[:15]

        return MapResult(
            tags=final_tags,
            tag_confidences=final_conf,
            borderline=border_zh,
            is_r18=is_r18,
            furry_context=furry_context,
            low_confidence=low_confidence,
            raw_top_scores=top_raw,
            concepts=[
                {"id": rule.id, "name": rule.zh, "score": round(float(score), 4), "source": "auto"}
                for rule, score in combined if rule.zh in merged
            ],
        )


@functools.lru_cache(maxsize=1)
def _load_runtime_mapper(revision: tuple[int, int]) -> TaxonomyMapper:
    return TaxonomyMapper()


def get_runtime_mapper() -> TaxonomyMapper:
    try:
        stamp = TAXONOMY_PATH.stat()
    except FileNotFoundError as error:
        raise FileNotFoundError("缺少 Android 应用资源中的运行时词表 taxonomy.json") from error
    return _load_runtime_mapper((stamp.st_size, stamp.st_mtime_ns))
