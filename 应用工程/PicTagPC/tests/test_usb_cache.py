"""Use synthetic files and a fake ADB process to test USB cache behavior."""

import os
import subprocess
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import patch

from fastapi import HTTPException

from PicTagPC import config, server, usb_sync


class UsbDiscoveryTests(TestCase):
    def test_discovers_adb_from_android_project_properties(self):
        root = Path(self.enterContext(TemporaryDirectory()))
        project = root / "PicTagAndroid"
        project.mkdir()
        sdk = root / "SDK with spaces"
        adb = sdk / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb")
        adb.parent.mkdir(parents=True)
        adb.touch()
        escaped_sdk = str(sdk).replace("\\", "\\\\").replace(":", r"\:")
        (project / "local.properties").write_text(f"sdk.dir={escaped_sdk}\n", encoding="utf-8")

        with patch.dict(os.environ, {"ADB_PATH": "", "ANDROID_HOME": "", "ANDROID_SDK_ROOT": "", "LOCALAPPDATA": ""}):
            with patch.object(config, "PROJECT_ROOT", root), patch.object(config, "DEFAULT_ADB_PATH", root / "missing"):
                with patch.object(config.shutil, "which", return_value=None):
                    self.assertEqual(config.find_adb_path(), str(adb))

    def test_usb_endpoint_exposes_the_device_status_and_excludes_network_devices(self):
        listing = (
            "List of devices attached\n"
            "phone-a device product:sdk model:Test_Phone usb:1-1 transport_id:1\n"
            "phone-b unauthorized usb:1-2 transport_id:2\n"
            "127.0.0.1:5555 device model:Network_Phone\n"
            "emulator-5554 device\n"
        )
        with patch.object(usb_sync, "_run_adb", return_value=(0, listing, "")):
            response = server.api_usb_devices()
        self.assertEqual([d["serial"] for d in response["devices"]], ["phone-a", "phone-b"])
        self.assertTrue(response["devices"][0]["ready"])
        self.assertFalse(response["devices"][1]["ready"])
        self.assertIn("USB 调试", response["devices"][1]["status_zh"])

    def test_usb_endpoint_distinguishes_missing_adb_and_timeout(self):
        with patch.object(usb_sync, "find_adb_path", return_value=None):
            with self.assertRaises(HTTPException) as missing:
                server.api_usb_devices()
        self.assertEqual(missing.exception.status_code, 503)
        with patch.object(usb_sync, "_run_adb", side_effect=subprocess.TimeoutExpired("adb", 10)):
            with self.assertRaises(HTTPException) as timeout:
                server.api_usb_devices()
        self.assertEqual(timeout.exception.status_code, 504)

    def test_common_folders_skip_absent_defaults_and_keep_media_from_existing_folders(self):
        path = "/sdcard/DCIM/photo.png"
        file = usb_sync.PhoneMediaEntry(path, "photo.png", "DCIM", 4, 1, "image")

        def collect(*, serial, remote_dir, recursive):
            if remote_dir == "/sdcard/DCIM":
                return [file]
            raise usb_sync.PhoneDirectoryMissing(remote_dir)

        with patch.object(server, "collect_phone_dir_media", side_effect=collect):
            with patch.object(server, "stat_remote_files", return_value={}) as stat:
                paths, _ = server._resolve_usb_targets(server.UsbPullRequest(serial="phone-a", common_folders=True))
        self.assertEqual(paths, [path])
        stat.assert_called_once_with("phone-a", [path])


