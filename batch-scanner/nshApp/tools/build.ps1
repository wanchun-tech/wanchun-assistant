# 一次构建「万椿设备调试助手」NSH 版：TSX bundle -> Android 壳。
# 用法：powershell -ExecutionPolicy Bypass -File nshApp/tools/build.ps1 [-Release]
param([switch]$Release)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$embed = Join-Path $root "embed"
$host_ = Join-Path $root "androidHost"
$assets = Join-Path $host_ "app/src/main/assets/nsh"

if (-not (Test-Path (Join-Path $host_ "app/libs/nsh.aar"))) {
    throw "缺少 nsh.aar：把 nsh v0.6.1 发行包里的 nsh.aar 放到 $host_\app\libs\"
}

Write-Host "==> nsh check" -ForegroundColor Cyan
Push-Location $embed; nsh check .; Pop-Location

Write-Host "==> nsh build" -ForegroundColor Cyan
$buildArgs = @("build", $embed, "--out", $assets)
if ($Release) { $buildArgs += "--release" }
& nsh @buildArgs

# 发布包只需要 bundle.nshc / capabilities.json / app.json；
# bundle.js 与 sourcemap 是调试用的，不进 APK（每份 0.3MB 左右）。
$embedAssets = Join-Path $assets "bundle.js"
$embedMap = Join-Path $assets "bundle.js.map"
if (Test-Path $embedAssets) { Remove-Item $embedAssets -Force }
if (Test-Path $embedMap) { Remove-Item $embedMap -Force }

Write-Host "==> gradlew assemble" -ForegroundColor Cyan
Push-Location $host_
$task = if ($Release) { "assembleRelease" } else { "assembleDebug" }
& .\gradlew.bat $task
Pop-Location

Write-Host "APK: $host_\app\build\outputs\apk" -ForegroundColor Green
