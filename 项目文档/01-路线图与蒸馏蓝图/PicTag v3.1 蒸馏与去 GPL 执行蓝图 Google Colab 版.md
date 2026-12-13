# PicTag v3.1 终极蒸馏与去 GPL/AGPL 执行蓝图（零坑定稿 · Google Colab 版）

> **用途**：供执行 AI 直接落地。基于 **Google Colab（200 计算单元，A100 + 免费 CPU）+ Google Drive**，产出 **100% 实查纯 Apache-2.0 / MIT** 的多合一移动端视觉引擎（彻底清零 GPL-3.0 与 AGPL-3.0 血统），并附可选漫画翻译蒸馏与 Android 端侧替换清单。

---

## 一、不可逾越的 6 条硬红线

1. **严格 0-R18 服务器红线**：云端严禁出现任何 NSFW / R18 图片，全量 222,511 张图严格来自 `deepghs/danbooru2024-sfw`（`rating=="g"`）。
2. **彻底切断旧 GPL 血统**：**严禁加载旧版 `ckpt/`（含 GPL `Camie v2` 血统）或复用旧 `cache/*.npy`**；学生必须从原版 **Apache-2.0 `SmilingWolf/wd-convnext-tagger-v3`** 从头开始训练。
3. **100% 纯 Apache-2.0 / MIT 锁定**：严禁使用 GPL-3.0（`Camie v2`、`animetimm`）、AGPL-3.0（`NudeNet`）、未声明协议（`waifu-scorer-moas`）、CC-BY-NC（`SakuraLLM`）或受限许可（`cl_tagger_v2`、`DINOv3`、`C-RADIO`）。
4. **Colab 零浪费与无缝断点续训**：
   - 下载数据、打包 16 个无压缩 `.tar`、下载教师权重、脚本 `py_compile` **一律用免费 CPU 运行时（0 单元）**；
   - **严禁直接从 Drive 挂载目录读 22 万张散图**；每次连 A100 先解压 `data_tars/*.tar` 到 `/content/work/data/` 本地 SSD；
   - 每 1,500 步评测时，**无论 F1 是否刷新，均覆盖保存 `resume_latest.pt`（含 `model + optimizer + scaler + scheduler + step + hard_weights`）同步回 Drive**；刷新 F1 时另存 `best_f1.pt`。
5. **验证集防泄漏严格切分**：5,877 张验证集永久切分为 **`val_calib`（1,877 张）**（用于实时 F1 门控、Model Soup 选权、逐标签校准）与 **`val_test`（4,000 张）**（全程锁死，仅在最终 Stage 7/8 跑一次盲测）。
6. **预处理与反盲训门禁**：每个教师全量推理前必须用 3 张参考图跑通 Top-5 对拍（防 RGB/BGR 或归一化搞反）；严禁使用 `ASL(gamma_neg=4.0, clip=0.05)`；严禁恒定 LR 跑多 epoch；严禁放宽验收脚本。

---

## 二、100% 实查纯 Apache-2.0 模型阵容

### 1. 学生主干（自主命名，如 `PicTag-Vision-v3`）
- **起点**：`SmilingWolf/wd-convnext-tagger-v3`（**Apache-2.0**，纯卷积 ConvNeXt，ARM64 CPU 极快且未来全图兼容安卓 QNN/Vulkan NPU；将预处理烘焙进 ONNX 图内，保持 Kotlin 端 RGB `[0,1]` 输入不变）。
- **多合一输出头**（1 次前向全出，直接替代原有 4 个独立视觉模型）：
  1. `danbooru_probs`：核心 Danbooru 通用 + 2026 新角色 + 画风融合标签（对齐统一 `taxonomy.json`）
  2. `jtp_probs`：3,715 维兽人标签
  3. `aesthetic_score`：1 维画面美学分
  4. `semantic_embed`：全局语义向量（对齐 `fg-clip2-base` 文本塔，替代 `semantic_vision_q8`）
  5. `visual_embed`：384 维视觉相似向量（对齐 `DINOv2-Large`，替代 `dinov2_small_q8`）
  6. `spatial_grid`：经 `AvgPool(7×7) + Linear(64)` 压缩的空间语义网格（单图 INT8 存储仅 **~3.1 KB**，解锁**局部圈选元素搜图**且绝不撑爆手机数据库）
  7. `uncertainty_score`：1 维教师分歧度路由分（供端侧难图按需触发局部重看）

### 2. 8 路纯 Apache-2.0 教师（全员经 HF API 实查 `license: apache-2.0`）

