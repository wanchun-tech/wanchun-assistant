$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot

$settings = Get-Content -LiteralPath "$PSScriptRoot\config.json" -Raw | ConvertFrom-Json
$port = [int]$settings.port

function Wait-ForDevice([string]$Serial, [int]$Seconds = 8) {
    for ($attempt = 0; $attempt -lt $Seconds; $attempt++) {
        if ((& adb -s $Serial get-state 2>$null) -eq 'device') { return $true }
        Start-Sleep -Seconds 1
    }
    return $false
}

$usb = @(& adb devices -l | Select-String -Pattern '^\S+\s+device\b' | Where-Object { $_.Line -notmatch ':\d+\s' })
if ($usb.Count -eq 0) {
    Write-Host '未检测到 USB 调试设备。请先用数据线连接手机，解锁屏幕，并在“USB 调试”提示中允许这台电脑。' -ForegroundColor Yellow
    exit 2
}
if ($usb.Count -gt 1) {
    Write-Host '检测到多台 USB 设备，请只保留需要扫码连接的一部手机。' -ForegroundColor Yellow
    exit 3
}

$serial = ($usb[0].Line -split '\s+')[0]
$phoneIp = ''
for ($attempt = 0; $attempt -lt 10; $attempt++) {
    $route = & adb -s $serial shell ip route 2>$null
    $matches = [regex]::Matches(($route -join ' '), '10\.\d+\.\d+\.\d+\/\d+\s+dev\s+wlan0\s+proto\s+kernel\s+scope\s+link\s+src\s+(\d+\.\d+\.\d+\.\d+)')
    if ($matches.Count) { $phoneIp = $matches[0].Groups[1].Value; break }
    Start-Sleep -Seconds 1
}
if (-not $phoneIp) { throw '未读取到手机 Wi-Fi IP，请确认手机已连接 Wi-Fi。' }
Write-Host "手机 Wi-Fi 地址：$phoneIp"
Write-Host '正在启用手机无线调试…'
& adb -s $serial tcpip 5555
if ($LASTEXITCODE -ne 0) { throw '手机未能启用无线调试，请确认 USB 调试已授权。' }
Start-Sleep -Seconds 2

$wireless = "${phoneIp}:5555"
Write-Host "正在无线连接 $wireless…"
& adb connect $wireless | Out-Host
if (-not (Wait-ForDevice $wireless)) {
    throw "无线连接未完成。请解锁手机并允许无线调试，然后重新运行此脚本。手机地址：$wireless"
}

& adb -s $wireless reverse tcp:$port tcp:$port
if ($LASTEXITCODE -ne 0) { throw 'ADB 端口转发失败，请重新插一次数据线后运行此脚本。' }

$listening = Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue
if (-not $listening) {
    $python = (Get-Command python).Source
    $process = Start-Process -FilePath $python -ArgumentList "$PSScriptRoot\app.py" -WorkingDirectory $PSScriptRoot -WindowStyle Hidden -RedirectStandardOutput "$PSScriptRoot\server.log" -RedirectStandardError "$PSScriptRoot\server-error.log" -PassThru
    $process.Id | Set-Content -LiteralPath "$PSScriptRoot\data-service.pid"
    Start-Sleep -Seconds 2
}

$key = (Get-Content -LiteralPath "$PSScriptRoot\data\access-key.txt" -Raw).Trim()
$url = "http://127.0.0.1:$port/?key=$key"
& adb -s $wireless shell am start -a android.intent.action.VIEW -d $url | Out-Host
Set-Content -LiteralPath "$PSScriptRoot\data\wireless-state.txt" -Value "$wireless`n$url" -Encoding UTF8
Write-Host "无线扫码已连接：$wireless" -ForegroundColor Green
Write-Host '现在可以拔掉数据线。手机和电脑需保持联网；电脑扫码程序需保持运行。'


