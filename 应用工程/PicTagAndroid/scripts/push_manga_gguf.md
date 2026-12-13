# Qwen3 漫画翻译 GGUF 推送脚本

把 GGUF 放到 App 私有目录，App 直接读取，不打进 APK（0.6b 378 MB / 1.7b 1.03 GB，塞不进 549 MB 的包）。

## Windows（PowerShell）

```powershell
# 轻量档（默认，378 MB）
powershell -ExecutionPolicy Bypass -File scripts\push_manga_gguf.ps1

# 高精档（1.03 GB）
powershell -ExecutionPolicy Bypass -File scripts\push_manga_gguf.ps1 -Which 1.7b

# 两个都推
powershell -ExecutionPolicy Bypass -File scripts\push_manga_gguf.ps1 -Which both
```

## Git Bash / macOS / Linux

```bash
bash scripts/push_manga_gguf.sh          # 0.6b
bash scripts/push_manga_gguf.sh 1.7b     # 1.7b
bash scripts/push_manga_gguf.sh both
```

## 手工等价命令

```bash
adb shell mkdir -p /sdcard/Android/data/com.pictag.app/files/models
adb push "C:/Users/chx27/Desktop/pictag/arcana_wave2_release/exports_wave2/arcana_manga_translate/arcana_manga_qwen3_0.6b_q4_k_m.gguf" \
  /sdcard/Android/data/com.pictag.app/files/models/
adb shell ls -l /sdcard/Android/data/com.pictag.app/files/models
```

## 说明

- 目标目录是 **App 私有外部目录**，Android 11+ 无需 root，卸载 App 会一并删除。
- 换机或重装后需要重推；脚本可重复执行（adb push 会覆盖同名文件）。
- 文件名必须保持 `arcana_manga_qwen3_0.6b_q4_k_m.gguf` / `arcana_manga_qwen3_1.7b_q4_k_m.gguf`，App 按固定名查找。
