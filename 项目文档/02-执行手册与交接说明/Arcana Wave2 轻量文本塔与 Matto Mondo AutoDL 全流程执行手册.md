# Arcana 模型家族第二波（轻量文本塔 + P2 + P3）AutoDL 全流程 AI 接手执行手册

> **适用对象**：接手本项目的云端执行 AI（WorkBuddy / OpenHands / Claude Code / Cursor 等）  
> **目标平台**：AutoDL（推荐 `2× RTX 5090 32GB` 并行，或 `1× RTX 5090 32GB` 串行）  
> **交付目标**：完成 **轻量 768 维文本塔**、**P2（`Arcana-Matto v2`）**、**P3a（`Arcana-Mondo v2`）** 与 **P3b（语境注入漫画翻译 `Qwen3-0.6B/1.7B` GGUF）** 的训练、量化导出、契约审计与打包回传。

## 1. 项目背景、已有资产与不可逾越的红线

### 1.1 已封板资产（严禁重复训练）

以下阶段已 100% 完成并通过盲测验收，本轮任务直接复用底座缓存，严禁重跑：

| 已完成模块 | 核心产物 | 关键指标 / 状态 |
| :--- | :--- | :--- |
| **Phase 0–2 底座缓存** | 46 个 `.tar` 图像分片（222,511 张纯 SFW 图）+ `cache/fused_top256.npz` + `cache/jtp_top128.npz` + `cache/global_embs.npz` + `cache/phis_stats.pt` | **永久冻结**。划分固定为 `train=216,634` (`split==0`)、`val_calib=1,877` (`split==1`)、`val_test=4,000` (`split==2`) |
| **`v1` 主力模型** | `student_v3_2_2_final_fp32.pt` (473 MB) / `student_v3_2_2_q8.onnx` (131.8 MB) / `student_v3_2_2_fp32.onnx` (473.2 MB) | `val_test` Q8 `f1_035=0.6334`、`sem_r10=1.000`、`vis_r10=0.994`、`aes_pearson=0.7983` |
| **P0 检索加速包** | `idf_weights_22k.npy` + `top8k_tag_text_int8.npz` + `arcana_binary_512_proj.onnx` | 7.8 MB，已封板 |
| **P1 `Arcana-Fortuna`** | `fortuna_side_adapter_q8.onnx` (13.34 MB) + `W_char_128x128_fp16.npy` (32 KB) + `fortuna_compose_head.onnx` (5.65 MB) | OC 5-shot `top1=0.9828`，已封板 |
| **Aux 独立外挂** | `marqo_nsfw_384_q8.onnx` (6.51 MB) + `ocr_ppocrv4_mobile/` (3 个 ONNX) | Apache-2.0，已封板（原 833 MB `fg_clip2_text_q8.onnx` 已废弃，由本轮模块一替代） |

### 1.2 七条绝对红线（违反即视为任务失败）

1. **严禁触碰 `val_test`（`split == 2`，4,000 张）**：任何训练、早停、阈值调优、词表统计、模型融合均**只能使用 `train`（`split == 0`）与 `val_calib`（`split == 1`）**。代码里必须写死 `assert` 阻断 `split == 2` 进入 DataLoader。
2. **严禁破坏「Arcana 统一向量宇宙」**：全家族所有视觉模型的 `emb_sem`（768 维，L2 归一化）必须死锁对齐 `global_embs.npz["fgclip2_global"]`，`emb_vis`（1024 维，L2 归一化）必须死锁对齐 `global_embs.npz["dinov2_global"]`。严禁修改目标向量空间或引入旋转对比损失破坏既有坐标。
3. **100% 严格 GPL/AGPL-free**：所有预训练底座、分词器、推理/量化工具链必须是 **Apache-2.0 / MIT / BSD** 协议。严禁引入 Ultralytics（AGPL-3.0）、Apple Sample Code License 等非标准许可代码或权重。
4. **云端严格 0-R18**：AutoDL 云端实例与网盘内严禁出现任何 R18 图像或敏感数据，所有云端数据仅使用纯 SFW 的 222,511 张已清洗图库。
5. **ONNX 移动端量化铁律**：面向端侧的 QInt8 模型（`Arcana-Matto v2`、轻量文本塔）导出审计必须满足 **`ConvInteger == 0`** 且 **`fp16_cast == 0`**（移动端 ONNX Runtime CPU 遇到 `ConvInteger` 速度会暴跌 3–5 倍）。
6. **严禁写满 30 GB 系统盘 `/`**：AutoDL 系统盘极小，**所有数据集、HF 权重缓存、临时文件、Checkpoint 与导出产物必须全部放在 `/root/autodl-tmp/`**。
7. **跑完即验、验完即传、传完即提醒关机**：每个模块完成后立即运行自动化验收脚本并打印标准 JSON 报告；全部回传完毕后立即停止后台进程并提示用户关机止损。

## 2. 推荐算力配置与并行执行拓扑

