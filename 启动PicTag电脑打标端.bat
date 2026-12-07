@echo off
chcp 65001 >nul
cd /d "%~dp0"
if exist "%~dp0PicTag电脑打标端.exe" (
    start "" "%~dp0PicTag电脑打标端.exe"
    exit /b 0
)
set "PY_BIN=%~dp0PicTagDemo\.venv\Scripts\pythonw.exe"
if not exist "%PY_BIN%" set "PY_BIN=%~dp0PicTagDemo\.venv\Scripts\python.exe"
start "" "%PY_BIN%" "%~dp0PicTagPC\desktop_app.py"
