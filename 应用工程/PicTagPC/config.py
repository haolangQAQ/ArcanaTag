"""Path configuration, CUDA DLL preloading, and zero-GPL Arcana model/hardware audit."""

from __future__ import annotations

import os
import shutil
import subprocess
import threading
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Any

APP_NAME = "ArcanaTag 桌面端"
APP_VERSION = "1.1"
GITHUB_REPO_URL = "https://github.com/haolangQAQ/ArcanaTag"
GITHUB_MODELS_URL = "https://github.com/haolangQAQ/Arcana-Models"

PC_ROOT = Path(__file__).resolve().parent
PROJECT_ROOT = PC_ROOT.parent
REPO_ROOT = PROJECT_ROOT.parent
MODELS_DIR = PC_ROOT / "models"
ANDROID_MODELS_DIR = PROJECT_ROOT / "PicTagAndroid" / "app" / "src" / "main" / "assets" / "models"
TAXONOMY_PATH = PROJECT_ROOT / "PicTagAndroid" / "app" / "src" / "main" / "assets" / "taxonomy.json"
DEFAULT_ADB_PATH = PROJECT_ROOT / "PicTagAndroid" / "tools" / "android-sdk" / "platform-tools" / "adb.exe"

DATA_DIR = PC_ROOT / "data"
THUMBS_DIR = DATA_DIR / "thumbs"
PULLED_PHONE_DIR = DATA_DIR / "pulled_phone"
UNPACKED_VAULT_DIR = DATA_DIR / "unpacked_vault"
FP16_CACHE_DIR = DATA_DIR / "fp16_cache"
EXPORTS_DIR = DATA_DIR / "exports"
TRANSLATE_CACHE_DIR = DATA_DIR / "translate_cache"
DEPTH_CACHE_DIR = DATA_DIR / "depth_cache"
STATE_PATH = DATA_DIR / "state.json"
STATIC_DIR = PC_ROOT / "static"

DEFAULT_HOST = "127.0.0.1"
DEFAULT_PORT = 18765

_CUDA_DLL_INITIALIZED = False
_CUDA_DLL_HANDLES: list[Any] = []
_CUDA_DLL_LOCK = threading.Lock()


def ensure_data_dirs() -> None:
    """Create all local working directories safely."""
    for folder in (
        DATA_DIR,
        THUMBS_DIR,
        PULLED_PHONE_DIR,
        UNPACKED_VAULT_DIR,
        FP16_CACHE_DIR,
        EXPORTS_DIR,
        TRANSLATE_CACHE_DIR,
        DEPTH_CACHE_DIR,
    ):
        folder.mkdir(parents=True, exist_ok=True)


def ensure_cuda_dlls() -> Path | None:
    """Expose torch's bundled CUDA 12 / cuDNN 9 DLLs before importing onnxruntime."""
    global _CUDA_DLL_INITIALIZED
    with _CUDA_DLL_LOCK:
        if _CUDA_DLL_INITIALIZED:
            return None
        _CUDA_DLL_INITIALIZED = True
        try:
            import torch  # noqa: WPS433

            torch_lib = Path(torch.__file__).resolve().parent / "lib"
            if not torch_lib.is_dir():
                return None
            lib_str = str(torch_lib)
            cur_path = os.environ.get("PATH", "")
            if lib_str.lower() not in cur_path.lower():
                os.environ["PATH"] = lib_str + os.pathsep + cur_path
            if hasattr(os, "add_dll_directory"):
                _CUDA_DLL_HANDLES.append(os.add_dll_directory(lib_str))
            return torch_lib
        except Exception:
            return None


def adb_candidates() -> list[tuple[str, Path]]:
    name = "adb.exe" if os.name == "nt" else "adb"
    paths: list[tuple[str, Path]] = []
    env_adb = os.environ.get("ADB_PATH", "").strip().strip('"')
    if env_adb:
        paths.append(("ADB_PATH", Path(env_adb).expanduser()))
    paths.append(("项目自带", DEFAULT_ADB_PATH))
    local_path = shutil.which("adb")
    if local_path:
        paths.append(("PATH", Path(local_path)))
    for source in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        root = os.environ.get(source, "").strip()
        if root:
            paths.append((source, Path(root).expanduser() / "platform-tools" / name))
    local = os.environ.get("LOCALAPPDATA", "").strip()
    if local:
        paths.append(("LocalAppData", Path(local) / "Android" / "Sdk" / "platform-tools" / name))
    properties = PROJECT_ROOT / "PicTagAndroid" / "local.properties"
    try:
        for line in properties.read_text(encoding="utf-8-sig").splitlines():
            key, _, value = line.partition("=")
            if key.strip() == "sdk.dir":
                sdk = value.strip().replace(r"\:", ":").replace("\\\\", "\\").replace(r"\ ", " ")
                paths.append(("local.properties", Path(sdk) / "platform-tools" / name))
                break
    except (OSError, UnicodeError):
        pass
    return paths


