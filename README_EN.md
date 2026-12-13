<p align="center">
  <a href="./README.md">中文</a> | <strong>English</strong> | <a href="./README_JA.md">日本語</a>
</p>

<p align="center">
  <img src="./项目文档/assets/arcanatag-banner.png" width="720" alt="PicTag v1.0.0 Banner" />
</p>

<p align="center">
  <a href="https://github.com/haolangQAQ/ArcanaTag/releases/tag/v1.0.0">📦 Download v1.0.0 APK</a> |
  <a href="#-arcana-distilled-model-family">🧠 Arcana Models</a> |
  <a href="./模型蒸馏/README.md">🔬 Distillation</a> |
  <a href="./THIRD_PARTY_LICENSES.md">⚖️ Licenses</a> |
  <a href="https://github.com/haolangQAQ/ArcanaTag/issues">💬 Issues</a>
</p>

<p align="center">
  <a href="https://github.com/haolangQAQ/ArcanaTag/releases/tag/v1.0.0"><img src="https://img.shields.io/badge/Release-v1.0.0-2563EB?style=flat-square" alt="Release v1.0.0" /></a>
  <img src="https://img.shields.io/badge/Android-10%2B%20(arm64--v8a)-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 10+" />
  <img src="https://img.shields.io/badge/License-Apache--2.0-blue?style=flat-square" alt="Apache-2.0" />
  <img src="https://img.shields.io/badge/Compliance-Zero%20GPL%20%2F%20AGPL-10B981?style=flat-square" alt="Zero GPL" />
</p>

> [!IMPORTANT]
> **PicTag `v1.0.0` Official Release is out!** Featuring a brand-new icon, unified **Arcana** distilled models, offline & online manga translation, exact/visual-near duplicate cleanup, and full legal compliance. Download the APK and all distilled weights from [GitHub Releases v1.0.0](https://github.com/haolangQAQ/ArcanaTag/releases/tag/v1.0.0).

> [!TIP]
> **100% Local-First & Offline by Default**: All media, tags, and databases are encrypted on-device with **AES-256-GCM + SQLCipher**. Network requests are only made when you explicitly enable an OpenAI-compatible Vision API in Settings.

---

## ✨ Key Features

- **Encrypted Local Vault**: `AES-256-GCM` + `SQLCipher`, zero-copy external indexing (`LINK_EXTERNAL`), WebP compression, decoy PIN, and `.ptvault` encrypted backup/restore.
- **Arcana Offline AI Tagging & Semantic Search**: 22k Danbooru + 8.8k JTP tags, aesthetic scoring, and 768-d semantic search powered by `Arcana-Matto`, `Arcana-Matto Lite`, `Arcana-Fortuna`, and `Arcana-Mago`.
- **Manga OCR & Dual-Mode Translation**: `Comic Text & Bubble Detector` + `Baberu OCR` + bundled `Qwen3 Manga Translate` (0.6B GGUF, optional 1.7B external), plus optional OpenAI-compatible Vision APIs (DeepSeek, MiniMax, DashScope, SiliconFlow, Gemini, OpenAI, Ollama/LM Studio) with per-provider key vault, connectivity test, and balance check.
- **Exact & Visual-Near Deduplication**: Separates byte-identical / normalized-pixel-identical duplicates from visual-near groups, with background pixel-hash backfill and fast side scrollbar.
- **3D Depth Parallax**: On-demand monocular depth estimation via `Depth Anything V2 Small`.

---

## 🧠 Arcana Distilled Model Family

All weights are distilled from **Apache-2.0 / MIT** teachers with zero GPL/AGPL dependencies. See [`模型蒸馏/`](./模型蒸馏/README.md) for full Model Cards and I/O contracts.

| Model | Role | Filename | Size | Key Metric |
| :--- | :--- | :--- | ---: | :--- |
| **Arcana-Matto** | Primary mobile vision tagger & embeddings (448×448) | `Arcana-Matto-v1-448-Q8.onnx` | 131.83 MB | F1 `0.6339` |
| **Arcana-Matto Lite** | Lightweight fast mobile tagger (HGNetv2-B4@384) | `Arcana-Matto-Lite-v2.1-384-Q8.onnx` | 30.70 MB | F1 `0.3036` |
| **Arcana-Fortuna** | Disentangled character/style/composition side adapter | `Arcana-Fortuna-v1-Adapter-Q8.onnx` | 13.34 MB | 3×128-d |
| **Arcana-Mago** | Offline text tower for semantic search (768-d) | `Arcana-Mago-v1-Q8.onnx` | 36.23 MB | Cos `0.9920` |
| **Arcana-Mondo** | Desktop flagship vision model (ConvNeXt-L@512) | `arcana_mondo_v2_q8.onnx` | 209.72 MB | F1 `0.5204` |
| **Qwen3 Manga Translate** | Offline manga translation (0.6B bundled / 1.7B optional) | `arcana_manga_qwen3_0.6b_q4_k_m.gguf` | 378 MB / 1.03 GB | `Q4_K_M` |

---

## 🛠️ Build from Source

```bash
cd 应用工程/PicTagAndroid
gradle compileDebugUnitTestKotlin --no-daemon
gradle assembleRelease --no-daemon
```
