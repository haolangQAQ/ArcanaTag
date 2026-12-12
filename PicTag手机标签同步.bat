@echo off
chcp 65001 >nul
cd /d "%~dp0"
echo ==========================================
echo   PicTag 手机 / 电脑 标签同步
echo   请先在手机 App 设置里启动 Wi-Fi 同步
echo ==========================================
echo.

set "ROOT=%~dp0"
set "DEMO=%ROOT%03-应用工程\PicTagDemo"
set "PY=%DEMO%\.venv\Scripts\python.exe"

if not exist "%PY%" (
    echo [错误] 找不到 Python 环境：
    echo     %PY%
    pause
    exit /b 1
)
if not exist "%DEMO%\sync_phone.py" (
    echo [错误] 找不到同步脚本：
    echo     %DEMO%\sync_phone.py
    pause
    exit /b 1
)

set /p HOST=请输入手机地址（例如 http://192.168.1.5:8766）:
set /p TOKEN=请输入手机上的配对码:
"%PY%" "%DEMO%\sync_phone.py" --host "%HOST%" --token "%TOKEN%" sync-tags
echo 同步结束。按任意键关闭窗口。
pause >nul
