<p align="center">
  <strong>中文</strong> | <a href="./README_EN.md">English</a> | <a href="./README_JA.md">日本語</a>
</p>

<p align="center">
  <img src="./项目文档/assets/arcanatag-banner.png" width="720" alt="ArcanaTag v1.0.0 Banner" />
</p>

<p align="center">
  <a href="https://github.com/haolangQAQ/ArcanaTag/releases/tag/v1.0.0">📦 下载 v1.0.0 APK</a> |
  <a href="#-为什么选择-arcanatag">✨ 核心亮点</a> |
  <a href="#-arcana-自研蒸馏模型家族">🧠 Arcana 蒸馏模型</a> |
  <a href="./模型蒸馏/README.md">🔬 蒸馏方案与指标</a> |
  <a href="./THIRD_PARTY_LICENSES.md">⚖️ 开源许可</a> |
  <a href="https://github.com/haolangQAQ/ArcanaTag/issues">💬 问题反馈</a>
</p>

<p align="center">
  <a href="https://github.com/haolangQAQ/ArcanaTag/releases/tag/v1.0.0"><img src="https://img.shields.io/badge/Release-v1.0.0-2563EB?style=flat-square" alt="Release v1.0.0" /></a>
  <img src="https://img.shields.io/badge/Android-10%2B%20(arm64--v8a)-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 10+" />
  <img src="https://img.shields.io/badge/License-Apache--2.0-blue?style=flat-square" alt="Apache-2.0" />
  <img src="https://img.shields.io/badge/Compliance-Zero%20GPL%20%2F%20AGPL-10B981?style=flat-square" alt="Zero GPL" />
  <a href="https://github.com/haolangQAQ/ArcanaTag"><img src="https://img.shields.io/github/stars/haolangQAQ/ArcanaTag?style=flat-square" alt="GitHub Stars" /></a>
</p>

