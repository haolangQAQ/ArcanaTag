"""Transactions for local tagging jobs and queue entries."""

from __future__ import annotations

from contextlib import closing
import json
import sqlite3
from pathlib import Path
from typing import Any


class QueueStore:
    def __init__(self, path: Path) -> None:
        self.path = path
        self._ready = False

    def _connect(self) -> sqlite3.Connection:
        db = sqlite3.connect(self.path)
        if not self._ready:
            db.executescript("""
                CREATE TABLE IF NOT EXISTS entries (
                    item_id TEXT PRIMARY KEY,
                    value TEXT NOT NULL
                );
                CREATE TABLE IF NOT EXISTS state (
                    key TEXT PRIMARY KEY,
                    value TEXT NOT NULL
                );
                CREATE TABLE IF NOT EXISTS targets (
                    item_id TEXT PRIMARY KEY,
                    outcome TEXT NOT NULL
                );
            """)
            self._ready = True
        return db

    def gallery_page(self, offset: int, limit: int) -> tuple[list[dict[str, Any]], int]:
        """Read a default gallery page while the complete queue is being restored."""
        if not self.path.is_file():
            return [], 0
        with closing(self._connect()) as db:
            db.execute("BEGIN")
            visible = "COALESCE(json_extract(value, '$.trashed_at'), 0) = 0"
            total = db.execute(f"SELECT COUNT(*) FROM entries WHERE {visible}").fetchone()[0]
            page = db.execute(
                f"SELECT value FROM entries WHERE {visible} "
                "ORDER BY COALESCE(json_extract(value, '$.imported_at'), 0) DESC, item_id LIMIT ? OFFSET ?",
                (limit, offset),
            )
            return [json.loads(row[0]) for row in page], total

    def load(self) -> tuple[list[dict[str, Any]], dict[str, Any], dict[str, str]]:
        if not self.path.is_file():
            return [], {}, {}
        with closing(self._connect()) as db:
            entries = [json.loads(value) for (value,) in db.execute("SELECT value FROM entries ORDER BY rowid")]
            state = {key: json.loads(value) for key, value in db.execute("SELECT key, value FROM state")}
            targets = dict(db.execute("SELECT item_id, outcome FROM targets ORDER BY rowid"))
            return entries, state, targets

    def save(
        self,
        *,
        entries: tuple[dict[str, Any], ...] = (),
        removed: tuple[str, ...] = (),
        state: dict[str, Any] | None = None,
        new_targets: list[str] | None = None,
        outcome: tuple[str, str] | None = None,
        clear_queue: bool = False,
    ) -> None:
        with closing(self._connect()) as db, db:
            if clear_queue:
                db.execute("DELETE FROM entries")
            if removed:
                db.executemany("DELETE FROM entries WHERE item_id = ?", ((item_id,) for item_id in removed))
                db.executemany("DELETE FROM targets WHERE item_id = ?", ((item_id,) for item_id in removed))
            db.executemany(
                "INSERT INTO entries VALUES (?, ?) ON CONFLICT(item_id) DO UPDATE SET value = excluded.value",
                ((entry["item_id"], json.dumps(entry, ensure_ascii=False)) for entry in entries),
            )
            if state:
                db.executemany(
                    "INSERT INTO state VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                    ((key, json.dumps(value, ensure_ascii=False)) for key, value in state.items()),
                )
            if new_targets is not None:
                db.execute("DELETE FROM targets")
                db.executemany("INSERT INTO targets VALUES (?, 'pending')", ((item_id,) for item_id in new_targets))
            if outcome is not None:
                item_id, value = outcome
                db.execute("UPDATE targets SET outcome = ? WHERE item_id = ?", (value, item_id))

    def load_meta(self, key: str, default: Any = None) -> Any:
        if not self.path.is_file():
            return default
        with closing(self._connect()) as db:
            row = db.execute("SELECT value FROM state WHERE key = ?", (key,)).fetchone()
            return json.loads(row[0]) if row else default

    def save_meta(self, key: str, value: Any) -> None:
        with closing(self._connect()) as db, db:
            db.execute(
                "INSERT INTO state VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                (key, json.dumps(value, ensure_ascii=False)),
            )
