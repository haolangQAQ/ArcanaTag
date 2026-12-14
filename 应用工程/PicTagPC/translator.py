"""Manga OCR & dual-mode translation (12 Online VLM presets + Offline Bubble/OCR)."""

from __future__ import annotations

import base64
import io
import json
import re
import time
from dataclasses import asdict, dataclass
from pathlib import Path
from typing import Any

import httpx
import numpy as np
from PIL import Image

from .config import TRANSLATE_CACHE_DIR, ensure_data_dirs, resolve_model_file


@dataclass(frozen=True)
class VlmPreset:
    id: str
    name: str
    base_url: str
    default_model: str
    supports_balance: bool = False
    requires_key: bool = True
    note: str = ""


VLM_PRESETS: tuple[VlmPreset, ...] = (
    VlmPreset("deepseek", "DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat", supports_balance=True, note="支持余额查询；注意平台内容安全审核"),
    VlmPreset("minimax", "MiniMax", "https://api.minimaxi.com/v1", "MiniMax-M3.1-Flash", supports_balance=False, note="响应快；注意平台内容安全审核"),
    VlmPreset("dashscope", "阿里云百炼 (Qwen-VL)", "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-vl-max-latest", supports_balance=False),
    VlmPreset("siliconflow", "硅基流动 (SiliconFlow)", "https://api.siliconflow.cn/v1", "Qwen/Qwen2.5-VL-72B-Instruct", supports_balance=True),
    VlmPreset("zhipu", "智谱清言 (GLM-4V)", "https://open.bigmodel.cn/api/paas/v4", "glm-4v-flash", supports_balance=False),
    VlmPreset("volcengine", "火山引擎 (豆包)", "https://ark.cn-beijing.volces.com/api/v3", "doubao-1-5-vision-pro-32k-250115", supports_balance=False),
    VlmPreset("moonshot", "月之暗面 (Kimi)", "https://api.moonshot.cn/v1", "moonshot-v1-8k-vision-preview", supports_balance=True),
    VlmPreset("gemini", "Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-2.5-flash", supports_balance=False),
    VlmPreset("openai", "OpenAI", "https://api.openai.com/v1", "gpt-4o-mini", supports_balance=False),
    VlmPreset("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", "google/gemini-2.5-flash", supports_balance=True),
    VlmPreset("xai", "xAI Grok", "https://api.x.ai/v1", "grok-2-vision-1212", supports_balance=False),
    VlmPreset("local_ollama", "本地 Ollama / LM Studio", "http://127.0.0.1:11434/v1", "qwen2.5vl:7b", supports_balance=False, requires_key=False, note="纯本机离线，无内容审查与封号风险"),
)

_PRESET_MAP: dict[str, VlmPreset] = {p.id: p for p in VLM_PRESETS}


def list_presets() -> list[dict[str, Any]]:
    return [asdict(p) for p in VLM_PRESETS]


def get_vault_key(vault: dict[str, str], preset_id: str, base_url: str = "") -> str:
    if preset_id in vault and vault[preset_id]:
        return vault[preset_id]
    norm = base_url.strip().rstrip("/").lower()
    if norm and norm in vault:
        return vault[norm]
    return ""


def set_vault_key(vault: dict[str, str], preset_id: str, api_key: str, base_url: str = "") -> dict[str, str]:
    out = dict(vault or {})
    if preset_id:
        out[preset_id] = api_key.strip()
    norm = base_url.strip().rstrip("/").lower()
    if norm:
        out[norm] = api_key.strip()
    return out


def _encode_image_data_uri(image_path: Path, max_side: int = 1920) -> tuple[str, int, int]:
    with Image.open(image_path) as im:
        rgb = im.convert("RGB")
        w, h = rgb.size
        if max(w, h) > max_side:
            s = max_side / float(max(w, h))
            rgb = rgb.resize((max(1, int(round(w * s))), max(1, int(round(h * s)))), Image.Resampling.LANCZOS)
        buf = io.BytesIO()
        rgb.save(buf, format="JPEG", quality=88)
        b64 = base64.b64encode(buf.getvalue()).decode("ascii")
        return f"data:image/jpeg;base64,{b64}", w, h


