# Wave2 模型契约扫描（2026-12-12）

用 `onnx` 1.23.2 直接读取图结构（不加载权重），SHA-256 与各目录 `SHA256SUMS.json` 逐项比对。
运行时目标：ORT Android 1.23.2 / arm64-v8a / opset ≤ 17。

## 1. 结论速览

| 资产 | 存在 | 哈希核对 | 契约可用 | 备注 |
|---|---|---|---|---|
| Arcana-Matto v2.1 q8（30.7 MiB） | ✅ | ✅ `b7cd8b19…` | ⚠️ 输入 **384×384**（现役 448） | 输出头与现役同名同维 |
| Arcana-Mago v1 q8（36.2 MiB） | ✅ | ✅ `038375cd…` | ⚠️ 需 HF Unigram 分词器 | `emb_sem` 768 维，与图像塔同空间 |
| Mago top8k 标签向量 int8 | ✅ | ✅ `fbbc4c6b…` | ✅ 可直接用 | 8000×768 int8 + per-row scale |
| PP-OCRv4 det/rec/cls | ✅ | ✅ | ⚠️ 日文竖排 0 框 | `end_to_end_pass=false` |
| **Marqo NSFW（6.51 MB）** | ❌ | — | — | 清单自述「本地暂无资产，待补」 |
| **极速检索索引 binary512 + IDF** | ❌ | — | — | 目录 README 自述「未产出」 |

## 2. 逐模型契约

### 2.1 Arcana-Matto v2.1（愚者 · 轻量视觉）

`arcana_matto_v2_1_q8.onnx` — 32,192,094 B，opset 17，ir 8，`onnx.quantize 0.1.0`

| 方向 | 名称 | 类型 | 形状 |
|---|---|---|---|
| IN | `input` | float32 | `[B, 3, **384**, 384]` |
| OUT | `logits_d` | float32 | `[B, 22000]` |
| OUT | `logits_j` | float32 | `[B, 8886]` |
| OUT | `aes` | float32 | `[B]` |
| OUT | `emb_sem` | float32 | `[B, 768]` |
| OUT | `emb_vis` | float32 | `[B, 1024]` |
| OUT | `sp_64` | float32 | `[B, 64, 7, 7]`（q8 里是符号维，qdq 里是静态） |

与现役 `student_v3_2_2_q8`（448×448，其余输出同名同维）的差异**只有输入尺寸**。
=> 切换必须把预处理尺寸参数化，不能只替换文件；`448` 在 `AutoTagger` 里是硬编码常量。

`arcana_matto_v2_1_qdq.onnx`（29.3 MB）比 q8 小 2.8 MB 且维度静态，但量化方式不同（QDQ），需实测端侧延迟后再决定默认档。

### 2.2 Arcana-Mago v1（魔术师 · 文本塔）

`arcana_mago_v1_q8.onnx` — 37,994,454 B，opset 17

| 方向 | 名称 | 类型 | 形状 |
|---|---|---|---|
| IN | `input_ids` | int64 | `[B, T]`，`T ≤ 64` |
| IN | `attention_mask` | int64 | `[B, T]`，**必填** |
| OUT | `emb_sem` | float32 | `[B, 768]`，已 L2 归一 |

- 教师 `qihoo360/fg-clip2-base`（Apache-2.0）；学生 `intfloat/multilingual-e5-small`（MIT）+ `Linear(384→768)`。
- `parity_cos = 0.9920`（云端 x86 测），q8 体积 36.23 MB 在 35–48 MB 门内。
- **与图像塔同空间**：`emb_sem` 768 == 图像 `emb_sem` 768，语义检索从「必然降级」变成「可用」。
- 分词器：`tokenizer.json`（HF，`Unigram`，vocab 40000，`unk_id=3`，Metaspace `▁`，含 `precompiled_charsmap` 归一化）。
  现役 app 用的是 `semantic_vocab.txt` 简易词表 + 52 长度定长输入 —— **分词器必须新写**。

### 2.3 Mago top8k 标签向量（可当极速检索索引）

`arcana_mago_v1_top8k_tag_emb_int8.npz` — 4,959,677 B

| 数组 | 形状 | 类型 |
|---|---|---|
| `tags` | `(8000,)` | `<U44` 标签原文 |
| `emb_int8` | `(8000, 768)` | int8，范围 −127..127 |
| `scale` | `(8000,)` | float32，0.00097..0.00505 |
| `dim` | `()` | int32 = 768 |

8000×768 int8 内积约 610 万次乘加，端侧可直接做「文本→标签」极速召回，不依赖缺失的 binary512/IDF。

