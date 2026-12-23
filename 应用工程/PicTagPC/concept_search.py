"""Shared dictionary, normalized query conditions and search evidence."""

from __future__ import annotations

import json
import re
import unicodedata
from collections import Counter
from dataclasses import dataclass
from functools import lru_cache

from .config import TAXONOMY_PATH


def normalize(value: str) -> str:
    return " ".join(unicodedata.normalize("NFKC", value).lower().replace("_", " ").split())


@dataclass(frozen=True)
class Concept:
    id: str
    name: str
    values: frozenset[str]
    narrower: frozenset[str]


@dataclass(frozen=True)
class QueryTerm:
    text: str
    values: frozenset[str]
    narrower: frozenset[str]
    negative: bool = False


@lru_cache(maxsize=1)
def _dictionary() -> tuple[dict[str, tuple[Concept, ...]], dict[str, str]]:
    if not TAXONOMY_PATH.is_file():
        return {}, {}
    rows = json.loads(TAXONOMY_PATH.read_text(encoding="utf-8-sig"))
    if not isinstance(rows, list):
        raise ValueError("运行时词表应为标签定义数组")
    by_id = {row["id"]: row for row in rows}
    alias_file = TAXONOMY_PATH.with_name("concept_aliases.json")
    overrides = json.loads(alias_file.read_text(encoding="utf-8")) if alias_file.is_file() else {"entries": []}
    if alias_file.is_file() and overrides.get("version") != 1:
        raise ValueError("概念词表版本不受支持")
    special = {row["id"]: row for row in overrides["entries"]}
    duplicates = Counter(row["zh"] for row in rows)
    index: dict[str, list[Concept]] = {}
    groups: dict[str, str] = {}
    for row in rows:
        identifier = row["id"]
        config = special.get(identifier, {})
        name = config.get("name", row["zh"])
        alternatives = {identifier, row["zh"], row.get("en", identifier), name, *config.get("aliases", [])}
        if duplicates[row["zh"]] > 1:
            alternatives.add({"blindfold": "遮眼布", "eyepatch": "单眼眼罩"}.get(
                identifier, f"{row['zh']} · {identifier}"))
        for legacy in config.get("legacy", []):
            alternatives.add(legacy)
            if legacy in by_id:
                alternatives.add(by_id[legacy]["zh"])
        pending = list(config.get("narrower", []))
        seen = {identifier}
        children = set()
        while pending:
            key = pending.pop()
            if key not in by_id or key in seen:
                continue
            seen.add(key)
            child = special.get(key, {})
            children.update((key, by_id[key]["zh"], *child.get("aliases", []), *child.get("legacy", [])))
            pending.extend(child.get("narrower", []))
        concept = Concept(identifier, name, frozenset(map(normalize, alternatives)), frozenset(map(normalize, children)))
        for value in concept.values:
            index.setdefault(value, []).append(concept)
        category = row.get("category")
        group = (
            "interaction" if category == "行为与癖好" else "appearance"
            if category in {"身体与服装", "人物与兽人", "动漫角色", "姿势与表情"} else "legacy"
        )
        if identifier in {"nipple_pull", "nipple_stimulation", "nipple_tweak", "licking_nipple"}:
            group = "interaction"
        if identifier == "eyepatch":
            group = "appearance"
        for value in (identifier, row["zh"], name):
            groups.setdefault(normalize(value), group)
    return {name: tuple(concepts) for name, concepts in index.items()}, groups


def resolve_alias(alias: str, target: str) -> tuple[str, str]:
    key = normalize(alias)
    if not key or key in {"not", "-"} or key.startswith("-") or "排除" in key or any(c in key for c in '"“”'):
        raise ValueError("请填写有效别名")
    dictionary = _dictionary()[0]
    if key in dictionary:
        raise ValueError("该词已在内置词典中")
    candidates = dictionary.get(normalize(target), ())
    direct = next((concept for concept in candidates if concept.id == target.strip()), None)
    if direct is None and len(candidates) != 1:
        raise ValueError("请填写唯一的内置标签名或英文 ID")
    return key, (direct or candidates[0]).id


def equivalent_values(value: str, aliases: dict[str, str] | None = None) -> frozenset[str]:
    key = normalize(value)
    if aliases and key in aliases:
        key = normalize(aliases[key])
    concepts = _dictionary()[0].get(key, ())
    return frozenset({key}).union(*(concept.values for concept in concepts))


