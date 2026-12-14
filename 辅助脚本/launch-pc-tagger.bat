@echo off
chcp 65001 >nul
cd /d "%~dp0"

set "ROOT=%~dp0"
set "APPDIR=%~dp0..\应用工程"

if exist "%ROOT%ArcanaTag桌面端.exe" (
    start "" "%ROOT%ArcanaTag桌面端.exe"
    exit /b 0
)
if exist "%ROOT%PicTag电脑打标端.exe" (
    start "" "%ROOT%PicTag电脑打标端.exe"
    exit /b 0
)

set "PY_BIN=%APPDIR%\PicTagDemo\.venv\Scripts\pythonw.exe"
if not exist "%PY_BIN%" set "PY_BIN=%APPDIR%\PicTagDemo\.venv\Scripts\python.exe"
if not exist "%PY_BIN%" (
    echo [错误] 找不到 Python 环境：
    echo     %PY_BIN%
    echo 请确认 应用工程\PicTagDemo\.venv 是否存在。
    pause
    exit /b 1
)

start "" "%PY_BIN%" "%APPDIR%\PicTagPC\desktop_app.py"
