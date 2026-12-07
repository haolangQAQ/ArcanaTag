@echo off
setlocal EnableDelayedExpansion
chcp 65001 >nul
set HF_ENDPOINT=https://hf-mirror.com
set HF_HUB_ENABLE_HF_TRANSFER=0

echo === PicTag PC 打标模型国内直连下载 ===
echo 镜像源: %HF_ENDPOINT%
echo.

set "PY_EXE="

if exist "%~dp0.venv\Scripts\python.exe" (
    set "PY_EXE=%~dp0.venv\Scripts\python.exe"
)

if not defined PY_EXE (
    for /f "delims=" %%i in ('where python 2^>nul') do (
        echo %%i | findstr /i "WindowsApps" >nul
        if errorlevel 1 (
            if not defined PY_EXE set "PY_EXE=%%i"
        )
    )
)

if not defined PY_EXE if exist "C:\Users\chx27\Desktop\pictag\PicTagAndroid\tools\py311\python.exe" (
    set "PY_EXE=C:\Users\chx27\Desktop\pictag\PicTagAndroid\tools\py311\python.exe"
)

if not defined PY_EXE if exist "C:\Users\chx27\Desktop\pictag\PicTagDemo\.venv\Scripts\python.exe" (
    set "PY_EXE=C:\Users\chx27\Desktop\pictag\PicTagDemo\.venv\Scripts\python.exe"
)

if not defined PY_EXE if exist "%APPDATA%\uv\python\cpython-3.12.13-windows-x86_64-none\python.exe" (
    set "PY_EXE=%APPDATA%\uv\python\cpython-3.12.13-windows-x86_64-none\python.exe"
)

if not defined PY_EXE (
    echo [错误] 未检测到可用的 Python（已自动跳过微软商店占位符 WindowsApps\python.exe）。
    echo 请先准备 Python 3.10~3.12 环境后再运行本脚本。
    pause
    exit /b 1
)

echo 使用 Python: %PY_EXE%
echo.

"%PY_EXE%" "%~dp0download_models_cn.py" %*
if errorlevel 1 (
    echo.
    echo [提示] 下载中出现异常或缺失依赖，请先使用清华镜像安装依赖：
    echo "%PY_EXE%" -m pip install -r "%~dp0requirements-cn.txt" -i https://pypi.tuna.tsinghua.edu.cn/simple
    pause
    exit /b 1
)

echo.
echo [完成] 请查看目标目录下的 download_manifest.json。
pause
