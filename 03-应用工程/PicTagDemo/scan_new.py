import json
import os
import sys
import time
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent
os.chdir(BASE_DIR)
sys.path.insert(0, str(BASE_DIR))
sys.stdout.reconfigure(encoding="utf-8", errors="replace")
sys.stderr.reconfigure(encoding="utf-8", errors="replace")

from app import db  # noqa: E402
from app.scan import job  # noqa: E402


def main() -> None:
    db.init_db()
    job.start(force=False)
    while True:
        status = job.status()
        print(json.dumps(status, ensure_ascii=False), flush=True)
        if not status["running"]:
            break
        time.sleep(10)


if __name__ == "__main__":
    main()