> [!IMPORTANT]
> **ArcanaTag `v1.0.0` 正式版已发布！** 专为二次元画师、收藏党与重度图库用户打造：**本地 AI 自动给你的图片 / 视频 / GIF 打上精准细粒度中文 Tag**，从此告别「存完就再也找不到」。全部 APK 与自研 **Arcana** 蒸馏模型权重均已上传至 [GitHub Releases v1.0.0](https://github.com/haolangQAQ/ArcanaTag/releases/tag/v1.0.0)。

> [!TIP]
> **🛡️ 零收集铁律：坚决不会使用你图库里的任何素材训练 AI！**
> ArcanaTag 默认 **100% 断网本地离线运行**，无任何开发者服务器，绝不上传、收集或窥探你的图片、视频、GIF、标签或密钥。你的约稿、原创作品与私人收藏永远只保存在你自己的本地加密设备中，源码完全开源可审计。

> [!WARNING]
> 若你主动开启设置页的「在线视觉翻译 API」（DeepSeek、MiniMax、阿里云百炼等）翻译敏感或 R18 内容，可能会触发第三方商业平台的内容安全审核拦截、限流甚至封号风险；敏感内容建议优先使用本机离线模型，或在电脑端部署本地 Ollama / LM Studio。

---

## 🌟 为什么选择 ArcanaTag？

手机里存了几千上万张二次元**图片、视频、动图 GIF**，想找某一张时却只能盲翻相册？**ArcanaTag** 用端侧 AI 帮你把整个图库变成「秒级可检索的私人美术馆」：

1. 🏷️ **图片 / 视频 / GIF 全媒体本地 AI 自动打标**
   - 自动识别画风、角色特征、服饰、动作、场景、构图与分级，覆盖 **22,000+ Danbooru + 8,800+ JTP** 细粒度中文标签。
   - 支持**视频智能抽帧**与 **GIF 动图识别**，打完标后直接用**中文、英文或拼音首字母** 1 秒精准搜图，支持 `AND / OR / NOT` 布尔组合与自动动态合集。
2. 🛡️ **坚决不用用户素材练 AI · 军工级隐私加密保险箱**
   - **AES-256-GCM + SQLCipher** 全库加密存储；支持**原位零复制索引（`LINK_EXTERNAL`）**，几十 GB 素材几乎不占双倍空间。
   - 支持指纹/面容解锁、**伪装假密码**（输入假密码进入空白伪装库），以及**桌面图标一键伪装**成相册、计算器、备忘录等外观。
3. 💬 **离线漫画一键嵌字翻译 + 可选外接视觉 API**
   - 自动检测漫画气泡与日/英/中竖横排文字，按原气泡底色自然覆盖译文。
   - 内置 **Qwen3 Manga Translate** 离线翻译开箱即用，也可按需切换 **DeepSeek / MiniMax / 阿里云百炼 / 硅基流动 / 本地 Ollama** 等视觉 API（支持多厂商 Key 独立保存、连通性测试、余额查询与单图重新翻译）。
4. 🧹 **精确与视觉近似查重 + 套图自动归拢**
   - 严格区分「字节/像素完全一致」与「视觉近似」，拒绝误删不同构图；支持全库像素哈希后台回填与侧边快速滑块万图翻页。
5. ✨ **看图页一键「3D 空间」立体视差**
   - 基于离线单目景深估计 + 手机陀螺仪，让二次元立绘呈现随手晃动的立体景深视差效果。
6. 📦 **零 GPL / AGPL · 开源透明 · 装完即用**
   - 核心视觉、OCR 与 0.6B 漫画翻译模型已全部内置于 APK，无任何 GPL/AGPL 传染风险。

---

## 🔥 发布动态 (News)

- **2026-12-13 · ArcanaTag `v1.0.0` 正式版发布**：
  - 正式定名为 **ArcanaTag**，启用全新吊牌画作风格 App 图标（桌面自适应图标 + 通知栏纯白镂空小图标同步更新）。
  - 完整公开 **Arcana** 多教师蒸馏模型家族（Matto / Matto Lite / Fortuna / Mago / Mondo）与 **Qwen3 Manga Translate** GGUF 权重。
  - 新增首次启动滑动到底部才能同意的完整免责声明、单图重新翻译按钮、DeepSeek / MiniMax 官方视觉预设与 API Key 独立保存。
  - 修复退化感知哈希导致的查重误判，拆分为「精确重复 / 视觉近似」双标签页并加入侧边快速滑块。

---

## 🏗️ 系统架构图

```mermaid
flowchart LR
    A["本地图片 / 视频 / GIF"] --> B["AES-256-GCM 加密图库\n(SQLCipher + Room v15)"]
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

全部模型均基于 **Apache-2.0 / MIT** 上游教师联合蒸馏并经过端侧 INT8/Q4 量化验证，详细架构、I/O 契约与评测指标见 [`模型蒸馏/`](./模型蒸馏/README.md)。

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
- **Marqo NSFW**（Apache-2.0）：`marqo_nsfw_384_q8.onnx`（6.51 MB）
- **Depth Anything V2 Small**（Apache-2.0）：`depth_anything_v2_small_q8.onnx`（26.02 MB）
- **Google ML Kit**（专有，免费可商用）：离线文字识别兜底

---

## 📲 下载安装与快速上手

1. 前往 **[GitHub Releases v1.0.0](https://github.com/haolangQAQ/ArcanaTag/releases/tag/v1.0.0)** 下载 `ArcanaTag-v1.0.0-arm64-v8a-release.apk`。
2. 在 Android 10+（`arm64-v8a`）手机上安装；APK 已内置全部核心视觉、OCR 与 0.6B 漫画翻译模型，装完即可离线使用。
3. （可选）如需更高翻译质量，可从 Release 下载 `Arcana-Manga-Qwen3-1.7B-Q4_K_M.gguf`，重命名为 `arcana_manga_qwen3_1.7b_q4_k_m.gguf` 后推送至手机 `/sdcard/Android/data/com.pictag.app/files/models/`。

---

## 📂 仓库目录结构

```text
ArcanaTag/
├── README.md / README_EN.md / README_JA.md   # 多语言项目主页
├── LICENSE                                   # Apache-2.0 开源协议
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
