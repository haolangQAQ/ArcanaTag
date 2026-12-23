<p align="center">
  <strong>中文</strong> | <a href="./README_EN.md">English</a> | <a href="./README_JA.md">日本語</a>
</p>

<p align="center">
  <img src="./项目文档/assets/arcanatag-banner.png" width="720" alt="ArcanaTag v1.1 Banner" />
</p>

<p align="center">
  <a href="https://github.com/haolangQAQ/ArcanaTag/releases/tag/v1.1">📦 下载 v1.1 APK</a> |
  <a href="#-arcanatag-的功能">✨ 功能介绍</a> |
  <a href="https://github.com/haolangQAQ/Arcana-Models">🧠 模型与蒸馏经验仓</a> |
  <a href="./THIRD_PARTY_LICENSES.md">⚖️ 开源许可</a> |
  <a href="https://github.com/haolangQAQ/ArcanaTag/issues">💬 问题反馈</a>
</p>

<p align="center">
  <a href="https://github.com/haolangQAQ/ArcanaTag/releases/tag/v1.1"><img src="https://img.shields.io/badge/Release-v1.1-2563EB?style=flat-square" alt="Release v1.1" /></a>
  <img src="https://img.shields.io/badge/Android-10%2B%20(arm64--v8a)-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 10+" />
  <img src="https://img.shields.io/badge/License-Apache--2.0-blue?style=flat-square" alt="Apache-2.0" />
  <img src="https://img.shields.io/badge/Compliance-Zero%20GPL%20%2F%20AGPL-10B981?style=flat-square" alt="Zero GPL" />
  <a href="https://github.com/haolangQAQ/ArcanaTag"><img src="https://img.shields.io/github/stars/haolangQAQ/ArcanaTag?style=flat-square" alt="GitHub Stars" /></a>
</p>

