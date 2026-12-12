"""Path configuration, CUDA DLL preloading, and local hardware/model audit."""

from __future__ import annotations

import os
import shutil
import subprocess
import threading
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Any

PC_ROOT = Path(__file__).resolve().parent
PROJECT_ROOT = PC_ROOT.parent
MODELS_DIR = PROJECT_ROOT / "pc_models"
TAXONOMY_PATH = PROJECT_ROOT / "PicTagAndroid" / "app" / "src" / "main" / "assets" / "taxonomy.json"
DEFAULT_ADB_PATH = PROJECT_ROOT / "PicTagAndroid" / "tools" / "android-sdk" / "platform-tools" / "adb.exe"

DATA_DIR = PC_ROOT / "data"
THUMBS_DIR = DATA_DIR / "thumbs"
PULLED_PHONE_DIR = DATA_DIR / "pulled_phone"
UNPACKED_VAULT_DIR = DATA_DIR / "unpacked_vault"
FP16_CACHE_DIR = DATA_DIR / "fp16_cache"
EXPORTS_DIR = DATA_DIR / "exports"
STATE_PATH = DATA_DIR / "state.json"
STATIC_DIR = PC_ROOT / "static"

DEFAULT_HOST = "127.0.0.1"
DEFAULT_PORT = 18765

_CUDA_DLL_INITIALIZED = False
_CUDA_DLL_HANDLES: list[Any] = []


def ensure_data_dirs() -> None:
    """Create all local working directories safely."""
    for folder in (DATA_DIR, THUMBS_DIR, PULLED_PHONE_DIR, UNPACKED_VAULT_DIR, FP16_CACHE_DIR, EXPORTS_DIR):
        folder.mkdir(parents=True, exist_ok=True)


def ensure_cuda_dlls() -> Path | None:
    """Expose torch's bundled CUDA 12 / cuDNN 9 DLLs before importing onnxruntime."""
    global _CUDA_DLL_INITIALIZED
    if _CUDA_DLL_INITIALIZED:
        return None
    _CUDA_DLL_INITIALIZED = True
    try:
        import torch  # noqa: WPS433

        torch_lib = Path(torch.__file__).resolve().parent / "lib"
        if torch_lib.is_dir():
            lib_str = str(torch_lib)
            cur_path = os.environ.get("PATH", "")
            if lib_str.lower() not in cur_path.lower():
                os.environ["PATH"] = lib_str + os.pathsep + cur_path
            if hasattr(os, "add_dll_directory"):
                _CUDA_DLL_HANDLES.append(os.add_dll_directory(lib_str))
            return torch_lib
    except Exception:
        return None
    return None


def find_adb_path() -> str | None:
    """Locate bundled adb.exe or system adb without network calls."""
    if DEFAULT_ADB_PATH.is_file():
        return str(DEFAULT_ADB_PATH)
    which = shutil.which("adb")
    return which


