$ErrorActionPreference = "Stop"
# 一键推送 Qwen3 漫画翻译 GGUF 到 App 私有目录（Android 11+ 无需 root）
# 用法： powershell -ExecutionPolicy Bypass -File scripts\push_manga_gguf.ps1 [-Which 0.6b|1.7b|both]
param(
    [string]$Src = "C:\Users\chx27\Desktop\pictag\arcana_wave2_release\exports_wave2\arcana_manga_translate",
    [ValidateSet("0.6b", "1.7b", "both")][string]$Which = "0.6b",
    [string]$Pkg = "com.pictag.app"
)

$dst = "/sdcard/Android/data/$Pkg/files/models"
Write-Host "==> adb devices"
adb devices
Write-Host "==> mkdir $dst"
adb shell mkdir -p $dst

if ($Which -eq "0.6b" -or $Which -eq "both") {
    $f = Join-Path $Src "arcana_manga_qwen3_0.6b_q4_k_m.gguf"
    if (-not (Test-Path $f)) { throw "找不到 $f" }
    Write-Host "==> push 0.6b (378 MB)"
    adb push $f "$dst/"
}

if ($Which -eq "1.7b" -or $Which -eq "both") {
    $f = Join-Path $Src "arcana_manga_qwen3_1.7b_q4_k_m.gguf"
    if (-not (Test-Path $f)) { throw "找不到 $f" }
    Write-Host "==> push 1.7b (1.03 GB)"
    adb push $f "$dst/"
}

Write-Host "==> verify"
adb shell ls -l $dst
