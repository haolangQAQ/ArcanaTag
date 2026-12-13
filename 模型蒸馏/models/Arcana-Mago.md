# Arcana-Mago（魔术师 · 离线文本检索塔）

- **文件**：`Arcana-Mago-v1-Q8.onnx`（36.23 MB，INT8 量化）
- **定位**：离线自然语言语义搜图文本塔，输出与 `Arcana-Matto` 图像塔 `emb_sem` 同空间的 768 维向量。
- **学生基座**：`intfloat/multilingual-e5-small`（MIT）+ `Linear(384 → 768) + L2 Norm`
- **教师模型**：`qihoo360/fg-clip2-base` 文本编码器（Apache-2.0）
- **开源许可**：MIT / Apache-2.0

## 配套资产

- `tokenizer.json`（2.71 MB）：裁剪重训的 40,000 词表 Unigram 分词器（保留 2,344 个 CJK token）
- `mago_top8k_emb.bin`（5.89 MB）+ `mago_top8k_tags.txt`：8,000 个高频标签的预计算 int8 向量索引

## 训练与量化指标

- 训练样本：249,375 条文本嵌入缓存，10 epochs / 4,300 steps
- **FP32 vs INT8 余弦一致性**：`0.99202`（通过 `≥ 0.990` 门禁）
- **算子合规**：`ConvInteger = 0`、`FP16 Cast = 0`、`external_data = 0`
- **已知局限**：训练语料以英文标签及组合为主，英文检索效果强，中文/日文自然语言搜图仍有持续优化空间。