### 2.1 三档选型对比（AutoDL 实测性价比）

| 方案 | 实例规格 | 预计耗时 | 预估总卡费 | 适用场景 |
| :--- | :--- | :--- | :--- | :--- |
| **方案 A（最推荐）** | **2× RTX 5090 (32 GB × 2)** | **~5 小时** | **约 ¥26–30** | GPU 0 跑「文本塔 → P2 → P3b」，GPU 1 跑「P3a」，两路几乎同时收工 |
| **方案 B（单卡省心）** | **1× RTX 5090 (32 GB)** | **~9 小时** | **约 ¥25** | 全部串行，无需多卡调度，适合挂机过夜 |
| **方案 C（极限省钱）** | **1× RTX 4090 (24 GB)** + API 造数 | **~11 小时** | **约 ¥20** | P3b 漫画翻译语料改用外部低价 API 生成，避开 24 GB 跑 32B 的显存瓶颈 |

### 2.2 双卡 `2× RTX 5090` 并行编排（方案 A）

使用 `tmux` 开两个独立会话，通过 `CUDA_VISIBLE_DEVICES` 严格隔离显存：

- **Session 0（`CUDA_VISIBLE_DEVICES=0`）**：
  1. `00:00 – 00:35`：模块一（轻量 768 维文本塔蒸馏 + 导出验收）
  2. `00:35 – 02:20`：模块二（P2 `Arcana-Matto v2` HGNetv2 @ 384 蒸馏 + 导出验收）
  3. `02:20 – 04:20`：模块四（P3b `Qwen3-32B-AWQ` 造漫画语料 + `Qwen3-0.6B/1.7B` LoRA 微调 + GGUF 量化）
- **Session 1（`CUDA_VISIBLE_DEVICES=1`）**：
  1. `00:00 – 05:00`：模块三（P3a `Arcana-Mondo v2` `ConvNeXt-Large` 448 主训 + 512 高分微调 + Model Soup + 导出验收）

## 3. 阶段 0：AutoDL 环境初始化与资产预检（约 10 分钟）

### 3.1 目录结构与环境变量固化

在启动任何脚本前，必须将环境变量写入 `~/.bashrc` 并立即 `source`：

```bash
export WORK_ROOT=/root/autodl-tmp/arcana_wave2
export DATA_ROOT=/root/autodl-tmp/PicTag_v3_2_2   # 若数据盘路径不同，启动前先 ls /root/autodl-tmp 确认
export HF_HOME=/root/autodl-tmp/hf_cache
export TORCH_HOME=/root/autodl-tmp/torch_cache
export PIP_CACHE_DIR=/root/autodl-tmp/pip_cache
export TMPDIR=/root/autodl-tmp/tmp
export HF_ENDPOINT=https://hf-mirror.com
export PYTHONUNBUFFERED=1

mkdir -p $WORK_ROOT/{scripts,ckpts,logs,exports_wave2,data_synth} $HF_HOME $TORCH_HOME $PIP_CACHE_DIR $TMPDIR
source /etc/network_turbo  # 开启 AutoDL 学术加速（拉取 GitHub/HF 更稳定）
```

### 3.2 启动前强制资产与磁盘预检

执行以下核验，**任何一项缺失都必须立即暂停并回报用户，不得自行编造或重跑 Phase 0–2**：

1. **磁盘与显卡检查**：
   - `nvidia-smi`：确认 GPU 型号、显存（32 GB / 24 GB）与驱动正常。
   - `df -h / /root/autodl-tmp`：确认 `/root/autodl-tmp` 剩余空间 **>= 120 GB**。
2. **底座数据完整性核验**：
   - `shards/`：46 个 `.tar` 分片齐全。
   - `config/split_manifest.jsonl`：总行数 **222,511**，`split==0` 为 `216,634`，`split==1` 为 `1,877`，`split==2` 为 `4,000`。
   - `config/taxonomy.json`：22,000 Danbooru 标签 + 8,886 JTP-3 标签词表。
   - `cache/fused_top256.npz`、`cache/jtp_top128.npz`、`cache/global_embs.npz`、`cache/phis_stats.pt` 全部可读。
   - **关键键名验证**（历史真坑，务必按此精确键名读取）：
     - `global_embs.npz` 真实键名为：`fgclip2_global`（`[N, 768]`）、`dinov2_global`（`[N, 1024]`）、`aesthetic_scores`（`[N]`）。
     - `phis_stats.pt` 真实键名为：`phis["dinov2"]["mean"|"std"]`、`phis["fgclip2"]["mean"|"std"]`。
   - `exports/student_v3_2_2_final_fp32.pt`（473 MB，供 P2 的低秩 22k 头 SVD 初始化使用）。
   - `models/fg_clip2_base`（若本地没有，用 `HF_ENDPOINT=https://hf-mirror.com` 拉取 `qihoo360/fg-clip2-base`）。
