<p align="center">
  <a href="./README.md">中文</a> | <strong>English</strong> | <a href="./README_JA.md">日本語</a>
</p>

<p align="center">
  <img src="./项目文档/assets/arcanatag-banner.png" width="720" alt="ArcanaTag v1.0.0 Banner" />
</p>

<p align="center">
  <a href="https://github.com/haolangQAQ/ArcanaTag/releases/tag/v1.0.0">📦 Download v1.0.0 APK</a> |
  <a href="#-arcanatag-features">✨ Features</a> |
  <a href="https://github.com/haolangQAQ/Arcana-Models">🧠 Arcana-Models Repo</a> |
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
> **ArcanaTag `v1.0.0` Official Release (2026-12-14)**: Built for organizing **R18 illustrations, short manga, variations/diffs (差分), picture sets (套图), furry / kemono, niche fetish art, videos, GIFs, and loose images** on your phone — local auto-tagging, fast search, and strong privacy. Download the APK and all distilled weights from [GitHub Releases v1.0.0](https://github.com/haolangQAQ/ArcanaTag/releases/tag/v1.0.0).

> [!TIP]
> **Privacy & Data Pledge**: ArcanaTag runs **100% offline on your device by default** with zero developer servers. **We NEVER upload, collect, or use any asset in your gallery to train AI.**

---

## ✨ ArcanaTag Features

If you keep lots of **R18 art, short manga, variations/diffs, artist sets, furry / kemono, niche tags, GIFs, videos, and loose images** on your phone, leaving them in the system gallery is both awkward and hard to search. **ArcanaTag** keeps everything private and searchable in one place:

- **Auto-Tag Images, Videos & GIFs**: Local AI tags art style, character traits, outfits, poses, ratings, and **furry / kemono / niche tags** (22k+ Danbooru & 8.8k+ JTP-3 / e621 tags), with smart video frame sampling and GIF support.
- **Private & Strictly Zero AI Training**: Local `AES-256-GCM + SQLCipher` vault, zero-copy `LINK_EXTERNAL` indexing, biometric lock, decoy PIN, and launcher icon disguise. No backend servers — **your gallery is never used to train AI**.
- **One-Tap Manga Translation**: Built-in bubble detection + JA/EN/ZH OCR + offline translation, plus optional DeepSeek / MiniMax / DashScope / Ollama vision APIs.
- **Sets, Diffs & Duplicate Cleanup**: Groups sets/variations and separates exact duplicates from similar diffs so you don't accidentally delete variations.

---

## 🧠 Arcana Distilled Model Family

All weights are distilled from **Apache-2.0 / MIT** teachers with zero GPL/AGPL dependencies. For detailed **student bases, teacher ensembles, and our full distillation experience pack**, visit **[haolangQAQ/Arcana-Models](https://github.com/haolangQAQ/Arcana-Models)**.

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
