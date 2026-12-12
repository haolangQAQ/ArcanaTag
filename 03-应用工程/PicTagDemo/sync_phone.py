#!/usr/bin/env python3
"""Sync PicTag tags and media with the Android app over the local Wi-Fi network.

Run this on the PC while the Android app shows "Wi-Fi 同步已开启".

Examples:
  python sync_phone.py --host http://192.168.1.5:8766 --token TOKEN sync-tags
  python sync_phone.py --host http://192.168.1.5:8766 --token TOKEN sync-tags --full
  python sync_phone.py --host http://192.168.1.5:8766 --token TOKEN pull HASH --out "C:\\图片\\从手机同步"
  python sync_phone.py --host http://192.168.1.5:8766 --token TOKEN push "C:\\图片\\视频\\a.mp4"
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import http.client
import json
import mimetypes
import os
import shutil
import sqlite3
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent
DEFAULT_DB = BASE_DIR / "data" / "demo.db"
DEFAULT_PULL_DIR = Path(r"C:\图片\从手机同步")
CHUNK = 1024 * 1024


def log(message: str) -> None:
    print(message, flush=True)


def connect(db_path: Path) -> sqlite3.Connection:
    conn = sqlite3.connect(str(db_path), timeout=60)
    conn.row_factory = sqlite3.Row
    conn.execute("PRAGMA busy_timeout=30000")
    conn.execute("PRAGMA journal_mode=WAL")
    return conn


def ensure_sync_schema(conn: sqlite3.Connection) -> None:
    conn.executescript(
        """
        CREATE TABLE IF NOT EXISTS sync_state (
            image_id TEXT PRIMARY KEY,
            content_hash TEXT,
            tags_updated_at INTEGER NOT NULL DEFAULT 0
        );
        CREATE INDEX IF NOT EXISTS idx_sync_state_hash ON sync_state(content_hash);

        CREATE TRIGGER IF NOT EXISTS sync_tags_ai
        AFTER INSERT ON image_tags BEGIN
            INSERT INTO sync_state(image_id, tags_updated_at)
            VALUES(NEW.image_id, CAST(strftime('%s','now') AS INTEGER) * 1000)
            ON CONFLICT(image_id) DO UPDATE SET
                tags_updated_at=excluded.tags_updated_at;
        END;

        CREATE TRIGGER IF NOT EXISTS sync_tags_au
        AFTER UPDATE ON image_tags BEGIN
            INSERT INTO sync_state(image_id, tags_updated_at)
            VALUES(NEW.image_id, CAST(strftime('%s','now') AS INTEGER) * 1000)
            ON CONFLICT(image_id) DO UPDATE SET
                tags_updated_at=excluded.tags_updated_at;
        END;

        CREATE TRIGGER IF NOT EXISTS sync_tags_ad
        AFTER DELETE ON image_tags BEGIN
            INSERT INTO sync_state(image_id, tags_updated_at)
            VALUES(OLD.image_id, CAST(strftime('%s','now') AS INTEGER) * 1000)
            ON CONFLICT(image_id) DO UPDATE SET
                tags_updated_at=excluded.tags_updated_at;
        END;

        CREATE TRIGGER IF NOT EXISTS sync_r18_au
        AFTER UPDATE OF is_r18 ON images BEGIN
            INSERT INTO sync_state(image_id, tags_updated_at)
            VALUES(NEW.id, CAST(strftime('%s','now') AS INTEGER) * 1000)
            ON CONFLICT(image_id) DO UPDATE SET
                tags_updated_at=excluded.tags_updated_at;
        END;
        """
    )
    cols = {row[1] for row in conn.execute("PRAGMA table_info(sync_state)")}
    if "favorite" not in cols:
        conn.execute("ALTER TABLE sync_state ADD COLUMN favorite INTEGER NOT NULL DEFAULT 0")
    if "albums_json" not in cols:
        conn.execute("ALTER TABLE sync_state ADD COLUMN albums_json TEXT NOT NULL DEFAULT '[]'")
    if "collections_updated_at" not in cols:
        conn.execute(
            "ALTER TABLE sync_state ADD COLUMN collections_updated_at INTEGER NOT NULL DEFAULT 0"
        )
    conn.commit()


def parse_host(value: str) -> tuple[str, int]:
    value = value.strip()
    parsed = urllib.parse.urlparse(value if "://" in value else "http://" + value)
    if parsed.scheme not in ("http", ""):
        raise SystemExit("Only http:// is supported for the LAN sync server")
    host = parsed.hostname
    if not host:
        raise SystemExit("Invalid --host")
    return host, parsed.port or 8766


def request_json(
    host: str,
    port: int,
    token: str,
    path: str,
    method: str = "GET",
    payload: dict | None = None,
    timeout: float = 1800,
) -> dict:
    body = None
    headers = {"X-PicTag-Token": token, "Accept": "application/json"}
    if payload is not None:
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        headers["Content-Type"] = "application/json; charset=utf-8"
    request = urllib.request.Request(
        f"http://{host}:{port}{path}",
        data=body,
        headers=headers,
        method=method,
    )
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            data = response.read().decode("utf-8", "replace")
    except urllib.error.HTTPError as exc:
        detail = exc.read().decode("utf-8", "replace")
        raise SystemExit(f"HTTP {exc.code}: {detail}") from exc
    except urllib.error.URLError as exc:
        raise SystemExit(f"Cannot reach the phone: {exc.reason}") from exc
    try:
        return json.loads(data)
    except json.JSONDecodeError as exc:
        raise SystemExit(f"Bad JSON from phone: {data[:300]}") from exc


def hash_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        while True:
            chunk = handle.read(CHUNK)
            if not chunk:
                break
            digest.update(chunk)
    return digest.hexdigest()


def cached_hash(conn: sqlite3.Connection, image_id: str, path: str) -> str | None:
    row = conn.execute(
        "SELECT content_hash FROM sync_state WHERE image_id=?", (image_id,)
    ).fetchone()
    if row and row["content_hash"]:
        return row["content_hash"]
    file_path = Path(path)
    if not file_path.exists():
        return None
    value = hash_file(file_path)
    conn.execute(
        """
        INSERT INTO sync_state(image_id, content_hash)
        VALUES(?, ?)
        ON CONFLICT(image_id) DO UPDATE SET content_hash=excluded.content_hash
        """,
        (image_id, value),
    )
    return value


def phone_tags(conn: sqlite3.Connection, image_id: str) -> list[str]:
    rows = conn.execute(
        """
        SELECT t.name_zh
        FROM image_tags it
        JOIN tags t ON t.id=it.tag_id
        WHERE it.image_id=? AND it.suppressed=0
        ORDER BY t.name_zh
        """,
        (image_id,),
    ).fetchall()
    return [row["name_zh"] for row in rows]


def pc_timestamp(conn: sqlite3.Connection, image_id: str) -> int:
    row = conn.execute(
        "SELECT tags_updated_at FROM sync_state WHERE image_id=?", (image_id,)
    ).fetchone()
    if row:
        return int(row["tags_updated_at"] or 0)
    conn.execute(
        "INSERT INTO sync_state(image_id, tags_updated_at) VALUES(?, 0) "
        "ON CONFLICT(image_id) DO NOTHING",
        (image_id,),
    )
    return 0


def pc_collections(conn: sqlite3.Connection, image_id: str) -> tuple[bool, list[str], int]:
    row = conn.execute(
        "SELECT favorite, albums_json, collections_updated_at FROM sync_state WHERE image_id=?",
        (image_id,),
    ).fetchone()
    if not row:
        return False, [], 0
    try:
        albums = [str(a) for a in json.loads(row["albums_json"] or "[]") if str(a).strip()]
    except (ValueError, TypeError):
        albums = []
    return bool(row["favorite"]), albums, int(row["collections_updated_at"] or 0)


def apply_collections_to_pc(
    conn: sqlite3.Connection,
    image_id: str,
    favorite: bool,
    albums: list[str],
    collections_updated_at: int,
) -> None:
    conn.execute(
        """
        INSERT INTO sync_state(image_id, favorite, albums_json, collections_updated_at)
        VALUES(?, ?, ?, ?)
        ON CONFLICT(image_id) DO UPDATE SET
            favorite=excluded.favorite,
            albums_json=excluded.albums_json,
            collections_updated_at=excluded.collections_updated_at
        """,
        (
            image_id,
            1 if favorite else 0,
            json.dumps(sorted(set(albums)), ensure_ascii=False),
            collections_updated_at,
        ),
    )


def merge_collections(
    pc_fav: bool,
    pc_albums: list[str],
    pc_cts: int,
    phone_fav: bool | None,
    phone_albums: list[str] | None,
    phone_cts: int,
) -> tuple[bool, list[str], int, bool]:
    """Return merged (favorite, albums, phone_cts_out, pc_changed)."""
    if phone_fav is None and phone_albums is None:
        return pc_fav, pc_albums, pc_cts, False
    p_fav = bool(phone_fav) if phone_fav is not None else False
    p_albums = sorted({str(a).strip() for a in (phone_albums or []) if str(a).strip()})
    l_albums = sorted({str(a).strip() for a in pc_albums if str(a).strip()})

    if pc_cts > 0 and phone_cts > 0:
        if phone_cts > pc_cts:
            merged_fav, merged_albums, base_ts = p_fav, p_albums, phone_cts
        elif pc_cts > phone_cts:
            merged_fav, merged_albums, base_ts = pc_fav, l_albums, pc_cts
        else:
            merged_fav = pc_fav or p_fav
            merged_albums = sorted(set(l_albums) | set(p_albums))
            base_ts = pc_cts
    elif phone_cts > 0 and pc_cts == 0:
        merged_fav, merged_albums, base_ts = p_fav, p_albums, phone_cts
    elif pc_cts > 0 and phone_cts == 0:
        merged_fav, merged_albums, base_ts = pc_fav, l_albums, pc_cts
    else:
        merged_fav = pc_fav or p_fav
        merged_albums = sorted(set(l_albums) | set(p_albums))
        base_ts = max(pc_cts, phone_cts)

    differs_from_phone = merged_fav != p_fav or merged_albums != p_albums
    phone_cts_out = base_ts + 1 if differs_from_phone else base_ts
    pc_changed = merged_fav != pc_fav or merged_albums != l_albums or phone_cts_out != pc_cts
    return merged_fav, merged_albums, phone_cts_out, pc_changed


def match_phone_to_pc(
    conn: sqlite3.Connection,
    records: list[dict],
    full_scan: bool,
) -> dict[str, sqlite3.Row]:
    """Return hash -> images row for media that exist on both devices."""
    matched: dict[str, sqlite3.Row] = {}
    remaining = {record["hash"]: record for record in records if record.get("hash")}

    log(f"Phone has {len(remaining)} tagged media record(s). Matching filenames/sizes…")
    for hash_value, record in list(remaining.items()):
        name = record.get("name") or ""
        size = int(record.get("size") or 0)
        if not name:
            continue
        if size > 0:
            rows = conn.execute(
                """
                SELECT * FROM images
                WHERE filename=?
                  AND (bytes IS NULL OR bytes BETWEEN ? AND ?)
                """,
                (name, max(0, size - 128), size + 128),
            ).fetchall()
        else:
            rows = conn.execute(
                "SELECT * FROM images WHERE filename=?",
                (name,),
            ).fetchall()
        for row in rows:
            value = cached_hash(conn, row["id"], row["path"])
            if value == hash_value:
                matched[hash_value] = row
                remaining.pop(hash_value, None)
                break

    if full_scan and remaining:
        log(
            f"{len(remaining)} record(s) did not match by name/size; hashing the "
            "whole PC library (this can take a while)…"
        )
        rows = conn.execute("SELECT * FROM images").fetchall()
        for index, row in enumerate(rows, start=1):
            if not remaining:
                break
            value = cached_hash(conn, row["id"], row["path"])
            if value in remaining:
                matched[value] = row
                remaining.pop(value, None)
            if index % 200 == 0:
                conn.commit()
                log(f"  hashed {index}/{len(rows)}, matched {len(matched)}")
    conn.commit()
    if remaining:
        log(f"Not found on PC: {len(remaining)} phone item(s) (skipped).")
    log(f"Matched {len(matched)} item(s) present on both devices.")
    return matched


def ensure_tag(conn: sqlite3.Connection, name: str, cache: dict[str, str]) -> str:
    if name in cache:
        return cache[name]
    row = conn.execute("SELECT id FROM tags WHERE name_zh=?", (name,)).fetchone()
    if row:
        cache[name] = row["id"]
        return row["id"]
    tag_id = "sync_" + hashlib.sha1(name.encode("utf-8")).hexdigest()[:12]
    conn.execute(
        """
        INSERT INTO tags(id, name_zh, name_en, category, color, is_system)
        VALUES(?, ?, ?, ?, ?, 0)
        ON CONFLICT(id) DO NOTHING
        """,
        (tag_id, name, name, "同步", "#888888"),
    )
    cache[name] = tag_id
    return tag_id


def apply_tags_to_pc(
    conn: sqlite3.Connection,
    image_id: str,
    tags: set[str],
    is_r18: bool,
    timestamp: int,
    tag_cache: dict[str, str],
) -> None:
    conn.execute("DELETE FROM image_tags WHERE image_id=?", (image_id,))
    for name in sorted(tags):
        tag_id = ensure_tag(conn, name, tag_cache)
        conn.execute(
            """
            INSERT OR REPLACE INTO image_tags(
                image_id, tag_id, source, confidence, suppressed, created_at
            ) VALUES(?, ?, 'sync', 1.0, 0, ?)
            """,
            (image_id, tag_id, time.time()),
        )
    conn.execute(
        "UPDATE images SET is_r18=? WHERE id=?",
        (1 if is_r18 else 0, image_id),
    )
    # The triggers above set a fresh timestamp; the explicit value makes both
    # devices converge without a timestamp ping-pong.
    conn.execute(
        "UPDATE sync_state SET tags_updated_at=? WHERE image_id=?",
        (timestamp, image_id),
    )


def merge_tag_sets(
    pc_tags: set[str],
    pc_r18: bool,
    pc_ts: int,
    phone_tags_set: set[str],
    phone_r18: bool,
    phone_ts: int,
) -> tuple[set[str], bool, int, bool]:
    """Return merged tags, R18, the timestamp the phone should receive, changed."""
    if pc_ts > 0 and phone_ts > 0:
        if phone_ts > pc_ts:
            merged = set(phone_tags_set)
            is_r18 = phone_r18
            base_ts = phone_ts
        elif pc_ts > phone_ts:
            merged = set(pc_tags)
            is_r18 = pc_r18
            base_ts = pc_ts
        else:
            merged = pc_tags | phone_tags_set
            is_r18 = pc_r18 or phone_r18
            base_ts = pc_ts
    else:
        merged = pc_tags | phone_tags_set
        is_r18 = pc_r18 or phone_r18
        base_ts = max(pc_ts, phone_ts)

    # If the merged set differs from what the phone currently has, give the PC
    # record a newer timestamp so the phone accepts the result.
    phone_ts_out = base_ts + 1 if (merged != phone_tags_set or is_r18 != phone_r18) else base_ts
    changed = merged != pc_tags or is_r18 != pc_r18
    return merged, is_r18, phone_ts_out, changed


def record_for_pc(
    conn: sqlite3.Connection,
    hash_value: str,
    row: sqlite3.Row,
    tags: set[str],
    is_r18: bool,
    timestamp: int,
    favorite: bool = False,
    albums: list[str] | None = None,
    collections_updated_at: int = 0,
    include_collections: bool = False,
) -> dict:
    item = {
        "hash": hash_value,
        "name": row["filename"],
        "size": int(row["bytes"] or 0),
        "tags": sorted(tags),
        "isR18": bool(is_r18),
        "updatedAt": int(timestamp),
    }
    if include_collections:
        item["favorite"] = bool(favorite)
        item["albums"] = list(albums or [])
        item["collectionsUpdatedAt"] = int(collections_updated_at)
    return item


def sync_tags(args: argparse.Namespace) -> None:
    host, port = parse_host(args.host)
    if not Path(args.db).exists():
        raise SystemExit(f"PC database not found: {args.db}")
    conn = connect(Path(args.db))
    ensure_sync_schema(conn)

    log("Reading phone tags…")
    response = request_json(host, port, args.token, "/api/tags")
    if not response.get("ok"):
        raise SystemExit(f"Phone error: {response}")
    phone_records = response.get("items") or []
    log(f"Phone returned {len(phone_records)} media record(s).")

    if args.limit:
        phone_records = phone_records[: args.limit]

    matched = match_phone_to_pc(conn, phone_records, args.full)
    if not matched:
        log("No media matched on both devices. Import the same files on both first.")
        conn.close()
        return

    tag_cache: dict[str, str] = {}
    pc_records_to_send: list[dict] = []
    phone_by_hash = {record["hash"]: record for record in phone_records}

    log("Merging phone tags and collections into the PC database…")
    supports_v2 = int(response.get("protocolVersion") or 1) >= 2
    for hash_value, row in matched.items():
        phone = phone_by_hash[hash_value]
        local_tags = set(phone_tags(conn, row["id"]))
        local_r18 = bool(row["is_r18"])
        local_ts = pc_timestamp(conn, row["id"])
        remote_tags = set(phone.get("tags") or [])
        remote_r18 = bool(phone.get("isR18"))
        remote_ts = int(phone.get("updatedAt") or 0)

        merged, merged_r18, phone_ts_out, changed = merge_tag_sets(
            local_tags,
            local_r18,
            local_ts,
            remote_tags,
            remote_r18,
            remote_ts,
        )
        if changed or phone_ts_out != local_ts:
            apply_tags_to_pc(
                conn,
                row["id"],
                merged,
                merged_r18,
                phone_ts_out,
                tag_cache,
            )

        local_fav, local_albums, local_cts = pc_collections(conn, row["id"])
        has_remote_collections = supports_v2 or ("favorite" in phone) or ("albums" in phone)
        merged_fav, merged_albums, phone_cts_out, coll_changed = merge_collections(
            local_fav,
            local_albums,
            local_cts,
            phone.get("favorite") if "favorite" in phone else None,
            phone.get("albums") if "albums" in phone else None,
            int(phone.get("collectionsUpdatedAt") or 0),
        )
        if has_remote_collections and coll_changed:
            apply_collections_to_pc(
                conn,
                row["id"],
                merged_fav,
                merged_albums,
                phone_cts_out,
            )

        pc_records_to_send.append(
            record_for_pc(
                conn,
                hash_value,
                row,
                merged,
                merged_r18,
                phone_ts_out,
                favorite=merged_fav,
                albums=merged_albums,
                collections_updated_at=phone_cts_out,
                include_collections=has_remote_collections,
            )
        )
    conn.commit()
    conn.close()

    log(f"Sending {len(pc_records_to_send)} merged record(s) back to the phone…")
    result = request_json(
        host,
        port,
        args.token,
        "/api/tags",
        method="POST",
        payload={"protocolVersion": 2 if supports_v2 else 1, "items": pc_records_to_send},
    )
    log(
        f"Phone merge result: matched={result.get('matched')} "
        f"updated={result.get('updated')} "
        f"collectionsUpdated={result.get('collectionsUpdated', 0)}"
    )
    log("Tag sync finished.")


def sanitize_filename(raw_name: str, fallback: str) -> str:
    cleaned = "".join(ch for ch in (raw_name or "") if ord(ch) >= 32 and ord(ch) != 127)
    cleaned = cleaned.replace("\\", "/").split("/")[-1].lstrip(".").strip()
    if not cleaned or cleaned in (".", ".."):
        return fallback
    return cleaned[:180]


def pull_media(args: argparse.Namespace) -> None:
    host, port = parse_host(args.host)
    hash_value = args.hash.strip().lower()
    out_dir = Path(args.out)
    out_dir.mkdir(parents=True, exist_ok=True)

    url = f"http://{host}:{port}/api/media/{hash_value}"
    request = urllib.request.Request(
        url,
        headers={"X-PicTag-Token": args.token},
        method="GET",
    )
    try:
        response = urllib.request.urlopen(request, timeout=1800)
    except urllib.error.HTTPError as exc:
        raise SystemExit(f"HTTP {exc.code}: {exc.read().decode('utf-8', 'replace')}") from exc
    name_b64 = response.headers.get("X-File-Name-B64")
    if name_b64:
        name = base64.b64decode(name_b64).decode("utf-8", "replace")
    else:
        name = hash_value
    name = sanitize_filename(name, hash_value)
    destination = out_dir / name
    if destination.exists():
        destination = out_dir / f"{destination.stem}_{int(time.time())}{destination.suffix}"
    total = 0
    with destination.open("wb") as handle:
        while True:
            chunk = response.read(CHUNK)
            if not chunk:
                break
            handle.write(chunk)
            total += len(chunk)
            if total % (10 * CHUNK) < CHUNK:
                log(f"  downloaded {total // (1024 * 1024)} MB…")
    log(f"Saved {destination} ({total} bytes)")


def push_media(args: argparse.Namespace) -> None:
    host, port = parse_host(args.host)
    file_path = Path(args.path)
    if not file_path.exists() or not file_path.is_file():
        raise SystemExit(f"File not found: {file_path}")
    size = file_path.stat().st_size
    name = file_path.name
    extension = file_path.suffix.lower()
    mime_by_extension = {
        ".mp4": "video/mp4",
        ".m4v": "video/mp4",
        ".mkv": "video/x-matroska",
        ".webm": "video/webm",
        ".mov": "video/quicktime",
        ".avi": "video/x-msvideo",
        ".jpg": "image/jpeg",
        ".jpeg": "image/jpeg",
        ".png": "image/png",
        ".webp": "image/webp",
        ".gif": "image/gif",
    }
    mime = mime_by_extension.get(extension) or mimetypes.guess_type(name)[0] or "application/octet-stream"
    name_b64 = base64.b64encode(name.encode("utf-8")).decode("ascii")

    connection = http.client.HTTPConnection(host, port, timeout=1800)
    connection.putrequest("POST", "/api/media")
    connection.putheader("X-PicTag-Token", args.token)
    connection.putheader("X-File-Name-B64", name_b64)
    connection.putheader("X-Mime-Type", mime)
    connection.putheader("X-Taken-At", str(int(file_path.stat().st_mtime * 1000)))
    connection.putheader("Content-Length", str(size))
    connection.endheaders()
    with file_path.open("rb") as handle:
        sent = 0
        while True:
            chunk = handle.read(CHUNK)
            if not chunk:
                break
            connection.send(chunk)
            sent += len(chunk)
            if sent % (10 * CHUNK) < CHUNK:
                log(f"  uploaded {sent // (1024 * 1024)} MB / {size // (1024 * 1024)} MB")
    response = connection.getresponse()
    body = response.read().decode("utf-8", "replace")
    connection.close()
    if response.status != 200:
        raise SystemExit(f"HTTP {response.status}: {body}")
    result = json.loads(body)
    log(f"Uploaded {name}; phone hash={result.get('hash')}")


def show_info(args: argparse.Namespace) -> None:
    host, port = parse_host(args.host)
    ping = request_json(host, port, args.token, "/api/ping", timeout=30)
    log(json.dumps(ping, ensure_ascii=False, indent=2))
    tags = request_json(host, port, args.token, "/api/tags", timeout=1800)
    log(json.dumps(
        {
            "ok": tags.get("ok"),
            "protocolVersion": tags.get("protocolVersion", 1),
            "count": tags.get("count"),
            "albums": len(tags.get("albums") or []),
            "device": tags.get("device"),
        },
        ensure_ascii=False,
        indent=2,
    ))


def main() -> None:
    parser = argparse.ArgumentParser(description="PicTag PC ↔ Android LAN sync")
    parser.add_argument("--host", required=True, help="http://PHONE_IP:8766")
    parser.add_argument("--token", required=True, help="pairing token shown in the app")
    parser.add_argument("--db", default=str(DEFAULT_DB), help="PC demo.db path")
    sub = parser.add_subparsers(dest="command", required=True)

    sync_parser = sub.add_parser("sync-tags", help="two-way tag sync")
    sync_parser.add_argument(
        "--full",
        action="store_true",
        help="hash the whole PC library if filename/size matching fails",
    )
    sync_parser.add_argument(
        "--limit",
        type=int,
        default=0,
        help="only inspect the first N phone records (debugging)",
    )
    sync_parser.set_defaults(func=sync_tags)

    pull_parser = sub.add_parser("pull", help="download and decrypt one media file")
    pull_parser.add_argument("hash")
    pull_parser.add_argument("--out", default=str(DEFAULT_PULL_DIR))
    pull_parser.set_defaults(func=pull_media)

    push_parser = sub.add_parser("push", help="upload one file to the phone")
    push_parser.add_argument("path")
    push_parser.set_defaults(func=push_media)

    info_parser = sub.add_parser("info", help="read phone status")
    info_parser.set_defaults(func=show_info)

    args = parser.parse_args()
    args.token = args.token.strip()
    args.func(args)


if __name__ == "__main__":
    main()
