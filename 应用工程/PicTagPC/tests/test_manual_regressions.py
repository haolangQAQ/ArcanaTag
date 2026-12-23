import shutil
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import numpy as np
from fastapi import FastAPI
from fastapi.testclient import TestClient
from PIL import Image, PngImagePlugin

from PicTagPC import usb_sync, v1_routes
from PicTagPC.dedup import backfill_missing_pixel_hashes, has_direct_exact_evidence, scan_exact_duplicates
from PicTagPC.model_engine import EngineConfig, PicTagEngine
from PicTagPC.server import AppState, QueueItem
from PicTagPC.taxonomy_mapper import TagRule, TaxonomyMapper


class ManualRegressions(unittest.TestCase):
    def test_shared_exact_queries_and_exclusions(self):
        import json
        from PicTagPC.config import TAXONOMY_PATH
        from PicTagPC.concept_search import normalize, parse_query

        path = TAXONOMY_PATH.parents[2] / "test" / "resources" / "search_replay_v1.json"
        replay = json.loads(path.read_text(encoding="utf8"))
        self.assertEqual(len(replay["equivalent"]), 100)
        self.assertEqual(len(replay["combined"]), 50)
        for group in replay["equivalent"]:
            queries = [parse_query(text) for text in group["phrases"]]
            for query in queries:
                self.assertEqual(query, queries[0], group["id"])
                self.assertEqual(len(query), 1)
                self.assertIn(normalize(group["id"]), query[0].values)
        for row in replay["combined"]:
            positive, negative = parse_query(row["query"])
            self.assertFalse(positive.negative)
            self.assertTrue(negative.negative)
            self.assertIn(normalize(row["expected"]), positive.values)
            self.assertIn(normalize(row["forbidden"]), negative.values)
            self.assertNotIn(normalize(row["forbidden"]), positive.values)

    def test_hotfix9_chinese_compounds_and_directed_children(self):
        from PicTagPC.concept_search import normalize, parse_query
        self.assertEqual(parse_query("白发 眼镜 黑丝"), parse_query("白毛戴着眼镜穿着黑色丝袜"))
        self.assertEqual(parse_query("玩乳頭"), parse_query("玩弄乳头"))
        self.assertIn(normalize("nipple_pull"), parse_query("乳头")[0].narrower)
        self.assertNotIn("nipples", parse_query("捏乳头")[0].values)

    def test_count_conflicts_and_weighted_timeline(self):
        from PicTagPC.taxonomy_mapper import dominant_count, resolve_counts
        from PicTagPC.server import _visible_moments

        scores = {"no_humans": .74, "solo": .87, "e621_duo": .72, "1boy": .9, "1girl": .67, "glasses": .85}
        self.assertEqual(set(scores) - resolve_counts(scores), {"solo", "1boy", "glasses"})
        moments = [{"id": "solo", "ms": 0}, {"id": "e621_duo", "ms": 500}]
        self.assertEqual(dominant_count(moments, 1000), "e621_duo")
        self.assertEqual(_visible_moments(moments, {"solo"}, []), moments)
        self.assertEqual(_visible_moments(moments, {"solo"}, ["双人"]), moments[:1])

    def test_scene_sampling_keeps_the_tail(self):
        from PicTagPC.media_utils import _scene_samples
        from unittest.mock import Mock

        cap = Mock()
        cap.read.side_effect = [(True, np.full((24, 32, 3), 45 if i < 7 else 180, np.uint8)) for i in range(10)]
        self.assertEqual(_scene_samples(cap, [0, 30, 60, 90]), [0, 30, 60, 70, 90])

    def test_full_resolution_exact_evidence_and_replacement(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            a, b, c, duplicate = [root / f"{name}.png" for name in ("a", "b", "c", "duplicate")]
            image = Image.new("RGB", (2048, 2048), (128, 128, 128))
            image.save(a)
            info = PngImagePlugin.PngInfo()
            info.add_text("note", "same RGBA")
            image.save(c, pnginfo=info)
            shutil.copyfile(a, duplicate)
            image.putpixel((1000, 1000), (129, 128, 128))
            image.save(b)
            fake = dict(tags=[], tag_scores={}, is_r18=False, aesthetic_score=1.0,
                        emb_sem=[0.0] * 768, emb_vis=[0.0] * 1024, char_emb=None,
                        nsfw_score=0.0, engine_id="fixture")
            with patch("PicTagPC.arcana_engine.ArcanaVisualEngine.infer_images", return_value=fake):
                results = PicTagEngine()._run_arcana_batch([a, b, c, duplicate], EngineConfig(), None, None, None)
            self.assertEqual(len(results), 4)
            rows = []
            for index, result in enumerate(results):
                rows.append(dict(
                    item_id=str(index), source_path=str(result.file_path), media_type="image",
                    content_hash=result.content_hash, pixel_hash=result.pixel_hash,
                    pixel_hash_algorithm=result.pixel_hash_algorithm, pixel_hash_version=result.pixel_hash_version,
                    pixel_hash_content_hash=result.pixel_hash_content_hash, source_revision=result.source_revision,
                ))
            self.assertNotEqual(rows[0]["pixel_hash"], rows[1]["pixel_hash"])
            self.assertEqual(scan_exact_duplicates(rows[:2]), [])
            expected = scan_exact_duplicates(rows)
            self.assertEqual([group["kind"] for group in expected],
                             ["BYTE_IDENTICAL", "NORMALIZED_PIXEL_IDENTICAL"])
            self.assertTrue(has_direct_exact_evidence(rows[0], rows[2], "NORMALIZED_PIXEL_IDENTICAL"))
            legacy = [{**row, "pixel_hash_version": 0} for row in rows[:3]]
            self.assertEqual(scan_exact_duplicates(legacy), [])
            self.assertEqual(backfill_missing_pixel_hashes(legacy), 3)
            self.assertEqual(len(scan_exact_duplicates(legacy)), 1)
            shutil.copyfile(b, c)
            self.assertFalse(has_direct_exact_evidence(rows[0], rows[2], "NORMALIZED_PIXEL_IDENTICAL"))
            self.assertFalse(has_direct_exact_evidence(rows[0], rows[3], "VISUAL_NEAR"))

    def test_full_tag_count_after_confidence_threshold(self):
        mapper = TaxonomyMapper.__new__(TaxonomyMapper)
        mapper.defs = [
            TagRule(id=f"fixture_{i}", zh=f"样本{i}", en=f"fixture_{i}", category="通用",
                    rules=((f"fixture_{i}",),), threshold=0.5,
                    exclude_tags=(), exclude_threshold=0.4, filename_keywords=())
            for i in range(148)
        ]
        mapper.by_id = {rule.id: rule for rule in mapper.defs}
        for count in (0, 1, 34, 35, 36, 37, 64, 65, 100, 147):
            scores = {f"fixture_{i}": 0.99 for i in range(count)}
            scores["fixture_147"] = 0.05
            result = mapper.map_scores(scores, max_tags=1)
            self.assertEqual(len(result.tags), count)
            self.assertEqual(len(result.concepts), count)
        self.assertIn("样本146", result.tags)
        self.assertNotIn("样本147", result.tags)
        self.assertEqual(mapper.map_scores({}).tags, [])

    def test_all_503_lexical_hits_with_missing_vectors_and_exclusions(self):
        with tempfile.TemporaryDirectory() as directory:
            state = AppState(Path(directory) / "gallery.sqlite")
            for i in range(506):
                tags = ["黑丝" if i % 2 else "黑色丝袜"]
                if i >= 503:
                    tags.append("眼镜")
                identifier = f"fixture-{i:04d}"
                state.queue[identifier] = QueueItem(
                    item_id=identifier, file_path=Path(directory) / f"{identifier}.png",
                    display_name=identifier, source_kind="local", album_name="fixture", tags=tags,
                    media_type="image", mime_type="image/png", size_bytes=0,
                )
            with patch.multiple(v1_routes, _LOCK_MANAGER=None, _MAGO_ENCODER=None, _DEPTH_ESTIMATOR=None):
                app = FastAPI()
                v1_routes.attach_v1_routes(app, state)
                with TestClient(app) as client, patch.object(v1_routes._MAGO_ENCODER, "encode_query", return_value=None):
                    pages = []
                    for alias in ("黑丝", "黑色丝袜", "黑絲襪"):
                        offset = 0
                        ids = []
                        while offset is not None:
                            response = client.post("/api/gallery/query", json=dict(
                                search=f"{alias} 排除眼镜", semantic_query=alias,
                                offset=offset, limit=60,
                            ))
                            self.assertEqual(response.status_code, 200, response.text)
                            page = response.json()
                            self.assertEqual(page["total"], 503)
                            ids.extend(item["item_id"] for item in page["items"])
                            offset = page["next_offset"]
                        self.assertEqual(len(set(ids)), 503)
                        pages.append(ids)
                    self.assertEqual(pages[0], pages[1])
                    self.assertEqual(pages[0], pages[2])

    def test_local_alias_is_persistent_reversible_and_does_not_replace_builtin_names(self):
        with tempfile.TemporaryDirectory() as directory:
            state = AppState(Path(directory) / "alias.sqlite")
            state.queue["single"] = QueueItem(
                item_id="single", file_path=Path(directory) / "a.png", display_name="a.png",
                source_kind="local", album_name="", tags=["黑丝"], media_type="image",
                mime_type="image/png", size_bytes=0,
            )
            app = FastAPI()
            v1_routes.attach_v1_routes(app, state)
            with TestClient(app) as client:
                alias = "测试别称一号"
                url = "/api/tags/aliases"
                query = "/api/gallery/query"
                payload = {"alias": alias, "target": "black_pantyhose"}
                self.assertEqual(client.post(query, json={"search": alias}).json()["total"], 0)
                self.assertEqual(client.post(url, json=payload).status_code, 200)
                self.assertEqual(client.get(url).json()["aliases"][alias], payload["target"])
                self.assertEqual(client.post(query, json={"search": alias}).json()["total"], 1)
                self.assertEqual(client.post(query, json={"search": "黑丝 排除" + alias}).json()["total"], 0)
                self.assertEqual(client.post(url, json={**payload, "alias": "眼镜"}).status_code, 400)
                self.assertEqual(client.post(url, json={"alias": alias}).json()["aliases"], {})
                self.assertEqual(client.post(query, json={"search": alias}).json()["total"], 0)

    def test_detail_edits_keep_evidence_and_restore_machine_rating(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "queue.sqlite"
            state = AppState(path)
            item = QueueItem(
                item_id="entry", file_path=Path(directory) / "entry.png", display_name="entry",
                source_kind="local", album_name="fixture", media_type="image", mime_type="image/png",
                size_bytes=0, tags=["黑丝", "眼镜"], model_r18=True, is_r18=True,
                concepts=[{"id": "black_pantyhose", "name": "黑丝", "source": "auto", "score": 0.94}],
            )
            state.save_item_locked(item)
            app = FastAPI()
            v1_routes.attach_v1_routes(app, state)
            with TestClient(app) as client:
                result = client.post("/api/gallery/query", json={}).json()["items"][0]
                self.assertIn("黑丝", result["tag_groups"]["appearance"])
                url = "/api/items/entry/update"
                first = client.post(url, json={"tags": ["黑丝", "眼镜", "自定义"], "is_r18": False})
                self.assertEqual(first.json()["item"]["manual_tags"], ["自定义"])
                second = client.post(url, json={"suppress_tag": "黑丝", "reset_rating": True}).json()["item"]
                self.assertTrue(second["is_r18"])
                self.assertIsNone(second["manual_r18"])
                self.assertEqual(second["manual_tags"], ["自定义"])
                self.assertEqual(second["tags"], ["眼镜", "自定义"])
            restored = AppState(path).queue[item.item_id]
            self.assertEqual(restored.suppressed_tags, ["黑丝"])
            self.assertEqual(restored.manual_tags, ["自定义"])

    def test_usb_state_sequence_excludes_network_and_simulators(self):
        seq = ["", "ABC unauthorized", "ABC device usb:1-2", "ABC offline", "ABC device usb:1-2"]
        replays = [
            (0, f"* daemon started successfully *\nList of devices attached\n{line}\nemulator-5554 device\n192.0.2.1:5555 device\n", "")
            for line in seq
        ]
        with patch.object(usb_sync, "_run_adb", side_effect=replays):
            observed = [[device.state for device in usb_sync.list_usb_devices(strict=True)] for _ in seq]
        self.assertEqual(observed, [[], ["unauthorized"], ["device"], ["offline"], ["device"]])

    def test_usb_timeout_and_adb_failure_are_distinct_from_empty_list(self):
        import subprocess
        from fastapi import HTTPException
        from PicTagPC.server import api_usb_devices

        replies = [
            subprocess.TimeoutExpired("adb", 10),
            (1, "", "failed"),
            (0, "invalid output", ""),
            (0, "List of devices attached\n", ""),
        ]
        with patch.object(usb_sync, "_run_adb", side_effect=replies):
            for status in (504, 503, 503):
                with self.assertRaises(HTTPException) as failure:
                    api_usb_devices()
                self.assertEqual(failure.exception.status_code, status)
            self.assertEqual(api_usb_devices(), {"devices": []})

    def test_adb_discovery_selection_and_reconnect(self):
        with tempfile.TemporaryDirectory() as root:
            first = Path(root) / "中文路径" / "adb.exe"
            second = Path(root) / "adb.exe"
            first.parent.mkdir()
            first.touch()
            second.touch()
            candidates = [("项目自带", first), ("PATH", second)]
            with patch.object(usb_sync, "adb_candidates", return_value=candidates), \
                    patch.object(usb_sync, "_chosen_adb", None), \
                    patch.object(usb_sync, "_probe_adb", return_value=True):
                self.assertEqual(len(usb_sync.adb_path_options()["paths"]), 2)
                usb_sync.select_adb_path(str(first))
                self.assertEqual(usb_sync._adb_executable(), str(first))
                first.unlink()
                with self.assertRaises(OSError):
                    usb_sync._adb_executable()
                usb_sync.select_adb_path(str(second))
                self.assertEqual(usb_sync._adb_executable(), str(second))
                with self.assertRaises(ValueError):
                    usb_sync.select_adb_path("unlisted")
        lines = "List of devices attached\nA device usb:1-2\nB no permissions\nC device usb:2-2\n"
        with patch.object(usb_sync, "_run_adb", return_value=(0, lines, "")):
            usb_sync.require_usb_device("C")
            with self.assertRaisesRegex(OSError, "无权"):
                usb_sync.require_usb_device("B")
            with self.assertRaisesRegex(OSError, "断开"):
                usb_sync.require_usb_device("D")

    def test_late_scene_is_searchable_after_archive_and_queue_roundtrip(self):
        from PicTagPC import server
        from PicTagPC.media_utils import decode_scene_vectors, encode_scene_vectors
        from PicTagPC.ptvault_codec import VaultItemRecord, pack_ptvault

        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            media = root / "clip.mp4"
            media.write_bytes(bytes((1, 2, 3)))
            state = AppState(root / "state.sqlite")
            axes = np.eye(6, 768, dtype=np.float32)
            packed = encode_scene_vectors([i * 900 for i in range(6)], axes)
            self.assertEqual(len(decode_scene_vectors(packed, 5000)), 4)
            self.assertEqual(decode_scene_vectors(packed, 4000), [])
            self.assertEqual(decode_scene_vectors(packed[:-1]), [])
            tags = [f"样本{i}" for i in range(1, 148)]
            record = VaultItemRecord(
                "m_1", media, media.name, "video/mp4", "video", 3, 10, 10, duration_ms=5000,
                tags=tags, manual_tags=[tags[-1]], manual_r18=False, engine_id="arcana-matto-v1-448",
                siglip_vec=axes[0].astype("<f2").tobytes(), scene_vectors=packed,
            )
            archive = root / "test.ptvault"
            pack_ptvault([record], archive, "fixture-password", pbkdf2_iterations=4000)
            with patch.multiple(server, STATE=state, UNPACKED_VAULT_DIR=root / "vault"):
                server._load_ptvault_into_queue(archive, "fixture-password")
                server._load_ptvault_into_queue(archive, "fixture-password")
            self.assertEqual(len(state.queue), 1)
            item = QueueItem.from_storage(next(iter(state.queue.values())).to_storage())
            self.assertEqual(item.tags, tags)
            self.assertEqual(item.manual_tags, [tags[-1]])
            self.assertIs(item.manual_r18, False)
            self.assertEqual(item.scene_vectors, packed)
            self.assertEqual(item.siglip_vec, record.siglip_vec)
            app = FastAPI()
            v1_routes.attach_v1_routes(app, state)
            with TestClient(app) as client, patch.object(v1_routes._MAGO_ENCODER, "encode_query", return_value=axes[-1]):
                result = client.post("/api/gallery/query", json={"semantic_query": "scene search"}).json()
                self.assertEqual(result["total"], 1)
                self.assertEqual(result["items"][0]["semantic_match_ms"], 4500)
                self.assertEqual(result["items"][0]["match_kind"], "semantic")

    def test_matching_dimension_alone_does_not_make_a_compatible_vector(self):
        with tempfile.TemporaryDirectory() as directory:
            state = AppState(Path(directory) / "gallery.sqlite")
            good = np.ones(768, dtype="<f2").tobytes()
            engine = "arcana-matto-v1-448"
            examples = [
                (engine, np.ones(512, dtype="<f2").tobytes()),
                (engine + "-incompatible", good),
                (engine, np.zeros(768, dtype="<f2").tobytes()),
                (engine, np.full(768, np.nan, dtype="<f2").tobytes()),
                (engine, good),
            ]
            for i, (name, vector) in enumerate(examples):
                key = str(i)
                state.queue[key] = QueueItem(
                    item_id=key, file_path=Path(directory) / key, display_name=key, source_kind="local",
                    album_name="sample", tags=["黑丝"] if i == 0 else [], media_type="image",
                    mime_type="image/png", size_bytes=0, siglip_vec=vector, engine_id=name,
                )
            app = FastAPI()
            v1_routes.attach_v1_routes(app, state)
            with TestClient(app) as client, patch.object(v1_routes._MAGO_ENCODER, "encode_query", return_value=np.ones(768)):
                result = client.post("/api/gallery/query", json={"search": "黑丝", "semantic_query": "黑丝"}).json()
                self.assertEqual(result["missing_embeddings"], 4)
                self.assertEqual([i["item_id"] for i in result["items"]], ["0", "4"])
                self.assertEqual(result["matches"], {"exact": 1, "narrower": 0, "semantic": 1})
