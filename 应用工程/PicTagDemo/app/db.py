import json
import sqlite3
import time
from contextlib import contextmanager
from typing import Iterable

from . import config
from .taxonomy import TAG_DEFS, CATEGORY_COLORS


@contextmanager
def _connect():
    conn = sqlite3.connect(str(config.DB_PATH), timeout=30)
    conn.row_factory = sqlite3.Row
    conn.execute("PRAGMA busy_timeout=30000")
    conn.execute("PRAGMA synchronous=NORMAL")
    try:
        yield conn
        conn.commit()
    finally:
        conn.close()


def init_db() -> None:
    config.DATA_DIR.mkdir(parents=True, exist_ok=True)
    config.THUMB_DIR.mkdir(parents=True, exist_ok=True)
    with _connect() as conn:
        conn.execute("PRAGMA journal_mode=WAL")
        conn.executescript(
            """
            CREATE TABLE IF NOT EXISTS images (
                id TEXT PRIMARY KEY,
                path TEXT UNIQUE NOT NULL,
                filename TEXT NOT NULL,
                mime TEXT,
                width INTEGER,
                height INTEGER,
                bytes INTEGER,
                thumb_path TEXT,
                is_r18 INTEGER DEFAULT 0,
                r18_score REAL DEFAULT 0,
                r18_source TEXT,
                tag_status TEXT DEFAULT 'pending',
                tag_error TEXT,
                created_at REAL
            );
            CREATE TABLE IF NOT EXISTS tags (
                id TEXT PRIMARY KEY,
                name_zh TEXT NOT NULL UNIQUE,
                name_en TEXT,
                category TEXT,
                color TEXT,
                is_system INTEGER DEFAULT 0
            );
            CREATE TABLE IF NOT EXISTS image_tags (
                image_id TEXT NOT NULL,
                tag_id TEXT NOT NULL,
                source TEXT NOT NULL DEFAULT 'auto',
                confidence REAL DEFAULT 0,
                suppressed INTEGER DEFAULT 0,
                created_at REAL,
                PRIMARY KEY (image_id, tag_id)
            );
            CREATE INDEX IF NOT EXISTS idx_image_tags_tag ON image_tags(tag_id);
            CREATE INDEX IF NOT EXISTS idx_image_tags_image ON image_tags(image_id);
            CREATE INDEX IF NOT EXISTS idx_images_r18 ON images(is_r18);
            """
        )
        columns = {row[1] for row in conn.execute("PRAGMA table_info(images)")}
        if "media_type" not in columns:
            conn.execute("ALTER TABLE images ADD COLUMN media_type TEXT DEFAULT 'image'")
        if "duration" not in columns:
            conn.execute("ALTER TABLE images ADD COLUMN duration REAL")
        if "frame_samples" not in columns:
            conn.execute("ALTER TABLE images ADD COLUMN frame_samples INTEGER")
        conn.executescript(
            """
            CREATE TABLE IF NOT EXISTS sync_state (
                image_id TEXT PRIMARY KEY,
                content_hash TEXT,
                tags_updated_at INTEGER NOT NULL DEFAULT 0,
                favorite INTEGER NOT NULL DEFAULT 0,
                albums_json TEXT NOT NULL DEFAULT '[]',
                collections_updated_at INTEGER NOT NULL DEFAULT 0
            );
            CREATE INDEX IF NOT EXISTS idx_sync_state_hash ON sync_state(content_hash);
            """
        )
        sync_cols = {row[1] for row in conn.execute("PRAGMA table_info(sync_state)")}
        if "favorite" not in sync_cols:
            conn.execute("ALTER TABLE sync_state ADD COLUMN favorite INTEGER NOT NULL DEFAULT 0")
        if "albums_json" not in sync_cols:
            conn.execute("ALTER TABLE sync_state ADD COLUMN albums_json TEXT NOT NULL DEFAULT '[]'")
        if "collections_updated_at" not in sync_cols:
            conn.execute(
                "ALTER TABLE sync_state ADD COLUMN collections_updated_at INTEGER NOT NULL DEFAULT 0"
            )
        for d in TAG_DEFS:
            conn.execute(
                """
                INSERT INTO tags(id, name_zh, name_en, category, color, is_system)
                VALUES(?, ?, ?, ?, ?, 0)
                ON CONFLICT(id) DO UPDATE SET
                    name_zh=excluded.name_zh,
                    name_en=excluded.name_en,
                    category=excluded.category,
                    color=excluded.color
                """,
                (
                    d["id"],
                    d["zh"],
                    d.get("en", ""),
                    d["category"],
                    CATEGORY_COLORS.get(d["category"], "#888888"),
                ),
            )


