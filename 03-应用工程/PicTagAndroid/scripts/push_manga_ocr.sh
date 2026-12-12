#!/usr/bin/env bash
# 一键推送外置 manga-ocr 精修器（日漫竖排 OCR）到 App 私有目录
#
# 权重**不进 APK**（encoder 87 MB + decoder 45 MB），未安装时翻译链路静默跳过精修。
# 用法： bash scripts/push_manga_ocr.sh [int8|fp32]
set -euo pipefail

WEIGHTS="${WEIGHTS:-D:/PicTagArchive/01-模型权重/开源辅助模型/文字识别/漫画日文竖排识别-manga-ocr}"
VOCAB_DIR="${VOCAB_DIR:-D:/PicTagArchive/arcana_wave2_release/exports_wave2/arcana_ocr/manga_ocr}"
WHICH="${1:-int8}"
PKG="com.pictag.app"
DST="/sdcard/Android/data/$PKG/files/models"

adb devices
adb shell mkdir -p "$DST"

if [[ "$WHICH" == "int8" ]]; then
  adb push "$WEIGHTS/aux_ocr_manga_int8_encoder.onnx" "$DST/"
  adb push "$WEIGHTS/aux_ocr_manga_int8_decoder.onnx" "$DST/"
elif [[ "$WHICH" == "fp32" ]]; then
  # fp32 组合约 460 MB，仅用于离线对比验证，真机不建议常驻
  adb push "$WEIGHTS/aux_ocr_manga_fp32_encoder.onnx" "$DST/"
  adb push "$WEIGHTS/aux_ocr_manga_fp32_decoder.onnx" "$DST/"
else
  echo "未知档位：$WHICH（可选 int8 / fp32）" >&2
  exit 1
fi

adb push "$VOCAB_DIR/vocab.txt" "$DST/manga_ocr_vocab.txt"
if [[ -f "$VOCAB_DIR/preprocessor_config.json" ]]; then
  adb push "$VOCAB_DIR/preprocessor_config.json" "$DST/manga_ocr_preprocessor_config.json"
else
  echo "提示：无 preprocessor_config.json，运行时按 0.5/0.5 中性归一化（不猜 ImageNet 默认值）"
fi

adb shell ls -l "$DST"