3. **公共依赖安装**（建议为 `vLLM` 建独立 venv 避免与训练 PyTorch 冲突）：
   - 主训练环境：`pip install -U timm onnx onnxruntime-gpu onnxscript transformers safetensors scipy tqdm`
   - P3b 推理造数环境（可选独立 venv `/root/autodl-tmp/venv_vllm`）：`vllm`、`peft`、`trl`、`bitsandbytes`、`datasets`、`accelerate`

## 4. 模块一：轻量 768 维多语言文本塔蒸馏（`arcana_text_tower`）

### 4.1 为什么必须重做（前车之鉴）

此前直接导出完整 `fg_clip2_base` 文本塔并做 INT8 量化，得到 `fg_clip2_text_q8.onnx`：
- 体积高达 **833.05 MB**（其中 256k 多语言大词表 Embedding 矩阵未量化就占了 ~786 MB），手机端根本装不下；
- 且直接 INT8 量化导致严重精度漂移（`parity_cos = 0.7666`）。

### 4.2 目标架构与词表裁剪方案

- **教师模型**：冻结的 `FG-CLIP2-Base` 文本编码器，输出 L2 归一化 768 维向量 `emb_sem`（与手机端所有图库向量 100% 同空间）。
- **学生骨架（纯 Apache-2.0 / MIT）**：
  - 首选：**`BAAI/bge-small-zh-v1.5`**（中文极强，4 层/6 层 512 维，词表 21,128，原生仅 ~24M 参数）或 **`intfloat/multilingual-e5-small`**（12 层 384 维，支持中/英/日，**必须做词表裁剪**：将原 250k XLM-R 词表裁剪保留高频 **40,000 个 token**——覆盖全部中英日常用字、标点、ASCII 与 Danbooru 常用子词，Embedding 矩阵体积直接从 ~380 MB 砍至 ~30 MB FP16）。
  - 推荐策略：**优先选 `intfloat/multilingual-e5-small` + 40k 词表裁剪**（天然同时懂中文自然语言、英文 Danbooru tag、日文角色名）+ 一层 `Linear(384 → 768)` 投影头 + L2 Normalize。
- **总参数量与目标体积**：
  - 裁剪后 Embedding（`40,000 × 384`）FP16 存约 **30 MB**（或 INT8 按行量化约 **15 MB**），Transformer 12 层 + 投影头 QInt8 约 **18–22 MB**。
  - **最终 ONNX 体积目标：35–50 MB**（相比 833 MB 缩小 18 倍）。

### 4.3 蒸馏语料构造（离线一次抽教师特征，~25 万条文本）

不依赖外部大规模下载，3 分钟即可在本地拼出高质量二次元搜图语料：
1. **22,000 条 Danbooru 原始英文标签**（去下划线 + 原样双份，共 44,000 条）与 **8,886 条 JTP-3 标签**。
2. **中英日二次元高频标签翻译与同义词组合**（可用 `train` 集每张图的真实多标签组合随机采样 2–6 个 tag 拼成自然短语，如 `white hair, red eyes, school uniform, rain, umbrella`，采样 **150,000 条**）。
3. **中文自然语言检索句模板**（覆盖「发色/瞳色 + 服饰 + 动作 + 场景 + 画风 + 构图 + 光影」随机组合，约 **50,000 条**）。
4. **教师离线缓存**：用冻结 `FG-CLIP2-Base` 对全部 ~25 万条文本跑一次前向（batch=512，5090 仅需 **2 分钟**），落盘 `text_teacher_embs.fp16.npy`。

### 4.4 损失函数、训练与量化导出

- **损失函数**：
  $$\mathcal{L}_{\text{text}} = (1 - \cos(e_s, e_t)) + 0.5 \cdot \text{SmoothL1}(e_s, e_t) + 0.2 \cdot \mathcal{L}_{\text{InfoNCE}}(e_s, e_t, \tau=0.07)$$
  其中 `InfoNCE` 使用 batch 内其他样本作为负样本，确保近似词的相对排序（R@10）不坍塌。
- **训练超参**：`AdamW`，`lr=3e-4`（Cosine 衰减），`batch_size=256`，`epochs=15`（5090 约 **20–25 分钟**）。
- **防精度漂移量化导出**：
  - 导出 `arcana_text_tower_fp32.onnx`（输入 `input_ids [B, 64]`、`attention_mask [B, 64]` `int64`；输出 `emb_sem [B, 768]` L2 归一化 `float32`）。
  - 动态量化时**仅量化 `MatMul` / `Gemm`（`op_types_to_quantize=["MatMul", "Gemm"]`）**，严禁量化 `LayerNorm` 与 `Softmax`；若 Embedding 表用 QInt8 导致 `parity_cos < 0.98`，则将 Embedding 保留 FP16（或使用 `per_channel=True` 对称量化），确保最终 `arcana_text_tower_q8.onnx` 同时满足体积与精度。