class UsbCacheTests(TestCase):
    def setUp(self) -> None:
        self.root = Path(self.enterContext(TemporaryDirectory()))
        self.pulled = self.root / "pulled"
        self.remote = "/sdcard/DCIM/image.png"
        self.version = usb_sync.RemoteFileVersion(4, "version-a", "change-a", 10)
        self.remote_files = {
            "phone-a": (self.version, b"old!"),
            "phone-b": (self.version, b"new!"),
        }
        self.transfers: list[str] = []
        self.enterContext(patch.object(usb_sync, "find_adb_path", return_value="fake-adb"))
        self.enterContext(patch.object(usb_sync, "stat_remote_files", side_effect=self.stat_remote))
        self.enterContext(patch.object(usb_sync.subprocess, "Popen", side_effect=self.fake_pull))

    def stat_remote(self, serial, paths):
        version, _ = self.remote_files[serial]
        return {self.remote: version} if version and self.remote in paths else {}

    def fake_pull(self, args, **kwargs):
        serial = args[2]
        self.transfers.append(serial)
        Path(args[-1]).write_bytes(self.remote_files[serial][1])

        class FinishedPull:
            returncode = 0

            def communicate(self, timeout=None):
                return "", ""

            def poll(self):
                return self.returncode

        return FinishedPull()

    def pull(self, serial: str, **kwargs) -> Path:
        return usb_sync.pull_files_from_phone(serial, [self.remote], self.pulled, **kwargs)[0]

    def test_cache_is_scoped_to_device_and_source_version(self):
        first = self.pull("phone-a")
        other_device = self.pull("phone-b")
        self.assertNotEqual(first, other_device)
        self.assertEqual(other_device.read_bytes(), b"new!")
        self.assertEqual(self.pull("phone-a"), first)
        self.assertEqual(self.transfers, ["phone-a", "phone-b"])

        changed = usb_sync.RemoteFileVersion(4, "version-b", "change-b", 10)
        self.remote_files["phone-a"] = (changed, b"edit")
        updated = self.pull("phone-a", remote_versions={self.remote: self.version})
        self.assertNotEqual(first, updated)
        self.assertEqual(updated.read_bytes(), b"edit")
        self.assertEqual(self.transfers, ["phone-a", "phone-b", "phone-a"])

    def test_missing_version_is_never_reused(self):
        self.remote_files["phone-a"] = (None, b"same")
        self.assertNotEqual(self.pull("phone-a"), self.pull("phone-a"))
        self.assertEqual(self.transfers, ["phone-a", "phone-a"])

    def test_truncated_transfer_does_not_create_a_cache_entry(self):
        self.remote_files["phone-a"] = (self.version, b"bad")
        with self.assertRaisesRegex(RuntimeError, "大小校验失败"):
            self.pull("phone-a")
        self.assertEqual(list(self.pulled.iterdir()), [])

    def test_cleanup_protects_queue_items_in_both_cache_directories(self):
        unpacked = self.root / "unpacked"
        self.pulled.mkdir()
        (unpacked / "batch").mkdir(parents=True)
        state = server.AppState(self.root / "test-queue.sqlite3")
        self.enterContext(patch.object(server, "STATE", state))
        self.enterContext(patch.object(server, "PULLED_PHONE_DIR", self.pulled))
        self.enterContext(patch.object(server, "UNPACKED_VAULT_DIR", unpacked))
        kept = [self.pulled / "active.png", unpacked / "batch" / "active.png"]
        stale = [self.pulled / "stale.png", unpacked / "batch" / "stale.png"]
        for path in kept + stale:
            path.write_bytes(b"temp-media")
        for path in kept:
            self.assertIsNotNone(server._enqueue_path(path, "test"))
        self.assertEqual(server.api_cache_info()["protected_count"], 2)
        state.pull_running = True
        with self.assertRaises(HTTPException) as blocked:
            server.api_cache_clear()
        self.assertEqual(blocked.exception.status_code, 409)
        self.assertTrue(all(path.exists() for path in stale))
        state.pull_running = False

        cleared = server.api_cache_clear()
        self.assertEqual(cleared["removed_files"], 2)
        self.assertEqual(cleared["skipped_active"], 2)
        self.assertTrue(all(path.exists() for path in kept))
        self.assertFalse(any(path.exists() for path in stale))