def find_adb_path() -> str | None:
    for _, candidate in adb_candidates():
        if candidate.is_file():
            return str(candidate)
    return None


def get_model_search_roots(extra_dirs: list[str | Path] | None = None) -> list[Path]:
    """Return ordered list of candidate directories containing Arcana ONNX/JSON weights."""
    roots: list[Path] = []
    if extra_dirs:
        for d in extra_dirs:
            if d:
                p = Path(d)
                if p.is_dir() and p not in roots:
                    roots.append(p)
    env_dir = os.environ.get("ARCANATAG_MODELS_DIR", "").strip()
    if env_dir:
        p = Path(env_dir)
        if p.is_dir() and p not in roots:
            roots.append(p)
    for cand in (
        MODELS_DIR,
        ANDROID_MODELS_DIR,
        REPO_ROOT / "01-模型权重" / "自研塔罗模型" / "世界-Mondo-桌面端旗舰视觉",
        REPO_ROOT / "01-模型权重",
        REPO_ROOT / "arcana_wave2_release" / "exports_wave2" / "arcana_manga_translate",
    ):
        if cand.is_dir() and cand not in roots:
            roots.append(cand)
    return roots


def resolve_model_file(
    candidates: tuple[str, ...] | list[str],
    extra_dirs: list[str | Path] | None = None,
) -> Path | None:
    """Resolve the first existing non-empty model file across candidate directories."""
    roots = get_model_search_roots(extra_dirs)
    for root in roots:
        for rel in candidates:
            fp = root / rel
            if fp.is_file() and fp.stat().st_size > 0:
                return fp
    return None


def find_llama_server() -> str | None:
    """Locate optional local llama-server executable for offline GGUF translation."""
    candidates = [
        PC_ROOT / "tools" / "llama" / "llama-server.exe",
        PROJECT_ROOT / "tools" / "llama" / "llama-server.exe",
        MODELS_DIR / "llama-server.exe",
    ]
    for cand in candidates:
        if cand.is_file():
            return str(cand)
    return shutil.which("llama-server")


@dataclass(frozen=True)
class ModelSpec:
    key: str
    name: str
    stage: str
    candidates: tuple[tuple[str, ...], ...]
    license: str = "Apache-2.0"
    optional: bool = True
    note: str = ""