def find_llama_server() -> str | None:
    """Locate optional local llama-server executable for Stage 3 GGUF VLM."""
    candidates = [
        PC_ROOT / "tools" / "llama" / "llama-server.exe",
        PROJECT_ROOT / "tools" / "llama" / "llama-server.exe",
        MODELS_DIR / "qwen3_vl_4b_gguf" / "llama-server.exe",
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
    required_files: tuple[str, ...]
    optional: bool = False
    note: str = ""


MODEL_SPECS: tuple[ModelSpec, ...] = (
    ModelSpec(
        key="cl_tagger_v2",
        name="CL Tagger v2 (主力 1)",
        stage="Stage 1 主力",
        required_files=(
            "cl_tagger_v2/cl_tagger_1_02/model_optimized.onnx",
            "cl_tagger_v2/cl_tagger_1_02/tag_mapping.json",
        ),
    ),
    ModelSpec(
        key="camie_tagger_v2",
        name="Camie Tagger v2 (主力 2)",
        stage="Stage 1 主力",
        required_files=(
            "camie_tagger_v2/camie-tagger-v2.onnx",
            "camie_tagger_v2/camie-tagger-v2-metadata.json",
        ),
    ),
    ModelSpec(
        key="jtp3_hydra",
        name="JTP-3 Hydra (兽人主力 3)",
        stage="Stage 1 主力",
        required_files=(
            "jtp3_hydra/jtp-3-hydra-fp32.onnx",
            "jtp3_hydra/jtp-3-hydra-fp32.onnx.data",
            "jtp3_hydra/tags.csv",
            "jtp3_hydra/pos_embed.safetensors",
        ),
    ),
    ModelSpec(
        key="nudenet",
        name="NudeNet 640m (R18与裸露部位)",
        stage="Stage 2 辅助",
        required_files=("nudenet/640m.onnx",),
    ),
    ModelSpec(
        key="waifu_scorer_v4",
        name="Waifu Scorer v4 (美学评分)",
        stage="Stage 2 辅助",
        required_files=(
            "waifu_scorer_v4/model.safetensors",
            "waifu_scorer_v4/backbone/model.safetensors",
            "waifu_scorer_v4/backbone/config.json",
        ),
    ),
    ModelSpec(
        key="anime_head_detect",
        name="Anime Head Detect v2 (脸部定位)",
        stage="Stage 2 辅助",
        required_files=(
            "anime_head_detect/head_detect_v2.0_s_yv11/model.onnx",
            "anime_head_detect/head_detect_v2.0_s_yv11/threshold.json",
        ),
    ),
    ModelSpec(
        key="anime_person_detect",
        name="Anime Person Detect (人物框选)",
        stage="Stage 2 辅助",
        required_files=(
            "anime_person_detect/person_detect_v1_m/model.onnx",
            "anime_person_detect/person_detect_v1_m/threshold.json",
        ),
    ),
    ModelSpec(
        key="comic_text_detector",
        name="Comic Text Detector (对白/嵌字检测)",
        stage="Stage 2 辅助",
        required_files=("comic_text_detector/comic-text-detector.onnx",),
    ),
    ModelSpec(
        key="manga_ocr",
        name="Manga-OCR (日漫竖排文字识别)",
        stage="Stage 2 OCR",
        required_files=(
            "manga_ocr/pytorch_model.bin",
            "manga_ocr/config.json",
            "manga_ocr/vocab.txt",
        ),
    ),
    ModelSpec(
        key="siglip2_base_256",
        name="SigLIP 2 Base 256 (手机端语义索引)",
        stage="Stage 2 语义",
        required_files=(
            "siglip2_base_256/model.safetensors",
            "siglip2_base_256/config.json",
            "siglip2_base_256/preprocessor_config.json",
        ),
    ),
    ModelSpec(
        key="dinov2_base",
        name="DINOv2 Base (PC 相似图与差分特征)",
        stage="Stage 2 语义",
        required_files=(
            "dinov2_base/model.safetensors",
            "dinov2_base/config.json",
        ),
    ),
    ModelSpec(
        key="qwen3_vl_4b_gguf",
        name="Qwen3-VL-4B GGUF (长图/低置信度补标)",
        stage="Stage 3 可选 VLM",
        required_files=(
            "qwen3_vl_4b_gguf/Qwen3VL-4B-Instruct-Q4_K_M.gguf",
            "qwen3_vl_4b_gguf/mmproj-Qwen3VL-4B-Instruct-F16.gguf",
        ),
        optional=True,
        note="模型权重已就绪；若需开启 Stage 3 补标，可配置本机 llama-server 或 Ollama",
    ),
)


def check_ollama_alive(timeout: float = 0.6) -> bool:
    """Check if a local Ollama daemon is listening on 127.0.0.1:11434."""
    import urllib.request

    try:
        with urllib.request.urlopen("http://127.0.0.1:11434/api/tags", timeout=timeout) as resp:
            return resp.status == 200
    except Exception:
        return False


def audit_environment() -> dict[str, Any]:
    """Inspect downloaded models, CUDA availability, ORT GPU provider, ADB, and VLM runtime."""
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
    missing_required = 0
    total_bytes = 0
    for spec in MODEL_SPECS:
        missing: list[str] = []
        spec_bytes = 0
        for rel in spec.required_files:
            fp = MODELS_DIR / rel
            if not fp.is_file() or fp.stat().st_size <= 0:
                missing.append(rel)
            else:
                spec_bytes += fp.stat().st_size
        total_bytes += spec_bytes
        ok = len(missing) == 0
        if not ok and not spec.optional:
            missing_required += 1
        model_reports.append(
            {
                "key": spec.key,
                "name": spec.name,
                "stage": spec.stage,
                "ok": ok,
                "optional": spec.optional,
                "size_mb": round(spec_bytes / (1024 * 1024), 1),
                "missing": missing,
                "note": spec.note,
            }
        )

    llama_server = find_llama_server()
    ollama_alive = check_ollama_alive() if llama_server is None else False
    vlm_runtime = "llama-server" if llama_server else ("ollama" if ollama_alive else None)

    adb_path = find_adb_path()
    taxonomy_ok = TAXONOMY_PATH.is_file()

    return {
        "cuda_available": cuda_available,
        "gpu_name": gpu_name,
        "vram_total_mb": vram_total_mb,
        "vram_free_mb": vram_free_mb,
        "ort_version": ort_version,
        "ort_providers": ort_providers,
        "ort_cuda_ready": ort_cuda_ready,
        "rapidocr_ready": rapidocr_ready,
        "taxonomy_ok": taxonomy_ok,
        "adb_path": adb_path,
        "vlm_runtime": vlm_runtime,
        "llama_server_path": llama_server,
        "models_total_gb": round(total_bytes / (1024**3), 2),
        "missing_required_count": missing_required,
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
