$ErrorActionPreference = "Stop"
$root = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$exe = Join-Path $root "ArcanaTag桌面端.exe"
if (-not (Test-Path $exe)) {
    throw "Executable not found: $exe"
}
$desktop = [Environment]::GetFolderPath("Desktop")
$lnk = Join-Path $desktop "ArcanaTag 桌面端.lnk"

$oldLnk = Join-Path $desktop "PicTag电脑打标端.lnk"
if (Test-Path $oldLnk) {
    Remove-Item $oldLnk -Force
}

$ws = New-Object -ComObject WScript.Shell
$s = $ws.CreateShortcut($lnk)
$s.TargetPath = $exe
$s.WorkingDirectory = $root
$s.IconLocation = "$exe,0"
$s.Description = "ArcanaTag 桌面端 v1.0.0 · 离线 AI 图库与手机同步"
$s.WindowStyle = 1
$s.Save()

Write-Output "Created shortcut: $lnk"
Write-Output ("TargetPath: " + $s.TargetPath)
Write-Output ("IconLocation: " + $s.IconLocation)
