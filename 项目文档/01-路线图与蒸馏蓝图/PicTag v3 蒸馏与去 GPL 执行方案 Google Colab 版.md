# PicTag v3 终极蒸馏与去 GPL/AGPL 执行方案（Google Colab 版）

> **用途**：供执行 AI 直接接手落地。本方案在 **Google Colab（200 计算单元，A100 + 免费 CPU）+ Google Drive** 上运行，产出 **100% 经 Hugging Face 官方 API 实查确认的纯 Apache-2.0 / MIT** 下一代多合一视觉引擎（彻底清零旧版 GPL-3.0 与 AGPL-3.0 血统），并包含可选的纯 Apache-2.0 漫画翻译蒸馏与 Android 端侧替换清单。

---

## 一、不可逾越的 5 条工程红线

1. **严格 0-R18 服务器红线**：云端严禁出现任何 NSFW / R18 图像文件，全量 222,511 张图必须严格来自 `deepghs/danbooru2024-sfw`（`rating=="g"`）。R18 能力仅通过 **R18 Anchor 锚定损失（`lam_anchor=1.0`，`r18_cos >= 0.99`）**保底。
2. **彻底切断旧 GPL 血统**：**严禁加载旧版 `ckpt/last.pt` / `best.pt`（曾用 GPL-3.0 `Camie v2` 蒸馏）或复用旧 `cache/*.npy`**。学生必须从原版 **Apache-2.0 `SmilingWolf/wd-convnext-tagger-v3`** 从头开始 Stage 5 训练。
3. **100% 纯 Apache-2.0 / MIT 锁定**：严禁引入 GPL-3.0（`Camie v2`、`animetimm`）、AGPL-3.0（`NudeNet`）、未声明协议（`waifu-scorer-moas`）、CC-BY-NC（`SakuraLLM`）或自定义受限许可（`cl_tagger_v2`、`DINOv3`、`C-RADIO`）。
4. **Colab 零浪费与防断连铁律**：
   - 拉取 22 万图、打 16 个无压缩 `.tar` 包、下载 8 路教师权重、代码 `py_compile` **一律使用免费 CPU 运行时（0 计算单元）**；
   - **严禁直接从 Google Drive FUSE 挂载目录读 22 万张散图**；每次切 A100 后先花 2–3 分钟将 `data_tars/*.tar` 解压到 `/content/work/data/` 本地 SSD 再开跑；
   - 每个教师缓存完成、每次 `best_f1.pt` 刷新后，**立即同步备份回 Google Drive**。
5. **反盲训铁律**：严禁只看 `val_loss` 盲跑；严禁使用 `ASL(gamma_neg=4.0, clip=0.05)`；严禁恒定学习率跑多 epoch；严禁放宽验收门槛；必须每 **1,500 步**跑一次真实 `TaxonomyMapper` + `apply_arbitration` F1 评测，只保存和导出 `best_f1.pt`。

---

## 二、100% 实查纯 Apache-2.0 模型阵容

### 1. 唯一学生主干（自主命名，如 `PicTag-Vision-v3`）
- **起点权重**：`SmilingWolf/wd-convnext-tagger-v3`（**Apache-2.0**，纯卷积 ConvNeXt，ARM64 CPU 极快且未来全图兼容安卓 QNN/Vulkan NPU，自带 722 万二次元预训与 R18 Anchor 头，Stage 3 输出 `28×28`、Stage 4 输出 `14×14` 空间特征图）。
- **5 路多合一输出头**（1 次前向全出，直接替代原有 4 个独立视觉模型）：
  1. `danbooru_probs`：核心 Danbooru 通用 + 2026 新角色 + 画风融合标签（对齐新 `taxonomy.json`）
  2. `jtp_probs`：3,715 维兽人 / Furry 标签
  3. `aesthetic_score`：1 维画面美学分
  4. `semantic_embed`：全局 + 压缩空间语义向量（对齐 `fg-clip2-base` 文本塔，**替代 `semantic_vision_q8.onnx`**）
  5. `visual_embed`：384 维视觉相似向量（对齐 `DINOv2-Large`，**替代 `dinov2_small_q8.onnx`**）
  *(另附 1 维轻量 `uncertainty_score` 教师分歧度路由头，用于端侧难图自动触发局部重看)*

