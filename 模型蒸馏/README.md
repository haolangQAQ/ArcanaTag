# Arcana 多教师知识蒸馏与端侧量化体系

本目录包含 **PicTag `v1.0.0`** 所使用的全部自研蒸馏模型技术文档（Model Cards）、训练与标定脚本、输入输出契约（I/O Contracts）及端侧量化规范。

---

## 一、设计原则

1. **多教师联合蒸馏（Multi-Teacher Knowledge Distillation）**：将多个上游专业教师模型的标签能力、审美评分与跨模态语义空间收敛到单一端侧学生主干，避免手机端同时加载多个大模型导致 OOM。
2. **100% 零 GPL / AGPL 红线**：仅使用 Apache-2.0 / MIT 上游教师与运行时；严格排除 `cl_tagger_v2`、`camie-tagger-v2`（GPL-3.0）及 `Ultralytics YOLO11`（AGPL-3.0）。
3. **端侧 ONNX Runtime 硬性约束**：
   - `ConvInteger == 0`（避免 ARM64 ORT 算子回退或崩溃）
   - `FP16 Cast == 0`（全链路 `float32` 输入输出 + INT8 权重量化）
   - `no_external_data`（单文件自包含 `.onnx`，便于 Android `assets` 内存映射）

---

## 二、Arcana 模型家族总览

| 模型 | 塔罗代号 | 职责 | 输入规格 | 体积 (INT8/Q4) | 核心指标 | 详细说明 |
| :--- | :--- | :--- | :--- | ---: | :--- | :--- |
| **Arcana-Matto** | 0 · 愚者 | 手机端视觉打标与语义检索主力 | `448×448` BGR `[-1,1]` | 131.83 MB | F1 `0.6339` | [Arcana-Matto.md](models/Arcana-Matto.md) |
| **Arcana-Matto Lite** | 0-L · 愚者 | 低内存/极速视觉打标 | `384×384` BGR `[-1,1]` | 30.70 MB | F1 `0.3036` | [Arcana-Matto-Lite.md](models/Arcana-Matto-Lite.md) |
| **Arcana-Fortuna** | X · 命运之轮 | 解耦视觉特征侧挂适配器 | 主干 4 中间张量 | 13.34 MB | 角色/画风/构图 128-d | [Arcana-Fortuna.md](models/Arcana-Fortuna.md) |
| **Arcana-Mago** | I · 魔术师 | 离线三语搜图文本塔 | `T ≤ 64` int64 | 36.23 MB | 余弦一致性 `0.9920` | [Arcana-Mago.md](models/Arcana-Mago.md) |
| **Arcana-Mondo** | XXI · 世界 | 桌面端旗舰视觉（PC） | `512×512` BGR `[-1,1]` | 209.72 MB | F1 `0.5204` | [Arcana-Mondo.md](models/Arcana-Mondo.md) |
| **Qwen3 Manga Translate** | — | 离线漫画日译中大模型 | `chat-v1` GGUF | 378 MB / 1.03 GB | `Q4_K_M` 量化 | [Arcana-Manga-Qwen3.md](models/Arcana-Manga-Qwen3.md) |
| **开源辅助组件** | — | 气泡检测 / OCR / NSFW / 景深 / 二值索引 | 见各模型卡片 | — | 零 GPL | [Auxiliary-Models.md](models/Auxiliary-Models.md) |

---

## 三、目录结构

```text
模型蒸馏/
├── README.md                                  # 本说明
├── models/                                    # 每个模型的详细 Model Card
│   ├── Arcana-Matto.md
│   ├── Arcana-Matto-Lite.md
│   ├── Arcana-Fortuna.md
│   ├── Arcana-Mago.md
│   ├── Arcana-Mondo.md
│   ├── Arcana-Manga-Qwen3.md
│   └── Auxiliary-Models.md
├── notebooks/                                 # 数据准备与教师验证 Notebook
│   ├── Phase0_Download_Danbooru2024_TarShards.ipynb
│   ├── Phase1_Models_And_SanityCheck.ipynb
│   └── Phase1_Finish_7to9_And_Taxonomy.ipynb
├── scripts/                                   # 教师离线推理与阈值标定脚本
│   ├── phase2_infer.py
│   └── phase2_calibrate_fuse.py
└── contracts/                                 # 端侧 I/O 契约与评测报告
    ├── model_io_contract.json
    ├── arcana_mago_v1_io_contract.json
    └── arcana_mago_v1_eval_report.json
```

---

## 四、权重获取

所有预训练与量化好的模型权重均发布在 **[GitHub Releases v1.0.0](https://github.com/haolangQAQ/ArcanaTag/releases/tag/v1.0.0)**，并附带 `SHA256SUMS.txt` 校验文件。
