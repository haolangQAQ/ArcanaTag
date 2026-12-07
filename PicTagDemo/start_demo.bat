@echo off
chcp 65001 >nul
cd /d "%~dp0"
powershell -NoProfile -Command "try { $c=New-Object Net.Sockets.TcpClient('127.0.0.1',8765); $c.Close(); exit 0 } catch { exit 1 }"
if %errorlevel%==0 (
    start "" http://127.0.0.1:8765
    exit /b
)
if not exist ".venv\Scripts\python.exe" (
    echo 正在安装依赖...
    uv sync
)
".venv\Scripts\python.exe" -m app.main
pause