- **导出产物**：`exports_wave2/arcana_text/` 下包含 `arcana_text_tower_q8.onnx`、`tokenizer.json`（裁剪后词表）、`text_io_contract.json`。

### 4.5 模块一验收门禁

- 体积 `<= 55 MB`（理想 `35–48 MB`），`ConvInteger == 0`。
- 学生 FP32 vs 教师 `FG-CLIP2-Base` 在留出 5,000 条中英日混合测试句上平均 `cos >= 0.95`。
- 量化保真度（学生 Q8 vs 学生 FP32）`parity_cos >= 0.990`。
- 端到端跨模态检索校验：用 `arcana_text_tower_q8.onnx` 编码 `val_calib`（1,877 张图）的标签组合句，检索 `global_embs.npz["fgclip2_global"][val_calib]`，与原版 `FG-CLIP2-Base` 相比 **R@10 掉点 `< 0.02`**。

## 5. 模块二：P2 — `Arcana-Matto v2` 手机极速主模型

### 5.1 架构与 I/O 契约（与 `v1` 100% 接口兼容）

- **输入契约**：`input [batch, 3, 384, 384]` `float32`，预处理与 `v1` 一致：`white_pad_square -> bicubic_384 -> RGB_to_BGR -> (x / 127.5) - 1.0`（分辨率从 448 降至 384，计算量直降 27%）。
- **骨干网络**：`timm` 纯 Apache-2.0 **`hgnetv2_b4.ssld_stage2_ft_in1k`**（或 `hgnetv2_b3` 若 B4 体积略超 42 MB；先跑一次干测确认导出 Q8 体积）。严禁使用需要多分支重参数化的 RepViT 未融合结构。
- **低秩瓶颈 22k 分类头（立省 15–30 MB）**：
  - 将标准 `Linear(C, 22000)` 替换为两层无偏置+有偏置瓶颈：`Linear(C, 320, bias=False) -> Linear(320, 22000, bias=True)`（`320 × 22000 ≈ 7.0M` 参数，INT8 仅 ~7 MB）。
  - **SVD 热启动初始化**：从 `student_v3_2_2_final_fp32.pt` 读取 `v1` 的 `head_d.weight`（`[22000, 1024]`）与 `head_d.bias`（`[22000]`），做截断奇异值分解 $W = U \Sigma V^T$，取前 `r=320` 个奇异值，将 $U_{:,:r}\Sigma_{:r}^{1/2}$ 赋给第二层 `Linear(320, 22000)` 并保留原 bias；若骨干维度 $C \ne 1024$，第一层用 Kaiming 初始化、前 1 个 epoch 线性探测热身即可。
- **完整 6-head 输出（与 `v1` 键名与维度完全一致）**：
  - `logits_d [B, 22000]`、`logits_j [B, 8886]`（也可做 `C -> 256 -> 8886` 低秩瓶颈）、`aes [B]`、`emb_sem [B, 768]`（L2）、`emb_vis [B, 1024]`（L2）、`sp_64 [B, 64, 7, 7]`（从最后一层 `12×12` 自适应平均池化到 `7×7` 再投影 64 维）。

### 5.2 防负类梯度淹没的 Top-K 非对称多标签蒸馏

**核心教训**：22,000 类中每张图只有 ~35 个正类，如果对全量 22k 维统一做 $T=2.0$ 软化或全量 Smooth-L1，21,965 个极易负类的梯度会彻底淹没正类导致 F1 归零。必须严格分区计算：

1. **活跃候选集** $\mathcal{S} = \text{GT}_{\text{pos}} \cup \text{Top-}512(\text{Teacher}_{\text{fused}})$（直接复用 `cache/fused_top256.npz` 里的 Top-256 稀疏索引 + `GT_pos`，无需全量 22k 教师前向）：
   $$\mathcal{L}_{\text{active}} = \frac{1}{|\mathcal{S}|} \sum_{j \in \mathcal{S}} \left[ T^2 \cdot \text{BCE}\!\left(\sigma\!\left(\frac{z_{s,j}}{T}\right), \sigma\!\left(\frac{z_{t,j}}{T}\right)\right) + 0.25 \cdot \text{SmoothL1}(z_{s,j}, z_{t,j}) \right], \quad T = 2.0$$
2. **极易负类集** $\mathcal{N} = \{1, \dots, 22000\} \setminus \mathcal{S}$：保持 $T = 1.0$，使用轻权重 **Asymmetric Loss（ASL，`gamma_neg=4, clip=0.05`）** 压制假阳性，权重系数 `0.15`（按有效样本归一，严禁直接求和压垮活跃集）。
3. **JTP-3 头**：同法复用 `cache/jtp_top128.npz`。
4. **向量与美学死锁**：
   - `emb_sem`：`(1 - cos) + 0.5 * SmoothL1` 对齐 `global_embs.npz["fgclip2_global"]`，权重 `2.0`。
   - `emb_vis`：`(1 - cos) + 0.5 * SmoothL1` 对齐 `global_embs.npz["dinov2_global"]`，权重 `2.0`。
   - `aes`：`SmoothL1` 对齐 `global_embs.npz["aesthetic_scores"]`，权重 `0.5`。
   - `sp_64`：在 Stage 2 最后 2 个 epoch 可选开轻量自蒸馏对齐 `v1` 的 `sp_64`（或直接使用最后一层特征线性投影 + 方差正则，不拖慢主训速度）。