| 教师模型 | 输入与预处理注意 | 缓存策略（防爆盘） | 蒸馏职责 |
|---|---|---|---|
| `pixai-labs/pixai-tagger-v1.0` | 1008×1008（按其 `preprocessor_config.json`） | **实时映射到 `taxonomy.json`** → 融合后删原始缓存 | 显微细节 + 2026-05 新角色 + 画风 |
| `ashen-sensored/wd-eva02-tagger-2026-canary` | 448×448 白底居中 **BGR** `(x-0.5)/0.5` | 同上 | 2026-05 新角色 + 均衡校准 |
| `Redstonexs/kagami-24k` | 448×448 白底居中 **BGR** `(x-0.5)/0.5` | 同上 | 24k 通用细节天花板 |
| `KaraKaraWitch/haruka-tagger` | 448×448 白底居中 **RGB** ImageNet 归一化 | **务必推理时实时映射到 `taxonomy.json`**（禁存 9.8 万全量） | 超长尾 2026 角色 / 微标签 |
| `RedRocket/JTP-3` | 384×384 | 离线存 3,715 维 FP16（~1.5 GB） | `jtp_probs` |
| `Eugeoter/waifu-scorer-v4-beta` | 384×384 | 离线存 1 维 FP16（<1 MB） | `aesthetic_score` |
| `qihoo360/fg-clip2-base`（图像塔） | 224+ | **全局向量离线存（~0.3 GB）**；**空间 Patch 在 Stage 5 在线抽** | `semantic_embed` + `spatial_grid` |
| `facebook/dinov2-large` | 224×224 | **全局向量离线存（~0.45 GB）**；**中层特征在 Stage 5 在线抽** | `visual_embed` + Stage 3 细节对齐 |

---

## 三、分阶段执行 SOP（已修复全部 12 项隐患）

### Phase 0 & 1：数据与模型准备（免费 CPU 运行时，0 单元）
1. 挂载 Drive 创建 `/content/drive/MyDrive/PicTag_v3/{meta,data_tars,upstream_models,cache,ckpt,out}`，放入 `index.parquet`（标记 `train=216,634` / `val_calib=1,877` / `val_test=4,000`）与 `taxonomy.json`。
2. 从 HF 拉取 `deepghs/danbooru2024-sfw` 对应 222,511 张 0-R18 图，打包为 16 个无压缩 `.tar` 存入 `data_tars/`。
3. 下载上述 8 路教师 + `wd-convnext-tagger-v3` 到 `upstream_models/`；用 3 张测试图跑通各教师 Top-5 对拍与 64 张样本端到端冒烟测试。

### Phase 2：Stage 4 轻量缓存 + 共识洗标（A100，~4–6 小时 / ~30–45 单元）
1. 将 `data_tars/*.tar` 解压至 `/content/work/data/`（~2–3 分钟）。
2. 4 路标签教师逐个跑 BF16 推理，**实时映射至 `taxonomy.json` 词表**，计算：
   - **三教师共识洗脏标**：原硬标签为 `0` 但 `pixai + eva02-2026 + kagami` 一致 `> 0.85` → 写入 `hard_ignore_mask` 屏蔽硬标签负惩罚；硬标签为 `1` 但三教师全 `< 0.02` → 降权。
   - **融合与瘦身**：生成单份融合软概率（FP16 或 Top-256 稀疏缓存，~1–2 GB）与 `teacher_variance`，校验零 NaN 后**立刻删除 4 份原始大缓存**。
3. 跑 `JTP-3`、`Waifu v4` 以及 `fg-clip2` / `dinov2-large` / 原版 `wd-convnext-v3` 的**全局向量缓存**（总计仅 ~1.2 GB）；另抽 1 万张图算 `fg-clip2` 与 `dinov2-large` 空间特征的 **PHI-S 均方差归一化统计量**（几 MB）落盘并备份 Drive。

### Phase 3：Stage 5 干净基线联训 → 消融精调 → Model Soup（A100，~6–8 小时 / ~40–55 单元）
1. **常驻在线模型**（共占显存 ~2.5 GB，BF16 `torch.no_grad()`）：`fg-clip2-base` 图像塔、`dinov2-large`、**冻结的原版 `wd-convnext-tagger-v3` 主干**（用于全局特征余弦保真，防止纯 SFW 训练拉漂 R18 特征空间）。
2. **首轮干净基线（先移除 MixUp 与 Canvas-Packing，防互相打架）**：
   - **Round 1（1 epoch）**：冻结学生主干，预热 6 个输出头与 PHI-S 双适配器（`head_d` 用 `fg-clip2` 文本塔编码词表做语义先验初始化）。
   - **Round 2（3 epoch，`CosineAnnealingLR`）**：全量解冻联训：
     - **主标签损失**：**带温度缩放的原生概率 BCE**（保绝对阈值语义）+ `0.15 * gentle_asl(gamma_neg=1.5, clip=0.0)`（施加 `hard_ignore_mask`）+ 极轻 Z-score 辅助排序损失 + Danbooru 父子隐含/互斥逻辑正则；
     - **特征与空间损失**：全局语义/视觉余弦损失 + **每 2 步抽样 50% batch** 在线算 `fg-clip2` 空间 Patch（`14×14`→`7×7×64`）与 `dinov2-large` Stage 3 中层 PHI-S 归一化对齐损失；
     - **防漂移保真**：对冻结原版 `wd-convnext-v3` 全局池化特征加轻量余弦保真损失 + `R18 Anchor (lam=1.0)`。
