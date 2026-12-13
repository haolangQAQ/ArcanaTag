# PicTag

本地离线二次元 / 插画加密图库整理、AI 自动打标、语义检索与漫画翻译工具（Android + PC）。

- **GitHub 仓库**：https://github.com/haolangQAQ/PicTag
- **当前版本**：`v1.4.5`（`versionCode = 145`）
- **作者**：`haolangQAQ`

---

## 核心特性

- **本地 AES-256-GCM 加密图库**：SQLCipher 加密数据库 + 独立加密媒体存储，支持原位零复制索引（`LINK_EXTERNAL`）、WebP 压缩入库、启动密码与伪装密码、`.ptvault` 整库离线加密迁移。
- **离线 AI 视觉打标与语义搜图**：基于 **Arcana-Matto** / **Arcana-Matto Lite** / **Arcana-Fortuna** 视觉模型与 **Arcana-Mago** 三语文本塔，离线完成标签识别、美学评分、相似特征提取与自然语言搜图。
- **漫画 OCR 与翻译（离线 + 可选在线视觉 API）**：
  - 离线链路：**Comic Text & Bubble Detector** + **Baberu OCR**（辅以 Google ML Kit 兜底）+ **Qwen3 Manga Translate**（内置 0.6B GGUF / 可选外置 1.7B GGUF）。
  - 在线视觉 API（可选，默认关闭）：支持 DeepSeek（`deepseek-flash`）、MiniMax（`MiniMax-M3.1-Flash` / `MiniMax-M4`）、阿里云百炼、硅基流动、Gemini、OpenAI 及本地 Ollama / LM Studio 等 OpenAI 兼容接口，支持多厂商 Key 分开保存、连通性测试、余额查询与单图重新翻译。
- **3D 景深视差**：基于 **Depth Anything V2 Small** 的实时单目景深估计，看图页按需开启「3D 空间」。
- **精确与视觉近似查重**：区分字节完全一致、规范化像素完全一致与视觉近似组，支持全库像素哈希后台回填与侧边快速滑块翻页。
- **合规与免责声明**：首次启动需完整阅读并滑动至底部同意免责声明；翻译设置页与关于页提供安全审查与账号风控说明。

---

## 统一模型命名清单（零 GPL / AGPL）

| 模型展示名 | 职责 | 端侧文件名 | 开源许可 |
| :--- | :--- | :--- | :--- |
| **Arcana-Matto** | 愚者 · 视觉标签与语义检索主力 | `Arcana-Matto-v1-448-Q8.onnx` | Apache-2.0 |
| **Arcana-Matto Lite** | 愚者 · 轻量快速视觉标签 | `Arcana-Matto-Lite-v2.1-384-Q8.onnx` | Apache-2.0 |
| **Arcana-Fortuna** | 命运之轮 · 解耦视觉特征适配 | `Arcana-Fortuna-v1-Adapter-Q8.onnx` | Apache-2.0 |
| **Arcana-Mago** | 魔术师 · 离线文本检索 | `Arcana-Mago-v1-Q8.onnx` | MIT / Apache-2.0 |
| **Arcana-Mondo** | 世界 · 桌面端旗舰视觉（PC 端） | `arcana_mondo_v2_q8.onnx` | Apache-2.0 |
| **Comic Text & Bubble Detector** | 漫画气泡与文字区域检测 | `comic_bubble_det_int8.onnx` | Apache-2.0 |
| **Baberu OCR** | 离线日/英/中漫画文字识别 | `baberu_ocr/*.onnx` | Apache-2.0 |
| **Marqo NSFW** | 本地内容分级辅助 | `marqo_nsfw_384_q8.onnx` | Apache-2.0 |
| **Depth Anything V2 Small** | 3D 景深视差估计 | `depth_anything_v2_small_q8.onnx` | Apache-2.0 |
| **Qwen3 Manga Translate** | 离线漫画翻译（内置 0.6B / 可选外置 1.7B） | `arcana_manga_qwen3_0.6b_q4_k_m.gguf` | Apache-2.0 / MIT |

> 注：本仓库仅包含源码与文档；大型模型权重（`.onnx` / `.gguf`）与安装包（`.apk`）不直接入库。

---

## 目录结构

```text
PicTag/
├── README.md                    # 仓库说明
├── 项目总览.md                   # 项目架构与模型命名规范
├── 第三方软件许可证.md            # 第三方依赖与模型许可清单
├── taxonomy.json                # 标签词库
├── 02-项目文档/                  # 路线图、执行手册与复盘文档
└── 03-应用工程/
    ├── PicTagAndroid/           # Android 客户端工程（Kotlin + Jetpack Compose + Room + ORT + llama.cpp）
    ├── PicTagPC/                # 桌面端工程
    └── PicTagDemo/              # 演示工具
```

---

## 构建说明（Android）

1. 环境要求：JDK 17、Android SDK（`compileSdk 35`、`minSdk 29`、`targetSdk 35`）、Gradle 8.10.2。
2. 在 `03-应用工程/PicTagAndroid` 目录执行：

```bash
gradle compileDebugUnitTestKotlin --no-daemon
gradle assembleRelease --no-daemon
```

> 若本地工程路径包含非 ASCII 字符（如中文目录名），可在 `gradle.properties` 中保留 `android.overridePathCheck=true`。

---

## 免责声明

PicTag 为本地离线加密图库与开源学习研究工具。本软件不提供、不存储、不传播任何媒体内容；所有图片、视频、标签及第三方 API 密钥均由用户自行导入、配置并保存在本地设备。使用本软件或接入第三方在线 API 所产生的费用、内容审核拦截、账号风控或法律责任均由用户自行承担。