def upsert_image(
    *,
    image_id: str,
    path: str,
    filename: str,
    mime: str,
    width: int,
    height: int,
    size_bytes: int,
    thumb_path: str,
    media_type: str = "image",
    duration: float | None = None,
    frame_samples: int | None = None,
    created_at: float | None = None,
) -> None:
    with _connect() as conn:
        conn.execute(
            """
            INSERT INTO images(
                id, path, filename, mime, width, height, bytes, thumb_path,
                media_type, duration, frame_samples, created_at
            )
            VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(id) DO UPDATE SET
                path=excluded.path,
                filename=excluded.filename,
                mime=excluded.mime,
                width=excluded.width,
                height=excluded.height,
                bytes=excluded.bytes,
                thumb_path=excluded.thumb_path,
                media_type=excluded.media_type,
                duration=excluded.duration,
                frame_samples=excluded.frame_samples
            """,
            (
                image_id,
                path,
                filename,
                mime,
                width,
                height,
                size_bytes,
                thumb_path,
                media_type,
                duration,
                frame_samples,
                created_at or time.time(),
            ),
        )


def get_image_by_id(image_id: str) -> dict | None:
    with _connect() as conn:
        row = conn.execute("SELECT * FROM images WHERE id=?", (image_id,)).fetchone()
        return dict(row) if row else None


def get_image_by_path(path: str) -> dict | None:
    with _connect() as conn:
        row = conn.execute("SELECT * FROM images WHERE path=?", (path,)).fetchone()
        return dict(row) if row else None


def delete_image(image_id: str) -> None:
    with _connect() as conn:
        conn.execute("DELETE FROM image_tags WHERE image_id=?", (image_id,))
        conn.execute("DELETE FROM sync_state WHERE image_id=?", (image_id,))
        conn.execute("DELETE FROM images WHERE id=?", (image_id,))


def _parse_albums(raw: str | None) -> list[str]:
    if not raw:
        return []
    try:
        items = json.loads(raw)
        if not isinstance(items, list):
            return []
        return sorted({str(x).strip() for x in items if str(x).strip()})
    except (ValueError, TypeError):
        return []


def set_favorite(image_id: str, favorite: bool) -> None:
    now_ms = int(time.time() * 1000)
    with _connect() as conn:
        exists = conn.execute("SELECT 1 FROM images WHERE id=?", (image_id,)).fetchone()
        if not exists:
            raise KeyError(image_id)
        conn.execute(
            """
            INSERT INTO sync_state(image_id, favorite, collections_updated_at)
            VALUES(?, ?, ?)
            ON CONFLICT(image_id) DO UPDATE SET
                favorite=excluded.favorite,
                collections_updated_at=excluded.collections_updated_at
            """,
            (image_id, 1 if favorite else 0, now_ms),
        )


def set_image_albums(image_id: str, albums: list[str]) -> None:
    now_ms = int(time.time() * 1000)
    clean = sorted({str(a).strip() for a in albums if str(a).strip()})
    with _connect() as conn:
        exists = conn.execute("SELECT 1 FROM images WHERE id=?", (image_id,)).fetchone()
        if not exists:
            raise KeyError(image_id)
        conn.execute(
            """
            INSERT INTO sync_state(image_id, albums_json, collections_updated_at)
            VALUES(?, ?, ?)
            ON CONFLICT(image_id) DO UPDATE SET
                albums_json=excluded.albums_json,
                collections_updated_at=excluded.collections_updated_at
            """,
            (image_id, json.dumps(clean, ensure_ascii=False), now_ms),
        )


def get_albums() -> list[dict]:
    counts: dict[str, int] = {}
    with _connect() as conn:
        rows = conn.execute(
            """
            SELECT s.albums_json
            FROM sync_state s
            JOIN images i ON i.id = s.image_id
            WHERE s.albums_json IS NOT NULL AND s.albums_json != '[]'
            """
        ).fetchall()
        for row in rows:
            for name in _parse_albums(row["albums_json"]):
                counts[name] = counts.get(name, 0) + 1
    return [
        {"name": name, "count": count}
        for name, count in sorted(counts.items(), key=lambda kv: (-kv[1], kv[0]))
    ]


def set_tag_status(image_id: str, status: str, error: str | None = None) -> None:
    with _connect() as conn:
        conn.execute(
            "UPDATE images SET tag_status=?, tag_error=? WHERE id=?",
            (status, error, image_id),
        )


