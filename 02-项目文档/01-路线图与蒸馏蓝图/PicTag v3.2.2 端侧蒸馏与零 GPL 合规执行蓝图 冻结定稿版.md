# PicTag v3.2.2 端侧视觉大模型蒸馏与零 GPL/AGPL 合规执行蓝图（冻结定稿版）

> **版本状态**：v3.2.2（在 v3.2.1 基础上完成第 3 轮深度工程审计与收口优化）
>
> **目标平台**：Android ARM64 CPU 优先（ONNX Runtime Mobile），同步兼容未来 QNN / NNAPI / Vulkan 加速
>
> **训练环境**：Google Colab（200 Compute Units，A100 40GB 为主）+ Google Drive（需预留 $\ge 75\text{ GB}$ 空间）
>
> **核心底线**：**100% 纯 Apache-2.0 / MIT 开源合规**、**云端严格 0-R18**、**零 GPL 历史血统继承**、**综合能力与端侧速度双升不降**

## 1. v3.2.1 → v3.2.2 本轮核心收口优化清单

本轮审计聚焦于“**不增加多余算法复杂度，只堵住会导致训练掉点、推理变慢或 Colab 炸盘的隐蔽工程漏洞**”，共落实 6 项高收益修正：

| 优化模块 | v3.2.1 遗留隐患 | v3.2.2 最终修正方案 | 预期收益 | 
| ----- | ----- | ----- | ----- | 
| **1. `head_d` 新增标签初始化与两阶段热身** | 2026 新增冷门标签若默认 `bias=0.0`，第 1 步预测概率 `0.5` 会产生巨幅梯度尖峰，冲坏 `wd-convnext-v3` 预训练特征 | 新增标签偏置按先验对数几率初始化 $b_j = \text{clip}(\log\frac{\pi_j}{1-\pi_j}, -8, -2)$；前 **1,000 步冻结主干**仅热身新头与新增行，再全量解冻差分学习率训练 | 保护预训练特征不漂移，消除训练前期震荡，收敛更快更稳 | 
| **2. 标签融合缓存稀疏化（Top-256）** | 全量 22 万 × 2 万词表 FP16 稠密缓存占 **\~8.9 GB**，且容易引入历史 v2 出现过的非零底噪（`p50 ≈ 0.096`） | 实时映射并融合后，仅存 **Top-256 稀疏索引 + FP16 概率**（`uint16[N,256]` + `float16[N,256]`），总计仅 **\~228 MB**；全局词表覆盖掩码 `mask_d` 仅几 KB | 存储缩小 **40 倍**，Stage 5 直接全量常驻内存零磁盘 I/O，同时清除底噪 | 
| **3. 空间对齐与多标签数据增强一致性** | `RandomResizedCrop` 会裁掉边缘物体导致多标签真值失真；随机翻转若未同步给在线空间教师会破坏 `7×7` 空间坐标对齐 | **禁用 `RandomResizedCrop`**，全程统一白底等比补齐（White-Pad Square）；若启用水平翻转，须同步作用于学生与在线空间教师（且跳过含方向性标签样本） | 兼顾多标签召回精度与 `7×7` 局部圈选搜图几何对齐 | 
| **4. 轻量级残差适配器与梯度配平** | 单个线性层直接从主干映射语义/视觉空间，易与多标签分类几何相互拉扯 | `head_sem`、`head_vis`、`head_spatial` 采用 `LayerNorm → Linear → GELU → Linear` 轻量瓶颈适配器；训练中监控主干梯度占比，保证标签任务占主干梯度的 **55%–65%** | 避免多任务负迁移，让 F1 与中文搜图 `R@10` 同时抬升 | 
| **5. ONNX 量化算子精准锁死（天然零 `ConvInteger`）** | ConvNeXt 含 `7×7` Depthwise Conv，若盲目对全图做动态量化会生成 ARM64 CPU 不友好的 `ConvInteger` | 利用 ConvNeXt 96%+ 参数集中在 `MatMul/Gemm` 的结构特性，量化时显式限定 `op_types_to_quantize=['MatMul', 'Gemm']`（Per-Channel `QInt8`），7×7 Depthwise Conv 与 Stem/轻量头天然保留 FP32 | 天然满足 `ConvInteger == 0`、零 FP16 Cast 开销，体积稳控 **110–118 MB** | 
| **6. Per-Tag 校准收缩防过拟合 + A100 40GB 省币策略** | 稀有标签在 `val_calib`（1,877 张）上正样本极少，独立拟合温度 $T_j$ 易过拟合；盲选 A100 80GB 单位成本高 40% | 对正样本 $<20$ 的标签施加向类目温度 $T_g$ 的 L2 收缩并截断 $T_j \in [0.5, 2.5]$；Phase 2/3 主力改用 **A100 40GB**（\~5.3 CU/h，BF16 显存占用 \~18–20 GB 完全足够） | 防止长尾标签阈值漂移，总耗币压低至 **65–95 CU**（200 CU 富余一半以上） | 

