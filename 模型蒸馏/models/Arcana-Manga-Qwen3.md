# Qwen3 Manga Translate（离线漫画翻译）

- **内置轻量版**：`arcana_manga_qwen3_0.6b_q4_k_m.gguf`（378.33 MB，`Q4_K_M` 量化，随 APK 内置打包）
- **可选高精版**：`arcana_manga_qwen3_1.7b_q4_k_m.gguf`（1.03 GB，`Q4_K_M` 量化，可通过 `scripts/push_manga_gguf` 推送到 `/sdcard/Android/data/com.pictag.app/files/models/`）
- **运行时**：`llama.cpp`（MIT，通过 `dev.ffmpegkit-maintained:llama-android:0.1.1` 接入）
- **开源许可**：Apache-2.0 / MIT

## 端侧推理契约（`chat-v1`）

- 结合画面标签、同页最近 2 条日文前文（`takeLast(2)`）与当前气泡台词进行上下文翻译。
- 关闭思考输出（并自动剥离偶发 `<think>...</think>` 块），`temperature = 0`、`top_k = 1`。
- `max_new_tokens` 按 `clamp(字数 × 2, 96, 320)` 动态放宽，防止长台词截断。
