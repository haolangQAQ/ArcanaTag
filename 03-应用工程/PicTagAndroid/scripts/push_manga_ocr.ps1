$ErrorActionPreference = "Stop"
# 一键推送外置 manga-ocr 精修器（日漫竖排 OCR）到 App 私有目录（Android 11+ 无需 root）
# 权重不进 APK；未安装时翻译链路静默跳过精修，只用 ML Kit 结果。
# 用法： powershell -ExecutionPolicy Bypass -File scripts\push_manga_ocr.ps1 [-Which int8|fp32]
param(
    [string]$Weights = "D:\PicTagArchive\01-模型权重\开源辅助模型\文字识别\漫画日文竖排识别-manga-ocr",
    [string]$VocabDir = "D:\PicTagArchive\arcana_wave2_release\exports_wave2\arcana_ocr\manga_ocr",
    [ValidateSet("int8", "fp32")][string]$Which = "int8",
    [string]$Pkg = "com.pictag.app"
)

$dst = "/sdcard/Android/data/$Pkg/files/models"
Write-Host "==> adb devices"
adb devices
Write-Host "==> mkdir $dst"
adb shell mkdir -p $dst

if ($Which -eq "int8") {
    foreach ($name in @("aux_ocr_manga_int8_encoder.onnx", "aux_ocr_manga_int8_decoder.onnx")) {
        $f = Join-Path $Weights $name
        if (-not (Test-Path $f)) { throw "找不到 $f" }
        Write-Host "==> push $name"
        adb push $f "$dst/"
    }
} else {
    foreach ($name in @("aux_ocr_manga_fp32_encoder.onnx", "aux_ocr_manga_fp32_decoder.onnx")) {
        $f = Join-Path $Weights $name
        if (-not (Test-Path $f)) { throw "找不到 $f" }
        Write-Host "==> push $name（fp32 组合约 460 MB，仅用于离线对比）"
        adb push $f "$dst/"
    }
}

$vocab = Join-Path $VocabDir "vocab.txt"
if (-not (Test-Path $vocab)) { throw "找不到 $vocab" }
adb push $vocab "$dst/manga_ocr_vocab.txt"

$pre = Join-Path $VocabDir "preprocessor_config.json"
if (Test-Path $pre) {
    adb push $pre "$dst/manga_ocr_preprocessor_config.json"
} else {
    Write-Host "提示：无 preprocessor_config.json，运行时按 0.5/0.5 中性归一化"
}

Write-Host "==> verify"
adb shell ls -l $dst
