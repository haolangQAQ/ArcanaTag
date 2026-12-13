<p align="center">
  <a href="./README.md">中文</a> | <a href="./README_EN.md">English</a> | <strong>日本語</strong>
</p>

<p align="center">
  <img src="./项目文档/assets/arcanatag-banner.png" width="720" alt="PicTag v1.0.0 Banner" />
</p>

<p align="center">
  <a href="https://github.com/haolangQAQ/ArcanaTag/releases/tag/v1.0.0">📦 v1.0.0 APK をダウンロード</a> |
  <a href="#-arcana-蒸留モデルファミリー">🧠 Arcana モデル</a> |
  <a href="./模型蒸馏/README.md">🔬 蒸留ドキュメント</a> |
  <a href="./THIRD_PARTY_LICENSES.md">⚖️ ライセンス</a>
</p>

> [!IMPORTANT]
> **PicTag `v1.0.0` 正式版リリース！** 新しいアプリアイコン、統一された **Arcana** 蒸留モデル群、オフライン/オンライン漫画翻訳、高精度重複検出を備えています。APK と全蒸留モデルは [GitHub Releases v1.0.0](https://github.com/haolangQAQ/ArcanaTag/releases/tag/v1.0.0) からダウンロードできます。

---

## ✨ 主な機能

- **ローカル暗号化ギャラリー**：`AES-256-GCM` + `SQLCipher` による端末内暗号化、ゼロコピー外部インデックス（`LINK_EXTERNAL`）、偽装 PIN、`.ptvault` バックアップ対応。
- **Arcana オフライン AI タグ付け・意味検索**：`Arcana-Matto` / `Matto Lite` / `Fortuna` / `Mago` による高速タグ付けと自然言語検索。
- **漫画 OCR & 翻訳**：`Comic Text & Bubble Detector` + `Baberu OCR` + 内蔵 `Qwen3 Manga Translate`（0.6B GGUF / 1.7B オプション）、さらに DeepSeek / MiniMax などの OpenAI 互換 Vision API にも対応。
- **3D 視差 & 重複画像整理**：`Depth Anything V2 Small` による 3D 空間表示、および完全一致・視覚的類似画像の分離クリーンアップ。

---

## 🧠 Arcana 蒸留モデルファミリー

| モデル | 役割 | ファイル名 | サイズ | 指標 |
| :--- | :--- | :--- | ---: | :--- |
| **Arcana-Matto** | モバイル主力視覚モデル (448×448) | `Arcana-Matto-v1-448-Q8.onnx` | 131.83 MB | F1 `0.6339` |
| **Arcana-Matto Lite** | 軽量高速視覚モデル (384×384) | `Arcana-Matto-Lite-v2.1-384-Q8.onnx` | 30.70 MB | F1 `0.3036` |
| **Arcana-Fortuna** | キャラクター・画風・構図分離アダプター | `Arcana-Fortuna-v1-Adapter-Q8.onnx` | 13.34 MB | 3×128-d |
| **Arcana-Mago** | オフライン意味検索テキストタワー | `Arcana-Mago-v1-Q8.onnx` | 36.23 MB | Cos `0.9920` |
| **Arcana-Mondo** | デスクトップ向け高精度視覚モデル (512×512) | `arcana_mondo_v2_q8.onnx` | 209.72 MB | F1 `0.5204` |
| **Qwen3 Manga Translate** | オフライン漫画翻訳 (0.6B 内蔵 / 1.7B 外部) | `arcana_manga_qwen3_0.6b_q4_k_m.gguf` | 378 MB / 1.03 GB | `Q4_K_M` |
