import atexit
import ctypes
import os
import sys
import threading
import time
import traceback
import urllib.request
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent
os.chdir(BASE_DIR)
sys.path.insert(0, str(BASE_DIR))

HOST = "127.0.0.1"
PORT = 8765
BASE_URL = f"http://{HOST}:{PORT}"
PID_FILE = BASE_DIR / "data" / "ui.pid"


def server_alive() -> bool:
    try:
        with urllib.request.urlopen(BASE_URL + "/api/health", timeout=1.0) as response:
            return response.status == 200
    except Exception:
        return False


def _pid_is_running(pid: int) -> bool:
    PROCESS_QUERY_LIMITED_INFORMATION = 0x1000
    STILL_ACTIVE = 259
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


def another_instance_running() -> bool:
    try:
        pid = int(PID_FILE.read_text(encoding="utf-8").strip())
    except Exception:
        return False
    return _pid_is_running(pid)


def run_server() -> None:
    import uvicorn
    from app.main import app

    uvicorn.run(
        app,
        host=HOST,
        port=PORT,
        log_level="critical",
        access_log=False,
        log_config=None,
    )


def main() -> None:
    if another_instance_running():
        ctypes.windll.user32.MessageBoxW(
            0,
            "图库打标 Demo 已经在运行。\n请在任务栏中查看窗口。",
            "图库打标 Demo",
            0x40,
        )
        return

    PID_FILE.parent.mkdir(parents=True, exist_ok=True)
    PID_FILE.write_text(str(os.getpid()), encoding="utf-8")
    atexit.register(lambda: PID_FILE.unlink(missing_ok=True))

    if not server_alive():
        threading.Thread(target=run_server, daemon=True).start()
        for _ in range(50):
            time.sleep(0.2)
            if server_alive():
                break

    if not server_alive():
        ctypes.windll.user32.MessageBoxW(
            0,
            "本地服务启动失败。\n\n请先运行 start_demo.bat 查看错误信息。",
            "图库打标 Demo",
            0x10,
        )
        return

    import webview

    webview.create_window(
        "图库打标 Demo",
        BASE_URL,
        width=1280,
        height=860,
        min_size=(900, 600),
    )
    webview.start()


if __name__ == "__main__":
    try:
        main()
    except Exception:
        log = BASE_DIR / "data" / "desktop_error.log"
        log.parent.mkdir(parents=True, exist_ok=True)
        log.write_text(traceback.format_exc(), encoding="utf-8")
        raise