> [!IMPORTANT]
> **ArcanaTag `v1.1` 正式版已发布（2026-12-23）**：集中更新打标与分级可靠性、概念搜索与排序、套图整理、视频播放与断点恢复、Android/PC 功能对齐，以及完整的升级迁移和发布校验。详细内容见 [v1.1 更新日志](./CHANGELOG.md) 与 [GitHub Releases v1.1](https://github.com/haolangQAQ/ArcanaTag/releases/tag/v1.1)。

> [!TIP]
> **隐私与数据承诺**：ArcanaTag 默认纯离线在手机本地跑，没有开发者服务器，**坚决不会上传、收集或拿你图库里的任何素材去训练 AI**。代码全部开源，随时可查。

> [!WARNING]
> 若你主动开启设置页的「在线视觉翻译 API」（DeepSeek、MiniMax、阿里云百炼等）翻译敏感或 R18 内容，可能会触发第三方商业平台的内容安全审核拦截、限流甚至封号风险；敏感内容建议优先使用本机离线模型，或在电脑端部署本地 Ollama / LM Studio。

---

## ✨ ArcanaTag 的功能

平时在手机里存了一堆 **R18 插画、短篇漫画、画师差分、套图、furry / kemono / 兽人以及其他小众 XP 的散图、动图 GIF 和短视频**，放系统相册里既容易社死，图多了想找其中某一张又得翻半天。**ArcanaTag** 就是为了解决这个痛点做的：

- **自动给图片 / 视频 / GIF 打标签**：导入后在本地自动识别画风、角色特征、服饰、动作、构图、分级，以及 **furry / kemono / 兽人等各类小众癖好与细分 XP 标签**（覆盖 22,000+ Danbooru 与 8,800+ JTP-3 / e621 中文标签），视频会自动抽帧、GIF 也能识别。打完标直接用中文、英文或拼音首字母搜图，也支持 `AND / OR / NOT` 组合筛选和自动动态合集。
- **隐私藏得住，而且绝不拿你的图去练 AI**：图库和数据库都在本地通过 `AES-256-GCM + SQLCipher` 加密保存（支持原位零复制索引 `LINK_EXTERNAL`，不占双倍空间），带指纹解锁、伪装假密码和桌面图标伪装。没有后台服务器，**坚决不用用户图库里的任何素材训练 AI**。
- **看生肉漫画能直接一键翻译**：内置气泡检测 + 日/英/中 OCR + 本地离线翻译，按原气泡底色直接把译文嵌在图上；如果追求更高质量，也可以自己在设置里填 DeepSeek、MiniMax、阿里云百炼、Ollama 等视觉 API（支持分开保存 Key、测连通性、查余额和单图重译）。
- **套图、差分和重复图好整理**：自动归拢同一组套图与差分；查重严格区分「完全一模一样的重复图」和「只是构图相似的差分」，不会误删你的差分图，万张图库也能用侧边滑块快速翻页。
- **看图顺手带点实用体验**：看图页可按需开启「3D 空间」陀螺仪景深视差；所有依赖零 GPL/AGPL，APK 内置核心模型，装完断网就能用。

---

## 🔥 发布动态 (News)

- **2026-12-23 · ArcanaTag `v1.1` 正式版发布**：
  - 打标与分级链路升级为可追踪证据模型，新增 Safety S + DeepGHS 分级复核、待复核状态和视频/GIF 帧覆盖校验。
  - 新增概念词典、别名与动作概念搜索，重构相关度分层、分页和显式排序；新增主体一致性守卫与可控的重打标流程。
  - 新增套图分组策略与快照、视频检查点和任务恢复、Media3 播放路径、短静音视频兼容修复及本地诊断轨迹。
  - PC 端补齐图库查询、标签、相册、查重、套图、翻译、景深、锁屏、同步和系统控制接口，并修复 Windows 启动路径。
  - Room 数据库升级至 v19，补齐 `15→16→17→18→19` 迁移；Android 包升级为 `versionName 1.1` / `versionCode 164`。
  - 完整更新、修复、升级说明与下载校验信息见 [`CHANGELOG.md`](./CHANGELOG.md)。

- **2026-12-14 · ArcanaTag `v1.0.0` 正式版发布**：
  - 正式定名为 **ArcanaTag**，启用全新吊牌画作风格 App 图标（桌面自适应图标 + 通知栏纯白镂空小图标同步更新）。
  - 完整公开 **Arcana** 多教师蒸馏模型家族（Matto / Matto Lite / Fortuna / Mago / Mondo）与 **Qwen3 Manga Translate** GGUF 权重。
  - 新增首次启动滑动到底部才能同意的完整免责声明、单图重新翻译按钮、DeepSeek / MiniMax 官方视觉预设与 API Key 独立保存。
  - 修复退化感知哈希导致的查重误判，拆分为「精确重复 / 视觉近似」双标签页并加入侧边快速滑块。

---

## 🏗️ 系统架构图

```mermaid
flowchart LR
    A["本地图片 / 视频 / GIF"] --> B["AES-256-GCM 加密图库\n(SQLCipher + Room v19)"]
    B --> C["Arcana-Matto / Lite\n(全媒体打标 + 768d 语义向量)"]
    B --> D["Arcana-Fortuna\n(角色 / 画风 / 构图解耦)"]
    C --> E["Arcana-Mago 文本塔\n(离线自然语言搜图)"]
    B --> F["Comic Bubble + Baberu OCR\n(漫画气泡与文字识别)"]
    F --> G{"翻译模式"}
    G -->|"离线默认"| H["Qwen3 Manga Translate\n(0.6B 内置 / 1.7B 外置 GGUF)"]
    G -->|"可选在线"| I["OpenAI 兼容视觉 API\n(DeepSeek / MiniMax / 百炼等)"]
    B --> J["Depth Anything V2 Small\n(看图页 3D 空间视差)"]
```

---

## 🧠 Arcana 自研蒸馏模型家族

全部模型均基于 **Apache-2.0 / MIT** 上游教师联合蒸馏并经过端侧 INT8/Q4 量化验证。

> 👉 **独立模型与蒸馏经验仓库**：想了解每个模型的**学生基底、教师模型组合、训练踩坑复盘与完整蒸馏经验包**，请移步 **[haolangQAQ/Arcana-Models](https://github.com/haolangQAQ/Arcana-Models)**（本地简版文档见 [`模型蒸馏/`](./模型蒸馏/README.md)）。

| 模型 | 定位与职责 | 端侧文件与体积 | 核心指标 |
| :--- | :--- | :--- | :--- |
| **[Arcana-Matto](./模型蒸馏/models/Arcana-Matto.md)**<br><sub>愚者 · 0</sub> | 手机端视觉打标与语义检索主力（448×448） | `Arcana-Matto-v1-448-Q8.onnx`<br><sub>131.83 MB</sub> | F1 `0.6339` |
| **[Arcana-Matto Lite](./模型蒸馏/models/Arcana-Matto-Lite.md)**<br><sub>愚者 · 轻量版</sub> | 低内存/极速视觉打标（HGNetv2-B4 @ 384） | `Arcana-Matto-Lite-v2.1-384-Q8.onnx`<br><sub>30.70 MB</sub> | F1 `0.3036` |
| **[Arcana-Fortuna](./模型蒸馏/models/Arcana-Fortuna.md)**<br><sub>命运之轮 · X</sub> | 解耦视觉特征侧挂适配器（角色/画风/构图） | `Arcana-Fortuna-v1-Adapter-Q8.onnx`<br><sub>13.34 MB</sub> | `3×128-d` 解耦 |
| **[Arcana-Mago](./模型蒸馏/models/Arcana-Mago.md)**<br><sub>魔术师 · I</sub> | 离线三语搜图文本塔（E5-small → 768-d） | `Arcana-Mago-v1-Q8.onnx`<br><sub>36.23 MB</sub> | 余弦 `0.9920` |
| **[Arcana-Mondo](./模型蒸馏/models/Arcana-Mondo.md)**<br><sub>世界 · XXI</sub> | 桌面端旗舰视觉引擎（ConvNeXt-L @ 512） | `arcana_mondo_v2_q8.onnx`<br><sub>209.72 MB</sub> | F1 `0.5204` |
| **[Qwen3 Manga Translate](./模型蒸馏/models/Arcana-Manga-Qwen3.md)**<br><sub>离线漫画翻译</sub> | 离线漫画日译中（内置 0.6B / 外置 1.7B） | `arcana_manga_qwen3_0.6b_q4_k_m.gguf`<br><sub>378 MB（0.6B）/ 1.03 GB（1.7B）</sub> | `Q4_K_M` |

---

## 🧩 开源辅助模型与零 GPL 合规

ArcanaTag 严格遵守 **100% 零 GPL / AGPL** 原则，所有辅助模型均保留原始开源归属，详见 [Auxiliary-Models.md](./模型蒸馏/models/Auxiliary-Models.md) 与 [THIRD_PARTY_LICENSES.md](./THIRD_PARTY_LICENSES.md)：

- **Comic Text & Bubble Detector**（Apache-2.0）：`comic_bubble_det_int8.onnx`（10.61 MB）
- **Baberu OCR v1.2**（Apache-2.0）：`baberu_ocr/*.onnx`（116.61 MB）
- [**OwenElliott Safety S**](https://huggingface.co/OwenElliott/image-safety-classifier-s/tree/68667681a0a99593d9d1abcc70d83b6a400e6406)（MIT / Apache-2.0）使用 `image-safety-classifier-s.onnx`（22.60 MiB）
- [DeepGHS Anime Rating](https://huggingface.co/deepghs/anime_rating/tree/46be80bfe01a415efa5aa7c025528cac82a8b88a/mobilenetv3_sce_dist)（MIT）用于 Android 插画分级复核（16.05 MiB）。
- **Depth Anything V2 Small**（Apache-2.0）：`depth_anything_v2_small_q8.onnx`（26.02 MB）
- **Google ML Kit**（专有，免费可商用）：离线文字识别兜底

---

## 📲 下载安装与快速上手

1. 前往 **[GitHub Releases v1.1](https://github.com/haolangQAQ/ArcanaTag/releases/tag/v1.1)** 下载 `ArcanaTag-v1.1-arm64-v8a-release.apk`。
2. 在 Android 10+（`arm64-v8a`）手机上安装；APK 已内置全部核心视觉、OCR 与 0.6B 漫画翻译模型，装完即可离线使用。
3. （可选）如需更高翻译质量，可从 Release 下载 `Arcana-Manga-Qwen3-1.7B-Q4_K_M.gguf`，重命名为 `arcana_manga_qwen3_1.7b_q4_k_m.gguf` 后推送至手机 `/sdcard/Android/data/com.pictag.app/files/models/`。

---

## 📂 仓库目录结构

```text
ArcanaTag/
├── README.md / README_EN.md / README_JA.md   # 多语言项目主页
├── LICENSE                                   # Apache-2.0 开源协议
├── CHANGELOG.md                              # 版本更新与升级说明
├── THIRD_PARTY_LICENSES.md                   # 第三方组件与模型许可清单
├── taxonomy.json                             # 标签词库
├── 应用工程/                                 # Android / PC / Demo 工程
├── 模型蒸馏/                                 # Arcana 蒸馏方案、Model Cards、Notebook 与契约
├── 项目文档/                                 # 项目文档与品牌素材
└── 辅助脚本/                                 # 批处理与模型同步脚本
```

---

## 🛠️ 从源码构建

```bash
cd 应用工程/PicTagAndroid
gradle compileDebugUnitTestKotlin --no-daemon
gradle assembleRelease --no-daemon
```

> 若本地路径包含中文等非 ASCII 字符，可在 `应用工程/PicTagAndroid/gradle.properties` 中保留 `android.overridePathCheck=true`。

---

## 🛡️ 免责声明

ArcanaTag 为本地离线加密图库与开源学习研究工具。本软件不提供、不存储、不传播任何媒体内容，**更不会使用用户图库中的任何素材训练 AI**；所有图片、视频、GIF、标签及第三方 API 密钥均由用户自行导入、配置并保存在本地设备。使用本软件或接入第三方在线 API 所产生的费用、内容审核拦截、账号风控或法律责任均由用户自行承担。

---

## ⭐ Star

如果 **ArcanaTag** 对你有帮助，欢迎点亮右上角的 **Star ⭐** 支持一下！
