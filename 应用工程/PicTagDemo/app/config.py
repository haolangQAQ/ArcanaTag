from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent.parent
DATA_DIR = BASE_DIR / "data"
THUMB_DIR = DATA_DIR / "thumbs"
DB_PATH = DATA_DIR / "demo.db"
MODEL_DIR = BASE_DIR / "models"

WD14_MODEL = MODEL_DIR / "wd14" / "model.onnx"
WD14_TAGS = MODEL_DIR / "wd14" / "selected_tags.csv"
NUDENET_MODEL = MODEL_DIR / "nudenet_320n.onnx"

SCAN_ROOTS = [
    Path(r"C:\图片\视频"),
    Path(r"C:\图片\新建文件夹"),
]

HOST = "127.0.0.1"
PORT = 8765

SUPPORTED_IMAGE_EXTS = {".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp"}
SUPPORTED_VIDEO_EXTS = {".mp4", ".mkv", ".webm", ".avi", ".mov", ".m4v"}
WD14_THRESHOLD = 0.35
R18_THRESHOLD = 0.5
THUMB_SIZE = 512
VIDEO_SAMPLE_FRAMES = 12