3. **实时真 F1 门控与无缝续训**：每 **1,500 步**在 `val_calib`（1,877 张）上跑真 `TaxonomyMapper` F1，动态更新难例采样权重；**每次必存 `resume_latest.pt` 同步回 Drive**，刷新 F1 且 `r18_cos >= 0.990` 时存 `best_f1.pt`，连续 2 次不涨自动早停。
4. **Greedy Model Soup + 逐标签校准烘焙**：
   - 从 `best_f1.pt` 出发跑 3 组极短微调（各 1,500 步，其中 1 组可单独开启 Canvas-Packing 竖图分类微调并屏蔽空间 Loss），在 `val_calib` 上贪婪权重平均得到 `soup.pt`；
   - 在 `val_calib` 上拟合逐标签校准 `(a_i, b_i)` 并**直接乘进末层 `Linear` 的 `weight` 与 `bias`**（0 新增节点）。

### Phase 4：4,000 张盲测验收 + 混合精度 ONNX 导出（A100 / L4，~20 分钟）
1. 导出 ONNX：**首层 Stem 与末层分类/投影头锁定 FP32**（避免中低端 ARM64 CPU 因缺原生 FP16 算子插入 `Cast` 反向减速），中间 95% 主干经 SmoothQuant 激活平滑后压 **INT8**（确保 `ConvInteger == 0`、`ir_version <= 10`、无 `.onnx.data` 外挂），体积 ~115–120 MB。
2. 在全程未碰过的 **`val_test`（4,000 张）**跑最终盲测验收：纯学生 F1 显著超越旧基线、`quant_vs_fp32_cos >= 0.998`、`r18_cos >= 0.990`、`male_err <= 0.08`、`poke_fp <= 0.015`、`semantic R@10` 保住教师 ≥ 92% → 打包成品与 `fg_clip2_text_q8.onnx` 存回 Drive。

### Phase 5（独立选做）：纯 Apache-2.0 漫画翻译蒸馏（A100 80GB，~2–3 小时 / ~20–25 单元）
- 拉 `Qwen/Qwen3-32B` + `Qwen/Qwen3-0.6B`（Apache-2.0）→ `vLLM` 合成 5–10 万条日/英→中漫画短气泡语料 → 微调 `Qwen3-0.6B` 导出 `Q4_K_M` GGUF（~450 MB）作按需下载语言包。

---

## 四、Android 端侧同步升级清单（100% 纯 Apache-2.0 / MIT）

| 模块 | 变更动作 | 协议 | 体积变化 |
|---|---|---|---:|
| **主干** | 换上新版 `student_pro_v3_q8.onnx`（自由命名），删旧 `student_pro_q8.onnx` | **Apache-2.0** | ~0 MB |
| **去 GPL + 减重** | 删除 `camie_v2_pruned_q8q4.onnx`（GPL）、`semantic_vision_q8.onnx`、`dinov2_small_q8.onnx` | 清零 GPL | **-212.7 MB** |
| **搜图文本塔** | 换上 `fg_clip2_text_q8.onnx` 替换 `semantic_text_q8.onnx` | **Apache-2.0** | +30~60 MB |
| **去 AGPL（R18）** | `Marqo/nsfw-image-detection-384`（~7 MB）+ `EraX-NSFW-V1.0 (yolo11n)`（5.5 MB）替换 `nsfw_mobilenet_v2` + `nudenet_640m`（AGPL） | **Apache-2.0** | **-22.3 MB** |
| **画面结构** | 启用现成 `anime_head_yv11s_q8.onnx` 删 `c4_anime_face_q8.onnx`；`PP-OCRv4/v5 mobile_det`（~4.7 MB）替换 `c2_text_det_q8` | **MIT / Apache-2.0** | **-12.4 MB** |
| **端侧体验外挂** | 接入**图库 kNN 邻域标签传播**（<20ms 补齐背影/特写角色）+ 翻译/3D 改按需下载 + 竖图推理可选 TTA | 纯代码 | 安装包再减 **~197 MB** |

---

## 五、总耗时与 Colab 单元预算

- **Phase 0 & 1（准备与打包）**：免费 CPU，~30–40 分钟，**0 单元**
- **Phase 2（Stage 4 轻量缓存）**：A100，~4–6 小时，**~30–45 单元**
- **Phase 3 & 4（Stage 5 联训 + Model Soup + 盲测导出）**：A100，~6.5–8.5 小时，**~45–60 单元**
- **Phase 5（可选翻译蒸馏）**：A100 80GB，~2–3 小时，**~20–25 单元**
- **总计**：视觉主线约 **11–15 小时（~75–105 / 200 单元）**，加上翻译共 **~100–130 / 200 单元**，留足冗余应对调参或复跑。