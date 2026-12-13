# PicTag v3.2 终极蒸馏与去 GPL/AGPL 执行蓝图（零坑定稿 · Google Colab 版）

> **用途**：供执行 AI 直接落地。基于 **Google Colab（200 计算单元，A100 + 免费 CPU）+ Google Drive**，产出 **100% 实查纯 Apache-2.0 / MIT** 的多合一移动端视觉引擎（彻底清零旧版 GPL-3.0 与 AGPL-3.0 血统），兼顾最高综合能力、手机端极致速度与零炸机工程稳健性。

---

## 一、6 条不可逾越的工程红线

1. **严格 0-R18 服务器红线**：云端严禁出现任何 NSFW / R18 图片，全量 222,511 张图严格来自 `deepghs/danbooru2024-sfw`（`rating=="g"`）。
2. **彻底切断旧 GPL 血统**：**严禁加载旧版 `ckpt/`（含 GPL `Camie v2` 血统）或复用旧 `cache/*.npy`**；学生必须从原版 **Apache-2.0 `SmilingWolf/wd-convnext-tagger-v3`** 从头训练。
3. **100% 纯 Apache-2.0 / MIT 锁定**：严禁引入 GPL-3.0（`Camie v2`、`animetimm`）、AGPL-3.0（`NudeNet`）、未声明协议（`waifu-scorer-moas`）、CC-BY-NC（`SakuraLLM`）或受限许可（`cl_tagger_v2`、`DINOv3`、`C-RADIO`）。
4. **Colab 零浪费与防毁档原子续训**：
   - 下载数据、流式预缩打包、下载教师权重、脚本 `py_compile` **一律使用免费 CPU 运行时（0 单元）**；
   - **严禁直接从 Drive FUSE 读 22 万散图**；每次连 A100 先解压 `data_tars/*.tar` 到 `/content/work/data/` 本地 SSD；
   - 每 1,500 步评测时，无论 F1 是否刷新，均按 **“先写 `/tmp/resume.pt` → 复制到 Drive `resume_latest.pt.tmp` → `os.replace` 原子替换”** 备份完整断点（含 `model + optimizer + scaler + scheduler + step + hard_weights`），刷新 F1 时同方式原子备份 `best_f1.pt`。
5. **验证集防泄漏严格切分**：5,877 张验证集永久切分为 **`val_calib`（1,877 张）**（用于温度校准 $T_k$、实时 F1 门控、Model Soup 选权、逐标签校准）与 **`val_test`（4,000 张）**（全程锁死，仅在最终 Stage 7/8 跑一次盲测）。
6. **预处理对拍与反盲训门禁**：每个教师全量推理前必须用 3 张测试图做 Top-5 对拍（防 RGB/BGR 搞反）；严禁使用 `ASL(gamma_neg=4.0, clip=0.05)`；严禁恒定 LR 跑多 epoch；严禁放宽验收脚本。

---

## 二、100% 实查纯 Apache-2.0 模型阵容

### 1. 唯一学生主干（自主命名，如 `PicTag-Vision-v3`）
- **起点**：`SmilingWolf/wd-convnext-tagger-v3`（**Apache-2.0**，纯卷积 ConvNeXt，ARM64 CPU 极快且未来全图兼容安卓 QNN/Vulkan NPU；将 RGB→BGR 与归一化烘焙进 ONNX 图内，Kotlin 端保持 RGB `[0,1]` 输入零改动）。
- **多合一输出头**（1 次前向全出，直接替代原有 4 个独立视觉模型，目标总包 **~110–118 MB**）：
  1. `danbooru_probs`：核心 Danbooru 通用 + 2026 新角色 + 画风融合标签（对齐统一 `taxonomy.json`）
  2. `jtp_probs`：裁剪保留 **Top-800 ~ 1,200 高频兽人/亚人标签**（甩掉 2,500 个全负死维度，Per-Channel INT8 仅占 ~1 MB，保住兽人能力不掉）
  3. `aesthetic_score`：1 维画面美学分
  4. `semantic_embed`：全局语义向量（对齐 `fg-clip2-base` 文本塔，替代 `semantic_vision_q8`）
  5. `visual_embed`：384 维视觉相似向量（对齐 `DINOv2-Large`，替代 `dinov2_small_q8`）
  6. `spatial_grid`：经 `AvgPool(7×7) + Linear(64)` 压缩的空间语义网格（单图 INT8 存储仅 **~3.1 KB**，解锁**局部圈选元素搜图**且绝不爆手机数据库）
  7. `uncertainty_score`：1 维教师分歧度路由分（供端侧难图按需触发局部重看）