def _sample_box_colors(im: Image.Image, box_norm: list[float]) -> tuple[str, str]:
    """Sample median border background color and choose WCAG-contrasting text color."""
    w, h = im.size
    x1 = max(0, min(w - 1, int(box_norm[0] / 1000.0 * w)))
    y1 = max(0, min(h - 1, int(box_norm[1] / 1000.0 * h)))
    x2 = max(x1 + 1, min(w, int(box_norm[2] / 1000.0 * w)))
    y2 = max(y1 + 1, min(h, int(box_norm[3] / 1000.0 * h)))
    crop = np.asarray(im.crop((x1, y1, x2, y2)).convert("RGB"), dtype=np.uint8)
    if crop.size == 0:
        return "#FFFFFF", "#111111"
    border = np.concatenate([crop[0, :], crop[-1, :], crop[:, 0], crop[:, -1]], axis=0)
    med = np.median(border, axis=0).astype(int)
    r, g, b = int(med[0]), int(med[1]), int(med[2])
    luma = 0.2126 * r + 0.7152 * g + 0.0722 * b
    bg = f"#{r:02X}{g:02X}{b:02X}"
    fg = "#111111" if luma >= 140 else "#F8FAFC"
    return bg, fg


def test_connection(base_url: str, model: str, api_key: str, timeout: float = 15.0) -> dict[str, Any]:
    url = base_url.strip().rstrip("/") + "/chat/completions"
    headers = {"Content-Type": "application/json"}
    if api_key.strip():
        headers["Authorization"] = f"Bearer {api_key.strip()}"
    payload = {
        "model": model.strip(),
        "messages": [{"role": "user", "content": "Reply with OK"}],
        "max_tokens": 8,
        "temperature": 0.0,
    }
    t0 = time.monotonic()
    try:
        with httpx.Client(timeout=timeout) as client:
            resp = client.post(url, headers=headers, json=payload)
        ms = int((time.monotonic() - t0) * 1000)
        if resp.status_code == 200:
            return {"ok": True, "latency_ms": ms, "status_code": 200, "model": model, "message": f"连通成功 ({ms} ms)"}
        return {
            "ok": False,
            "latency_ms": ms,
            "status_code": resp.status_code,
            "model": model,
            "message": f"HTTP {resp.status_code}: {resp.text[:200]}",
        }
    except Exception as exc:
        return {"ok": False, "latency_ms": 0, "status_code": 0, "model": model, "message": f"连接失败: {exc}"}


