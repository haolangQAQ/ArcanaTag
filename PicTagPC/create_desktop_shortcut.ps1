$ErrorActionPreference = "Stop"
$root = "C:\Users\chx27\Desktop\pictag"
$exe = Join-Path $root "PicTag电脑打标端.exe"
if (-not (Test-Path $exe)) {
    throw "Executable not found: $exe"
}
$desktop = [Environment]::GetFolderPath("Desktop")
$lnk = Join-Path $desktop "PicTag电脑打标端.lnk"

$ws = New-Object -ComObject WScript.Shell
$s = $ws.CreateShortcut($lnk)
$s.TargetPath = $exe
$s.WorkingDirectory = $root
$s.IconLocation = "$exe,0"
$s.Description = "PicTag 电脑 GPU 打标端 · USB 零流量同步"
$s.WindowStyle = 1
$s.Save()

Write-Output "Created shortcut: $lnk"
Write-Output ("TargetPath: " + $s.TargetPath)
Write-Output ("IconLocation: " + $s.IconLocation)
