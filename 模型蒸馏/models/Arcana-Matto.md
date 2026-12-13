# Arcana-Matto（愚者 · 视觉主力）

- **文件**：`Arcana-Matto-v1-448-Q8.onnx`（131.83 MB，INT8 量化）
- **定位**：Android 端默认主力视觉引擎（性能分级「中 / 标准」及「高」档主干）
- **开源许可**：Apache-2.0

## 上游教师集合

- `SmilingWolf/wd-convnext-tagger-v3`（Apache-2.0）
- `cella110n/cl_tagger_1_02`（Apache-2.0）
- `RedRocket/JTP-3`（Apache-2.0）
- `Eugeoter/waifu-scorer-v4-beta`（Apache-2.0）
- `deepghs/danbooru2024-sfw`

## 输入输出契约

- **输入**：`448×448` RGB/BGR，白底等比居中填充，归一化至 `[-1, 1]`（`float32` NCHW）。
- **输出**：
  - `logits_d` (22,000)：Danbooru 标签 logits
  - `logits_j` (8,886)：JTP 标签 logits
  - `aes` (1)：美学评分
  - `emb_sem` (768)：L2 归一化语义向量（与 `Arcana-Mago` 文本塔同空间）
  - `emb_vis` (1024)：L2 归一化视觉特征向量
  - `sp_64`：局部空间特征描述子
  - 可选中间张量（供 `Arcana-Fortuna` 侧挂）：`s2`、`s3`、`s4`、`pooled`

## 实测指标

- 同协议标签 **F1 = 0.6339**，为移动端精度最高的主力视觉模型。
