<p align="center">
  <a href="./README.md">中文</a> | <a href="./README_EN.md">English</a> | <strong>日本語</strong>
</p>

<p align="center">
  <img src="./项目文档/assets/arcanatag-banner.png" width="720" alt="ArcanaTag v1.0.0 Banner" />
</p>

<p align="center">
  <a href="https://github.com/haolangQAQ/ArcanaTag/releases/tag/v1.0.0">📦 v1.0.0 APK をダウンロード</a> |
  <a href="#-arcanatag-の機能">✨ 機能紹介</a> |
  <a href="https://github.com/haolangQAQ/Arcana-Models">🧠 Arcana-Models リポジトリ</a> |
  <a href="./THIRD_PARTY_LICENSES.md">⚖️ ライセンス</a>
</p>

> [!IMPORTANT]
> **ArcanaTag `v1.0.0` 正式版リリース（2026-12-14）**：スマホ内の **R18 イラスト・短編漫画・差分・セット画像・ケモノ/Furry・ニッチな嗜好タグ・動画・GIF** をまとめて整理・検索するためのローカル専用ギャラリーです。APK と全蒸留モデルは [GitHub Releases v1.0.0](https://github.com/haolangQAQ/ArcanaTag/releases/tag/v1.0.0) からダウンロードできます。

> [!TIP]
> **プライバシーとデータに関する誓約**：デフォルトで **100% オフライン** で動作し、開発者サーバーは存在しません。**ユーザーの画像・動画・GIF を AI 学習に使用することは絶対にありません。**

---

## ✨ ArcanaTag の機能

- 🏷️ **画像・動画・GIF のローカル AI 自動タグ付け**：動画のスマートフレーム抽出と GIF 認識に対応し、Danbooru 22,000+ & JTP-3 / e621 8,800+ タグで **Furry / Kemono / ニッチな嗜好タグ** も高精度にカバー。

> 📘 各モデルのベースモデル・教師モデル・蒸留ノウハウと失敗談まとめは **[haolangQAQ/Arcana-Models](https://github.com/haolangQAQ/Arcana-Models)** で公開しています。
- 🛡️ **ローカル暗号化ギャラリー**：`AES-256-GCM` + `SQLCipher`、ゼロコピー外部インデックス（`LINK_EXTERNAL`）、偽装 PIN、アプリアイコン偽装機能。
- 💬 **漫画 OCR & 翻訳**：`Comic Text & Bubble Detector` + `Baberu OCR` + 内蔵 `Qwen3 Manga Translate`（0.6B GGUF）、さらに DeepSeek / MiniMax などの OpenAI 互換 Vision API にも対応。
- 🧹 **重複・類似画像整理 & 3D 視差**：完全一致と視覚的類似を分離してクリーンアップ、`Depth Anything V2 Small` による 3D 空間表示も搭載。
