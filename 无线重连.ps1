$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot

$settings = Get-Content -LiteralPath "$PSScriptRoot\config.json" -Raw | ConvertFrom-Json
$port = [int]$settings.port

$stateFile = Join-Path $PSScriptRoot 'data\wireless-state.txt'
if (-not (Test-Path -LiteralPath $stateFile)) {
    throw '尚未配置无线地址，请先插一次数据线并运行“配置无线连接.ps1”。'
}
$wireless = (Get-Content -LiteralPath $stateFile -TotalCount 1).Trim()
if ($wireless -notmatch '^\d+\.\d+\.\d+\.\d+:5555$') { throw '无线地址文件格式不正确，请重新配置。' }

& adb connect $wireless | Out-Host
$connected = $false
for ($attempt = 0; $attempt -lt 8; $attempt++) {
    if ((& adb -s $wireless get-state 2>$null) -eq 'device') { $connected = $true; break }
    Start-Sleep -Seconds 1
}
if (-not $connected) {
    throw "手机无线调试暂未恢复。请解锁手机，确认无线调试已开启并保持联网；如需更换网络，重新插一次 USB 配置。地址：$wireless"
}
& adb -s $wireless reverse tcp:$port tcp:$port
if ($LASTEXITCODE -ne 0) { throw '扫码端口转发未恢复，请重新插一次 USB 初始化。' }

if (-not (Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue)) {
    $python = (Get-Command python).Source
    $process = Start-Process -FilePath $python -ArgumentList "$PSScriptRoot\app.py" -WorkingDirectory $PSScriptRoot -WindowStyle Hidden -RedirectStandardOutput "$PSScriptRoot\server.log" -RedirectStandardError "$PSScriptRoot\server-error.log" -PassThru
    $process.Id | Set-Content -LiteralPath "$PSScriptRoot\data-service.pid"
    Start-Sleep -Seconds 2
}

$key = (Get-Content -LiteralPath "$PSScriptRoot\data\access-key.txt" -Raw).Trim()
$url = "http://127.0.0.1:$port/?key=$key"
& adb -s $wireless shell am start -a android.intent.action.VIEW -d $url | Out-Host
Write-Host "无线扫码连接已恢复：$wireless" -ForegroundColor Green