### 5.3 训练调度与 ONNX QInt8 导出

- **数据读取防坑**：`build_tar_index` 必须白名单过滤扩展名 `(".jpg", ".jpeg", ".png", ".webp")`，严禁让同名 `.json` 覆盖图片偏移。
- **训练超参（RTX 5090 32 GB）**：
  - `BF16` 混合精度，`batch_size=128`（`num_workers=8, pin_memory=True, persistent_workers=True`）。
  - **Phase A（1 epoch 线性热身）**：冻结骨干，仅训 6 个头，`lr=1e-3`。
  - **Phase B（10–12 epochs 全量蒸馏）**：全量解冻，`AdamW(weight_decay=1e-2)`，骨干 `lr=3e-4`、分类头 `lr=6e-4`，Cosine 退火 + EMA（`decay=0.999`）。
  - 每 1 个 epoch 在 `val_calib`（1,877 张）上评测 `f1_035 / best_f1 / sem_r10 / vis_r10 / aes_pearson`，保存 Top-3 checkpoint，训练结束对 Top-3 做 **Model Soup** 权平均。
- **ONNX 导出与静态/动态量化**：
  - 先导出 `arcana_matto_v2_fp32.onnx`（opset 17/18，动态 batch）。
  - 用 `onnxruntime.quantization.quantize_dynamic` 仅量化 `MatMul / Gemm` 或按 `v1` 经验证的 QInt8 流水线导出 `arcana_matto_v2_q8.onnx`；**务必运行节点审计脚本**，确认 `ConvInteger == 0`、`fp16_cast == 0`、`logits_d_cos(FP32 vs Q8) >= 0.995`。
  - 若 `hgnetv2` 卷积层较多导致动态量化体积偏大（> 45 MB），可对卷积权重采用 **权重量化（Weight-Only / FP16-storage 或 MatMul 量化 + 裁剪至 `hgnetv2_b3`）**，绝不允许出现 `ConvInteger` 节点。

### 5.4 模块二验收门禁

- `arcana_matto_v2_q8.onnx` 体积 **`30–45 MB`**，`ConvInteger == 0`，`fp16_cast == 0`。
- `val_calib` Q8 指标：`best_f1` 相比 `v1` 掉点 `< 0.015`（目标 `>= 0.618`），`sem_r10 >= 0.990`，`vis_r10 >= 0.985`，`aes_pearson >= 0.785`。
- 输出 `exports_wave2/arcana_matto_v2/`：`arcana_matto_v2_q8.onnx`、`arcana_matto_v2_fp32.onnx`、`matto_v2_io_contract.json`、`p2_val_calib_report.json`。

## 6. 模块三：P3a — `Arcana-Mondo v2` PC 旗舰视觉底座

### 6.1 架构与分辨率策略

- **骨干网络**：`timm` 纯 MIT/Apache-2.0 **`convnext_large_mlp.clip_laion2b_soup_ft_in12k_in1k_384`**（约 198M 参数，步长 32，二次元与图文对齐起手极强）。
- **分类头与输出**：PC 端不追求极致压缩，使用完整高容量头（`head_d: 1536 -> 22000`、`head_j: 1536 -> 8886`、`head_sem: 1536 -> 768`、`head_vis: 1536 -> 1024`、`head_aes: 1536 -> 1`、`head_sp64: 1536 -> 64`）。
- **两阶段分辨率课程**：
  1. **主训阶段（`448×448`，`14×14` 特征图）**：8 epochs，复用 `train`（216,634 张）全量多教师缓存。
  2. **高分精调阶段（`512×512`，`16×16` 特征图）**：2 epochs，小学习率 `3e-5` 精调，显著提升冷门角色配饰与小物件打标精度。

### 6.2 32 GB 显存（RTX 5090）工程配置

- 开启 `torch.amp.autocast("cuda", dtype=torch.bfloat16)` + `model.set_grad_checkpointing(True)`（ConvNeXt-Large 开启梯度检查点在 32 GB 上可稳开 `batch_size=64`，配合 `grad_accum=2` 达成等效 `batch=128`，显存占用 ~24–26 GB，无 OOM 风险）。
- 损失函数与 `v1` Phase 3 Stage 5 及模块二保持一致（`fused_top256` 软化 BCE + 轻权重 ASL + `emb_sem` / `emb_vis` 死锁 + `aes` + 在线 PHI-S 若需对齐 `sp_64` 可在最后 1 epoch 引入）。
- **导出格式**：PC 旗舰主要跑在用户本地 **RTX 4060 / 桌面 GPU（DirectML / CUDA）或高配 CPU** 上，导出：
  - `arcana_mondo_v2_fp16.onnx`（~400 MB，PC GPU 推理主力，显存省一半、速度翻倍）
  - `arcana_mondo_v2_fp32.onnx`（~800 MB，母版归档）
  - 可选 `arcana_mondo_v2_q8.onnx`（~220 MB，PC 纯 CPU 档）

