"""Desktop application entry point for PicTag PC Tagger & Zero-WiFi USB Sync."""

from __future__ import annotations

import argparse
import atexit
import ctypes
import os
import sys
import threading
import time
import traceback
import urllib.request
from pathlib import Path

PC_ROOT = Path(__file__).resolve().parent
PROJECT_ROOT = PC_ROOT.parent
if str(PROJECT_ROOT) not in sys.path:
    sys.path.insert(0, str(PROJECT_ROOT))

from PicTagPC.config import DATA_DIR, DEFAULT_HOST, DEFAULT_PORT, STATIC_DIR, ensure_data_dirs
from PicTagPC.startup_timing import START_ID, record_startup

PID_FILE = DATA_DIR / "app.pid"
APP_LOG_FILE = DATA_DIR / "app.log"
ERROR_LOG_FILE = DATA_DIR / "desktop_error.log"
ICON_FILE = STATIC_DIR / "pictag_pc.ico"


def _redirect_null_streams() -> None:
    """When launched under pythonw.exe, sys.stdout/sys.stderr are None and break uvicorn logging."""
    ensure_data_dirs()
    if sys.stdout is None or sys.stderr is None:
        log_fp = open(APP_LOG_FILE, "a", encoding="utf-8", errors="replace", buffering=1)
        if sys.stdout is None:
            sys.stdout = log_fp
        if sys.stderr is None:
            sys.stderr = log_fp


def _set_windows_app_id() -> None:
    """Assign an explicit AppUserModelID so Windows taskbar pins use PicTag PC's own icon."""
    try:
        ctypes.windll.shell32.SetCurrentProcessExplicitAppUserModelID("ArcanaTag.Desktop.1")
    except Exception:
        pass


def _pid_is_running(pid: int) -> bool:
    PROCESS_QUERY_LIMITED_INFORMATION = 0x1000
    STILL_ACTIVE = 259
    try:
        kernel32 = ctypes.windll.kernel32
        handle = kernel32.OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, False, pid)
        if not handle:
            return False
        try:
            exit_code = ctypes.c_ulong()
            if not kernel32.GetExitCodeProcess(handle, ctypes.byref(exit_code)):
                return False
            return exit_code.value == STILL_ACTIVE
        finally:
            kernel32.CloseHandle(handle)
    except Exception:
        return False


def _another_instance_running() -> bool:
    try:
        pid = int(PID_FILE.read_text(encoding="utf-8").strip())
    except Exception:
        return False
    return pid != 0 and _pid_is_running(pid)


def _server_alive(base_url: str) -> bool:
    try:
        with urllib.request.urlopen(base_url + "/api/health", timeout=0.2) as resp:
            return resp.status == 200
    except Exception:
        return False


def _run_uvicorn(host: str, port: int) -> None:
    import uvicorn
    record_startup("routes_import_start")
    from PicTagPC.server import app
    record_startup("routes_import_end")

    uvicorn.run(
        app,
        host=host,
        port=port,
        log_level="critical",
        access_log=False,
        log_config=None,
    )


def _show_message(title: str, text: str, flags: int = 0x40) -> None:
    if hasattr(ctypes, "windll"):
        ctypes.windll.user32.MessageBoxW(0, text, title, flags)


def main() -> int:
    _redirect_null_streams()

    parser = argparse.ArgumentParser(description="PicTag 电脑打标端")
    parser.add_argument("--host", default=DEFAULT_HOST)
    parser.add_argument("--port", type=int, default=DEFAULT_PORT)
    parser.add_argument("--headless", action="store_true", help="Run local server without GUI window")
    args = parser.parse_args()

    os.environ.setdefault("ARCANA_START_ID", START_ID)
    record_startup("python_entry")
    if not args.headless:
        _set_windows_app_id()
        from ctypes import wintypes
        kernel = ctypes.WinDLL("kernel32", use_last_error=True)
        kernel.CreateMutexW.argtypes = (ctypes.c_void_p, wintypes.BOOL, wintypes.LPCWSTR)
        kernel.CreateMutexW.restype = wintypes.HANDLE
        kernel.CloseHandle.argtypes = (wintypes.HANDLE,)
        kernel.CloseHandle.restype = wintypes.BOOL
        # The previous process removes its PID before Windows releases its handles.
        # Drop our reference between attempts so the old mutex can disappear.
        deadline = time.monotonic() + 2.0
        while True:
            ctypes.set_last_error(0)
            handle = kernel.CreateMutexW(None, False, "Local\\ArcanaTag.Desktop.1")
            if not handle:
                raise ctypes.WinError(ctypes.get_last_error())
            if ctypes.get_last_error() != 183:
                break
            kernel.CloseHandle(handle)
            if _another_instance_running() or time.monotonic() >= deadline:
                _show_message("ArcanaTag 桌面端", "桌面端已经在运行，请在任务栏查看窗口。")
                return 0
            time.sleep(0.05)
        PID_FILE.write_text(str(os.getpid()), encoding="utf-8")
        atexit.register(lambda: PID_FILE.unlink(missing_ok=True))

    base_url = f"http://{args.host}:{args.port}"
    failure: list[str] = []

    def server() -> None:
        try:
            _run_uvicorn(args.host, args.port)
        except Exception:
            failure.append("本地服务初始化失败")
            ERROR_LOG_FILE.write_text(traceback.format_exc(), encoding="utf-8")

    def wait_for_service() -> bool:
        if not _server_alive(base_url):
            threading.Thread(target=server, daemon=True).start()
        deadline = time.monotonic() + 60
        while not failure and time.monotonic() < deadline:
            if _server_alive(base_url):
                record_startup("health")
                return True
            time.sleep(0.08)
        return False

    if args.headless:
        if not wait_for_service():
            return 1
        print(f"PicTag PC server running at {base_url}")
        while True:
            time.sleep(1.0)

    service_ready = threading.Event()

    def prepare_service() -> None:
        if wait_for_service():
            service_ready.set()

    startup = threading.Thread(target=prepare_service, daemon=True)
    startup.start()
    import webview
    win = webview.create_window(
        "ArcanaTag 桌面端",
        html='<html><body style="color:#fff;background:#0b0f17;font:18px system-ui;padding:32px">'
             '<p>正在打开本地图库…</p></body></html>',
        width=1380,
        height=900,
        min_size=(960, 640),
        background_color="#0b0f17",
        text_select=True,
    )
    record_startup("window_created")

    def open_gallery() -> None:
        record_startup("window_shown")
        startup.join()
        if not service_ready.is_set():
            win.load_html(
                '<html><body style="font:18px system-ui;padding:32px">'
                '<p>本地服务启动失败。请查看 PicTagPC/data/desktop_error.log。</p>'
                '<p>关闭窗口后可重新启动。</p></body></html>',
            )
            return
        from PicTagPC.server import set_exit_handler
        set_exit_handler(win.destroy)
        win.load_url(base_url)

    icon_arg = str(ICON_FILE) if ICON_FILE.is_file() else None
    webview.start(open_gallery, icon=icon_arg)
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except SystemExit:
        raise
    except Exception:
        ensure_data_dirs()
        err = traceback.format_exc()
        ERROR_LOG_FILE.write_text(err, encoding="utf-8")
        _show_message("ArcanaTag 桌面端 · 启动异常", f"启动失败，错误已写入：\n{ERROR_LOG_FILE}", 0x10)
        raise SystemExit(1)
