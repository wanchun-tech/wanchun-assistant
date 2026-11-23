@echo off
chcp 65001 >nul
cd /d "%~dp0"
if exist "data\wireless-state.txt" (
  powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0无线重连.ps1"
) else (
  powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0配置无线连接.ps1"
)
if errorlevel 1 pause