### 6.3 模块三验收门禁

- `val_calib` FP16/FP32 指标：`best_f1` **必须严格高于 `v1` 在 `val_calib` 上的基线**（预期提升 `+0.015 ~ +0.025`），`sem_r10 >= 0.998`，`vis_r10 >= 0.995`，`aes_pearson >= 0.805`。
- FP16 ONNX 无 NaN/Inf（抽样 100 张 `val_calib` 图校验输出最大值与余弦一致性 `>= 0.999`）。
- 输出 `exports_wave2/arcana_mondo_v2/`：`arcana_mondo_v2_fp16.onnx`、`arcana_mondo_v2_fp32.onnx`、`mondo_v2_io_contract.json`、`p3a_val_calib_report.json`。

## 7. 模块四：P3b — 零幻觉语境漫画翻译（`Qwen3-0.6B` & `1.7B`）

### 7.1 端侧统一推理协议（训练与 App 推理 100% 一致）

彻底解决旧 Marian 模型「缺主语乱翻、语气生硬」的问题，每条样本统一采用以下轻量 Chat 格式（单次输入严格控制在 `< 256 tokens`）：

```text
[System]
你是专业日漫汉化翻译。结合画面标签与前文语境，将当前日文气泡台词翻译为自然、符合角色语气的简体中文。仅输出译文，不要解释。

[User]
画面标签: 1girl, angry, blushing, school_uniform
前文:
- 笨蛋，你到底在看哪里啊！
- 才、才不是在担心你呢。
当前台词: 勘違いしないでよねっ！

[Assistant]
别给我会错意了啊！
```

### 7.2 语料合成策略（25,000–30,000 条高质量日漫对话）

- **在 RTX 5090 (32 GB) 上部署教师模型**：
  - **严禁直接加载 BF16 或 FP8 版 `Qwen3-32B`**（32B FP8 权重本身就 ~32 GB，必 OOM！）。
  - 必须使用 **4-bit 量化版 `Qwen/Qwen3-32B-AWQ`**（权重 ~19.5 GB，Apache-2.0），通过独立 venv 的 vLLM 启动：
    ```bash
    vllm serve Qwen/Qwen3-32B-AWQ \
      --quantization awq_marlin \
      --dtype half \
      --gpu-memory-utilization 0.88 \
      --max-model-len 2048 \
      --max-num-seqs 64 \
      --port 8000
    ```
  - **关闭思考模式（Thinking Mode）**：调用时在 `extra_body={"chat_template_kwargs": {"enable_thinking": False}}` 显式关闭 `<think>`，防止生成大量无效思考 token 拖慢 5 倍速度。
  - **若走方案 C（RTX 4090 24 GB）**：跳过本地 vLLM，直接用并发脚本调用用户指定的外部大模型 API 生成同等格式 `manga_ja2zh_train.jsonl`。
- **语料多样性配比（25,000 条，分批次按题材+人设并发生成并去重）**：
  1. 日常校园 / 恋爱喜剧 / 傲娇 / 敬语 / 关西腔口语对白（40%）
  2. 战斗 / 奇幻 / 科幻 / 热血中二招式与宣言（20%）
  3. 极短气泡（1–5 字感叹词、省略主语、断句气泡、拟声词/拟态词）（25%）
  4. **OCR 噪声鲁棒样本**（15%：程序随机对日文源句注入 5–10% 常见 OCR 误识——如片假名 `ロ/口`、`シ/ツ`、`ソ/ン` 混淆、缺失标点、假名注音混入——让模型学会结合上下文自动纠错翻对）。
- **质量清洗门禁**：过滤空译文、中文字数比例 `< 40%`、包含「翻译如下」「注：」「`<think>`」等废话前缀的样本，以及与前文完全复读的样本；保留 500 条作验证集。

### 7.3 微调与 GGUF 量化导出

分别微调两个纯 Apache-2.0 基座，均在 **关闭 thinking 模式** 的 ChatML 模板下做 SFT：
1. **`Qwen/Qwen3-0.6B`**（手机端按需下载包）：全参 SFT 或 `LoRA (r=32, alpha=64, target=all-linear)`，3 epochs，`lr=2e-4`，5090 约 **15 分钟**。
2. **`Qwen/Qwen3-1.7B`**（PC 端高精度包）：`LoRA (r=32, alpha=64, target=all-linear)`，3 epochs，`lr=1.5e-4`，5090 约 **25 分钟**。

