# PicTag / Arcana 项目总览

本地离线二次元・插画智能打标、以图搜图与中文自然语言语义检索（Android + PC）。

- **GitHub 仓库**：https://github.com/haolangQAQ/ArcanaTag
- **当前版本**：`v1.0.0`（`versionCode = 146`）

> 源码备份仓：仅含源码与文档，不含私人图库数据、签名证书、虚拟环境、模型权重与安装包。
> 模型权重统一收在 `01-模型权重/`，文档统一收在 `02-项目文档/`。

---

## 一、Arcana 模型家族（自研，塔罗命名）

| 塔罗 | 英文名 | 中文展示名 | 定位与职责 | 端侧文件 |
| :--- | :--- | :--- | :--- | :--- |
| 0 | **Arcana-Matto** | **愚者 · 视觉标签与语义检索主力** | 手机端主力：打标 + 检索向量 + 美学分 | `Arcana-Matto-v1-448-Q8.onnx` |
| 0-L | **Arcana-Matto Lite** | **愚者 · 轻量快速视觉标签** | 手机端低内存/极速档（`384×384`） | `Arcana-Matto-Lite-v2.1-384-Q8.onnx` |
| I | **Arcana-Mago** | **魔术师 · 离线文本检索** | 自研蒸馏中/日/英学生文本塔，离线自然语言搜图 | `Arcana-Mago-v1-Q8.onnx` |
| X | **Arcana-Fortuna** | **命运之轮 · 解耦视觉特征适配** | 侧挂适配器，提取角色/画风/构图解耦特征 | `Arcana-Fortuna-v1-Adapter-Q8.onnx` |
| XXI | **Arcana-Mondo** | **世界 · 桌面端旗舰视觉** | 桌面端高精度（`ConvNeXt-L@512`，PC 端） | `arcana_mondo_v2_q8.onnx` |

配套索引组件：**极速检索索引**（`arcana_binary_512_proj.onnx` + `idf_weights_22k.bin`）。

完整清单（体积、SHA-256、验收指标）见 **[`01-模型权重/模型清单.md`](01-模型权重/模型清单.md)**。

## 二、开源辅助组件（保留原始归属，不冒充自研）

| 统一展示名 | 底层来源与协议 | 职责 | 端侧文件 |
| :--- | :--- | :--- | :--- |
| **Comic Text & Bubble Detector** | `ogkalu/comic-text-and-bubble-detector` · Apache-2.0 | 漫画气泡与文字区域检测（RT-DETR-v2 INT8） | `comic_bubble_det_int8.onnx` |
| **Baberu OCR** | `genshiai-daichi/baberu-ocr` v1.2 · Apache-2.0 | 离线日/英/中漫画文字识别（INT4+INT8） | `baberu_ocr/*.onnx` |
| **Marqo NSFW** | Marqo `nsfw_image_detection` · Apache-2.0 | 本地内容分级辅助（二分类 safe/nsfw） | `marqo_nsfw_384_q8.onnx` |
| **Depth Anything V2 Small** | `Depth-Anything-V2-Small-hf` · Apache-2.0 | 3D 景深视差估计 | `depth_anything_v2_small_q8.onnx` |
| **Qwen3 Manga Translate** | Qwen3 + `llama.cpp` · Apache-2.0 / MIT | 离线漫画翻译（内置 0.6B / 可选外置 1.7B GGUF） | `arcana_manga_qwen3_0.6b_q4_k_m.gguf` |

协议全文：[`../THIRD_PARTY_LICENSES.md`](../THIRD_PARTY_LICENSES.md)

## 三、目录结构

顶层共 7 个文件夹，按「模型 / 文档 / 工程 / 工具 / 设计 / 安装包 / 归档」分类：

```
pictag/
├── README.md / README_EN.md / README_JA.md
├── LICENSE  THIRD_PARTY_LICENSES.md  taxonomy.json  .gitignore
├── 应用工程/                      应用工程
│   ├── PicTagAndroid/             安卓手机端
│   ├── PicTagPC/                  电脑端
│   └── PicTagDemo/                演示程序
├── 模型蒸馏/                      Arcana 蒸馏方案、Model Cards、Notebook 与契约
├── 项目文档/                      项目文档与品牌素材
└── 辅助脚本/                      批处理与模型同步脚本
```

## 四、命名规范

1. **文件夹用中文**，名字写清楚用途，不带空格，用 `-` 连接。
2. **模型文件名与程序要加载的配置保持英文**——如 `arcana_matto_v2_1_q8.onnx`、`taxonomy.json`、`tokenizer.json`，因为代码按名字查找，改名会直接加载失败。
3. 工程目录名（`PicTagAndroid` / `PicTagPC` / `PicTagDemo`）保持英文原样，避免 Gradle 与启动脚本失效。
4. 文档用中文命名，专有名词（Arcana / PicTag / Matto / Mondo / Mago / AutoDL / Colab / ADB / GPL / ONNX）保持原名。
5. 对外文案不出现研发期代号（`P0/P1/P2/P3a/student_v3_2_2/模块X`），统一用「Arcana 英文名 + 中文展示名」。

## 五、当前已知差距（如实记录，不做美化）

| 项 | 现状 | 说明 |
| :--- | :--- | :--- |
| 标签 F1 | Mondo v2 **0.5204** ＞ Matto Lite v2.1 **0.3036**，低于 Matto 标准版 v1 的 **0.6339** | 小骨干的冻结头有上限；移动端默认使用 Arcana-Matto 标准版 |
| 中日文搜图 | 英文 R@10 **0.948**，中文 **0.236**，日文 **0.264** | 三语链路已打通，但中日文仍有提升空间 |
| Arcana-Fortuna | 已集成侧挂适配器 | 提取 `sp_14` 与角色/画风/构图三维解耦特征 |
| Arcana-Mondo 512 精调 | 完成 82.7% 步数 | 多卡集合通信死锁；loss 与 embedding 早已平稳 |

详细踩坑与分析见 [`02-项目文档/08-蒸馏踩坑经验复盘/PicTag_蒸馏经验包_2026-12-06/docs/08_Wave2蒸馏与量化踩坑实录.md`](02-项目文档/08-蒸馏踩坑经验复盘/PicTag_蒸馏经验包_2026-12-06/docs/08_Wave2蒸馏与量化踩坑实录.md)。