def replace_auto_tags(image_id: str, tags: Iterable[tuple[str, float]]) -> None:
    with _connect() as conn:
        conn.execute(
            "DELETE FROM image_tags WHERE image_id=? AND source='auto' AND suppressed=0",
            (image_id,),
        )
        for tag_id, confidence in tags:
            row = conn.execute(
                "SELECT source, suppressed FROM image_tags WHERE image_id=? AND tag_id=?",
                (image_id, tag_id),
            ).fetchone()
            if row and (row["source"] == "manual" or row["suppressed"]):
                continue
            conn.execute(
                """
                INSERT INTO image_tags(image_id, tag_id, source, confidence, suppressed, created_at)
                VALUES(?, ?, 'auto', ?, 0, ?)
                ON CONFLICT(image_id, tag_id) DO UPDATE SET
                    confidence=excluded.confidence
                """,
                (image_id, tag_id, confidence, time.time()),
            )


def merge_auto_tags(image_id: str, tags: Iterable[tuple[str, float]]) -> None:
    with _connect() as conn:
        for tag_id, confidence in tags:
            row = conn.execute(
                "SELECT source, suppressed FROM image_tags WHERE image_id=? AND tag_id=?",
                (image_id, tag_id),
            ).fetchone()
            if row and (row["source"] == "manual" or row["suppressed"]):
                continue
            conn.execute(
                """
                INSERT INTO image_tags(image_id, tag_id, source, confidence, suppressed, created_at)
                VALUES(?, ?, 'auto', ?, 0, ?)
                ON CONFLICT(image_id, tag_id) DO UPDATE SET
                    confidence=MAX(confidence, excluded.confidence)
                """,
                (image_id, tag_id, confidence, time.time()),
            )


def delete_auto_tag(image_id: str, tag_id: str) -> None:
    with _connect() as conn:
        conn.execute(
            "DELETE FROM image_tags WHERE image_id=? AND tag_id=? AND source='auto'",
            (image_id, tag_id),
        )


def set_r18(image_id: str, is_r18: bool, score: float, source: str) -> None:
    with _connect() as conn:
        conn.execute(
            "UPDATE images SET is_r18=?, r18_score=?, r18_source=? WHERE id=?",
            (1 if is_r18 else 0, score, source, image_id),
        )


def set_r18_manual(image_id: str, is_r18: bool) -> None:
    with _connect() as conn:
        conn.execute(
            "UPDATE images SET is_r18=?, r18_score=1.0, r18_source='manual' WHERE id=?",
            (1 if is_r18 else 0, image_id),
        )


def add_tag(image_id: str, tag_id: str) -> None:
    with _connect() as conn:
        exists = conn.execute("SELECT 1 FROM tags WHERE id=?", (tag_id,)).fetchone()
        if not exists:
            raise KeyError(tag_id)
        conn.execute(
            """
            INSERT INTO image_tags(image_id, tag_id, source, confidence, suppressed, created_at)
            VALUES(?, ?, 'manual', 1.0, 0, ?)
            ON CONFLICT(image_id, tag_id) DO UPDATE SET
                source='manual',
                confidence=1.0,
                suppressed=0
            """,
            (image_id, tag_id, time.time()),
        )


def remove_tag(image_id: str, tag_id: str) -> None:
    with _connect() as conn:
        row = conn.execute(
            "SELECT source FROM image_tags WHERE image_id=? AND tag_id=?",
            (image_id, tag_id),
        ).fetchone()
        if not row:
            return
        if row["source"] == "manual":
            conn.execute(
                "DELETE FROM image_tags WHERE image_id=? AND tag_id=?",
                (image_id, tag_id),
            )
        else:
            conn.execute(
                "UPDATE image_tags SET suppressed=1 WHERE image_id=? AND tag_id=?",
                (image_id, tag_id),
            )


def get_tags() -> list[dict]:
    with _connect() as conn:
        rows = conn.execute(
            """
            SELECT t.id, t.name_zh, t.name_en, t.category, t.color,
                   COUNT(it.image_id) AS count
            FROM tags t
            LEFT JOIN image_tags it ON it.tag_id=t.id AND it.suppressed=0
            GROUP BY t.id
            ORDER BY count DESC, t.name_zh
            """
        ).fetchall()
        return [dict(r) for r in rows]