def query_balance(preset_id: str, base_url: str, api_key: str, timeout: float = 12.0) -> dict[str, Any]:
    key = api_key.strip()
    if not key:
        return {"supported": True, "ok": False, "balance_text": "", "message": "请先填写 API Key"}
    headers = {"Authorization": f"Bearer {key}"}
    base = base_url.strip().rstrip("/")
    try:
        with httpx.Client(timeout=timeout) as client:
            if preset_id == "deepseek" or "deepseek.com" in base:
                r = client.get(f"{base}/user/balance", headers=headers)
                if r.status_code == 200:
                    data = r.json()
                    infos = data.get("balance_infos") or []
                    if infos:
                        b = infos[0]
                        txt = f"{b.get('total_balance', '0')} {b.get('currency', 'CNY')}"
                    else:
                        txt = "可用" if data.get("is_available") else "不可用"
                    return {"supported": True, "ok": True, "balance_text": txt, "raw": data, "message": f"余额: {txt}"}
                return {"supported": True, "ok": False, "balance_text": "", "message": f"HTTP {r.status_code}: {r.text[:160]}"}

            if preset_id == "siliconflow" or "siliconflow.cn" in base:
                r = client.get(f"{base}/user/info", headers=headers)
                if r.status_code == 200:
                    d = (r.json().get("data") or {})
                    txt = f"{d.get('totalBalance', d.get('balance', '0'))} 元"
                    return {"supported": True, "ok": True, "balance_text": txt, "raw": d, "message": f"余额: {txt}"}
                return {"supported": True, "ok": False, "balance_text": "", "message": f"HTTP {r.status_code}"}

            if preset_id == "moonshot" or "moonshot.cn" in base:
                r = client.get(f"{base}/users/me/balance", headers=headers)
                if r.status_code == 200:
                    d = (r.json().get("data") or {})
                    txt = f"{d.get('available_balance', '0')} 元"
                    return {"supported": True, "ok": True, "balance_text": txt, "raw": d, "message": f"余额: {txt}"}
                return {"supported": True, "ok": False, "balance_text": "", "message": f"HTTP {r.status_code}"}

            if preset_id == "openrouter" or "openrouter.ai" in base:
                r = client.get(f"{base}/auth/key", headers=headers)
                if r.status_code == 200:
                    d = (r.json().get("data") or {})
                    txt = f"已用 {d.get('usage', 0)} / 限额 {d.get('limit', '不限')}"
                    return {"supported": True, "ok": True, "balance_text": txt, "raw": d, "message": txt}
                return {"supported": True, "ok": False, "balance_text": "", "message": f"HTTP {r.status_code}"}

        return {"supported": False, "ok": True, "balance_text": "该厂商暂未开放标准余额接口", "message": "该厂商暂未开放标准余额接口"}
    except Exception as exc:
        return {"supported": True, "ok": False, "balance_text": "", "message": f"查询失败: {exc}"}


def _parse_vlm_json(content: str) -> list[dict[str, Any]]:
    text = (content or "").strip()
    m = re.search(r"```(?:json)?\s*([\s\S]*?)```", text)
    if m:
        text = m.group(1).strip()
    arr_m = re.search(r"\[[\s\S]*\]", text)
    if arr_m:
        text = arr_m.group(0)
    data = json.loads(text)
    if not isinstance(data, list):
        return []
    out: list[dict[str, Any]] = []
    for item in data:
        if not isinstance(item, dict):
            continue
        box = item.get("box")
        tr = str(item.get("translated") or item.get("text") or "").strip()
        if isinstance(box, list) and len(box) == 4 and tr:
            out.append({
                "box": [float(box[0]), float(box[1]), float(box[2]), float(box[3])],
                "source": str(item.get("source") or ""),
                "translated": tr,
                "direction": str(item.get("direction") or "horizontal"),
            })
    return out


def translate_online_vlm(
    image_path: Path,
    base_url: str,
    model: str,
    api_key: str,
    timeout: float = 45.0,
) -> dict[str, Any]:
    data_uri, _w, _h = _encode_image_data_uri(image_path)
    prompt = (
        "你是专业漫画翻译器。请识别图片中的所有日文/英文/韩文对白、旁白、拟声词和密集小字，"
        "并全部准确翻译成自然流畅的简体中文（绝对不要原文照抄）。"
        "请只返回严格 JSON 数组，每个元素格式为："
        '{"box":[x1,y1,x2,y2],"source":"原文","translated":"简体中文译文","direction":"vertical|horizontal"}，'
        "其中坐标为 0~1000 归一化整数。若无文字返回 []。"
    )
    url = base_url.strip().rstrip("/") + "/chat/completions"
    headers = {"Content-Type": "application/json"}
    if api_key.strip():
        headers["Authorization"] = f"Bearer {api_key.strip()}"
    payload = {
        "model": model.strip(),
        "messages": [
            {
                "role": "user",
                "content": [
                    {"type": "text", "text": prompt},
                    {"type": "image_url", "image_url": {"url": data_uri}},
                ],
            }
        ],
        "temperature": 0.2,
        "max_tokens": 2048,
    }
    with httpx.Client(timeout=timeout) as client:
        resp = client.post(url, headers=headers, json=payload)
    if resp.status_code != 200:
        raise RuntimeError(f"在线视觉 API 错误 HTTP {resp.status_code}: {resp.text[:200]}")
    body = resp.json()
    content = (((body.get("choices") or [{}])[0].get("message") or {}).get("content") or "").strip()
    low = content.lower()
    if any(w in low for w in ("i cannot", "i'm sorry", "content policy", "安全策略", "无法协助", "违规")):
        return {
            "boxes": [],
            "mode": "online_vlm",
            "warning": "平台安全审查拦截了该图片，建议切换为本地 Ollama 或离线模式。",
        }
    items = _parse_vlm_json(content)
    with Image.open(image_path) as im:
        rgb = im.convert("RGB")
        for it in items:
            bg, fg = _sample_box_colors(rgb, it["box"])
            it["bg_color"] = bg
            it["fg_color"] = fg
    return {"boxes": items, "mode": "online_vlm", "warning": ""}


