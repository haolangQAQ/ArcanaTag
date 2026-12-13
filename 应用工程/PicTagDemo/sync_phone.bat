@echo off
setlocal
"C:\Users\chx27\Desktop\pictag\PicTagDemo\.venv\Scripts\python.exe" "C:\Users\chx27\Desktop\pictag\PicTagDemo\sync_phone.py" %*
if errorlevel 1 pause
endlocal
