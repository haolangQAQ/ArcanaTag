@echo off
chcp 65001 >nul
cd /d "%~dp0"

rem 应用工程已收进「03-应用工程」，这里用 ROOT 显式拼接，避免 %~dp003 这种歧义写法
set "ROOT=%~dp0"
set "APPDIR=%ROOT%03-应用工程"

if exist "%ROOT%PicTag电脑打标端.exe" (
    start "" "%ROOT%PicTag电脑打标端.exe"
    exit /b 0
)

set "PY_BIN=%APPDIR%\PicTagDemo\.venv\Scripts\pythonw.exe"
if not exist "%PY_BIN%" set "PY_BIN=%APPDIR%\PicTagDemo\.venv\Scripts\python.exe"
if not exist "%PY_BIN%" (
    echo [错误] 找不到 Python 环境：
    echo     %PY_BIN%
    echo 请确认 03-应用工程\PicTagDemo\.venv 是否存在。
    pause
    exit /b 1
)

start "" "%PY_BIN%" "%APPDIR%\PicTagPC\desktop_app.py"
