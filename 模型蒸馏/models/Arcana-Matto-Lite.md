# Arcana-Matto Lite（愚者 · 轻量快速）

- **文件**：`Arcana-Matto-Lite-v2.1-384-Q8.onnx`（30.70 MB INT8 / `arcana_matto_v2_1_qdq.onnx` 27.98 MB 静态 QDQ）
- **定位**：低内存（≤8 GB RAM）或「省电极速」档位视觉引擎
- **骨干架构**：`HGNetv2-B4 @ 384`
- **开源许可**：Apache-2.0

## 输入输出契约

- **输入**：`384×384` BGR，白底等比居中，归一化至 `[-1, 1]`。
- **输出**：与 `Arcana-Matto` 保持一致的 `logits_d` / `logits_j` / `aes` / `emb_sem (768)` / `emb_vis (1024)` / `sp_64`。

## 实测指标与注意事项

- 同协议标签 **F1 = 0.3036**（体积仅为标准版的 23%）。
- 切换至 384×384 档位后，语义/视觉检索向量需与标准版区分或重算。
