# ArcanaTag 桌面端 v1.1 (PC Desktop)

ArcanaTag 桌面端 v1.1 与 Android 端保持全功能对齐，提供纯本地优先的个人图库管理、零 GPL/AGPL 的 Arcana 视觉打标与语义搜图、漫画 OCR 与双模翻译、精确/视觉近似查重、套图/差分归拢、3D 景深视差、隐私应用锁与伪装密码，以及 `.ptvault` / USB 零流量手机同步。

## 核心特性
- **零 GPL/AGPL Arcana 引擎**：支持 `Arcana-Mondo (512)`、`Arcana-Matto (448)`、`Arcana-Matto Lite (384)`、`Arcana-Fortuna`、`Arcana-Mago`（中英日自然语言搜图）、`OwenElliott Safety S`（全年龄 / R18）、`Depth Anything V2 Small`（3D 景深视差）。
- **全功能本地图库**：网格/瀑布流切换、中文/英文/拼音首字母联想、布尔组合（`AND` / `OR` / `NOT`）、收藏、回收站、手动相册、智能动态相册、套图/差分自动归拢。
- **漫画翻译**：离线 OCR + 12 家在线视觉 API 预设（含独立 Key 保险库、连通性测试、余额查询、翻译缓存清理与单图强制重译）。
- **精确与视觉近似查重**：字节 SHA-256 + EXIF 归一化像素哈希 + 退化 pHash 过滤。
- **隐私锁与伪装密码**：PBKDF2-HMAC-SHA256 加密锁屏，支持伪装假密码进入空白库；首次启动强制阅读完整免责声明。

## 启动方式
```powershell
# 桌面窗口模式（推荐）
.\辅助脚本\launch-pc-tagger.bat

# 或在 应用工程 目录下使用虚拟环境直接启动
.\PicTagDemo\.venv\Scripts\python.exe .\PicTagPC\desktop_app.py
```

## 运行测试
```powershell
cd 应用工程
.\PicTagDemo\.venv\Scripts\python.exe -m unittest discover -s PicTagPC/tests -v
```
