"""Zero-dependency Chinese Pinyin initial & substring search for ArcanaTag PC."""

from __future__ import annotations

from typing import Any

# GB2312 Pinyin initial boundaries (identical approach to Android PinyinSearch.kt)
_GB_BOUNDARIES: tuple[tuple[int, str], ...] = (
    (0xB0A1, "a"), (0xB0C5, "b"), (0xB2C1, "c"), (0xB4EE, "d"),
    (0xB6EA, "e"), (0xB7A2, "f"), (0xB8C1, "g"), (0xB9FE, "h"),
    (0xBBF7, "j"), (0xBFA6, "k"), (0xC0AC, "l"), (0xC2E8, "m"),
    (0xC4C3, "n"), (0xC5B6, "o"), (0xC5BE, "p"), (0xC6DA, "q"),
    (0xC8BB, "r"), (0xC8F6, "s"), (0xCBF0, "t"), (0xCDDA, "w"),
    (0xCEF4, "x"), (0xD1B9, "y"), (0xD4D1, "z"),
)


def char_pinyin_initial(ch: str) -> str:
    """Return lowercase ASCII initial for a Chinese character (or itself if ASCII)."""
    if not ch:
        return ""
    if ch.isascii():
        return ch.lower()
    try:
        gb = ch.encode("gb2312")
    except UnicodeEncodeError:
        return ""
    if len(gb) != 2:
        return ""
    code = (gb[0] << 8) | gb[1]
    if code < 0xB0A1 or code > 0xD7F9:
        return ""
    initial = "a"
    for bound, letter in _GB_BOUNDARIES:
        if code >= bound:
            initial = letter
        else:
            break
    return initial


def to_pinyin_initials(text: str) -> str:
    """Convert Chinese text to compact lowercase Pinyin initials (e.g. '白毛' -> 'bm')."""
    out: list[str] = []
    for ch in text:
        ini = char_pinyin_initial(ch)
        if ini and ini.isalnum():
            out.append(ini)
    return "".join(out)


def matches_query(text: str, query: str) -> bool:
    """Check if `text` matches `query` by substring or Pinyin initials."""
    q = (query or "").strip().lower()
    if not q:
        return True
    t = (text or "").lower()
    if q in t:
        return True
    if q.isascii() and q.isalnum():
        initials = to_pinyin_initials(text)
        if q in initials:
            return True
    return False


def rank_tags(
    query: str,
    taxonomy: Any,
    corpus_counts: dict[str, int] | None = None,
    favorite_tags: set[str] | None = None,
    limit: int = 40,
) -> list[dict[str, Any]]:
    """Rank matching tags from TaxonomyMapper + corpus counts."""
    q = (query or "").strip().lower()
    counts = corpus_counts or {}
    favs = favorite_tags or set()
    entries = getattr(taxonomy, "defs", None) or []
    results: list[tuple[int, int, str, dict[str, Any]]] = []

    seen_cn: set[str] = set()
    for entry in entries:
        cn = getattr(entry, "zh", "") or getattr(entry, "id", "")
        en_key = getattr(entry, "en", "") or getattr(entry, "id", "")
        if not cn or cn in seen_cn:
            continue
        matched = False
        score = 0
        if not q:
            matched = True
            score = 1
        elif q == cn.lower() or q == en_key.lower():
            matched = True
            score = 100
        elif cn.lower().startswith(q) or en_key.lower().startswith(q):
            matched = True
            score = 80
        elif q in cn.lower() or q in en_key.lower():
            matched = True
            score = 60
        elif q.isascii() and q.isalnum() and q in to_pinyin_initials(cn):
            matched = True
            score = 45

        if matched:
            seen_cn.add(cn)
            cnt = counts.get(cn, 0)
            is_fav = 1 if cn in favs else 0
            results.append((
                is_fav * 1000 + score,
                cnt,
                cn,
                {
                    "tag": cn,
                    "en": en_key,
                    "category": getattr(entry, "category", "general"),
                    "count": cnt,
                    "favorite": bool(is_fav),
                },
            ))

    results.sort(key=lambda x: (-x[0], -x[1], x[2]))
    return [r[3] for r in results[:limit]]
