# Arcana-Mondo（世界 · 桌面端旗舰视觉）

- **文件**：`arcana_mondo_v2_q8.onnx`（209.72 MB INT8，另有 FP16 411.42 MB / FP32 822.68 MB）
- **定位**：桌面端（`PicTagPC`）高精度旗舰视觉引擎，不随 Android APK 打包。
- **骨干架构**：`ConvNeXt-Large @ 512`（215.6M 参数，六头输出）
- **开源许可**：Apache-2.0

## 实测指标

- 同协议标签 **F1 = 0.5204**，用于 PC 端批量高精打标与标签同步回手机端（`scripts/sync-phone-tags.bat`）。
