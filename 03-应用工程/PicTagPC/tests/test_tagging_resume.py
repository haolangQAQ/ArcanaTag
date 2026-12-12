"""Offline task recovery tests. All media and writable state are temporary."""

from __future__ import annotations

from dataclasses import replace
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from PIL import Image

from PicTagPC import server
from PicTagPC.model_engine import EngineConfig, PicTagEngine, TaggedItemResult


def result_for(path: Path) -> TaggedItemResult:
    return TaggedItemResult(
        file_path=path,
        display_name=path.name,
        media_type="image",
        mime_type="image/png",
        size_bytes=path.stat().st_size,
        width=24,
        height=24,
        duration_ms=None,
        is_animated_gif=False,
        content_hash="sample",
        perceptual_hash="example",
        thumb_jpeg=b"thumbnail",
        tags=["new-auto", "excluded"],
        tag_confidences={"new-auto": 0.9, "excluded": 0.7},
        borderline_tags=[],
        is_r18=True,
        furry_context=False,
        low_confidence=False,
        siglip_vec=b"\x00\xff\x10",
    )


class OfflineEngine:
    def __init__(self, *, fail: bool = False) -> None:
        self.paths: list[Path] = []
        self.options: EngineConfig | None = None
        self.fail = fail

    def run_batch(self, *, paths, config, on_item, **kwargs):
        self.options = config
        for path in paths:
            self.paths.append(path)
            if self.fail:
                on_item(path, None, "invalid image")
            else:
                on_item(path, result_for(path), "")


class TaggingResumeTests(unittest.TestCase):
    def setUp(self) -> None:
        temp = self.enterContext(tempfile.TemporaryDirectory())
        self.root = Path(temp)
        self.db_path = self.root / "queue.sqlite3"
        self.state = server.AppState(self.db_path)
        self.enterContext(patch.object(server, "STATE", self.state))
        self.enterContext(patch.object(server, "THUMBS_DIR", self.root))
        self.enterContext(patch.object(server, "query_gpu_memory_mb", return_value=(0, 0)))

    def add_item(self, name: str, meta: dict | None = None):
        path = self.root / name
        Image.new("RGB", (24, 24), (50, 100, 150)).save(path)
        return server._enqueue_path(path, "ptvault" if meta else "pc_file", meta)

    def wait_for_worker(self) -> None:
        self.assertIsNotNone(server.STATE.worker_thread)
        server.STATE.worker_thread.join(timeout=10)
        self.assertFalse(server.STATE.running)

    def test_reopen_and_resume_keeps_committed_results_and_original_options(self):
        first = self.add_item("first.png")
        second = self.add_item("second.png")
        with self.state.lock:
            self.state.save_job_locked("running", options={"max_tags": 7}, targets=[first.item_id, second.item_id])
        server._save_tagging_outcome(first.item_id, result_for(first.file_path), "")

        restarted = server.AppState(self.db_path)
        self.assertEqual(restarted.job_status, "interrupted")
        self.assertEqual(restarted.job_outcomes, {first.item_id: "success", second.item_id: "pending"})
        self.assertEqual(restarted.queue[first.item_id].siglip_vec, b"\x00\xff\x10")
        restarted.engine = OfflineEngine()
        with patch.object(server, "STATE", restarted):
            self.assertEqual(server.api_tag_resume(), {"started": 1})
            self.wait_for_worker()
        self.assertEqual(restarted.engine.paths, [second.file_path])
        self.assertEqual(restarted.engine.options.max_tags, 7)
        self.assertEqual(server.AppState(self.db_path).job_status, "complete")

    def test_retag_keeps_manual_additions_exclusions_and_rating_across_restart(self):
        item = self.add_item("edited.png", {"tags": ["original", "excluded"], "tagStatus": "done"})
        server.api_patch_item(item.item_id, server.PatchItemRequest(add_tag="my-label", is_r18=False))
        server.api_patch_item(item.item_id, server.PatchItemRequest(remove_tag="excluded"))
        restarted = server.AppState(self.db_path)
        restarted.engine = OfflineEngine()
        with patch.object(server, "STATE", restarted):
            server.api_tag_start(server.TagStartRequest(retag_all=True))
            self.wait_for_worker()
        result = server.AppState(self.db_path).queue[item.item_id]
        self.assertEqual(result.tags, ["original", "my-label", "new-auto"])
        self.assertEqual(result.suppressed_tags, ["excluded"])
        self.assertEqual(result.manual_tags, ["original", "my-label"])
        self.assertFalse(result.is_r18)

    def test_failure_is_persisted_and_only_failed_items_are_retried(self):
        failed = self.add_item("failure.png")
        self.state.engine = OfflineEngine(fail=True)
        server.api_tag_start(server.TagStartRequest())
        self.wait_for_worker()
        restarted = server.AppState(self.db_path)
        self.assertEqual(restarted.job_status, "partial")
        self.assertEqual(restarted.queue[failed.item_id].error, "invalid image")
        restarted.engine = OfflineEngine()
        with patch.object(server, "STATE", restarted):
            pending = self.add_item("pending.png")
            self.assertEqual(server.api_tag_start(server.TagStartRequest(failed_only=True)), {"started": 1})
            self.wait_for_worker()
            progress = server.api_progress()
        self.assertEqual(restarted.engine.paths, [failed.file_path])
        self.assertEqual(restarted.queue[pending.item_id].status, "pending")
        self.assertEqual((progress["succeeded"], progress["failed"], progress["remaining"]), (1, 0, 0))

    def test_removing_items_and_clearing_queue_persists(self):
        first = self.add_item("first.png")
        second = self.add_item("second.png")
        server.api_delete_item(first.item_id)
        self.assertEqual(list(server.AppState(self.db_path).queue), [second.item_id])
        server.api_clear_queue()
        restarted = server.AppState(self.db_path)
        self.assertEqual(restarted.queue, {})
        self.assertEqual(restarted.job_outcomes, {})
        self.assertEqual(restarted.job_status, "idle")

    def test_real_engine_commits_each_result_before_next_item_can_cancel(self):
        first = self.add_item("first.png")
        second = self.add_item("second.png")
        self.state.engine = PicTagEngine()
        with self.state.lock:
            self.state.save_job_locked("running", targets=[first.item_id, second.item_id])
        original = server._save_tagging_outcome

        def save_then_stop(*args):
            original(*args)
            self.state.cancel_event.set()

        offline = replace(
            EngineConfig(),
            use_cl=False, use_camie=False, use_jtp3=False, use_nudenet=False, use_waifu=False,
            use_face_person=False, use_text_ocr=False, use_siglip2=False, use_dinov2=False, use_vlm_fallback=False,
        )
        with (
            patch.object(server, "_save_tagging_outcome", side_effect=save_then_stop),
            patch("PicTagPC.model_engine.query_gpu_memory_mb", return_value=(0, 0)),
        ):
            server._tagging_worker([first.item_id, second.item_id], offline)
        reopened = server.AppState(self.db_path)
        self.assertEqual(reopened.job_status, "stopped")
        self.assertEqual(reopened.job_outcomes, {first.item_id: "success", second.item_id: "pending"})
