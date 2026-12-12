<#
.SYNOPSIS
  从 Google Drive 拉取 Arcana Wave1 的 6 个模型/索引文件到本目录.

.DESCRIPTION
  零配置路径: 自动下载便携版 rclone.exe -> 浏览器一键授权 -> 按白名单复制 6 个文件.
  已淘汰的 fg_clip2_text_q8.onnx (833 MB) 不会出现在白名单里.

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File .\pull_via_rclone.ps1
  powershell -ExecutionPolicy Bypass -File .\pull_via_rclone.ps1 -SkipAuth   # 已授权过, 只重新拉取
#>
[CmdletBinding()]
param(
    [string]$Remote = "gdrive",
    [string]$DriveRoot = "PicTag_v3_2_2",
    [switch]$SkipAuth
)

$ErrorActionPreference = "Stop"
$Here = Split-Path -Parent $MyInvocation.MyCommand.Path
$Tools = Join-Path $Here "tools"
$Rclone = Join-Path $Tools "rclone.exe"

$Files = @(
    "exports/arcana_p0/arcana_binary_512_proj.onnx",
    "exports/arcana_p0/idf_weights_22k.npy",
    "exports/arcana_aux/marqo_nsfw_384_q8.onnx",
    "exports/arcana_fortuna/fortuna_side_adapter_q8.onnx",
    "exports/arcana_fortuna/W_char_128x128_fp16.npy",
    "exports/arcana_fortuna/fortuna_compose_head.onnx"
)

function Get-Rclone {
    if (Test-Path $Rclone) { return }
    New-Item -ItemType Directory -Force -Path $Tools | Out-Null
    $zip = Join-Path $Tools "rclone.zip"
    Write-Host "[1/4] 下载便携版 rclone..." -ForegroundColor Cyan
    Invoke-WebRequest -Uri "https://downloads.rclone.org/rclone-current-windows-amd64.zip" -OutFile $zip -UseBasicParsing
    Expand-Archive -Path $zip -DestinationPath $Tools -Force
    $exe = Get-ChildItem -Path $Tools -Recurse -Filter "rclone.exe" | Select-Object -First 1
    if (-not $exe) { throw "rclone.exe 解压失败" }
    Move-Item -Path $exe.FullName -Destination $Rclone -Force
    Remove-Item $zip -Force
    Get-ChildItem -Path $Tools -Recurse -Directory | Remove-Item -Recurse -Force -ErrorAction SilentlyContinue
    Write-Host "      rclone -> $Rclone"
}

Get-Rclone
Write-Host ("      " + (& $Rclone version | Select-Object -First 1))

if (-not $SkipAuth) {
    $list = & $Rclone listremotes 2>$null
    if ($list -notcontains "${Remote}:") {
        Write-Host "[2/4] 授权 Google Drive (浏览器会自动打开, 登录 2776035031chx@gmail.com 并点允许)..." -ForegroundColor Cyan
        & $Rclone config create $Remote drive scope=drive --non-interactive
        if ($LASTEXITCODE -ne 0) { throw "rclone 授权失败" }
    } else {
        Write-Host "[2/4] 已存在 remote '${Remote}:', 跳过授权" -ForegroundColor DarkGray
    }
}

Write-Host "[3/4] 拉取 6 个文件..." -ForegroundColor Cyan
$failed = @()
foreach ($f in $Files) {
    $src = "${Remote}:$DriveRoot/$f"
    $dst = Join-Path $Here ($f -replace '/', '\')
    $dstDir = Split-Path -Parent $dst
    New-Item -ItemType Directory -Force -Path $dstDir | Out-Null
    Write-Host "      $f" -NoNewline
    & $Rclone copyto $src $dst --stats-one-line --stats=0 --retries 3 2>&1 | Out-Null
    if ($LASTEXITCODE -eq 0 -and (Test-Path $dst)) {
        $mb = [math]::Round((Get-Item $dst).Length / 1MB, 2)
        Write-Host "  OK ($mb MB)" -ForegroundColor Green
    } else {
        Write-Host "  FAIL" -ForegroundColor Red
        $failed += $f
    }
}

Write-Host "[4/4] 校验大小并生成 SHA256SUMS.json..." -ForegroundColor Cyan
Push-Location $Here
try { python .\verify_sha256.py } finally { Pop-Location }

if ($failed.Count -gt 0) {
    Write-Host "`n以下文件拉取失败, 请检查 Drive 路径或文件名:" -ForegroundColor Yellow
    $failed | ForEach-Object { Write-Host "  - $_" }
    exit 1
}
