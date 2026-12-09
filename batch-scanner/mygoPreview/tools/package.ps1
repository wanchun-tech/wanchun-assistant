param(
    [ValidateSet('arm64-v8a', 'x86_64', 'armeabi-v7a')]
    [string]$Abi = 'arm64-v8a',
    [switch]$Debug
)

$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
$architecture = @{ 'arm64-v8a' = 'arm64'; 'x86_64' = 'amd64'; 'armeabi-v7a' = 'arm' }[$Abi]
$build = Join-Path $project 'build'
$bin = Join-Path $build 'tools'
$out = Join-Path $build $Abi
$mygo = Join-Path $bin 'mygo.exe'
Push-Location -LiteralPath $project
try {
    $actualGo = & go env GOVERSION
    if ($LASTEXITCODE -ne 0 -or $actualGo -ne 'go1.27.3') {
        throw "MyGo 预览需要 Go 1.27.3，实际为 $actualGo"
    }
    & go build -mod=readonly -o $mygo github.com/egoist/mygo/cmd/mygo
    if ($LASTEXITCODE -ne 0) { throw '构建锁定版 MyGo CLI 失败' }

    $arguments = @('build', '-platform', "android/$architecture", '-o', $out)
    if ($Debug) { $arguments += '-debug' }
    & $mygo @arguments
    if ($LASTEXITCODE -ne 0) { throw "MyGo Android $Abi 构建失败" }

    $apk = Join-Path $out 'android/wanchun-mygo-preview-0.1.0.apk'
    if (!(Test-Path -LiteralPath $apk -PathType Leaf)) { throw "构建未生成预期 APK $apk" }
    Get-FileHash -LiteralPath $apk -Algorithm SHA256
} finally {
    Pop-Location
}