## 2. 100% 纯 Apache-2.0 / MIT 模型选型与合规清单

所有参与蒸馏、替换与端侧部署的模型均经 Hugging Face 元数据核验为 **Apache-2.0** 或 **MIT**，彻底剥离 GPL-3.0（`camie-tagger-v2`、`animetimm`）、AGPL-3.0（`nudenet_640m`、Ultralytics YOLO11 衍生权重）、无协议模型（`waifu-scorer-moas`）及非商用/自定义限制模型（`cl_tagger_v2`、`DINOv3`、`C-RADIO`、`SakuraLLM`）。

### 2.1 云端教师与学生主干矩阵

| 角色 | 模型名称 | 开源协议 | 输入规格（实测核对项） | 核心职责与来源 | 
| ----- | ----- | ----- | ----- | ----- | 
| **学生主干** | `SmilingWolf/wd-convnext-tagger-v3` | Apache-2.0 | `448×448` BGR 白底等比补齐 | 统一视觉主干（\~88.6M 参数），纯 CNN 架构对 ARM64 CPU 与未来 NPU 极度友好，[Hugging Face](https://www.google.com/search?q=https%3A%2F%2Fhuggingface.co%2FSmilingWolf%2Fwd-convnext-tagger-v3) | 
| **标签教师 1** | `pixai-labs/pixai-tagger-v1.0` | Apache-2.0 | `1008×1008` RGB | 30,877 标签（含 4,917 画风标签，2026-05 截断），[Hugging Face](https://www.google.com/search?q=https%3A%2F%2Fhuggingface.co%2Fpixai-labs%2Fpixai-tagger-v1.0) | 
| **标签教师 2** | `ashen-sensored/wd-eva02-tagger-2026-canary` | Apache-2.0 | `448×448` BGR | 16,473 标签（2026-05-18 截断，P=R F1=0.5416），[Hugging Face](https://www.google.com/search?q=https%3A%2F%2Fhuggingface.co%2Fashen-sensored%2Fwd-eva02-tagger-2026-canary) | 
| **标签教师 3** | `Redstonexs/kagami-24k` | Apache-2.0 | `448×448` BGR | 24k 通用标签，新图 micro-F1 0.671（同系参考 [danbooru-tagger-v1](https://www.google.com/search?q=https%3A%2F%2Fhuggingface.co%2FRedstonexs%2Fdanbooru-tagger-v1)） | 
| **标签教师 4** | `KaraKaraWitch/haruka-tagger` | Apache-2.0 | RGB ImageNet Norm | 98,782 超大词表（2026 角色/长尾补齐），[Hugging Face](https://www.google.com/search?q=https%3A%2F%2Fhuggingface.co%2FKaraKaraWitch%2Fharuka-tagger) | 
| **兽人/e621 教师** | `RedRocket/JTP-3` | Apache-2.0 | 按官方配置核验 | 专精 Furry / e621 标签分支 `head_j`，[Hugging Face](https://www.google.com/search?q=https%3A%2F%2Fhuggingface.co%2FRedRocket%2FJTP-3) | 
| **美学教师** | `Eugeoter/waifu-scorer-v4-beta` | Apache-2.0 | RGB | 连续美学打分回归 `head_a`，[Hugging Face](https://www.google.com/search?q=https%3A%2F%2Fhuggingface.co%2FEugeoter%2Fwaifu-scorer-v4-beta) | 
| **语义搜图教师** | `qihoo360/fg-clip2-base` | Apache-2.0 | `224×224` RGB CLIP Norm | ICML 2026 中英双语细粒度 CLIP（全局 + 空间 Patch），[Hugging Face](https://www.google.com/search?q=https%3A%2F%2Fhuggingface.co%2Fqihoo360%2Ffg-clip2-base) | 
| **视觉相似教师** | `facebook/dinov2-large` | Apache-2.0 | `224×224` RGB ImageNet Norm | 视觉构图相似 + 局部空间特征，[Hugging Face](https://www.google.com/search?q=https%3A%2F%2Fhuggingface.co%2Ffacebook%2Fdinov2-large) | 

### 2.2 端侧 Android APK 模型资产对照（v1.2.7 → v3.2.2）

| 功能模块 | v1.2.7 现状（总计 \~681.5 MB） | v3.2.2 目标替换方案 | 协议状态 | 体积与速度变化 | 
| ----- | ----- | ----- | ----- | ----- | 
| **主标签 + 语义视觉 + 以图搜图** | `student_pro_q8` (117.8 MB) + `camie_v2` (105.6 MB, **GPL**) + `semantic_vision_q8` (83.8 MB) + `dinov2_small_q8` (23.3 MB) | **单模型合一**：`student_v3_2_2_q8.onnx`（\~112–118 MB） | **Apache-2.0** | 体积净减 **\~215 MB**；单图视觉前向从 4 次合并为 **1 次（\~180–220 ms）** | 
| **语义搜图文本塔** | `semantic_text_q8` (93.0 MB, Chinese-CLIP) | `fg_clip2_text_q8.onnx`（\~100–115 MB，参考 [Immich ONNX](https://www.google.com/search?q=https%3A%2F%2Fhuggingface.co%2Fpigzhou%2Ffg-clip2-base-immich)） | **Apache-2.0** | 中英细粒度语义检索显著增强 | 
| **独立 R18 审核** | `nudenet_640m_q8` (25.0 MB, **AGPL**) + `nsfw_mobilenet_v2` (9.8 MB) | `marqo_nsfw_384_q8.onnx`（\~6–8 MB，[Marqo-384](https://www.google.com/search?q=https%3A%2F%2Fhuggingface.co%2FMarqo%2Fnsfw-image-detection-384)） | **Apache-2.0** | 体积净减 **\~27 MB**，二次元/写实/AI 图综合准确率 98.41% | 
| **文字检测** | `c2_text_det_q8` (11.8 MB) | `ppocrv4_mobile_det.onnx` / `ppocrv5`（\~4.7 MB，[PP-OCRv5](https://www.google.com/search?q=https%3A%2F%2Fhuggingface.co%2Fblog%2Fbaidu%2Fppocrv5)） | **Apache-2.0** | 体积减半，漫画气泡/竖排检出更稳 | 
| **动漫人脸/头部** | `c4_anime_face_q8` (5.3 MB, MIT) + `anime_head_yv11s_q8` (9.4 MB, 未启用且含 Ultralytics AGPL 风险) | 保留 `c4_anime_face_q8` (MIT)，**彻底删除** `anime_head_yv11s_q8` | **MIT** | 体积净减 9.4 MB，消除 AGPL 隐患 | 
| **3D 空间深度** | `depth_anything_v2_small_q8` (26.0 MB) | 保留不变 | **Apache-2.0** | 稳定不变 | 
| **离线翻译（可选 Phase 5）** | Marian `ja_zh` (170.8 MB, 仅日→中) | 初期保留 Marian；Phase 5 可选升级 `Qwen3-0.6B` INT4（[Qwen3](https://www.google.com/search?q=https%3A%2F%2Fhuggingface.co%2FQwen%2FQwen3-1.7B)） | **Apache-2.0** | 升级后补齐英/日/韩→中漫画翻译 | 

## 3. 统一学生模型架构与多头数学设计

### 3.1 网络拓扑（单次前向，六路输出）

学生模型以 `SmilingWolf/wd-convnext-tagger-v3`（`convnext_base`，输入 `448×448` BGR，末层特征图 `14×14×1024`，全局平均池化后 `1024-d`）为唯一共享视觉主干：

1. **`head_d`（Danbooru 统一标签头）**：`Linear(1024, V_d)`（`V_d ≈ 18,000–22,000`，由 `taxonomy.json` 严格锁定）。

   * **权重继承**：与原版 `wd-convnext-v3` 重合的标签直接拷贝原权重与偏置。

   * **新增标签初始化**：2026 新增标签权重初始化为 $\mathcal{N}(0, 10^{-3})$，偏置初始化为先验对数几率 $b_j = \text{clip}\left(\log\frac{\pi_j}{1-\pi_j}, -8.0, -2.0\right)$。

2. **`head_j`（JTP-3 兽人/e621 标签头）**：`Linear(1024, V_j)`，继承或按先验偏置初始化。

3. **`head_a`（美学打分头）**：`LayerNorm(1024) → Linear(1024, 256) → GELU → Linear(256, 1)`，对齐 `waifu-scorer-v4-beta`。

4. **`head_sem`（全局语义检索头）**：`LayerNorm(1024) → Linear(1024, 1024) → GELU → Linear(1024, D_clip)` + L2 归一化，对齐 `fg-clip2-base` 全局特征。

5. **`head_vis`（全局视觉相似头）**：`LayerNorm(1024) → Linear(1024, 1024) → GELU → Linear(1024, D_dino)` + L2 归一化，对齐 `dinov2-large` 全局 CLS 特征。

6. **`head_spatial`（局部圈选空间头）**：对主干 `14×14×1024` 特征图先做 `AdaptiveAvgPool2d((7, 7))`，经 `Conv1x1(1024→512) → GELU → Conv1x1(512→64)` 输出 `7×7×64`（端侧按 INT8 存储仅 **\~3.1 KB/图**）；训练期额外挂接两个临时线性投影 `proj_sp_clip(64 → D_clip)` 和 `proj_sp_dino(64 → D_dino)` 对齐在线教师，**导出 ONNX 时丢弃临时投影层**（端侧检索时可轻量映射或直接用 64-d 紧凑局部特征做局部相似度匹配）。

   * *注：若端侧需直接用文本搜局部区域，可在 `head_spatial` 后保留一个极小的 `Linear(64, D_clip)`（仅 `64×768 = 49K` 参数 ≈ 0.1 MB），只在查询时对候选图做矩阵乘，存储依然维持 3.1 KB/图。*

### 3.2 多教师校准、共识去噪与损失函数

汲取历史 v2 两次失败教训（Run 1 `ASL(γ=4.0, clip=0.05)` 导致 6.3 万步假阳性通胀至 F1 `0.248`；Run 2 纯双 BCE 无 ASL 被教师封顶在 `0.406`），v3.2.2 采用以下经严格数学校验的配方：

* **数据切分红线（严防泄露）**：

  * `train`：216,634 张（全部来自 `deepghs/danbooru2024-sfw`，`rating=="g"`，严格 0-R18）。

  * `val_calib`：1,877 张（仅用于教师温度校准 $T_{k,g}$、融合权重拟合、Per-Tag 阈值校准与 Model Soup 选型）。

  * `val_test`：4,000 张（**全程绝对锁死**，仅在最终验收门禁运行一次，与历史 v1/v2 同口径对比）。

* **分门类温度缩放与掩码感知融合**：

  * 在 `val_calib` 上为每位标签教师 $k$ 按类目 $g \in \{\text{General}, \text{Character}, \text{Artist/Style}\}$ 分别拟合温度 $T_{k,g}$，避免单个全局温度扭曲角色与通用标签分布。

  * 对每个标签 $j$ 仅在覆盖该标签的教师集合 $\mathcal{K}_j$ 内做加权平均（Mask-Aware Fusion），并按共识规则对原始 Danbooru 漏标做保守去噪（仅当 $\ge 3$ 位教师一致给出 $p > 0.85$ 时补正软/硬目标权重）。

* **核心多标签损失 `loss_d`**（全部施加静态有效词表掩码 `mask_d`）：
  

  $$
  \mathcal{L}_d = 0.70 \cdot \mathcal{L}_{\text{BCE}}^{\text{soft}}(z_d, p_{\text{fused}}) + 0.15 \cdot \mathcal{L}_{\text{BCE}}^{\text{hard}}(z_d, y_{\text{hard}}) + 0.15 \cdot \mathcal{L}_{\text{ASL}}^{\text{gentle}}(z_d, y_{\text{hard}};\, \gamma_- = 1.5,\, \text{clip} = 0.0)
  $$

  * **`clip = 0.0`** 彻底消灭负样本梯度死区，杜绝长步数假阳性膨胀；**`γ_- = 1.5`** 温和提升稀疏正样本召回，赋予学生反超教师单模型的能力。

* **特征保真与空间对齐损失**：

  * **特征保真 `loss_fidelity`**：Stage 5 显存常驻冻结原版 `wd-convnext-tagger-v3`（BF16 仅 \~0.35 GB），对全局池化特征施加轻量余弦保真损失 $\lambda_{\text{fid}} = 0.05$，防止主干在纯 SFW 训练下发生剧烈分布漂移（端侧 R18 硬拦截交由独立 `Marqo-384`）。

  * **在线空间对齐 `loss_spatial`**：Stage 5 显存常驻冻结 `fg-clip2-base` + `dinov2-large`（224px BF16 共 \~1.5 GB），按 **50% 步频随机采样**执行前向，剥离 CLS 与 Register Token 后 `AdaptiveAvgPool2d((7, 7))`，结合 Phase 2 在 1 万张图上统计的 **PHI-S 通道均衡统计量**（参考 [NVIDIA RADIOv2.5](https://www.google.com/search?q=https%3A%2F%2Farxiv.org%2Fhtml%2F2412.07679v2)）做余弦 + SmoothL1 对齐，彻底省去 >180 GB 离线空间缓存。

  * **全局语义/视觉对齐 `loss_sem`、`loss_vis`**：直接读取 Phase 2 落盘的 \~1.2 GB 全局嵌入缓存，使用 `CosineEmbedding + InfoNCE(in-batch)` 联合损失，保证中文/英文检索 `R@10` 稳定超越历史 `0.627` 基线。

* **训练调度与两阶段防震荡策略**：

  * **Stage 5a（Head Warmup，前 1,000 步）**：冻结 ConvNeXt 主干，仅训练新头与 `head_d` 新增行，`lr = 1e-3`，AdamW (`wd = 1e-2`)。

  * **Stage 5b（全量精调，3 Epoch ≈ 20,300 步，Effective BS = 32）**：解冻全主干，采用 `CosineAnnealingLR`（`lr_bb = 3e-5 → 1e-6`，`lr_head = 1.5e-4 → 2e-6`），启用 **WeightedRandomSampler** 对历史短板（男性伪娘、非宝可梦生物、兽人、漫画）定向过采样。

  * **首轮基线保持极简纯净**：不启用 `Canvas-Packing`、不启用 `Manifold MixUp`、不启用逐样本 `Z-score Logit Standardization`（单标签 Softmax 技巧不适配多标签 Sigmoid），确保消融归因 100% 清晰。

## 4. Google Colab（200 CU）分阶段执行路线图与防断连架构

### 4.1 算力与存储预算总览（按 A100 40GB \~5.35 CU/h 测算）

| 阶段 | 执行内容 | 推荐硬件 | 预计时长 | 预计消耗 CU | Drive 增量空间 | 
| ----- | ----- | ----- | ----- | ----- | ----- | 
| **Phase 0** | 流式下载 `danbooru2024-sfw` (`rating=="g"`) → 缩放至最长边 1024px JPEG q=92 → 打包为 45 个 `shard_xx.tar` 同步至 Drive 并清理本地 `/tmp` | Colab 免费 CPU | 2–3 小时 | **0 CU** | \~32–38 GB | 
| **Phase 1** | 下载 8 位纯 Apache-2.0 教师 + 学生主干至 Drive + **3 图 Top-5 预处理红线自检**（强制核验 RGB/BGR 与归一化） | Colab 免费 CPU / T4 | 0.5 小时 | **0–1 CU** | \~12–15 GB | 
| **Phase 2 (Stage 4)** | 逐一加载标签/美学/全局语义视觉教师推理 222,511 张图；实时映射 `taxonomy.json` → 拟合 $T_{k,g}$ → 生成 **Top-256 稀疏融合缓存（\~228 MB）** + 全局嵌入（\~1.2 GB）+ 1 万图 PHI-S 统计量（\~2 MB），立即删除原始稠密临时缓存 | **A100 40GB** | 4.5–6 小时 | **24–32 CU** | \~1.5 GB | 
| **Phase 3 (Stage 5)** | 两阶段训练（Warmup + 3 Epoch）+ 实时真 F1 门控 + 原子断点续训 + 多指标门控 Greedy Model Soup（2–3 个轻量分支）+ Per-Tag 收缩校准烘焙 | **A100 40GB** | 7.5–10 小时 | **40–54 CU** | \~3–5 GB | 
| **Phase 4 (Stage 7/8)** | ONNX 导出 + `MatMul/Gemm` Per-Channel INT8 量化 + `ConvInteger == 0` 静态扫描 + `val_test`（4,000 张）盲测硬验收 | A100 40GB / T4 | 0.5–1 小时 | **2–5 CU** | \~0.5 GB | 
| **合计（核心视觉栈）** | **Phase 0 → Phase 4 全链路完成** | — | **\~15–20.5 小时** | **\~66–92 CU** | **\~50–60 GB**（$< 75\text{ GB}$ 红线） | 
| **Phase 5（可选）** | `Qwen3-32B` → `Qwen3-0.6B` 漫画翻译蒸馏（利用剩余 >100 CU） | A100 80GB | 4–6 小时 | \~35–50 CU | \~10 GB | 

### 4.2 Colab 防断连与高速 I/O 铁律

1. **本地 SSD 暂存 TarShard**：每次开启 GPU 会话时，先用多线程把 Drive 上的 `data_tars/shard_*.tar` 拷贝到 Colab 本地 `/tmp/data_tars/`（耗时 \~2–3 分钟），DataLoader 直接顺序流式读取本地 Tar，严禁直接从 Google Drive FUSE 随机读 22 万张散图。

2. **原子化双重 Checkpointing（无缝断点续训）**：

   * 每 **1,500 步（约 15–20 分钟）** 运行一次 `val_calib` 实时真 F1 评测，输出：`[LIVE-F1] f1 | male_err | poke_fp | n>0.35 | sem_r10 | vis_r10 | fid_cos`。

   * **无论 F1 是否刷新**，先写本地 `/tmp/resume_latest.pt.tmp` → 拷贝到 Drive 临时文件 → `os.replace` 原子覆盖 `resume_latest.pt`（完整保存 `model + optimizer + scaler + scheduler + step + sampler_seed`）。

   * 仅当 **综合门控指标刷新新高** 时原子覆盖 `best_f1.pt`。Colab 意外断连后重开会话自动秒接断点，最多损失 15 分钟进度。

3. **Phase 0/2 分片幂等跳过**：每个 `shard_xx.tar` 及对应的教师推理分片完成后写 `.done` 标记文件，中途中断重跑自动跳过已完成分片。

## 5. 端侧量化、静态校验与 Stage 8 验收硬门禁

### 5.1 ONNX 导出与 Per-Channel INT8 量化规范

1. **先烘焙校准再导出**：在 `val_calib` 上拟合每类目温度 $T_g$ 与 Per-Tag 收缩校准 $(T_j, \Delta b_j)$（样本数 $<20$ 的标签向 $T_g$ 收缩，$T_j \in [0.5, 2.5]$），直接合并进 `head_d` 的 FP32 权重与偏置：
   

   $$
   W'_j = \frac{W_j}{T_j}, \qquad b'_j = \frac{b_j + \Delta b_j}{T_j}
   $$

2. **精准算子级动态量化**：

   * 调用 `onnxruntime.quantization.quantize_dynamic`，设置 `weight_type=QuantType.QInt8`、`per_channel=True`、`op_types_to_quantize=['MatMul', 'Gemm']`。

   * `nodes_to_exclude` 显式排除 Stem 卷积及超轻量头（`head_a`、`head_spatial` 末层），全程**不锁定 FP16**、**不引入 SmoothQuant**。

3. **导出后强制静态图体检**：

   * 断言 `count(ConvInteger) == 0`；

   * 断言 `count(Cast to/from FP16) == 0`；

   * 断言模型体积在 **105–125 MB** 区间；

   * 断言量化后 vs FP32 的 logits 余弦相似度 $\ge 0.997$，且 `n>0.35` 平均激活标签数漂移 $< \pm 1.5$。

### 5.2 Stage 8 盲测验收硬门禁（4,000 张 `val_test`，与历史严格同口径）

| 验收维度 | 历史 v1 PASS 基线 | 历史 v2 Run 2 失败值 | v3.2.2 强制通过门禁 | 
| ----- | ----- | ----- | ----- | 
| **纯学生单模型 F1（8G 档口径）** | 0.43339 | 0.40598 (FAIL) | $\ge 0.455$（目标 0.46–0.48+，无 GPL 辅模型直接碾压旧双模型） | 
| **男性误判女性率 (`male->female`)** | 7.49% | 11.96% (FAIL) | $\le 7.5\%$ | 
| **非宝可梦误报率 (`non_pokemon_fp`)** | 1.73% | 1.95% (FAIL) | $\le 1.39\%$ | 
| **平均激活标签数 (`n>0.35`)** | \~42–45 | \~43 | **38–50**（严防假阳性通胀） | 
| **中英细粒度语义检索 (`R@10`)** | 0.572 (v1) / 0.627 (v2) | 0.627 | $\ge 0.68$（FG-CLIP2 跨代红利） | 
| **视觉相似检索 (`DINOv2 Cos / R@10`)** | 独立小模型 | 独立小模型 | **余弦对齐** $\ge 0.88$（对齐 DINOv2-Large） | 
| **独立 R18 审核 (`Marqo-384`)** | NudeNet (AGPL) | NudeNet (AGPL) | **本地验证集准确率** $\ge 97\%$，彻底移除 NudeNet | 
| **Android ARM64 CPU 单图耗时** | \~350–450 ms（4 模型串联） | — | $\le 220\text{ ms}$（单次前向，内存峰值下降 35%+） | 
| **开源协议零污染扫描** | 含 GPL-3.0 + AGPL-3.0 | 含 GPL-3.0 + AGPL-3.0 | **APK 内 GPL/AGPL 模型数 = 0** | 

## 6. 立即开工清单（Phase 0 & Phase 1 首日行动）

1. **Google Drive 目录初始化**：创建 `/MyDrive/PicTag_v3_2_2/` 下的 `data_tars/`、`models/`、`cache/`、`ckpts/`、`logs/`、`exports/` 六个目录，确认剩余空间 $\ge 75\text{ GB}$。

2. **执行 Phase 0（免费 CPU Notebook）**：流式拉取 `deepghs/danbooru2024-sfw`（`rating=="g"`），统一转 RGB/JPEG q=92 最长边 1024px，按 5,000 张/分片写入 `shard_00.tar` \~ `shard_44.tar`，支持断点续传。

3. **执行 Phase 1（免费 CPU / T4 Notebook）**：批量拉取 8 位 Apache-2.0 教师与 `wd-convnext-tagger-v3` 权重，运行 **3 图 Top-5 预处理红线校验脚本**，逐一打印每个模型的 `data_config` 与前 5 个预测标签，确认无通道反转（RGB/BGR 错配）后再开启 A100 40GB 计费。

## 7. Phase 2 → Phase 4 详细执行步骤（A100 40GB 云端流水线）

### 7.1 Phase 2（Stage 4：多教师推理、词表统一与稀疏融合缓存）

1. **生成并冻结统一词表 `taxonomy.json`**：
   - 合并 `wd-convnext-v3` 原词表与 4 位 2026 标签教师的有效高频标签，明确记录原主干权重继承索引、2026 新增标签先验频率 $\pi_j$、静态有效覆盖掩码 `mask_d`，以及需跳过水平翻转的方向性标签列表。
2. **分片推理与断点续跑（A100 40GB）**：
   - 逐一加载 4 位标签教师、`RedRocket/JTP-3`、`waifu-scorer-v4-beta`、`fg-clip2-base`（全局）与 `dinov2-large`（全局），按 `shard_00`～`shard_44` 顺序处理全部 222,511 张图，实时映射至 `taxonomy.json` 索引，每片写 `.done` 标记防断连重跑。
3. **校准、融合与清理临时大文件**：
   - 在 `val_calib`（1,877 张）上拟合每位教师的分门类温度 $T_{k,g}$ 与 Mask-Aware 融合权重，执行 $\ge 3$ 教师共识去噪；
   - 落盘最终精简缓存：`fused_top256.npz`（~228 MB）、`global_embs.npz`（~1.2 GB）及 1 万图 `phis_stats.pt`（~2 MB），随后**立即删除**所有原始稠密临时文件，确保 Drive 空间始终低于 75 GB 红线。

### 7.2 Phase 3（Stage 5：两阶段蒸馏、实时门控与 Model Soup）

1. **高速启动与 Step 0 基线对齐**：
   - 启动 A100 40GB 会话后，先并发拷贝 `data_tars/shard_*.tar` 至本地 `/tmp/data_tars/`，并将 `fused_top256.npz`、`global_embs.npz` 全量常驻内存；
   - 先在 `val_calib` 上跑一次 `step=0` 实测，锚定原版 `wd-convnext-v3` 起点 F1、男性误判率与非宝可梦误报率。
2. **Stage 5a → 5b 两阶段训练**：
   - **Stage 5a（前 1,000 步）**：冻结 ConvNeXt 主干，以 `lr = 1e-3` 热身全部新适配器与 `head_d` 新增标签行；
   - **Stage 5b（3 Epoch ≈ 20,300 步）**：全量解冻并切换差分学习率 + `CosineAnnealingLR` + `WeightedRandomSampler`，以 50% 步频运行在线空间对齐（`fg-clip2` + `dinov2-large`），监控并维持 `L_tag` 占主干梯度比例在 **55%–65%**；
   - 每 1,500 步打印 `[LIVE-F1]` 并原子同步 `resume_latest.pt` 与 `best_f1.pt`。
3. **多指标门控 Greedy Model Soup 与 Per-Tag 校准烘焙**：
   - 基于 `best_f1.pt` 跑 2–3 个轻量微调分支（微调随机种子或难例过采样倍率），仅当 `val_calib` 上 F1、男性误判率、非宝可梦误报率及语义 `R@10` 均无退化时才合入权重平均；
   - 在 `val_calib` 上拟合带 L2 收缩的 Per-Tag 校准参数 $(T_j, \Delta b_j)$，直接合并进 `head_d` 的 FP32 权重与偏置。

### 7.3 Phase 4（Stage 7/8：ONNX 量化导出与 4,000 张盲测终审）

1. **导出与精准动态量化**：丢弃训练期临时空间投影层，导出六路输出 FP32 ONNX，执行 `quantize_dynamic(op_types_to_quantize=['MatMul', 'Gemm'], per_channel=True, weight_type=QInt8)`，显式排除 Stem 与超轻量头。
2. **静态图体检与唯一盲测验收**：通过 `ConvInteger == 0`、`FP16 Cast == 0`、体积 105–125 MB 及 FP32/INT8 余弦 $\ge 0.997$ 断言后，解锁 `val_test`（4,000 张）执行唯一一次终审盲测；全项达标即封板并下载 `student_v3_2_2_q8.onnx`、`taxonomy.json` 与验收报告回本地。

## 8. 端侧 Android 集成、合规替换与真机验收

### 8.1 APK 模型资产与代码改造清单

1. **零 GPL/AGPL 模型资产替换**：
   - **彻底移除**：`camie_v2_pruned_q8q4.onnx`（GPL-3.0）、`nudenet_640m_q8.onnx`（AGPL-3.0）、`nsfw_mobilenet_v2.onnx`、`anime_head_yv11s_q8.onnx`（Ultralytics AGPL 隐患）、`semantic_vision_q8.onnx`、`dinov2_small_q8.onnx`、`c2_text_det_q8.onnx`；
   - **正式置入**：`student_v3_2_2_q8.onnx`、`fg_clip2_text_q8.onnx`、`marqo_nsfw_384_q8.onnx`、`ppocrv4_mobile_det.onnx`（或 `ppocrv5`）。
2. **推理管线合一改造**：
   - 更新 `model_io_contract.json` 与 `AutoTagger.kt`，将原 4 路视觉模型串联改为 `student_v3_2_2_q8.onnx` **单次前向**同时产出标签、美学、全局语义、全局视觉与 `7×7×64` 空间特征；
   - 将独立 R18 检测切换为 `marqo_nsfw_384_q8.onnx`（384×384 预处理），文字检测切换为 PP-OCR 轻量模型。
3. **本地索引平滑迁移与合规文档更新**：
   - 为本地特征库增加模型版本标识，支持后台静默重建 `fg-clip2` 语义向量、`dinov2` 视觉向量与 `7×7×64` INT8 局部空间索引（约 3.1 KB/图，1 万张图仅占 ~31 MB）；
   - 同步更新 `THIRD_PARTY_LICENSES.md`，清除旧 GPL/AGPL 条目并完整列出所有 Apache-2.0 / MIT 模型声明。

### 8.2 单元测试与真机验收清单

1. **契约与回归测试**：补齐新模型 I/O 维度、白底等比补齐预处理与量化输出对齐的单元测试，确保全部测试套件 0 失败、0 警告。
2. **真机性能与稳定性压测**：在中端与旗舰 Android ARM64 真机上实测单图耗时 $\le 220\text{ ms}$、连续批量处理 500 张图无 OOM 或后台崩溃、APK 体积净减 ~200 MB+。
3. **业务体感抽检**：真机验证 2026 新角色/画风打标、中英细粒度搜图、局部圈选以图搜图与独立 R18 拦截准确率，确认全面优于 v1.2.7。

## 9. 后续可选演进（Phase 5 及长期迭代）

1. **Phase 5：全语种漫画离线翻译升级（复用剩余 >100 CU）**：在 Colab A100 80GB 上用 `Qwen3-32B` 蒸馏 `Qwen3-0.6B`（或 `1.7B`）INT4，替换仅支持日→中的 Marian 模型，补齐 `ImageTranslator.kt` 中英文及韩文漫画翻译能力。
2. **端侧硬件后端加速**：依托纯 CNN 主干与 `ConvInteger == 0` 结构优势，后续按机型灰度接入 ONNX Runtime **QNN（高通 NPU）/ NNAPI / Vulkan**，将单图推理进一步压向 `< 60 ms`。
3. **低成本年度增量迭代**：未来补充 2027 新角色/新画风时，直接复用现有 `data_tars` 叠加少量新图，仅跑短期 Head Warmup + 低学习率微调与校准即可平滑升级。