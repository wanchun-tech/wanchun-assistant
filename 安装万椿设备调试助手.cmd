@echo off
chcp 65001 >nul
cd /d "%~dp0"
set "APK=%~dp0批量入库-离线版.apk"
if exist "%APK%" goto install
for %%F in ("%~dp0*.apk") do set "APK=%%~fF"
if exist "%APK%" goto install
echo 当前目录没有找到 APK。请把手机安装包（例如 Releases 里的 wanchun-assistant-v0.5.0.apk）放到本目录后重试。
pause
exit /b 1
:install
echo 正在安装 %APK% ...
adb -d install -r "%APK%"
if errorlevel 1 (
  echo 未检测到 USB 手机或安装失败。请解锁手机并允许 USB 调试。
  pause
  exit /b 1
)
adb -d shell am start -n com.piliang.batch/.MainActivity
pause