MODEL_SPECS: tuple[ModelSpec, ...] = (
    ModelSpec(
        key="arcana_mondo",
        name="Arcana-Mondo（桌面端旗舰视觉 512）",
        stage="视觉打标 · 旗舰",
        candidates=(("arcana_mondo_v2_q8.onnx", "Arcana-Mondo-v2-512-Q8.onnx"),),
        license="Apache-2.0",
        optional=True,
        note="ConvNeXt-Large @ 512×512 桌面端高精度打标与语义特征塔",
    ),
    ModelSpec(
        key="arcana_matto",
        name="Arcana-Matto（标准视觉 448）",
        stage="视觉打标 · 标准",
        candidates=(("Arcana-Matto-v1-448-Q8.onnx", "arcana_matto_v1_448_q8.onnx"),),
        license="Apache-2.0",
        optional=False,
        note="端云同构主力视觉模型（22k Danbooru + 8.8k JTP/Furry + 美学 + 双向量）",
    ),
    ModelSpec(
        key="arcana_matto_lite",
        name="Arcana-Matto Lite（极速视觉 384）",
        stage="视觉打标 · 极速",
        candidates=(("Arcana-Matto-Lite-v2.1-384-Q8.onnx",),),
        license="Apache-2.0",
        optional=True,
        note="轻量化高速视觉引擎，适合超大规模图库极速批量扫库",
    ),
    ModelSpec(
        key="arcana_fortuna",
        name="Arcana-Fortuna（解耦特征侧挂适配器）",
        stage="解耦特征",
        candidates=(("Arcana-Fortuna-v1-Adapter-Q8.onnx",),),
        license="Apache-2.0",
        optional=True,
        note="将角色/画风/构图解耦为 3×128-d 向量，提升差分与套图识别",
    ),
    ModelSpec(
        key="arcana_mago",
        name="Arcana-Mago（离线中英日语义搜图文本塔）",
        stage="语义搜图",
        candidates=(
            ("Arcana-Mago-v1-Q8.onnx",),
            ("tokenizer.json",),
        ),
        license="Apache-2.0",
        optional=True,
        note="支持自然语言描述直接搜图（中文/英文/日文对齐 768-d 语义空间）",
    ),
    ModelSpec(
        key="safety_s",
        name="OwenElliott Safety S（全年龄 / R18）",
        stage="内容分级",
        candidates=(("image-safety-classifier-s.onnx",),),
        license="MIT / Apache-2.0",
        optional=True,
        note="本地二分级，视频孤立峰值结合相邻帧复核",
    ),
    ModelSpec(
        key="comic_bubble_det",
        name="Comic Text & Bubble Detector（漫画气泡检测）",
        stage="漫画 OCR",
        candidates=(("comic_bubble_det_int8.onnx",),),
        license="Apache-2.0",
        optional=True,
        note="自动定位对白气泡与无框文字区域",
    ),
    ModelSpec(
        key="baberu_ocr",
        name="Baberu OCR（日漫竖排/横排识别）",
        stage="漫画 OCR",
        candidates=(
            ("baberu_ocr/vision_int4.onnx",),
            ("baberu_ocr/decoder_prefill_int8.onnx",),
            ("baberu_ocr/decoder_step_int8.onnx",),
            ("baberu_ocr/vocab.json",),
        ),
        license="Apache-2.0",
        optional=True,
        note="日漫竖排/横排文字离线识别（可与 RapidOCR 协同）",
    ),
    ModelSpec(
        key="depth_anything_v2",
        name="Depth Anything V2 Small（离线 3D 景深估计）",
        stage="3D 景深视差",
        candidates=(("depth_anything_v2_small_q8.onnx",),),
        license="Apache-2.0",
        optional=True,
        note="看图页一键生成单目景深图，支持鼠标交互式 3D 立体视差",
    ),
)

TAG_INDEX_SPECS: tuple[tuple[str, tuple[str, ...]], ...] = (
    ("wd_tags", ("pictag_v322_wd_tags.json",)),
    ("jtp_tags", ("pictag_v322_jtp_tags.json",)),
)


def check_ollama_alive(timeout: float = 0.6) -> bool:
    """Check if a local Ollama daemon is listening on 127.0.0.1:11434."""
    import urllib.request

    try:
        with urllib.request.urlopen("http://127.0.0.1:11434/api/tags", timeout=timeout) as resp:
            return resp.status == 200
    except Exception:
        return False