### 2. 8 路纯 Apache-2.0 教师团（全部经 HF API 实查确认 `license: apache-2.0`）

| 教师模型 | 分辨率 | 蒸馏职责 |
|---|---|---|
| `pixai-labs/pixai-tagger-v1.0` | 1008×1008 | 显微细节 + 2026-05 新角色 + 4,917 画风标签（跨分辨率蒸馏） |
| `ashen-sensored/wd-eva02-tagger-2026-canary` | 448×448 | 2026-05 新角色 + 校准均衡标签 |
| `Redstonexs/kagami-24k` | 448×448 | 24,000 通用细节标签天花板 |
| `KaraKaraWitch/haruka-tagger` | 448×448 | 98,782 超长尾 2026 新角色 / 微标签补强（18-Query 空间树） |
| `RedRocket/JTP-3` (`jtp-3-ONNX-akasha`) | 384×384 | `jtp_probs`（3,715 兽人标签） |
| `Eugeoter/waifu-scorer-v4-beta` | 384×384 | `aesthetic_score`（画面美学分） |
| `qihoo360/fg-clip2-base`（图像塔） | 原生/224+ | `semantic_embed`（ICML 2026 中英双语细粒度语义 + 空间 Patch） |
| `facebook/dinov2-large` | 224×224 | `visual_embed`（画风/构图/差分 + Stage 3 中层特征对齐） |

---

## 三、9 项跃迁级核心蒸馏与优化技法

1. **三教师共识洗脏标（Label Denoising）**：利用 `pixai + eva02-2026 + kagami` 共识清洗 22 万图 Danbooru 人工漏标——硬标签为 `0` 但三教师一致 `> 0.85` 时，在 `mask_d` 中屏蔽其硬标签负惩罚（绝不冤枉正确预测）；硬标签为 `1` 但三教师全 `< 0.02` 时降权。
2. **竖图白边高清拼图（Canvas-Packing）**：对长宽比 `> 1.6` 的竖图/宽图，训练与推理时不再浪费 50%–67% 纯白边，将全图缩放放在半幅，另一半白边区塞入主体/头部 2× 高清特写（0 额外算力吞掉空白像素）。
3. **语义先验初始化 + Danbooru 逻辑约束**：用 `fg-clip2-base` 文本塔编码词表初始化 `head_d`；训练时叠加 Danbooru 父子隐含惩罚 `ReLU(p_child - p_parent)` 与互斥惩罚 `p_a * p_b`（0 额外推理参数）。
4. **Z-score Logit 标准化蒸馏（CVPR 2024）**：缓存教师原始 Logits 并逐样本做 Z-score 标准化后再蒸馏，彻底消除 `p50≈0.096` 底噪与幅度绑架，叠加 `0.15 * gentle_asl(gamma_neg=1.5, clip=0.0)` 实现反超单教师。
5. **RADIOv2.5 PHI-S 特征均衡 + 双适配器（CVPR 2025）**：对 `fg-clip2` 与 `dinov2-large` 离线特征先做 PHI-S 均方差归一化消除多头梯度冲突；用 `2-layer MLP + LayerNorm + GELU` 同时对齐全局 Summary 与 `14×14` 空间 Patch（原生解锁**手机端局部圈选搜图**与**零样本自定义标签**），并对 Stage 3 `28×28` 做中层特征对齐。
6. **Manifold / Embedding MixUp**：Stage 5 批内做轻度特征空间 MixUp 并同步混合标准化教师 Logits 与特征向量，将 22 万样本隐式扩增为百万级平滑分布。
7. **错误驱动动态难例课程 + 实时 F1 门控**：每 1,500 步跑 500 张真 `TaxonomyMapper` F1 评测，自动抽取 F1 最差与 `male_confusion / pokemon_mix` 出错的 Top-10% 样本动态提权；只存 `best_f1.pt`（且满足 `r18_cos >= 0.990`），连续 2 次不涨自动早停。
8. **Greedy Model Soup（10 分钟免费多模型集成）**：从 `best_f1.pt` 出发，用 3 组微调策略（通用细节 / 角色难例 / 平滑衰减）各极短微调 1,500–2,000 步，在验证集上贪婪寻找最优权重插值 `W_soup = αW_A + βW_B + γW_C`（0 体积和延迟增加）。
9. **逐标签校准烘焙 + 头尾 FP16 混合量化**：在 5,877 张验证集上拟合逐标签温度/偏置 `(a_i, b_i)` 直接乘进末层 `Linear` 权重与偏置（0 新增节点）；导出 ONNX 前做 SmoothQuant 激活平滑，**首层 Stem 与末层分类/投影头锁定 FP16**，中间 95% 主干压 INT8（`ConvInteger == 0`、`ir_version <= 10`、无外挂 `.onnx.data`）。

