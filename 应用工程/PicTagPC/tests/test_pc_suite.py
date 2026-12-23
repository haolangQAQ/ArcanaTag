"""End-to-end verification suite for PicTagPC (CUDA GPU models, codecs, ADB, and API)."""

from __future__ import annotations

import os
import re
import struct
import sys
import tempfile
import time
import unittest
from unittest.mock import patch
from pathlib import Path

import cv2
import numpy as np
from PIL import Image, ImageDraw

PROJECT_ROOT = Path(__file__).resolve().parents[2]
if str(PROJECT_ROOT) not in sys.path:
    sys.path.insert(0, str(PROJECT_ROOT))

from PicTagPC.config import MODELS_DIR, audit_environment, ensure_cuda_dlls
from PicTagPC.media_utils import compute_perceptual_hash, encode_float16_vector
from PicTagPC.model_engine import EngineConfig, PicTagEngine
from PicTagPC.ptvault_codec import PTVB_MAGIC, VaultCodecError, VaultItemRecord, pack_ptvault, unpack_ptvault
from PicTagPC.server import STATE, app
from PicTagPC.usb_sync import list_usb_devices

ASCII_RE = re.compile(r"^[A-Za-z0-9 _-]+$")


class PicTagPcSuiteTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        ensure_cuda_dlls()
        cls.tmp = tempfile.TemporaryDirectory()
        cls.tmp_dir = Path(cls.tmp.name)

        # 1. Synthetic anime-style artwork sample
        cls.art_path = cls.tmp_dir / "sample_art.jpg"
        im1 = Image.new("RGB", (320, 320), (200, 60, 80))
        ImageDraw.Draw(im1).ellipse((80, 60, 240, 220), fill=(250, 220, 190))
        im1.save(cls.art_path, quality=92)

        # 2. Second artwork with text
        cls.text_img_path = cls.tmp_dir / "sample_text.jpg"
        im2 = Image.new("RGB", (400, 240), (245, 245, 245))
        ImageDraw.Draw(im2).text((30, 80), "HELLO ARCANATAG 2026", fill=(10, 10, 10))
        im2.save(cls.text_img_path, quality=90)

        # 3. Animated 3-frame GIF (exercises multi-frame GIF extraction + auto '动图' tag)
        cls.gif_path = cls.tmp_dir / "sample_anim.gif"
        base = Image.open(cls.art_path).convert("RGB").resize((240, 240))
        frames = [base]
        for shift in (35, 70):
            f = base.copy()
            d = ImageDraw.Draw(f)
            d.rectangle((shift, shift, shift + 50, shift + 50), fill=(255, 220, 40))
            frames.append(f)
        frames[0].save(cls.gif_path, save_all=True, append_images=frames[1:], duration=120, loop=0)

        # 4. Short MP4 video (exercises OpenCV keyframe extraction + edge-energy cover)
        cls.mp4_path = cls.tmp_dir / "sample_clip.mp4"
        fourcc = cv2.VideoWriter_fourcc(*"mp4v")
        vw = cv2.VideoWriter(str(cls.mp4_path), fourcc, 5.0, (240, 240))
        arr0 = cv2.cvtColor(np.asarray(base), cv2.COLOR_RGB2BGR)
        for k in range(10):
            fr = arr0.copy()
            cv2.circle(fr, (30 + k * 15, 120), 18, (40, 200, 255), -1)
            vw.write(fr)
        vw.release()

    @classmethod
    def tearDownClass(cls) -> None:
        cls.tmp.cleanup()

    def test_01_environment_and_models_ready(self) -> None:
        env = audit_environment()
        self.assertTrue(env["zero_gpl_compliant"])
        self.assertEqual(env["missing_required_count"], 0, f"Missing models: {env['models']}")
        self.assertTrue(env["taxonomy_ok"])
        print(f"[Audit] GPU={env['gpu_name']}, ORT={env['ort_version']}, Models={env['models_total_gb']} GB")

    def test_02_full_3stage_gpu_pipeline_e2e(self) -> None:
        engine = PicTagEngine()
        logs: list[str] = []
        t0 = time.perf_counter()
        results = engine.run_batch(
            [self.art_path, self.text_img_path, self.gif_path, self.mp4_path],
            config=EngineConfig(
                use_cl=True,
                use_camie=True,
                use_jtp3=True,
                use_nudenet=True,
                use_waifu=True,
                use_face_person=True,
                use_text_ocr=True,
                use_siglip2=True,
                use_dinov2=True,
                use_vlm_fallback=True,
                long_image_crops=True,
                sensitivity="RICH",
                max_tags=34,
            ),
            on_progress=lambda st, d, tot, cur, vram, msg: logs.append(f"{st}: {msg}") if msg else None,
        )
        elapsed = time.perf_counter() - t0
        self.assertEqual(len(results), 4)
        self.assertLess(engine.peak_vram_mb, 6500, f"VRAM peak exceeded safe 8GB envelope: {engine.peak_vram_mb} MB")

        art_res, txt_res, gif_res, vid_res = results
        print(f"[E2E] 4 items (img, ocr-img, gif, mp4) in {elapsed:.2f}s | Peak VRAM={engine.peak_vram_mb} MB")
        print(f"  art tags ({len(art_res.tags)}): {art_res.tags}")
        print(f"  art aux: r18={art_res.is_r18}, aes={art_res.aesthetic_score}, faces={art_res.face_count}, persons={art_res.person_count}")
        print(f"  ocr snippet: {txt_res.ocr_text[:120]}")
        print(f"  gif tags: {gif_res.tags}")
        print(f"  vid tags: {vid_res.tags}")

        for r in results:
            self.assertGreaterEqual(len(r.tags), 1)
            for tag in r.tags:
                self.assertFalse(ASCII_RE.match(tag), f"Unexpected non-Chinese tag: {tag}")
            self.assertEqual(len(r.siglip_vec), 768 * 2)
            self.assertEqual(len(r.dinov2_vec), 1024 * 2)
            self.assertEqual(len(r.block_hash), 76)
            self.assertEqual(len(r.perceptual_hash), 16)
            self.assertEqual(len(r.pixel_hash), 64 if r.media_type == "image" and not r.is_animated_gif else 0)
            self.assertGreaterEqual(r.aesthetic_score, 1.0)
            self.assertLessEqual(r.aesthetic_score, 10.0)
            vec = np.frombuffer(r.siglip_vec, dtype="<f2").astype(np.float32)
            self.assertAlmostEqual(float(np.linalg.norm(vec)), 1.0, delta=0.02)

        self.assertIn("动图", gif_res.tags)
        self.assertTrue(gif_res.is_animated_gif)
        self.assertEqual(vid_res.media_type, "video")
        from PicTagPC.media_utils import decode_scene_vectors
        self.assertTrue(decode_scene_vectors(gif_res.scene_vectors, gif_res.duration_ms))
        self.assertTrue(decode_scene_vectors(vid_res.scene_vectors, vid_res.duration_ms))
        self.assertFalse(art_res.scene_vectors)

        from PicTagPC.arcana_engine import ArcanaMagoTextEncoder, DepthEstimator

        mago = ArcanaMagoTextEncoder()
        if mago.is_available():
            qvec = mago.encode_query("红发少女")
            self.assertIsNotNone(qvec)
            self.assertEqual(qvec.shape, (768,))
            self.assertAlmostEqual(float(np.linalg.norm(qvec)), 1.0, delta=0.02)

        depth = DepthEstimator()
        if depth.is_available():
            png = depth.get_or_create_depth_png("test_suite_art", self.art_path)
            self.assertTrue(png.startswith(b"\x89PNG"))

    def test_rating_peak_samples_adjacent_frames_once(self) -> None:
        from PicTagPC.media_utils import rating_neighbors

        self.assertEqual([ms for ms, _ in rating_neighbors(self.gif_path, 120, [120])], [0, 240])
        self.assertEqual(rating_neighbors(self.gif_path, 120, [0, 120, 240]), [])
        self.assertEqual([ms for ms, _ in rating_neighbors(self.mp4_path, 800, [800])], [600, 1000])
        self.assertEqual(rating_neighbors(self.mp4_path, 800, [600, 800, 1000]), [])

    def test_03_ptvault_codec_parity_and_tamper_checks(self) -> None:
        out_vault = self.tmp_dir / "test_bundle.ptvault"
        vec = encode_float16_vector(np.ones(768, dtype=np.float32))
        ph = compute_perceptual_hash(Image.open(self.art_path))
        thumb = self.art_path.read_bytes()[:4096]
        rec = VaultItemRecord(
            entry_key="m_42",
            media_path=self.art_path,
            display_name="red_furry_art.jpg",
            mime_type="image/jpeg",
            media_type="image",
            size_bytes=self.art_path.stat().st_size,
            width=472,
            height=420,
            is_r18=True,
            favorite=True,
            tags=["红头发", "兽人男性", "束缚"],
            suppressed_tags=["不需要的标签"],
            content_hash="a" * 64,
            perceptual_hash=ph,
            thumb_jpeg=thumb,
            siglip_vec=vec,
            aesthetic_score=7.5,
        )
        pack_ptvault(
            [rec],
            out_vault,
            "pictag-pass-2026",
            favorite_tags=["兽人男性"],
            albums=[{"name": "测试相册", "createdAt": 1000, "sortMode": "natural", "coverEntryKey": "m_42", "members": ["m_42"]}],
            pbkdf2_iterations=4000,
        )
        raw_head = out_vault.read_bytes()[:29]
        magic, ver, iters, _, chunk_sz = struct.unpack(">4sBI16sI", raw_head)
        self.assertEqual(magic, PTVB_MAGIC)
        self.assertEqual(ver, 1)
        self.assertEqual(iters, 4000)
        self.assertEqual(chunk_sz, 524288)

        # Wrong password must raise VaultCodecError
        with self.assertRaises(VaultCodecError):
            unpack_ptvault(out_vault, "wrong-password", self.tmp_dir / "bad_out")

        # Truncated archive must raise VaultCodecError
        trunc = self.tmp_dir / "truncated.ptvault"
        trunc.write_bytes(out_vault.read_bytes()[:-20])
        with self.assertRaises(VaultCodecError):
            unpack_ptvault(trunc, "pictag-pass-2026", self.tmp_dir / "trunc_out")

        # Valid unpack restores exact bytes + metadata
        res = unpack_ptvault(out_vault, "pictag-pass-2026", self.tmp_dir / "good_out")
        self.assertEqual(len(res["items"]), 1)
        meta = res["items"][0]["meta"]
        self.assertEqual(meta["tags"], ["红头发", "兽人男性", "束缚"])
        self.assertEqual(meta["suppressedTags"], ["不需要的标签"])
        self.assertEqual(res["manifest"]["albums"][0]["name"], "测试相册")
        self.assertEqual(res["items"][0]["local_path"].read_bytes(), self.art_path.read_bytes())

    def test_04_fastapi_server_and_usb_sync_export(self) -> None:
        from fastapi.testclient import TestClient

        with STATE.lock:
            STATE.queue.clear()

        client = TestClient(app)
        self.assertEqual(client.get("/").status_code, 200)
        self.assertEqual(client.get("/api/health").json(), {"status": "ok"})
        st = client.get("/api/status").json()
        self.assertTrue(st["env"]["cuda_available"])
        # ADB device listing works safely even with 0 physical phones plugged
        with patch("PicTagPC.usb_sync._run_adb", return_value=(0, "List of devices attached\n", "")):
            usb_res = client.get("/api/usb/devices")
            self.assertEqual(list_usb_devices(), [])
        self.assertEqual(usb_res.status_code, 200)
        self.assertEqual(usb_res.json()["devices"], [])

        # Add media files via API
        add_res = client.post("/api/pick/files", json={"paths": [str(self.art_path)]})
        self.assertEqual(add_res.status_code, 200)
        self.assertEqual(add_res.json()["added"], 1)

        q = client.get("/api/queue").json()["items"]
        self.assertEqual(len(q), 1)
        iid = q[0]["item_id"]

        # Thumbnail on-demand works
        t_resp = client.get(f"/api/thumb/{iid}")
        self.assertEqual(t_resp.status_code, 200)
        self.assertTrue(t_resp.content.startswith(b"\xff\xd8"))

        # Run real lightweight GPU tagging through server API (using CL + NudeNet for fast API E2E)
        start_resp = client.post(
            "/api/tag/start",
            json={
                "use_cl": True,
                "use_camie": False,
                "use_jtp3": False,
                "use_nudenet": True,
                "use_waifu": False,
                "use_face_person": False,
                "use_text_ocr": False,
                "use_siglip2": True,
                "use_dinov2": False,
                "use_vlm_fallback": False,
                "max_tags": 24,
            },
        )
        self.assertEqual(start_resp.status_code, 200)
        for _ in range(120):
            prog = client.get("/api/progress").json()
            if not prog["running"]:
                break
            time.sleep(0.25)
        self.assertFalse(prog["running"])
        self.assertEqual(prog["last_error"], "")

        q_after = client.get("/api/queue").json()["items"]
        self.assertEqual(q_after[0]["status"], "done")
        self.assertEqual(len(q_after[0]["tags"]), len(set(q_after[0]["tags"])))

        # Export .ptvault via API
        exp_path = self.tmp_dir / "api_export.ptvault"
        exp_resp = client.post(
            "/api/sync/export",
            json={
                "password": "sync-pw-1234",
                "only_done": True,
                "open_bluetooth": False,
                "out_path": str(exp_path),
                "pbkdf2_iterations": 2000,
            },
        )
        self.assertEqual(exp_resp.status_code, 200)
        self.assertTrue(exp_path.is_file())
        unpacked = unpack_ptvault(exp_path, "sync-pw-1234", self.tmp_dir / "api_unpacked")
        self.assertEqual(len(unpacked["items"]), 1)

        client.post("/api/queue/clear")


if __name__ == "__main__":
    unittest.main(verbosity=2)