### 2. 8 路纯 Apache-2.0 教师（全员经 HF API 实查 `license: apache-2.0`）

| 教师模型 | 输入与预处理要点 | 缓存与防爆盘策略 | 蒸馏职责 |
|---|---|---|---|
| `pixai-labs/pixai-tagger-v1.0` | 1008×1008（原生 `preprocessor_config.json`） | **推理时实时映射至 `taxonomy.json`** → 温度校准融合后删原始缓存 | 显微细节 + 2026-05 新角色 + 画风 |
| `ashen-sensored/wd-eva02-tagger-2026-canary` | 448×448 白底居中 **BGR** `(x-0.5)/0.5` | 同上 | 2026-05 新角色 + 均衡校准 |
| `Redstonexs/kagami-24k` | 448×448 白底居中 **BGR** `(x-0.5)/0.5` | 同上 | 24k 通用细节天花板 |
| `KaraKaraWitch/haruka-tagger` | 448×448 白底居中 **RGB** ImageNet 归一化 | **务必推理时实时映射至 `taxonomy.json`**（禁存 9.8 万全量） | 超长尾 2026 角色 / 微标签 |
| `RedRocket/JTP-3` | 384×384 | 离线存筛选后的 Top-1,000 维 FP16（~0.4 GB） | `jtp_probs` |
| `Eugeoter/waifu-scorer-v4-beta` | 384×384 | 离线存 1 维 FP16（<1 MB） | `aesthetic_score` |
| `qihoo360/fg-clip2-base`（图像塔） | **全局离线用原生预处理；空间在线用白底 Padding→224** | 全局向量离线存（~0.3 GB）；空间 Patch 在 Stage 5 在线抽 | `semantic_embed` + `spatial_grid` |
| `facebook/dinov2-large` | **全局离线用原生预处理；中层在线用白底 Padding→224** | 全局向量离线存（~0.45 GB）；中层特征在 Stage 5 在线抽 | `visual_embed` + Stage 3 细节对齐 |

---

## 三、分阶段执行 SOP

### Phase 0 & 1：流式预缩打包与权重准备（免费 CPU 运行时，0 单元）
1. 挂载 Drive 创建 `/content/drive/MyDrive/PicTag_v3/{meta,data_tars,upstream_models,cache,ckpt,out}`，放入 `index.parquet`（标记 `train=216,634` / `val_calib=1,877` / `val_test=4,000`）与 `taxonomy.json`。
2. 从 HF 拉取 `deepghs/danbooru2024-sfw` 对应 222,511 张 0-R18 图，**边下边按长边 `1024px`（JPEG q=92）流式预缩放写入 16 个无压缩 `.tar`** 存至 `data_tars/`（总盘仅 ~25–35 GB，不爆免费 CPU 磁盘，对 1008px `pixai` 零精度损失，且解码提速 2–3 倍）。
3. 下载上述 8 路教师 + `wd-convnext-tagger-v3` 到 `upstream_models/`；用 3 张测试图跑通各教师 Top-5 对拍与 64 张样本端到端冒烟测试。