---

## 四、Google Colab 分阶段执行 SOP

### Phase 0 & 1：数据打包与权重下载（免费 CPU 运行时，0 单元）
1. 挂载 Drive 创建 `/content/drive/MyDrive/PicTag_v3/{meta,data_tars,upstream_models,cache,ckpt,out}`，上传 `index.parquet`（222,511 行）与 `taxonomy.json`。
2. 在 Colab 海外直连下从 HF 拉取 `deepghs/danbooru2024-sfw` 对应 222,511 张 0-R18 图，打包为 16 个无压缩 `.tar` 存进 `data_tars/`。
3. 下载上述 8 路 Apache-2.0 教师 + `wd-convnext-tagger-v3` 到 `upstream_models/`（约 ~7–8 GB）。
4. 编写并通过 `py_compile` 校验全部脚本，用 64 张图跑通端到端冒烟测试。

### Phase 2：Stage 4 教师特征与 Logits 缓存（A100 40GB/80GB，~5–7 小时 / ~35–50 单元）
1. 将 `data_tars/*.tar` 解压至 `/content/work/data/`（~2–3 分钟）。
2. 严格按 `index.parquet` 行序逐个教师跑 BF16 推理并落盘 `.npy`（每完成一个立刻校验 `rows == 222,511`、零 NaN 并同步回 Drive）：
   - 4 路标签教师存**原始 Logits**（`pixai` 喂 1008px，`eva02-2026`、`kagami`、`haruka` 喂 448px），同时计算 `teacher_variance` 供难度路由头使用；
   - 运行**三教师共识洗脏标**生成干净的 `hard_ignore_mask` 与 `fused_logits_zscore`；
   - 跑 `JTP-3`、`Waifu v4`、`fg-clip2-base`（全局 + 空间 Patch，做 PHI-S 统计量）、`DINOv2-Large`（全局 + 中层，做 PHI-S 统计量）。

### Phase 3：Stage 5 多头联训 + Model Soup（A100 40GB/80GB，~6–9 小时 / ~40–60 单元）
1. 加载原版 `wd-convnext-tagger-v3`，冻结备份初始 R18 权重作为 `R18 Anchor`。
2. **Round 1（1 epoch）**：冻结主干，预热全部 5 个输出头与 PHI-S 双适配器（含语义先验初始化）。
3. **Round 2（3 epoch，`CosineAnnealingLR`）**：全量解冻联训，启用 Canvas-Packing 竖图特写拼图、Manifold MixUp、Z-score Logit 损失 + `0.15 * gentle_asl(γ=1.5, clip=0)` + Danbooru 逻辑约束 + PHI-S 语义/视觉余弦损失 + `R18 Anchor (lam=1.0)`。
4. 每 1,500 步执行 500 张真 F1 评测并动态更新难例采样权重，仅刷新 `pure_student_f1` 且 `r18_cos >= 0.990` 时保存 `best_f1.pt` 并备份 Drive。
5. 训练收敛后执行 **3 组极短微调 + Greedy Model Soup**，在验证集上拟合逐标签校准 `(a_i, b_i)` 并烘焙进末层权重。

