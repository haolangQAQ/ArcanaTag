"""Comprehensive unit & API integration tests for ArcanaTag PC v1.0.0."""

from __future__ import annotations

import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from fastapi.testclient import TestClient
from PIL import Image

PROJECT_ROOT = Path(__file__).resolve().parents[2]
if str(PROJECT_ROOT) not in sys.path:
    sys.path.insert(0, str(PROJECT_ROOT))

from PicTagPC.config import APP_VERSION, audit_environment
from PicTagPC.dedup import scan_exact_duplicates, scan_visual_near_duplicates
from PicTagPC.media_utils import compute_normalized_pixel_hash, is_degenerate_phash
from PicTagPC.pinyin_search import matches_query, to_pinyin_initials
from PicTagPC.security import LockManager
from PicTagPC.series import scan_series_clusters
from PicTagPC.server import app
from PicTagPC.translator import (
    clear_cache,
    get_cached_translation,
    get_vault_key,
    list_presets,
    query_balance,
    save_cached_translation,
    set_vault_key,
)


class ArcanaTagPcV1Tests(unittest.TestCase):
    def test_01_env_zero_gpl(self) -> None:
        env = audit_environment()
        self.assertEqual(env["app_version"], APP_VERSION)
        self.assertTrue(env["zero_gpl_compliant"])
        self.assertEqual(env["missing_required_count"], 0)
        keys = {m["key"] for m in env["models"]}
        self.assertIn("arcana_matto", keys)
        self.assertNotIn("camie_tagger_v2", keys)

    def test_02_pinyin_search(self) -> None:
        self.assertEqual(to_pinyin_initials("白毛"), "bm")
        self.assertTrue(matches_query("白毛", "bm"))
        self.assertTrue(matches_query("white_hair", "white"))
        self.assertFalse(matches_query("黑长直", "bm"))

    def test_03_dedup_exact_and_degenerate_guard(self) -> None:
        self.assertTrue(is_degenerate_phash("0000000000000000"))
        self.assertTrue(is_degenerate_phash("ffffffffffffffff"))
        self.assertFalse(is_degenerate_phash("a5a55a5a3c3cc3c3"))

        im = Image.new("RGB", (64, 64), (120, 180, 220))
        px_h = compute_normalized_pixel_hash(im)
        items = [
            {"item_id": "a", "content_hash": "sha1", "pixel_hash": px_h, "width": 64, "height": 64, "size_bytes": 100},
            {"item_id": "b", "content_hash": "sha1", "pixel_hash": px_h, "width": 128, "height": 128, "size_bytes": 200},
            {"item_id": "c", "content_hash": "sha2", "pixel_hash": px_h, "width": 64, "height": 64, "size_bytes": 90},
            {"item_id": "d", "content_hash": "sha3", "pixel_hash": "other", "perceptual_hash": "0000000000000000", "width": 64, "height": 64},
            {"item_id": "e", "content_hash": "sha4", "pixel_hash": "other2", "perceptual_hash": "0000000000000000", "width": 64, "height": 64},
        ]
        exact = scan_exact_duplicates(items)
        self.assertEqual(len(exact), 1)
        self.assertEqual(exact[0]["recommended_keep_id"], "b")
        near = scan_visual_near_duplicates(items, exact_groups=exact)
        self.assertEqual(len(near), 0)

    def test_04_series_clustering(self) -> None:
        items = [
            {"item_id": "1", "display_name": "12345678_p0.jpg", "source_path": "/tmp/12345678_p0.jpg"},
            {"item_id": "2", "display_name": "12345678_p1.jpg", "source_path": "/tmp/12345678_p1.jpg"},
            {"item_id": "3", "display_name": "other.jpg", "source_path": "/tmp/other.jpg"},
        ]
        clusters = scan_series_clusters(items)
        self.assertEqual(len(clusters), 1)
        self.assertEqual(clusters[0]["count"], 2)

    def test_05_translator_presets_vault_and_cache(self) -> None:
        presets = list_presets()
        self.assertEqual(len(presets), 12)
        vault = set_vault_key({}, "deepseek", "sk-ds-123", "https://api.deepseek.com/v1")
        vault = set_vault_key(vault, "minimax", "sk-mm-456", "https://api.minimaxi.com/v1")
        self.assertEqual(get_vault_key(vault, "deepseek"), "sk-ds-123")
        self.assertEqual(get_vault_key(vault, "minimax"), "sk-mm-456")

        save_cached_translation("test_item_cache", {"boxes": [{"box": [0, 0, 10, 10], "translated": "你好"}], "mode": "online"})
        c = get_cached_translation("test_item_cache")
        self.assertIsNotNone(c)
        self.assertTrue(c["cached"])
        clr = clear_cache()
        self.assertGreaterEqual(clr["cleared_files"], 1)

        with patch("httpx.Client") as mock_cli:
            mock_cli.return_value.__enter__.return_value.get.return_value.status_code = 200
            mock_cli.return_value.__enter__.return_value.get.return_value.json.return_value = {
                "is_available": True,
                "balance_infos": [{"total_balance": "42.50", "currency": "CNY"}],
            }
            bal = query_balance("deepseek", "https://api.deepseek.com/v1", "sk-ds-123")
            self.assertTrue(bal["ok"])
            self.assertIn("42.50 CNY", bal["balance_text"])

    def test_06_security_pin_and_decoy(self) -> None:
        lm = LockManager()
        lm.configure("1234", "9999")
        lm.lock()
        self.assertTrue(lm.status()["locked"])
        bad = lm.unlock("0000")
        self.assertFalse(bad["ok"])
        decoy = lm.unlock("9999")
        self.assertTrue(decoy["ok"])
        self.assertTrue(decoy["decoy_active"])
        real = lm.unlock("1234")
        self.assertTrue(real["ok"])
        self.assertFalse(real["decoy_active"])

    def test_07_fastapi_v1_endpoints(self) -> None:
        client = TestClient(app)
        self.assertEqual(client.get("/").status_code, 200)
        self.assertEqual(client.get("/static/styles.css").status_code, 200)
        self.assertEqual(client.get("/static/app.js").status_code, 200)
        self.assertEqual(client.get("/static/pictag_pc.ico").status_code, 200)
        self.assertEqual(client.get("/static/arcanatag-icon.png").status_code, 200)
        self.assertEqual(client.get("/api/env").status_code, 200)
        self.assertEqual(client.get("/api/translate/presets").status_code, 200)
        self.assertEqual(client.get("/api/disclaimer").status_code, 200)
        self.assertEqual(client.post("/api/gallery/query", json={"limit": 10}).status_code, 200)

        # Albums & Smart Albums
        alb = client.post("/api/albums", json={"name": "测试相册"}).json()["album"]
        sa = client.post("/api/smart-albums", json={"name": "智能", "include_tags": ["白毛"]}).json()["smart_album"]
        self.assertEqual(client.delete(f"/api/albums/{alb['id']}").status_code, 200)
        self.assertEqual(client.delete(f"/api/smart-albums/{sa['id']}").status_code, 200)

        # Lock -> 423 -> Decoy -> Unlock -> Disable
        client.post("/api/lock/configure", json={"pin": "1234", "decoy_pin": "9999"})
        client.post("/api/lock/lock")
        self.assertEqual(client.post("/api/gallery/query", json={}).status_code, 423)
        self.assertEqual(client.get("/api/queue").status_code, 423)
        dec = client.post("/api/lock/unlock", json={"pin": "9999"}).json()
        self.assertTrue(dec["decoy_active"])
        self.assertTrue(client.post("/api/gallery/query", json={}).json().get("decoy"))
        self.assertTrue(client.get("/api/queue").json().get("decoy"))
        self.assertTrue(client.post("/api/lock/unlock", json={"pin": "1234"}).json()["ok"])
        client.post("/api/lock/configure", json={"disable": True})


if __name__ == "__main__":
    unittest.main()