### Phase 2：Stage 4 轻量缓存 + 温度校准 + 共识洗标（A100，~4–5 小时 / ~25–38 单元）
1. 将 `data_tars/*.tar` 并行解压至 `/content/work/data/`（~1–2 分钟）。
2. 4 路标签教师逐个跑 BF16 推理并**实时映射至 `taxonomy.json`**：
   - **融合前温度校准**：在 `val_calib`（1,877 张）上为 4 路标签教师各自拟合 1 个标量温度 $T_k$（最小化 NLL），再用校准后的概率做加权融合与 `teacher_variance` 计算；
   - **三教师共识洗脏标**：硬标签为 `0` 但 `pixai + eva02-2026 + kagami` 校准后一致 `> 0.85` → 写入 `hard_ignore_mask` 屏蔽硬标签负惩罚；硬标签为 `1` 但三教师全 `< 0.02` → 降权；
   - **缓存瘦身**：只保留单份融合软概率（FP16 或 Top-256 稀疏缓存，~1–2 GB）与 `uncertainty_score`，校验零 NaN 后**立刻删除 4 份原始大缓存**。
3. 跑 `JTP-3`（Top-1,000）、`Waifu v4` 及 `fg-clip2` / `dinov2-large` 的**原生预处理全局向量**（合计 ~1.2 GB）；另抽 1 万张图（白底 Padding→224）算 `fg-clip2` 与 `dinov2-large` 空间特征的 **PHI-S 均方差归一化统计量**（几 MB）落盘并原子备份回 Drive。

### Phase 3：Stage 5 干净基线联训 → 精调 → Model Soup（A100，~6–8 小时 / ~40–55 单元）
1. **常驻在线模型**（共占显存 ~2.5 GB，BF16 `torch.no_grad()`）：`fg-clip2-base` 图像塔、`dinov2-large`、冻结的原版 `wd-convnext-tagger-v3` 主干。
2. **首轮干净基线（关闭 MixUp 与 Canvas-Packing，防逻辑冲突与空间错位）**：
   - **Round 1（1 epoch）**：冻结学生主干，预热全部输出头与 PHI-S 适配器（`head_d` 用 `fg-clip2` 文本塔编码词表做语义先验初始化）。
   - **Round 2（3 epoch，`CosineAnnealingLR`）**：全量解冻联训：
     - **主标签损失**：**带温度缩放的原生概率 BCE**（保绝对阈值语义）+ `0.15 * gentle_asl(gamma_neg=1.5, clip=0.0)`（施加 `hard_ignore_mask`）+ 极轻 Z-score 辅助排序损失 + Danbooru 父子隐含/互斥逻辑正则；
     - **全局与空间对齐**：全局 `semantic_embed` / `visual_embed` 余弦损失 + **每 2 步抽样 50% batch** 对同一白底 Padding 图像分别 Resize 至 448（学生）与 224（在线教师），计算 `7×7` 空间 Patch 与 Stage 3 中层的 PHI-S 归一化对齐损失（保证 1:1 像素坐标对齐）；
     - **防漂移（不锁死可塑性）**：对冻结原版 `wd-convnext-v3` 全局特征仅加低权重余弦保真（放宽至 `~0.95`），R18 头保留轻量 Anchor（端侧硬拦截由独立 `Marqo + EraX` 兜底）。
3. **实时真 F1 门控与原子续训**：每 **1,500 步**在 `val_calib`（1,877 张）上跑真 `TaxonomyMapper` F1，动态提权难例；**每次必原子备份 `resume_latest.pt` 至 Drive**，刷新 F1 时原子备份 `best_f1.pt`，连续 2 次不涨自动早停。
4. **Greedy Model Soup + 逐标签校准烘焙**：
   - 从 `best_f1.pt` 出发跑 3 组极短微调（各 1,500 步，其中 1 组可单独开启 Canvas-Packing 竖图分类微调并屏蔽空间 Loss），在 `val_calib` 上贪婪权重平均得到 `soup.pt`；
   - 在 `val_calib` 上拟合逐标签校准 `(a_i, b_i)` 并**直接乘进末层 `Linear` 的 `weight` 与 `bias`**（0 新增算子）。