def translate_offline_ocr(image_path: Path) -> dict[str, Any]:
    """Offline fallback using RapidOCR / Comic Bubble Detector."""
    boxes_out: list[dict[str, Any]] = []
    warning = ""
    try:
        from rapidocr_onnxruntime import RapidOCR

        ocr = RapidOCR()
        with Image.open(image_path) as im:
            rgb = im.convert("RGB")
            w, h = rgb.size
            res, _ = ocr(np.asarray(rgb))
            if res:
                for poly, text, _score in res:
                    xs = [p[0] for p in poly]
                    ys = [p[1] for p in poly]
                    box_norm = [
                        round(min(xs) / max(1, w) * 1000.0, 1),
                        round(min(ys) / max(1, h) * 1000.0, 1),
                        round(max(xs) / max(1, w) * 1000.0, 1),
                        round(max(ys) / max(1, h) * 1000.0, 1),
                    ]
                    bg, fg = _sample_box_colors(rgb, box_norm)
                    boxes_out.append({
                        "box": box_norm,
                        "source": str(text),
                        "translated": str(text),
                        "direction": "horizontal",
                        "bg_color": bg,
                        "fg_color": fg,
                    })
    except Exception as exc:
        warning = f"离线 OCR 失败: {exc}"

    if boxes_out and not warning:
        warning = "当前为离线 OCR 识别结果；如需自动译为中文，请在设置中配置本地 Ollama 或在线视觉 API。"
    return {"boxes": boxes_out, "mode": "offline_ocr", "warning": warning}


def get_cached_translation(item_id: str) -> dict[str, Any] | None:
    fp = TRANSLATE_CACHE_DIR / f"{item_id}.json"
    if not fp.is_file():
        return None
    try:
        data = json.loads(fp.read_text(encoding="utf-8"))
        data["cached"] = True
        return data
    except Exception:
        return None


def save_cached_translation(item_id: str, payload: dict[str, Any]) -> None:
    ensure_data_dirs()
    fp = TRANSLATE_CACHE_DIR / f"{item_id}.json"
    fp.write_text(json.dumps(payload, ensure_ascii=False), encoding="utf-8")


def cache_stats() -> dict[str, Any]:
    ensure_data_dirs()
    files = list(TRANSLATE_CACHE_DIR.glob("*.json"))
    total_bytes = sum(f.stat().st_size for f in files if f.is_file())
    return {"count": len(files), "bytes": total_bytes, "size_mb": round(total_bytes / (1024 * 1024), 2)}


def clear_cache() -> dict[str, Any]:
    ensure_data_dirs()
    files = list(TRANSLATE_CACHE_DIR.glob("*.json"))
    freed = 0
    cleared = 0
    for f in files:
        try:
            freed += f.stat().st_size
            f.unlink()
            cleared += 1
        except OSError:
            pass
    return {"cleared_files": cleared, "freed_bytes": freed}