合并权重（`merge_and_unload()`）后，拉取并编译 `llama.cpp`（MIT 协议）转为端侧 GGUF：
- `convert_hf_to_gguf.py --outtype f16`
- `./llama-quantize model-f16.gguf arcana_manga_qwen3_0.6b_q4_k_m.gguf Q4_K_M`（约 **400 MB**）
- `./llama-quantize model-f16.gguf arcana_manga_qwen3_1.7b_q4_k_m.gguf Q4_K_M`（约 **1.05 GB**）

### 7.4 模块四验收门禁

- 用 `llama-cli` 实测加载两个 GGUF 文件，跑通 30 条涵盖省略主语、拟声词、OCR 错字的测试台词：
  - 0 乱码、0 `<think>` 泄漏、0 解释性废话、0 无限复读。
  - 输出格式严格为纯简体中文译文，且正确响应 `画面标签` 中的情绪/性别线索。
- 输出 `exports_wave2/arcana_manga_translate/`：`arcana_manga_qwen3_0.6b_q4_k_m.gguf`、`arcana_manga_qwen3_1.7b_q4_k_m.gguf`、`manga_prompt_contract.json`、`eval_30_samples.jsonl`。

## 8. 最终交付物总清单与关机核对

全部完成后，`/root/autodl-tmp/arcana_wave2/exports_wave2/` 必须包含以下结构，并生成汇总 `wave2_summary_report.json`：

| 目录 | 必交文件 | 预估体积 | 验收核心指标 |
| :--- | :--- | :--- | :--- |
| `arcana_text/` | `arcana_text_tower_q8.onnx` + `tokenizer.json` + `text_io_contract.json` | ~35–48 MB | `ConvInteger==0`；教师 `cos>=0.95`；Q8 `parity>=0.99` |
| `arcana_matto_v2/` | `arcana_matto_v2_q8.onnx` + `arcana_matto_v2_fp32.onnx` + `matto_v2_io_contract.json` | Q8 ~30–45 MB | `ConvInteger==0`；`val_calib` F1 掉点 `<0.015` |
| `arcana_mondo_v2/` | `arcana_mondo_v2_fp16.onnx` + `arcana_mondo_v2_fp32.onnx` + `mondo_v2_io_contract.json` | FP16 ~400 MB | `val_calib` F1 严格高于 `v1`；无 NaN |
| `arcana_manga_translate/` | `arcana_manga_qwen3_0.6b_q4_k_m.gguf` + `arcana_manga_qwen3_1.7b_q4_k_m.gguf` + `manga_prompt_contract.json` + `eval_30_samples.jsonl` | ~400 MB + ~1.05 GB | 30 条抽检无乱码/无 `<think>` 泄漏 |

**回传与止损收尾**：
1. 将 `exports_wave2/` 打包为分卷或按模块压缩包（`tar -cf - ...`），确认 SHA-256 校验码。
2. 确认用户已通过 AutoDL 控制台 / SCP / 网盘完成下载或已转移到持久化网盘后，**立即停止所有后台进程（vLLM / tmux）并提醒用户关机**，防止空转扣费。

## 9. 全流程高频错误与排障手册（Troubleshooting Matrix）

以下涵盖我们在 P0/P1/Aux 阶段真实踩过的坑以及 AutoDL 跑本轮任务最易遇到的故障，执行 AI 遇到报错时必须优先按此表定位处理：

