@echo off
chcp 65001 >nul
cd /d "%~dp0"
if not exist "%~dp0批量入库-离线版.apk" (
  echo 当前目录没有「批量入库-离线版.apk」。
  echo 请从 GitHub Releases 下载后放到本目录，或直接把 APK 传到手机安装。
  pause
  exit /b 1
)
echo 正在安装批量入库离线版...
adb -d install -r "%~dp0批量入库-离线版.apk"
if errorlevel 1 (
  echo 未检测到 USB 手机或安装失败。请解锁手机并允许 USB 调试。
  pause
  exit /b 1
)
adb -d shell am start -n com.piliang.batch/.MainActivity
pause
