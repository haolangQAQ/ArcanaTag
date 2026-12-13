<#
.SYNOPSIS
  收纳"浏览器手动下载"的 Drive 产物: 支持 zip 或散落文件, 自动归位到 exports/ 子目录并校验.

.DESCRIPTION
  场景: 在 Drive 网页版选中 exports 文件夹 -> 下载 -> 得到 PicTag_v3_2_2.zip (或 6 个单独文件).
  本脚本按文件名匹配 6 个白名单目标, 归位到正确子目录, 丢弃 fg_clip2_text_q8.onnx 等淘汰文件.

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File .\ingest_from_downloads.ps1
  powershell -ExecutionPolicy Bypass -File .\ingest_from_downloads.ps1 -Source "C:\Users\chx27\Downloads\exports.zip"
#>
[CmdletBinding()]
param(
    [string]$Source = "$env:USERPROFILE\Downloads"
)

$ErrorActionPreference = "Stop"
$Here = Split-Path -Parent $MyInvocation.MyCommand.Path

$Targets = @{
    "arcana_binary_512_proj.onnx"      = "exports/arcana_p0"
    "idf_weights_22k.npy"              = "exports/arcana_p0"
    "marqo_nsfw_384_q8.onnx"           = "exports/arcana_aux"
    "fortuna_side_adapter_q8.onnx"     = "exports/arcana_fortuna"
    "W_char_128x128_fp16.npy"          = "exports/arcana_fortuna"
    "fortuna_compose_head.onnx"        = "exports/arcana_fortuna"
}
$Excluded = @("fg_clip2_text_q8.onnx")

# 1) 确定检索范围
$searchRoot = $null
$tempDir = $null
if (Test-Path $Source -PathType Leaf) {
    $tempDir = Join-Path $env:TEMP ("pictag_ingest_" + [guid]::NewGuid().ToString("N"))
    New-Item -ItemType Directory -Force -Path $tempDir | Out-Null
    Write-Host "解压 $Source ..." -ForegroundColor Cyan
    Expand-Archive -Path $Source -DestinationPath $tempDir -Force
    $searchRoot = $tempDir
} elseif (Test-Path $Source -PathType Container) {
    $searchRoot = $Source
} else {
    throw "路径不存在: $Source"
}

# 2) 收集候选文件: 只展开"确实含有目标文件"的 zip, 避免误扫下载目录里的无关压缩包
$candidates = @()
$candidates += Get-ChildItem -Path $searchRoot -Recurse -File -ErrorAction SilentlyContinue
$wanted = @($Targets.Keys)
Add-Type -AssemblyName System.IO.Compression.FileSystem
foreach ($z in @($candidates | Where-Object { $_.Extension -eq ".zip" })) {
    try {
        $zip = [System.IO.Compression.ZipFile]::OpenRead($z.FullName)
        $names = @($zip.Entries | ForEach-Object { [System.IO.Path]::GetFileName($_.FullName) })
        $hit = @($names | Where-Object { $wanted -contains $_ })
        if ($hit.Count -eq 0) { $zip.Dispose(); continue }
        $tmp = Join-Path $env:TEMP ("pictag_ingest_" + [guid]::NewGuid().ToString("N"))
        $zip.Dispose()
        Expand-Archive -Path $z.FullName -DestinationPath $tmp -Force
        $candidates += Get-ChildItem -Path $tmp -Recurse -File -ErrorAction SilentlyContinue
        Write-Host "  展开 zip: $($z.Name)  (命中 $($hit.Count) 个目标)" -ForegroundColor DarkGray
    } catch { Write-Host "  跳过无法读取的 $($z.Name)" -ForegroundColor DarkYellow }
}

# 3) 按 basename 归位
Write-Host "`n归位文件:" -ForegroundColor Cyan
$placed = 0
foreach ($name in $Targets.Keys) {
    $hit = $candidates | Where-Object { $_.Name -eq $name } |
           Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if (-not $hit) { Write-Host ("  {0,-34} 未找到" -f $name) -ForegroundColor Red; continue }
    $dstDir = Join-Path $Here ($Targets[$name] -replace '/', '\')
    New-Item -ItemType Directory -Force -Path $dstDir | Out-Null
    Copy-Item -Path $hit.FullName -Destination (Join-Path $dstDir $name) -Force
    $mb = [math]::Round($hit.Length / 1MB, 2)
    Write-Host ("  {0,-34} -> {1}  ({2} MB)" -f $name, $Targets[$name], $mb) -ForegroundColor Green
    $placed++
}

# 4) 淘汰文件提示
foreach ($ex in $Excluded) {
    $bad = $candidates | Where-Object { $_.Name -eq $ex } | Select-Object -First 1
    if ($bad) { Write-Host "  [忽略] 已淘汰文件未收纳: $ex" -ForegroundColor DarkYellow }
}

if ($tempDir) { Remove-Item $tempDir -Recurse -Force -ErrorAction SilentlyContinue }

# 5) 校验
Write-Host "`n校验:" -ForegroundColor Cyan
Push-Location $Here
try { python .\verify_sha256.py } finally { Pop-Location }
