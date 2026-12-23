# PicTag 第三方软件与模型许可清单（v1.0.0）

> 口径：本清单涵盖 **打包/随附模型**、**二进制与构建依赖**、**专有但免费可商用组件** 以及 **已移除的 GPL/AGPL 组件**。
> 目标：**100% 零 GPL / AGPL**。

## 一、自研蒸馏与打包模型

| 模型展示名 | 端侧文件 | 上游来源 | 许可 | 说明 |
| :--- | :--- | :--- | :--- | :--- |
| **Arcana-Matto** | `Arcana-Matto-v1-448-Q8.onnx` | `SmilingWolf/wd-convnext-tagger-v3`（Apache-2.0）蒸馏学生；教师 `cl_tagger_1_02`、`JTP-3`、`waifu-scorer-v4-beta`、`danbooru2024-sfw` | **Apache-2.0** | 愚者 · 视觉标签与语义检索主力（448×448）。已严格排除 `cl_tagger_v2` 等限制性许可模型。 |
| **Arcana-Matto Lite** | `Arcana-Matto-Lite-v2.1-384-Q8.onnx` | 同上教师集合蒸馏的轻量化学生（HGNetv2-B4@384） | **Apache-2.0** | 愚者 · 轻量快速视觉标签（384×384）。 |
| **Arcana-Fortuna** | `Arcana-Fortuna-v1-Adapter-Q8.onnx` | 自研 Ladder Side-Adapter | **Apache-2.0** | 命运之轮 · 解耦视觉特征适配，输出角色/画风/构图 128-d 解耦向量与 `sp_14`。 |
| **Arcana-Mago** | `Arcana-Mago-v1-Q8.onnx` | 学生 `intfloat/multilingual-e5-small`（MIT）；教师 `qihoo360/fg-clip2-base`（Apache-2.0） | **MIT / Apache-2.0** | 魔术师 · 离线文本检索塔（768-d）。 |
| **Arcana-Mondo** | `arcana_mondo_v2_q8.onnx` | ConvNeXt-Large@512 多头蒸馏（PC 端旗舰） | **Apache-2.0** | 世界 · 桌面端高精度视觉引擎（不随 APK 打包）。 |
| **Arcana Binary-512** | `arcana_binary_512_proj.onnx` + `idf_weights_22k.bin` | 自研二值投影头与 22k 标签 IDF 权重 | **Apache-2.0** | 512-bit 极速检索索引。 |
| **Comic Text & Bubble Detector** | `comic_bubble_det_int8.onnx` | `ogkalu/comic-text-and-bubble-detector`（RT-DETR-v2 INT8） | **Apache-2.0** | 漫画气泡与文字区域检测。 |
| **Baberu OCR** | `baberu_ocr/{vision_int4,decoder_prefill_int8,decoder_step_int8}.onnx` | `genshiai-daichi/baberu-ocr` v1.2 | **Apache-2.0** | 离线日/英/中漫画文字识别。 |
| OwenElliott Safety S | `image-safety-classifier-s.onnx` | [OwenElliott / SwiftFormer](https://huggingface.co/OwenElliott/image-safety-classifier-s/tree/68667681a0a99593d9d1abcc70d83b6a400e6406) | MIT / Apache-2.0 | Android 全年龄 / R18。完整许可见 Safety-S-LICENSE*.txt |
| WD ConvNeXt V3 | `wd-convnext-tagger-v3-quint8.onnx`、`wd-convnext-v3-tags.csv` | [Smashinfries 量化版](https://huggingface.co/Smashinfries/wd-convnext-tagger-v3-onnx-mobile/tree/f574b1b7c24a41b275fa0169f5a6905402f58870) 和 [SmilingWolf 原始词表](https://huggingface.co/SmilingWolf/wd-convnext-tagger-v3/tree/d39e46de298d27340111b64965e20b8185c407e6) | Apache-2.0 | 使用不含预处理的 QUINT8 版本，保留原始输出顺序。 |
| Anime / Real ResNet18 | `anime-real-resnet18-w8.onnx` | [jedzqg/is_anime_or_real](https://huggingface.co/jedzqg/is_anime_or_real/tree/7395b2679274352bb2281078c83cb0c1b3d9777e) | Apache-2.0 | 本地导出 ONNX opset 17，卷积和全连接权重按输出通道量化。 |
| DeepGHS Anime Classification | `anime-classification-mobilenetv3.onnx` | [DeepGHS 五分类模型](https://huggingface.co/deepghs/anime_classification/tree/5ee62e06f5f4cd68a1c2f3bc5dc9805e827d37df/mobilenetv3_v1.5_dist) | MIT | 仅改文件名。许可见 Anime-Classification-LICENSE.txt。 |
| Marqo NSFW 384 | `marqo_nsfw_384_q8.onnx` | [Marqo/nsfw-image-detection-384](https://huggingface.co/Marqo/nsfw-image-detection-384/tree/0c26ec22111b83f106d72a55f611ec35962bcb65) | Apache-2.0 | 恢复项目已有的量化 ONNX，用于分级复核。 |
| **Depth Anything V2 Small** | `depth_anything_v2_small_q8.onnx` | `depth-anything/Depth-Anything-V2-Small-hf` | **Apache-2.0** | 3D 景深视差估计。 |
| **Qwen3 Manga Translate** | `arcana_manga_qwen3_0.6b_q4_k_m.gguf`（内置） / `1.7b`（可选外置） | Qwen3（Apache-2.0）+ `ggml-org/llama.cpp`（MIT） | **Apache-2.0 / MIT** | 离线漫画翻译引擎。 |

上述新增权重的版本、改动及许可记录见 [随包声明](应用工程/PicTagAndroid/app/src/main/assets/models/Vision-Models-NOTICE.txt)。Apache-2.0 全文见 [随包许可](应用工程/PicTagAndroid/app/src/main/assets/models/Safety-S-LICENSE-APACHE-SwiftFormer.txt)。

## 二、二进制与构建依赖

| 组件 | 来源 | 许可 | 说明 |
| :--- | :--- | :--- | :--- |
| `llama-android-0.1.1.aar` | `ffmpegkit-maintained/llama-android`（内嵌 `llama.cpp`） | **MIT** | GGUF 推理 JNI 桥。 |
| `onnxruntime-android-1.23.2.aar` | Microsoft ONNX Runtime | **MIT** | 视觉、OCR、深度推理运行时。 |
| `net.zetetic:sqlcipher-android:4.6.1` | Zetetic SQLCipher | **BSD-3-Clause** | 本地加密数据库。 |
| `androidx.room:*` / `androidx.compose.*` | AndroidX | **Apache-2.0** | 本地持久化与 UI 框架。 |
| AndroidX Media3 / ExoPlayer 1.9.4 | [androidx/media](https://github.com/androidx/media) | **Apache-2.0** | Android 本地视频解析与播放；使用系统媒体解码器。 |
| `com.squareup.okhttp3` / `okio` | Square | **Apache-2.0** | 可选在线视觉 API 请求。 |

## 三、专有但免费可商用组件

| 组件 | 来源 | 条款 | 说明 |
| :--- | :--- | :--- | :--- |
| `com.google.mlkit:text-recognition:16.0.1` | Google ML Kit | **Google ML Kit 服务条款（专有，免费可商用）** | 离线文字识别兜底。 |
| `com.google.mlkit:text-recognition-japanese:16.0.1` | Google ML Kit | **Google ML Kit 服务条款（专有，免费可商用）** | 离线日文文字识别兜底。 |

## 四、已移除的 GPL / AGPL 或旧版组件

- `anime_head_yv11s_q8.onnx`（Ultralytics AGPL-3.0）—— 已彻底移除。
- `camie_v2_pruned_q8q4.onnx`（Camie Tagger v2 GPL-3.0）—— 已彻底移除。
- `c2_text_det_q8.onnx` / `dinov2_small_q8.onnx` / `semantic_vision_q8.onnx` / `semantic_text_q8.onnx` —— 已由新版 Arcana / Baberu / Comic Bubble 替代并移除。

中文词表参考 [amenorira/danbooru-tags-data-zh](https://github.com/amenorira/danbooru-tags-data-zh/tree/1dbec95e6610eab4ea2afa84a422abca15d0995b)，经编辑和消歧。MIT 许可见 Tag-Translations-LICENSE.txt。

### 插画分级复核

[DeepGHS Anime Rating MobileNetV3](https://huggingface.co/deepghs/anime_rating/tree/46be80bfe01a415efa5aa7c025528cac82a8b88a/mobilenetv3_sce_dist) 采用 MIT 许可。原始 ONNX 以 anime-rating-mobilenetv3.onnx 打包，许可随附于 Anime-Rating-LICENSE.txt。