### 2.4 PP-OCRv4

| 模型 | 大小 | opset | IN | OUT |
|---|---|---|---|---|
| `det_infer.onnx` | 4,745,517 | 12 | `x` float32 `[N,3,H,W]` 动态 | `sigmoid_0.tmp_0` `[N,1,H,W]` |
| `rec_infer.onnx` | 10,857,958 | 12 | `x` float32 `[N,3,?,W]` 动态 | `softmax_11.tmp_0` `[N,T,**6625**]` |
| `cls_infer.onnx` | 585,532 | 11 | `x` float32 `[-1,3,?,?]` | `save_infer_model/scale_0.tmp_1` `[-1,2]` |

- 词表 `ppocr_keys_v1.txt` 6623 字 + blank + space = 6625，与 rec 输出维一致 ✅
- rec 模型自带 `character` 元数据，可与词表交叉校验。
- 评测（云端 x86 端到端）：中文横排 1.0、描边漫画字 1.0、大图 1.0、**日文竖排 0 框（0.0）** → `end_to_end_pass: false`。

### 2.5 现役 NSFW / 检测（对照）

| 模型 | 契约 | 许可（元数据自述） |
|---|---|---|
| `nsfw_mobilenet_v2.onnx`（app 内，10.3 MB） | IN `input_1` `[N,224,224,3]` → OUT `dense_3` `[N,5]` | 未标注 |
| `aux_nsfw_nudenet_640m_q8.onnx`（01 目录，26 MB） | IN `images` `[N,3,H,W]` → OUT `output0` `[N,22,anchors]` | Ultralytics 系 |
| `anime_head_yv11s_q8.onnx`（app 内，9.8 MB） | IN `images` `[N,3,H,W]` → OUT `output0` `[N,5,anchors]` | **AGPL-3.0（Ultralytics）** |
| `c2_text_det_q8.onnx`（app 内，12.4 MB） | IN `input` `[N,3,H,W]` → OUT `output` `[N,C,H]` | 未标注 |

## 3. 阻塞项（需决策后才能动代码）

1. **Marqo NSFW 资产不存在**：`01-模型权重/模型清单.md` 第 58 行自述「方案中规划的 Marqo NSFW 本地暂无资产，待补」；全盘无 6.51 MB 的 NSFW onnx。当前可用的只有 NudeNet（26 MB）与 app 内 5 类 mobilenet。
2. **极速检索索引资产不存在**：`极速检索索引-待补/README.md` 明写 `arcana_index_binary512_proj.onnx` 与 `arcana_index_idf_22k.npy`「未产出（本地无资产）」，2026-12-12 全盘搜索无果。
3. **Mago「三语」未经证实**：`arcana_mago_v1_corpus_stats.json` 明写 `multilingual_claim: "NOT CLAIMED - no legitimate zh/en/ja tag-mapping asset was available"`；评测 `not_covered` 亦写明「cross-modal R@10 未跑」。可接 768 维文本塔，但不能宣称中文自然语言检索质量。
4. **PP-OCRv4 日文竖排失败**：评测 `end_to_end_pass=false`，唯一失败项是 `jp_vertical`（0 框）。

## 4. 顺带发现的合规问题

`anime_head_yv11s_q8.onnx` 元数据自述 **AGPL-3.0（Ultralytics YOLO11s）**，与「零 GPL 合规」目标冲突，建议本轮或下一轮一并替换/移除（当前人脸焦点检测可直接降级为空结果，功能影响小）。

## 5. 若按推荐口径开工，改动面预估

| 项 | 改动 | 风险 |
|---|---|---|
| schema | 新增 `MIGRATION_13_14`（引擎版本、文本塔版本、向量口径标记） | 低（沿用 v13 的增量写法） |
| 视觉引擎注册表 | 引擎描述（id/显示名/输入尺寸/输出头/体积/许可/默认档） | 中（`AutoTagger` 里 448 与输出名硬编码） |
| Matto v2.1 可切换档 | 384 输入参数化 + 设置页切换 + 回退 | 中（切换需重算 `emb_sem/emb_vis` 或标记失效） |
| Mago 文本塔 | Unigram 分词器 + 64 定长 + `attention_mask` + 768 维 | **高**（分词器从零实现） |
| 极速检索 | top8k int8 内积召回 | 低 |
| PP-OCRv4 | 替换 c2 检测 + CTC 解码 + 6625 类映射 | 中（CTC 解码与框合并要重写） |
| UI 中文化 + 引擎面板 | 文案表 + 代号清理 + 状态面板 | 低（但涉及面广，需逐页核对） |
