<p align="center">
  <a href="./README.md">中文</a> | <a href="./README_EN.md">English</a> | <strong>日本語</strong>
</p>

<p align="center">
  <img src="./项目文档/assets/arcanatag-banner.png" width="720" alt="ArcanaTag v1.0.0 Banner" />
</p>

<p align="center">
  <a href="https://github.com/haolangQAQ/ArcanaTag/releases/tag/v1.0.0">📦 v1.0.0 APK をダウンロード</a> |
  <a href="#-arcana-蒸留モデルファミリー">🧠 Arcana モデル</a> |
  <a href="./模型蒸馏/README.md">🔬 蒸留ドキュメント</a> |
  <a href="./THIRD_PARTY_LICENSES.md">⚖️ ライセンス</a>
</p>

> [!IMPORTANT]
> **ArcanaTag `v1.0.0` 正式版リリース！** ローカル AI があなたの**画像・動画・GIF** に自動で高精度なタグを付与し、大量のコレクションから一瞬で目的の作品を見つけ出せます。APK と全蒸留モデルは [GitHub Releases v1.0.0](https://github.com/haolangQAQ/ArcanaTag/releases/tag/v1.0.0) からダウンロードできます。

> [!TIP]
> **🛡️ 学習利用ゼロの誓約：ユーザーの画像・動画・GIF を AI 学習に使用することは絶対にありません！**
> デフォルトで **100% オフライン** で動作し、開発者サーバーへのアップロードや収集は一切行いません。すべてのデータは端末内で **AES-256-GCM + SQLCipher** により暗号化されます。

---

## ✨ 主な機能

- 🏷️ **画像・動画・GIF のローカル AI 自動タグ付け**：動画のスマートフレーム抽出と GIF 認識に対応し、22,000+ タグによる高速検索・論理フィルタ（`AND / OR / NOT`）を実現。
- 🛡️ **ローカル暗号化ギャラリー**：`AES-256-GCM` + `SQLCipher`、ゼロコピー外部インデックス（`LINK_EXTERNAL`）、偽装 PIN、アプリアイコン偽装機能。
- 💬 **漫画 OCR & 翻訳**：`Comic Text & Bubble Detector` + `Baberu OCR` + 内蔵 `Qwen3 Manga Translate`（0.6B GGUF）、さらに DeepSeek / MiniMax などの OpenAI 互換 Vision API にも対応。
- 🧹 **重複・類似画像整理 & 3D 視差**：完全一致と視覚的類似を分離してクリーンアップ、`Depth Anything V2 Small` による 3D 空間表示も搭載。
