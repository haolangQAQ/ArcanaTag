"""App Lock PIN, Decoy PIN, anti-brute-force cooldown, and First-Launch Disclaimer."""

from __future__ import annotations

import hashlib
import hmac
import os
import time
from typing import Any

PBKDF2_ITERATIONS = 120_000

FULL_DISCLAIMER_TEXT = """ArcanaTag 桌面端 v1.0.0 使用协议与免责声明

1. 本地离线与隐私承诺
ArcanaTag 是一款纯本地优先的个人图库整理与 AI 辅助打标工具。您的图片、视频、动图、标签库、相册、查重哈希与缓存数据均保存在本地设备，绝不会自动上传至任何作者服务器，也坚决不会使用您的图库素材训练任何 AI 模型。

2. 在线视觉 API 与内容安全审查风险提示
软件默认使用本地离线模型运行。仅当您在设置页主动开启并填写第三方在线视觉 API（如 DeepSeek、MiniMax、阿里云百炼、硅基流动、OpenAI 等）时，才会在您点击翻译时向您指定的接口发送图片请求。
请注意：商业在线视觉 API 均设有严格的内容安全审查策略。若您使用第三方商业 API 翻译包含敏感或 R18 内容的图片，可能会触发平台拦截、限流甚至账号封禁风险。敏感内容强烈建议优先使用本机离线模式或本地 Ollama / LM Studio，相关账号与合规风险由使用者自行承担。

3. 版权与合规责任
请确保您导入、整理、翻译或同步的媒体素材符合所在国家与地区的法律法规，并尊重原作者版权。开发者不对用户本地存储或第三方接口返回的任何内容承担法律责任。

4. 开源透明
本项目核心引擎采用零 GPL/AGPL 许可证组件，源代码公开透明，欢迎在 GitHub 审阅与反馈。"""


def hash_pin(pin: str) -> str:
    salt = os.urandom(16)
    dk = hashlib.pbkdf2_hmac("sha256", pin.encode("utf-8"), salt, PBKDF2_ITERATIONS)
    return f"pbkdf2_sha256${PBKDF2_ITERATIONS}${salt.hex()}${dk.hex()}"


def verify_pin(pin: str, stored_hash: str) -> bool:
    if not pin or not stored_hash:
        return False
    try:
        algo, iters_s, salt_hex, dk_hex = stored_hash.split("$", 3)
        if algo != "pbkdf2_sha256":
            return False
        dk = hashlib.pbkdf2_hmac("sha256", pin.encode("utf-8"), bytes.fromhex(salt_hex), int(iters_s))
        return hmac.compare_digest(dk.hex(), dk_hex)
    except Exception:
        return False


class LockManager:
    """Tracks lock state (`unlocked` | `decoy` | `locked`) and brute-force cooldown."""

    def __init__(self, security_cfg: dict[str, Any] | None = None) -> None:
        cfg = security_cfg or {}
        self.pin_hash: str = str(cfg.get("pin_hash") or "")
        self.decoy_pin_hash: str = str(cfg.get("decoy_pin_hash") or "")
        self.failed_attempts: int = 0
        self.cooldown_until: float = 0.0
        self.session_mode: str = "locked" if self.pin_hash else "unlocked"

    def to_dict(self) -> dict[str, Any]:
        return {
            "pin_hash": self.pin_hash,
            "decoy_pin_hash": self.decoy_pin_hash,
        }

    def status(self) -> dict[str, Any]:
        now = time.monotonic()
        rem = max(0, int(round(self.cooldown_until - now)))
        return {
            "pin_enabled": bool(self.pin_hash),
            "decoy_enabled": bool(self.decoy_pin_hash),
            "session_mode": self.session_mode,
            "locked": self.session_mode == "locked",
            "decoy_active": self.session_mode == "decoy",
            "cooldown_seconds": rem,
        }

    def configure(self, pin: str | None, decoy_pin: str | None = None, disable: bool = False) -> dict[str, Any]:
        if disable:
            self.pin_hash = ""
            self.decoy_pin_hash = ""
            self.session_mode = "unlocked"
            self.failed_attempts = 0
            self.cooldown_until = 0.0
            return self.status()

        p = (pin or "").strip()
        if not p.isdigit() or not (4 <= len(p) <= 12):
            raise ValueError("密码必须为 4~12 位数字")

        dp = (decoy_pin or "").strip()
        if dp:
            if not dp.isdigit() or not (4 <= len(dp) <= 12):
                raise ValueError("伪装密码必须为 4~12 位数字")
            if dp == p:
                raise ValueError("伪装密码不能与主密码相同")
            self.decoy_pin_hash = hash_pin(dp)
        elif decoy_pin == "":
            self.decoy_pin_hash = ""

        self.pin_hash = hash_pin(p)
        self.session_mode = "unlocked"
        self.failed_attempts = 0
        self.cooldown_until = 0.0
        return self.status()

    def lock(self) -> dict[str, Any]:
        if self.pin_hash:
            self.session_mode = "locked"
        return self.status()

    def unlock(self, pin: str) -> dict[str, Any]:
        if not self.pin_hash:
            self.session_mode = "unlocked"
            return {"ok": True, **self.status()}

        now = time.monotonic()
        if now < self.cooldown_until:
            rem = int(round(self.cooldown_until - now))
            return {"ok": False, "message": f"尝试次数过多，请等待 {rem} 秒后再试", **self.status()}

        if verify_pin(pin, self.pin_hash):
            self.session_mode = "unlocked"
            self.failed_attempts = 0
            self.cooldown_until = 0.0
            return {"ok": True, **self.status()}

        if self.decoy_pin_hash and verify_pin(pin, self.decoy_pin_hash):
            self.session_mode = "decoy"
            self.failed_attempts = 0
            self.cooldown_until = 0.0
            return {"ok": True, **self.status()}

        self.failed_attempts += 1
        if self.failed_attempts >= 5:
            self.cooldown_until = now + 30.0
            self.failed_attempts = 0
            return {"ok": False, "message": "连续输错 5 次，已锁定 30 秒", **self.status()}
        return {"ok": False, "message": "密码错误", **self.status()}