def audit_environment(extra_model_dirs: list[str | Path] | None = None) -> dict[str, Any]:
    """Inspect Arcana models, CUDA availability, ORT GPU provider, ADB, and local LLM runtime."""
    ensure_cuda_dlls()

    cuda_available = False
    gpu_name = "未检测到 CUDA GPU"
    vram_total_mb = 0
    vram_free_mb = 0
    try:
        import torch

        cuda_available = bool(torch.cuda.is_available())
        if cuda_available:
            gpu_name = torch.cuda.get_device_name(0)
            free_b, total_b = torch.cuda.mem_get_info(0)
            vram_total_mb = int(total_b // (1024 * 1024))
            vram_free_mb = int(free_b // (1024 * 1024))
    except Exception as exc:
        gpu_name = f"PyTorch 检查失败: {exc}"

    ort_version = "unknown"
    ort_providers: list[str] = []
    ort_cuda_ready = False
    try:
        import onnxruntime as ort

        ort.set_default_logger_severity(3)
        ort_version = ort.__version__
        ort_providers = ort.get_available_providers()
        ort_cuda_ready = "CUDAExecutionProvider" in ort_providers
    except Exception:
        pass

    rapidocr_ready = False
    try:
        import rapidocr_onnxruntime  # noqa: F401

        rapidocr_ready = True
    except Exception:
        pass

    model_reports: list[dict[str, Any]] = []
    total_bytes = 0
    visual_ok_count = 0
    for spec in MODEL_SPECS:
        missing: list[str] = []
        spec_bytes = 0
        resolved_paths: list[str] = []
        for group in spec.candidates:
            fp = resolve_model_file(group, extra_dirs=extra_model_dirs)
            if fp is None:
                missing.append(group[0])
            else:
                spec_bytes += fp.stat().st_size
                resolved_paths.append(str(fp))
        total_bytes += spec_bytes
        ok = len(missing) == 0
        if ok and spec.key in ("arcana_mondo", "arcana_matto", "arcana_matto_lite"):
            visual_ok_count += 1
        model_reports.append(
            {
                "key": spec.key,
                "name": spec.name,
                "stage": spec.stage,
                "license": spec.license,
                "ok": ok,
                "optional": spec.optional,
                "size_mb": round(spec_bytes / (1024 * 1024), 1),
                "path": resolved_paths[0] if resolved_paths else "",
                "missing": missing,
                "note": spec.note,
            }
        )

    tag_index_ok = all(resolve_model_file(cands, extra_dirs=extra_model_dirs) is not None for _, cands in TAG_INDEX_SPECS)
    missing_required = 0 if (visual_ok_count > 0 and tag_index_ok) else 1

    available_tiers: list[str] = []
    by_key = {m["key"]: m["ok"] for m in model_reports}
    if by_key.get("arcana_mondo"):
        available_tiers.append("mondo")
    if by_key.get("arcana_matto"):
        available_tiers.append("matto")
        if by_key.get("arcana_fortuna"):
            available_tiers.append("matto_fortuna")
    if by_key.get("arcana_matto_lite"):
        available_tiers.append("matto_lite")

    llama_server = find_llama_server()
    ollama_alive = check_ollama_alive() if llama_server is None else False
    vlm_runtime = "llama-server" if llama_server else ("ollama" if ollama_alive else None)

    adb_path = find_adb_path()
    taxonomy_ok = TAXONOMY_PATH.is_file()

    return {
        "app_name": APP_NAME,
        "app_version": APP_VERSION,
        "zero_gpl_compliant": True,
        "cuda_available": cuda_available,
        "gpu_name": gpu_name,
        "vram_total_mb": vram_total_mb,
        "vram_free_mb": vram_free_mb,
        "ort_version": ort_version,
        "ort_providers": ort_providers,
        "ort_cuda_ready": ort_cuda_ready,
        "rapidocr_ready": rapidocr_ready,
        "taxonomy_ok": taxonomy_ok,
        "tag_index_ok": tag_index_ok,
        "adb_path": adb_path,
        "vlm_runtime": vlm_runtime,
        "llama_server_path": llama_server,
        "models_total_gb": round(total_bytes / (1024**3), 2),
        "missing_required_count": missing_required,
        "available_tiers": available_tiers,
        "models": model_reports,
    }


_GPU_MEM_LOCK = threading.Lock()
_GPU_MEM_CACHE: tuple[float, tuple[int, int]] = (0.0, (0, 0))
_GPU_MEM_TTL = 2.0


def query_gpu_memory_mb() -> tuple[int, int]:
    """Return `(used_mb, total_mb)` for device 0 via initialized torch CUDA or cached nvidia-smi."""
    global _GPU_MEM_CACHE
    try:
        import torch

        if torch.cuda.is_available() and torch.cuda.is_initialized():
            free_b, total_b = torch.cuda.mem_get_info(0)
            used_b = total_b - free_b
            return int(used_b // (1024 * 1024)), int(total_b // (1024 * 1024))
    except Exception:
        pass

    now = time.monotonic()
    with _GPU_MEM_LOCK:
        cached_ts, cached_val = _GPU_MEM_CACHE
        if cached_val[1] > 0 and (now - cached_ts) < _GPU_MEM_TTL:
            return cached_val

    try:
        out = subprocess.check_output(
            [
                "nvidia-smi",
                "--query-gpu=memory.used,memory.total",
                "--format=csv,noheader,nounits",
            ],
            stderr=subprocess.DEVNULL,
            text=True,
            timeout=2.0,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        first = out.strip().splitlines()[0]
        used_s, total_s = [x.strip() for x in first.split(",")[:2]]
        val = (int(used_s), int(total_s))
        with _GPU_MEM_LOCK:
            _GPU_MEM_CACHE = (time.monotonic(), val)
        return val
    except Exception:
        with _GPU_MEM_LOCK:
            if _GPU_MEM_CACHE[1][1] > 0:
                return _GPU_MEM_CACHE[1]
    return 0, 0
