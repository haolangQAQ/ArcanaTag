"""Local startup timings without filenames or media metadata."""

import json
import os
import time
import uuid

from .config import DATA_DIR

START_ID = os.environ.get("ARCANA_START_ID", uuid.uuid4().hex)
STARTED = float(os.environ.get("ARCANA_STARTED_UNIX_MS", time.time() * 1000))


def record_startup(stage: str) -> None:
    try:
        path = DATA_DIR / "startup.jsonl"
        if path.is_file() and path.stat().st_size > 512 * 1024:
            path.replace(path.with_suffix(".previous.jsonl"))
        with path.open("a", encoding="utf-8") as log:
            log.write(json.dumps({
                "id": START_ID,
                "stage": stage,
                "elapsed_ms": max(0, round(time.time() * 1000 - STARTED)),
            }) + "\n")
    except OSError:
        pass
