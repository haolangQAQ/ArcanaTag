# 开源辅助组件与零 GPL 合规说明

| 模型 | 端侧文件 | 上游来源 | 体积 | 职责 | 许可 |
| :--- | :--- | :--- | ---: | :--- | :--- |
| **Comic Text & Bubble Detector** | `comic_bubble_det_int8.onnx` | `ogkalu/comic-text-and-bubble-detector` | 10.61 MB | 漫画气泡与文字区域检测（RT-DETR-v2 INT8） | Apache-2.0 |
| **Baberu OCR** | `baberu_ocr/*.onnx` | `genshiai-daichi/baberu-ocr` v1.2 | 116.61 MB | 离线日/英/中漫画文字识别（INT4+INT8） | Apache-2.0 |
| **Marqo NSFW** | `marqo_nsfw_384_q8.onnx` | `Marqo/nsfw_image_detection` | 6.51 MB | 本地内容分级辅助（safe / nsfw 二分类） | Apache-2.0 |
| **Depth Anything V2 Small** | `depth_anything_v2_small_q8.onnx` | `Depth-Anything-V2-Small-hf` | 26.02 MB | 3D 景深视差估计 | Apache-2.0 |
| **Arcana Binary-512** | `arcana_binary_512_proj.onnx` + `idf_weights_22k.bin` | 自研 | 3.58 MB | 512-bit 极速二值检索索引 | Apache-2.0 |
| **Google ML Kit** | 内置静态库 | Google ML Kit | — | 离线文字识别兜底 | 专有（免费可商用） |

## 严格排除的 GPL / AGPL 模型

- `Ultralytics YOLO11`（`anime_head_yv11s_q8.onnx`，AGPL-3.0）—— 已彻底移除。
- `Camie Tagger v2`（`camie_v2_pruned_q8q4.onnx`，GPL-3.0）—— 已彻底移除。
- `cl_tagger_v2`（自定义限制性许可）—— 蒸馏阶段严格排除。