### Phase 4：4,000 张盲测验收 + ARM64 友好混合量化导出（A100 / L4，~20 分钟）
1. **ONNX 量化策略（体积 ~110–118 MB，ARM64 CPU 速度最优）**：
   - **权重 Per-Channel INT8**：ConvNeXt 中间主干 + 末层大分类头（`danbooru_probs`、`jtp_probs`）权重压 Per-Channel INT8（激活与 Bias 保持 FP32，**不压 Depthwise Conv 静态激活、不用 SmoothQuant、不锁 FP16**，彻底杜绝 ARM64 `Cast` 减速与 `ConvInteger` 算子报错）；
   - **轻量头锁 FP32**：首层 Stem（<0.1 MB）与 `semantic_embed` / `visual_embed` / `spatial_grid` 投影头（共 ~3 MB）保持 FP32，确保检索余弦几乎无损；
   - 校验：`ConvInteger == 0`、`ir_version <= 10`、单文件无外挂 `.onnx.data`。
2. 在全程锁死的 **`val_test`（4,000 张）**跑最终盲测：纯学生 F1 显著超越旧基线（目标 `0.48+`）、`quant_vs_fp32_cos >= 0.998`、`male_err <= 0.08`、`poke_fp <= 0.015`、`semantic R@10` 保住教师 ≥ 92% → 打包成品与 `fg_clip2_text_q8.onnx` 原子备份至 Drive。

### Phase 5（独立选做）：纯 Apache-2.0 漫画翻译蒸馏（A100 80GB，~2–3 小时 / ~20–25 单元）
- 拉 `Qwen/Qwen3-32B` + `Qwen/Qwen3-0.6B`（Apache-2.0）→ `vLLM` 合成 5–10 万条日/英→中漫画短气泡语料 → 微调 `Qwen3-0.6B` 导 `Q4_K_M` GGUF（~450 MB）作按需下载语言包。

---

## 四、Android 端侧同步升级清单（100% 纯 Apache-2.0 / MIT）

| 模块 | 变更动作 | 协议 | 体积变化 |
|---|---|---|---:|
| **主干** | 换上 `student_pro_v3_q8.onnx`（自由命名，~115 MB），删旧 `student_pro_q8.onnx` | **Apache-2.0** | ~-3 MB |
| **去 GPL + 减重** | 删除 `camie_v2_pruned_q8q4.onnx`（GPL）、`semantic_vision_q8.onnx`、`dinov2_small_q8.onnx` | 清零 GPL | **-212.7 MB** |
| **搜图文本塔** | 换上 `fg_clip2_text_q8.onnx` 替换 `semantic_text_q8.onnx` | **Apache-2.0** | +30~60 MB |
| **去 AGPL（R18）** | `Marqo/nsfw-image-detection-384`（~7 MB）+ `EraX-NSFW-V1.0 (yolo11n)`（5.5 MB）替换 `nsfw_mobilenet_v2` + `nudenet_640m`（AGPL） | **Apache-2.0** | **-22.3 MB** |
| **画面结构** | 启用现成 `anime_head_yv11s_q8.onnx` 删 `c4_anime_face_q8.onnx`；`PP-OCRv4/v5 mobile_det`（~4.7 MB）替换 `c2_text_det_q8` | **MIT / Apache-2.0** | **-12.4 MB** |
| **端侧体验外挂** | 接入**图库 kNN 邻域标签传播**（<20ms 补齐背影/特写角色）+ 翻译/3D 改按需下载 + 竖图推理可选 TTA | 纯代码 | 安装包再减 **~197 MB** |

---

## 五、总耗时与 Colab 200 单元预算

- **Phase 0 & 1（流式 1024px 打包 + 下 8 教师）**：免费 CPU，~40–60 分钟，**0 单元**
- **Phase 2（Stage 4 轻量缓存 + 温度校准 + 共识洗标）**：A100，~4–5 小时，**~25–38 单元**
- **Phase 3 & 4（Stage 5 联训 + Model Soup + 4,000 张盲测导出）**：A100，~6–8 小时，**~40–55 单元**
- **Phase 5（可选漫画翻译蒸馏）**：A100 80GB，~2–3 小时，**~20–25 单元**
- **总计**：视觉主线约 **10–13 小时（~65–93 / 200 单元）**，加上翻译共 **~85–118 / 200 单元**（剩余近一半冗余）。