def list_images(
    tag_ids: list[str] | None = None,
    r18: str = "all",
    q: str = "",
    fav: str = "all",
    media_type: str = "all",
    album: str = "",
    page: int = 1,
    page_size: int = 60,
) -> dict:
    tag_ids = tag_ids or []
    page = max(1, page)
    page_size = max(1, min(200, page_size))

    where: list[str] = []
    params: list = []

    if r18 == "yes":
        where.append("i.is_r18 = 1")
    elif r18 == "no":
        where.append("i.is_r18 = 0")

    if fav == "yes":
        where.append("COALESCE(s.favorite, 0) = 1")

    if media_type in ("image", "video"):
        where.append("i.media_type = ?")
        params.append(media_type)

    if album:
        # Match exact album name inside JSON array or pre-filter cleanly and verify below
        where.append("EXISTS (SELECT 1 FROM json_each(COALESCE(s.albums_json, '[]')) WHERE value = ?)")
        params.append(album)

    if q:
        like = f"%{q}%"
        where.append(
            "(i.filename LIKE ? OR EXISTS ("
            "SELECT 1 FROM image_tags it JOIN tags t ON t.id=it.tag_id "
            "WHERE it.image_id=i.id AND it.suppressed=0 "
            "AND (t.name_zh LIKE ? OR t.name_en LIKE ?)))"
        )
        params.extend([like, like, like])

    if tag_ids:
        placeholders = ",".join("?" for _ in tag_ids)
        where.append(
            f"i.id IN (SELECT image_id FROM image_tags "
            f"WHERE tag_id IN ({placeholders}) AND suppressed=0 "
            f"GROUP BY image_id HAVING COUNT(DISTINCT tag_id)=?)"
        )
        params.extend(tag_ids)
        params.append(len(tag_ids))

    where_sql = " AND ".join(where) if where else "1=1"
    from_sql = "FROM images i LEFT JOIN sync_state s ON s.image_id = i.id"

    with _connect() as conn:
        total = conn.execute(
            f"SELECT COUNT(*) {from_sql} WHERE {where_sql}", params
        ).fetchone()[0]
        rows = conn.execute(
            f"SELECT i.*, COALESCE(s.favorite, 0) AS favorite, "
            f"COALESCE(s.albums_json, '[]') AS albums_json "
            f"{from_sql} WHERE {where_sql} "
            f"ORDER BY i.created_at DESC LIMIT ? OFFSET ?",
            params + [page_size, (page - 1) * page_size],
        ).fetchall()

        items = []
        ids = [r["id"] for r in rows]
        tag_map: dict[str, list] = {i: [] for i in ids}
        if ids:
            placeholders = ",".join("?" for _ in ids)
            tag_rows = conn.execute(
                f"""
                SELECT it.image_id, t.id, t.name_zh, t.name_en, t.category, t.color,
                       it.source, it.confidence
                FROM image_tags it
                JOIN tags t ON t.id=it.tag_id
                WHERE it.image_id IN ({placeholders}) AND it.suppressed=0
                ORDER BY t.category, t.name_zh
                """,
                ids,
            ).fetchall()
            for tr in tag_rows:
                tag_map[tr["image_id"]].append(dict(tr))

        for r in rows:
            item = dict(r)
            item["favorite"] = bool(r["favorite"])
            item["albums"] = _parse_albums(r["albums_json"])
            item.pop("albums_json", None)
            item["tags"] = tag_map.get(r["id"], [])
            item["thumb_url"] = f"/api/thumb/{r['id']}"
            item["file_url"] = f"/api/file/{r['id']}"
            items.append(item)

    return {"items": items, "total": total, "page": page, "page_size": page_size}


def get_image(image_id: str) -> dict | None:
    with _connect() as conn:
        row = conn.execute(
            """
            SELECT i.*, COALESCE(s.favorite, 0) AS favorite,
                   COALESCE(s.albums_json, '[]') AS albums_json
            FROM images i
            LEFT JOIN sync_state s ON s.image_id = i.id
            WHERE i.id=?
            """,
            (image_id,),
        ).fetchone()
        if not row:
            return None
        tags = conn.execute(
            """
            SELECT t.id, t.name_zh, t.name_en, t.category, t.color,
                   it.source, it.confidence
            FROM image_tags it
            JOIN tags t ON t.id=it.tag_id
            WHERE it.image_id=? AND it.suppressed=0
            ORDER BY t.category, t.name_zh
            """,
            (image_id,),
        ).fetchall()
        item = dict(row)
        item["favorite"] = bool(row["favorite"])
        item["albums"] = _parse_albums(row["albums_json"])
        item.pop("albums_json", None)
        item["tags"] = [dict(t) for t in tags]
        item["thumb_url"] = f"/api/thumb/{image_id}"
        item["file_url"] = f"/api/file/{image_id}"
        return item


def stats() -> dict:
    with _connect() as conn:
        row = conn.execute(
            "SELECT COUNT(*) AS total, "
            "COALESCE(SUM(tag_status='done'), 0) AS tagged, "
            "COALESCE(SUM(is_r18=1), 0) AS r18, "
            "COALESCE(SUM(media_type='video'), 0) AS videos, "
            "COALESCE(SUM(tag_status='error'), 0) AS errors "
            "FROM images"
        ).fetchone()
        fav_count = conn.execute(
            "SELECT COUNT(*) FROM sync_state s JOIN images i ON i.id = s.image_id WHERE s.favorite=1"
        ).fetchone()[0]
        tag_count = conn.execute("SELECT COUNT(*) FROM tags").fetchone()[0]
        return {**dict(row), "favorites": fav_count, "tags": tag_count}
