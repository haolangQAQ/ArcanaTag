import sqlite3
import tempfile
import unittest
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[1]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

import sync_phone


def _create_pc_db(path: Path) -> sqlite3.Connection:
    conn = sqlite3.connect(str(path))
    conn.row_factory = sqlite3.Row
    conn.executescript(
        """
        CREATE TABLE images (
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
        CREATE TABLE tags (
            id TEXT PRIMARY KEY,
            name_zh TEXT NOT NULL UNIQUE,
            name_en TEXT,
            category TEXT,
            color TEXT,
            is_system INTEGER DEFAULT 0
        );
        CREATE TABLE image_tags (
            image_id TEXT NOT NULL,
            tag_id TEXT NOT NULL,
            source TEXT NOT NULL DEFAULT 'auto',
            confidence REAL DEFAULT 0,
            suppressed INTEGER DEFAULT 0,
            created_at REAL,
            PRIMARY KEY (image_id, tag_id)
        );
        """
    )
    sync_phone.ensure_sync_schema(conn)
    return conn


class SyncPhoneTests(unittest.TestCase):
    def test_parse_host(self) -> None:
        self.assertEqual(sync_phone.parse_host("http://192.168.1.10:8766"), ("192.168.1.10", 8766))
        self.assertEqual(sync_phone.parse_host("10.0.0.2"), ("10.0.0.2", 8766))
        with self.assertRaises(SystemExit):
            sync_phone.parse_host("https://192.168.1.10:8766")

    def test_sanitize_filename(self) -> None:
        self.assertEqual(sync_phone.sanitize_filename("../../evil/a.png", "fallback"), "a.png")
        self.assertEqual(sync_phone.sanitize_filename("C:\\bad\\..\\b.jpg\r\n", "fallback"), "b.jpg")
        self.assertEqual(sync_phone.sanitize_filename("..", "fallback"), "fallback")

    def test_merge_tag_sets(self) -> None:
        merged, r18, ts_out, changed = sync_phone.merge_tag_sets(
            {"猫耳"}, False, 1000,
            {"白丝"}, True, 2000,
        )
        self.assertEqual(merged, {"白丝"})
        self.assertTrue(r18)
        self.assertEqual(ts_out, 2000)
        self.assertTrue(changed)

        merged2, r18_2, ts_out_2, changed2 = sync_phone.merge_tag_sets(
            {"A"}, False, 0,
            {"B"}, True, 0,
        )
        self.assertEqual(merged2, {"A", "B"})
        self.assertTrue(r18_2)
        self.assertEqual(ts_out_2, 1)
        self.assertTrue(changed2)

    def test_merge_collections_v1_and_v2(self) -> None:
        # v1 (None) ignores collections
        self.assertEqual(
            sync_phone.merge_collections(True, ["X"], 100, None, None, 0),
            (True, ["X"], 100, False),
        )
        # Newer phone timestamp overrides PC
        fav, albums, cts_out, changed = sync_phone.merge_collections(
            False, ["Old"], 1000,
            True, ["FavAlbum", "Cosplay"], 2000,
        )
        self.assertTrue(fav)
        self.assertEqual(albums, ["Cosplay", "FavAlbum"])
        self.assertEqual(cts_out, 2000)
        self.assertTrue(changed)

        # Newer PC timestamp keeps PC state and bumps cts_out
        fav2, albums2, cts_out2, changed2 = sync_phone.merge_collections(
            True, ["LocalOnly"], 5000,
            False, ["Remote"], 3000,
        )
        self.assertTrue(fav2)
        self.assertEqual(albums2, ["LocalOnly"])
        self.assertEqual(cts_out2, 5001)
        self.assertTrue(changed2)

    def test_schema_tags_and_collections_roundtrip(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            db_path = Path(tmp) / "test.db"
            conn = _create_pc_db(db_path)
            try:
                conn.execute(
                    "INSERT INTO images(id, path, filename) VALUES('img1', 'C:/x/a.png', 'a.png')"
                )
                cache: dict[str, str] = {}
                sync_phone.apply_tags_to_pc(conn, "img1", {"少女", "星空"}, True, 12345, cache)
                sync_phone.apply_collections_to_pc(conn, "img1", True, ["精选", "桌面"], 67890)
                conn.commit()

                self.assertEqual(sync_phone.phone_tags(conn, "img1"), ["少女", "星空"])
                self.assertEqual(sync_phone.pc_timestamp(conn, "img1"), 12345)
                self.assertEqual(sync_phone.pc_collections(conn, "img1"), (True, ["桌面", "精选"], 67890))
            finally:
                conn.close()


if __name__ == "__main__":
    unittest.main()
