$desktop = [Environment]::GetFolderPath("Desktop")
$lnk = Join-Path $desktop "图库打标 Demo.lnk"
$ws = New-Object -ComObject WScript.Shell
$s = $ws.CreateShortcut($lnk)
$s.TargetPath = "C:\Users\chx27\Desktop\pictag\PicTagDemo\.venv\Scripts\pythonw.exe"
$s.Arguments = '"C:\Users\chx27\Desktop\pictag\PicTagDemo\desktop.pyw"'
$s.WorkingDirectory = "C:\Users\chx27\Desktop\pictag\PicTagDemo"
$s.IconLocation = "C:\Users\chx27\Desktop\pictag\PicTagDemo\app\static\icon.ico,0"
$s.Description = "本地图片/视频自动打标 Demo"
$s.WindowStyle = 1
$s.Save()
Write-Output $lnk
Write-Output (Test-Path $lnk)
