<p align="center">
  <a href="./README.md">中文</a> | <strong>English</strong> | <a href="./README_JA.md">日本語</a>
</p>

<p align="center">
  <img src="./项目文档/assets/arcanatag-banner.png" width="720" alt="ArcanaTag v1.0.0 Banner" />
</p>

<p align="center">
  <a href="https://github.com/haolangQAQ/ArcanaTag/releases/tag/v1.0.0">📦 Download v1.0.0 APK</a> |
  <a href="#-why-arcanatag">✨ Highlights</a> |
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
> **ArcanaTag `v1.0.0` Official Release is out!** Built for anime collectors and creators: **local AI automatically tags your Images, Videos, and GIFs** with 22,000+ fine-grained tags so you can find anything in 1 second. Download the APK and all distilled weights from [GitHub Releases v1.0.0](https://github.com/haolangQAQ/ArcanaTag/releases/tag/v1.0.0).

> [!TIP]
> **🛡️ Strict Zero-Training Pledge: We NEVER use your gallery assets to train AI!**
> ArcanaTag runs **100% offline on your device by default** with zero developer servers. Your images, videos, GIFs, tags, and keys are encrypted locally with **AES-256-GCM + SQLCipher** and never leave your phone unless you explicitly enable an external Vision API.

---

## ✨ Why ArcanaTag?

- 🏷️ **All-Media Local AI Auto-Tagging (Images, Videos & GIFs)**: Smart video frame sampling and GIF recognition with 22,000+ Danbooru & 8,800+ JTP tags, instant search by keyword/pinyin, and `AND / OR / NOT` boolean filters.
- 🛡️ **Zero Data Collection & Encrypted Vault**: `AES-256-GCM` + `SQLCipher`, zero-copy external indexing (`LINK_EXTERNAL`), biometric unlock, decoy PIN, and one-tap launcher icon disguise.
- 💬 **Offline Manga OCR & Dual-Mode Translation**: `Comic Text & Bubble Detector` + `Baberu OCR` + bundled `Qwen3 Manga Translate` (0.6B GGUF), plus optional OpenAI-compatible Vision APIs (DeepSeek, MiniMax, DashScope, SiliconFlow, Gemini, OpenAI, Ollama/LM Studio) with per-provider key vault, connectivity test, and balance check.
- 🧹 **Exact & Visual-Near Deduplication**: Separates byte/pixel-identical duplicates from visual-near groups with fast side scrollbar.
- ✨ **3D Depth Parallax**: On-demand monocular depth estimation via `Depth Anything V2 Small`.

---

## 🧠 Arcana Distilled Model Family

All weights are distilled from **Apache-2.0 / MIT** teachers with zero GPL/AGPL dependencies. See [`模型蒸馏/`](./模型蒸馏/README.md) for full Model Cards and I/O contracts.

| Model | Role | Filename | Size | Key Metric |
| :--- | :--- | :--- | ---: | :--- |
| **[Arcana-Matto](./模型蒸馏/models/Arcana-Matto.md)** | Primary mobile vision tagger & embeddings (448×448) | `Arcana-Matto-v1-448-Q8.onnx` | 131.83 MB | F1 `0.6339` |
| **[Arcana-Matto Lite](./模型蒸馏/models/Arcana-Matto-Lite.md)** | Lightweight fast mobile tagger (HGNetv2-B4@384) | `Arcana-Matto-Lite-v2.1-384-Q8.onnx` | 30.70 MB | F1 `0.3036` |
| **[Arcana-Fortuna](./模型蒸馏/models/Arcana-Fortuna.md)** | Disentangled character/style/composition side adapter | `Arcana-Fortuna-v1-Adapter-Q8.onnx` | 13.34 MB | `3×128-d` |
| **[Arcana-Mago](./模型蒸馏/models/Arcana-Mago.md)** | Offline text tower for semantic search (768-d) | `Arcana-Mago-v1-Q8.onnx` | 36.23 MB | Cos `0.9920` |
| **[Arcana-Mondo](./模型蒸馏/models/Arcana-Mondo.md)** | Desktop flagship vision model (ConvNeXt-L@512) | `arcana_mondo_v2_q8.onnx` | 209.72 MB | F1 `0.5204` |
| **[Qwen3 Manga Translate](./模型蒸馏/models/Arcana-Manga-Qwen3.md)** | Offline manga translation (0.6B bundled / 1.7B optional) | `arcana_manga_qwen3_0.6b_q4_k_m.gguf` | 378 MB / 1.03 GB | `Q4_K_M` |

---

## 🛠️ Build from Source

```bash
cd 应用工程/PicTagAndroid
gradle compileDebugUnitTestKotlin --no-daemon
gradle assembleRelease --no-daemon
```
