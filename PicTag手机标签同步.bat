@echo off
chcp 65001 >nul
echo ==========================================
echo   PicTag 手机 / 电脑 标签同步
echo   请先在手机 App 设置里启动 Wi-Fi 同步
echo ==========================================
echo.
set /p HOST=请输入手机地址（例如 http://192.168.1.5:8766）:
set /p TOKEN=请输入手机上的配对码:
echo.
"C:\Users\chx27\Desktop\pictag\PicTagDemo\.venv\Scripts\python.exe" "C:\Users\chx27\Desktop\pictag\PicTagDemo\sync_phone.py" --host "%HOST%" --token "%TOKEN%" sync-tags
echo.
echo 同步结束。按任意键关闭窗口。
pause >nul