### Phase 4：全量验收与混合精度 ONNX 导出（A100 / L4，~20 分钟）
1. 导出头尾 FP16 + 主干 SmoothQuant INT8 的 `student_pro_v3_q8.onnx`（目标 ~115–120 MB）及 `fg_clip2_text_q8.onnx`。
2. 在 **4,000 张全量验证集**跑 Stage 7/8 验收：确认纯学生单模型 F1 显著超越旧基线（目标 `0.48+`）、`quant_vs_fp32_cos >= 0.998`、`r18_cos >= 0.990`、`male_err <= 0.08`、`poke_fp <= 0.015`、`semantic R@10` 保住教师 ≥ 92% → 打包回传 Drive。

### Phase 5（独立选做）：纯 Apache-2.0 漫画翻译蒸馏（A100 80GB，~2–3 小时 / ~20–25 单元）
- 拉取 `Qwen/Qwen3-32B` + `Qwen/Qwen3-0.6B`（全 Apache-2.0）→ `vLLM` 合成 5–10 万条日/英→中漫画短气泡语料 → 全量 SFT 微调 `Qwen3-0.6B` → 导出 `Q4_K_M` GGUF（~450 MB）作按需下载语言包。

---

## 五、Android 端侧“去 GPL/AGPL”同步升级清单（全部纯 Apache-2.0 / MIT）

| 操作 | 模型变更 | 协议 | 体积变化 |
|---|---|---|---:|
| **主干替换** | 换上 `student_pro_v3_q8.onnx`（自定义你的正式品牌名），删旧 `student_pro_q8.onnx` | **Apache-2.0** | ~0 MB |
| **彻底去 GPL/删冗余** | 删除 `camie_v2_pruned_q8q4.onnx`（GPL-3.0）、`semantic_vision_q8.onnx`、`dinov2_small_q8.onnx` | 清零 GPL | **-212.7 MB** |
| **更新搜图文本塔** | `fg_clip2_text_q8.onnx` 替换 `semantic_text_q8.onnx` | **Apache-2.0** | 视量化 +30~60 MB |
| **彻底去 AGPL（R18）** | `Marqo/nsfw-image-detection-384`（~7 MB）+ `EraX-NSFW-V1.0 (yolo11n)`（5.5 MB）替换 `nsfw_mobilenet_v2` + `nudenet_640m_q8`（AGPL-3.0） | **Apache-2.0** | **-22.3 MB** |
| **结构分析升级** | 启用现成 `anime_head_yv11s_q8.onnx` 删 `c4_anime_face_q8.onnx`；`PP-OCRv4/v5 mobile_det`（~4.7 MB）替换 `c2_text_det_q8.onnx` | **MIT / Apache-2.0** | **-12.4 MB** |
| **端侧零成本外挂** | 接入**图库 kNN 邻域标签传播**（<20ms 纯矩阵计算，同系列背影图自动补齐角色/作品）+ 翻译/3D 改按需下载 | 纯逻辑代码 | 安装包再减 **~197 MB** |

---

## 六、Colab 200 计算单元预算

- **Phase 0 & 1（拉 22 万图 + 打包 + 下 8 教师）**：免费 CPU → **0 单元**
- **Phase 2（Stage 4 8 路教师缓存，A100）**：~**35–50 单元**
- **Phase 3 & 4（Stage 5 联训 + Model Soup + 验收，A100）**：~**45–65 单元**
- **Phase 5（可选翻译蒸馏，A100 80GB）**：~**20–25 单元**
- **辅助模型 ONNX 量化（L4）**：**<5 单元**
- **合计**：约 **105–145 / 200 单元**，留出充足冗余供复跑或调参。