def index_tags(tags: list[str], manual: list[str], known: list[dict]) -> list[dict]:
    index = _dictionary()[0]
    names = set(tags)
    edits = set(manual)
    result = {}
    for row in known:
        if not isinstance(row, dict) or not isinstance(row.get("id"), str) or row.get("name") not in names:
            continue
        entry = dict(row)
        if entry["name"] in edits:
            entry.update(source="manual", score=1.0)
        result[entry["id"]] = entry
    covered = {row["name"] for row in result.values()}
    for tag in tags:
        if tag in covered:
            continue
        candidates = index.get(normalize(tag), ())
        identifier = candidates[0].id if len(candidates) == 1 else "legacy:" + tag
        result.setdefault(identifier, {
            "id": identifier, "name": tag, "source": "manual" if tag in edits else "legacy", "score": 1.0,
        })
    return list(result.values())


def tag_groups(tags: list[str], concepts: list[dict] | None = None) -> dict[str, list[str]]:
    grouped: dict[str, list[str]] = {"appearance": [], "interaction": [], "legacy": []}
    if not tags:
        return grouped
    mapping = _dictionary()[1]
    by_name = {row["name"]: row["id"] for row in concepts or []}
    for tag in tags:
        group = mapping.get(normalize(by_name.get(tag, ""))) or mapping.get(normalize(tag), "legacy")
        grouped[group].append(tag)
    return grouped


_QUERY_TOKEN = re.compile(r'排除\s*|(?<!\S)-|"([^"]+)"|“([^”]+)”|[^\s]+')


def _term(candidates: tuple[Concept, ...], negative: bool) -> QueryTerm:
    values = frozenset().union(*(concept.values for concept in candidates))
    children = frozenset().union(*(concept.narrower for concept in candidates))
    return QueryTerm(min(concept.name for concept in candidates), values, children, negative)


def _segment(word, dictionary, aliases, negative):
    def lookup(value):
        key = normalize(value)
        return dictionary.get(normalize(aliases.get(key, key)) if aliases else key)

    exact = lookup(word)
    if exact:
        return [_term(exact, negative)]
    if not 3 <= len(word) <= 48 or not all("一" <= ch <= "鿿" for ch in word):
        return []
    best = {len(word): []}
    for start in reversed(range(len(word))):
        for end in range(min(start + 16, len(word)), start + 1, -1):
            if end in best and (hit := lookup(word[start:end])):
                best[start] = [_term(hit, negative), *best[end]]
                break
        if start not in best:
            for part in ("穿着", "戴着", "穿著", "戴著", "穿上", "戴上", "佩戴", "穿", "戴"):
                if word.startswith(part, start) and best.get(start + len(part)):
                    best[start] = best[start + len(part)]
                    break
    return best.get(0, [])


def parse_query(query: str, aliases: dict[str, str] | None = None) -> tuple[QueryTerm, ...]:
    text = unicodedata.normalize("NFKC", query).strip()
    if not text:
        return ()
    # Explicit operators are recognized before the free-text fallback.
    text = re.sub(r"排除(?=\S)", "排除 ", text)
    quoted_words = [(m.group(1) or m.group(2) or m.group()).strip() for m in _QUERY_TOKEN.finditer(text)]
    dictionary = _dictionary()[0]
    result = []
    pos = 0
    negative = False
    while pos < len(quoted_words):
        word = quoted_words[pos]
        if word.lower() in {"-", "排除", "not"}:
            negative = True
            pos += 1
            continue
        candidates = ()
        tail = pos
        for end in range(min(len(quoted_words), pos + 6), pos, -1):
            key = normalize(" ".join(quoted_words[pos:end]))
            if aliases and key in aliases:
                key = normalize(aliases[key])
            if key in dictionary:
                candidates = dictionary[key]
                tail = end - 1
                break
        if candidates:
            result.append(_term(candidates, negative))
        else:
            for part in re.split("[的和与與、，,]", word):
                if part:
                    result.extend(_segment(part, dictionary, aliases, negative) or
                                  [QueryTerm(normalize(part), frozenset(), frozenset(), negative)])
        pos = tail + 1
        negative = False
    return tuple(result)
