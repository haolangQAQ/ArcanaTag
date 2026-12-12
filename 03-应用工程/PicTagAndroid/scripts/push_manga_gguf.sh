#!/usr/bin/env bash
# 一键推送 Qwen3 漫画翻译 GGUF 到 App 私有目录
# 用法： bash scripts/push_manga_gguf.sh [0.6b|1.7b|both]
set -euo pipefail
SRC="${SRC:-C:/Users/chx27/Desktop/pictag/arcana_wave2_release/exports_wave2/arcana_manga_translate}"
WHICH="${1:-0.6b}"
PKG="com.pictag.app"
DST="/sdcard/Android/data/$PKG/files/models"

adb devices
adb shell mkdir -p "$DST"

if [[ "$WHICH" == "0.6b" || "$WHICH" == "both" ]]; then
  adb push "$SRC/arcana_manga_qwen3_0.6b_q4_k_m.gguf" "$DST/"
fi
if [[ "$WHICH" == "1.7b" || "$WHICH" == "both" ]]; then
  adb push "$SRC/arcana_manga_qwen3_1.7b_q4_k_m.gguf" "$DST/"
fi

adb shell ls -l "$DST"