| 编号 | 阶段 | 典型报错 / 异常现象 | 根因分析 | 标准处理方法 |
| :--- | :--- | :--- | :--- | :--- |
| **E01** | 数据加载 | `PIL.UnidentifiedImageError` 或图片数少一半 | `.tar` 分片中混有同名 `.json` 元数据文件，构建 tar 索引时 `.json` 覆盖了 `.jpg` 键 | `build_tar_index` 必须强制白名单过滤后缀 `(".jpg", ".jpeg", ".png", ".webp")`，忽略其他文件 |
| **E02** | 蒸馏训练 | `RuntimeError: Inference tensors cannot be saved for backward` | 在 `with torch.inference_mode():` 下生成的张量（如教师特征或增强结果）进入了后续 autograd 计算图 | 教师前向统一改用 `with torch.no_grad():`，必要时对传出张量调用 `.clone().detach()` |
| **E03** | 缓存读取 | `KeyError: 'emb_sem'` 或 `KeyError: 'dinov2'` | 误用文档简称读取 `.npz` 键名 | `global_embs.npz` 真实键名固定为 `fgclip2_global`、`dinov2_global`、`aesthetic_scores` |
| **E04** | AutoDL 磁盘 | `OSError: [Errno 28] No space left on device` | HuggingFace / pip / PyTorch 默认把权重缓存写进 30 GB 系统盘 `/` | 立即 `rm -rf ~/.cache/huggingface ~/.cache/pip`，将 `HF_HOME`、`TORCH_HOME`、`PIP_CACHE_DIR`、`TMPDIR` 全部指向 `/root/autodl-tmp/` |
| **E05** | 网络拉取 | `ConnectionError` / 下载 HuggingFace 模型卡死或极慢 | 国内直连 HF 不稳定或未开学术加速 | 执行 `source /etc/network_turbo` 并设置 `export HF_ENDPOINT=https://hf-mirror.com`；大文件下载用 `huggingface-cli download --resume-download` |
| **E06** | P2 训练 | 22k 标签 F1 一直接近 0，或预测全为 0 / 全为 1 | 对 22k 全量负类做了 $T=2.0$ 软化，或 ASL 负类权重过大把 35 个正类梯度淹没 | 严格只在 $\mathcal{S} = \text{GT}_{\text{pos}} \cup \text{Top-}256/512$ 上算 $T=2.0$ 软化 BCE；负类集保持 $T=1.0$ 且 ASL 权重先从 `0.1` 起步；同时检查 `logits_d` 初始 bias 是否沿用 `v1` |
| **E07** | P2 SVD 初始化 | SVD 初始化后前几个 step loss 暴涨或出现 `NaN` | `v1` 分类头奇异值跨度大，直接全量解冻+高学习率冲坏骨干 BN/LN | 第一阶段务必冻结骨干线性热身 1 个 epoch；对 SVD 后的 `U*sqrt(S)` 做一次前向标准差校验，确保初始输出 logits 均值约 `-5 ~ -7`（符合稀疏多标签先验） |
| **E08** | ONNX 量化 | 导出 Q8 后节点审计发现 `ConvInteger > 0` 或手机实测比 FP32 还慢 | 对 `Conv` 节点做了静态/动态整数化，Android ORT CPU 缺乏对应高效内核 | 量化时强制指定 `op_types_to_quantize=["MatMul", "Gemm"]`；若模型含大量卷积导致体积略大，改用更小骨干（`hgnetv2_b3`）或权重量化，严禁放行 `ConvInteger > 0` |
| **E09** | 文本塔裁剪 | 裁剪词表后推理报错 `IndexError` 或检索 `cos` 暴跌至 0.1 | `tokenizer.json` 重映射 ID 后未同步更新 `special_tokens`（`cls/sep/pad/unk`）或 Embedding 行索引错位 | 裁剪词表时必须固定保留所有 special tokens 在原位或同步更新 `tokenizer_config.json`，并写单元测试：验证同一句文本在裁剪前后送入原始权重前向输出的向量 `cos == 1.0` |
| **E10** | 文本塔量化 | 文本塔 Q8 化后 `parity_cos < 0.90`（复现 833 MB 旧版坑） | Embedding 或 LayerNorm 激活分布离群值大，per-tensor INT8 截断严重 | 保持 `LayerNorm` / `Softmax` 为 FP32，`MatMul` 开启 `per_channel=True`；Embedding 表保留 FP16 存储（40k×384 FP16 仅 30 MB，精度零损失） |
| **E11** | P3a 显存 | `ConvNeXt-Large @ 512` 报 `CUDA Out of Memory` | 512×512 特征图翻倍，batch=64 超过 32 GB 显存 | 确保 `model.set_grad_checkpointing(True)` 已生效，将 512 精调阶段降至 `batch_size=32` + `grad_accum=4`（等效 128），并关闭不用的缓存张量 |
| **E12** | P3b 造数 | 5090 (32 GB) 启动 `Qwen3-32B` 直接 OOM | 拉错了 BF16（64 GB）或 FP8（32 GB 无 KV cache 空间）权重 | 必须拉取 4-bit **`Qwen/Qwen3-32B-AWQ`**，加 `--quantization awq_marlin --gpu-memory-utilization 0.88 --max-model-len 2048`；若仍紧则设 `--max-num-seqs 32` |
| **E13** | P3b 依赖冲突 | 安装 `vllm` 后原 `torch` / `timm` / `onnxruntime` 报错不兼容 | `vllm` 会强制升降级 `torch` 和 `transformers` 版本 | 强制把 `vllm` 装在独立虚拟环境 `/root/autodl-tmp/venv_vllm` 中，绝对不要污染主训练 Python 环境 |
| **E14** | P3b 生成与 GGUF | Qwen3 输出里夹带 `<think>...</think>`，或 `llama.cpp` 转 GGUF 失败 | Qwen3 默认开启思考模式；旧版 `llama.cpp` 不支持 Qwen3 架构 | 造数与微调均显式传 `enable_thinking=False` 并用正则清洗残留标签；`llama.cpp` 必须拉取最新 `master` 分支编译后再跑 `convert_hf_to_gguf.py` |
| **E15** | 长跑中断 | SSH 断连导致训练进程被 SIGHUP 杀掉 | 未放进后台持久化会话 | 所有耗时 > 5 分钟的脚本一律在 `tmux` 内运行，重定向日志 `2>&1 | tee logs/xxx.log`，且脚本支持 `--resume auto` 自动续跑最新 checkpoint |
