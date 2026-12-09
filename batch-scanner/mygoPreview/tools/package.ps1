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
$config = Get-Content -LiteralPath (Join-Path $project 'mygo.json') -Raw | ConvertFrom-Json
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { $env:ANDROID_SDK_ROOT }
if (!$sdk) { throw 'Set ANDROID_HOME or ANDROID_SDK_ROOT' }
$androidTools = Join-Path $sdk 'build-tools/36.0.0'
$expectedSigner = '7b946b6579869e69bbfb814748c7a400acfae8a0f480f44d8ad5de81e8085d6c'
$version = [version]$config.version
$versionCode = $version.Major * 10000 + $version.Minor * 100 + $version.Build
$updateSource = Join-Path $project '../rustApp/android/AndroidUpdate.java'
$updateTarget = Join-Path $project 'internal/update/android/AndroidUpdate.java'
Push-Location -LiteralPath $project
try {
    $actualGo = & go env GOVERSION
    if ($LASTEXITCODE -ne 0 -or $actualGo -ne 'go1.27.3') {
        throw "MyGo requires Go 1.27.3, found $actualGo"
    }
    & go build -mod=readonly -o $mygo github.com/egoist/mygo/cmd/mygo
    if ($LASTEXITCODE -ne 0) { throw '构建锁定版 MyGo CLI 失败' }

    # MyGo beta.6 prefixes plugin source filenames. Package visibility lets
    # javac compile the shared updater under that name beside its Kotlin bridge.
    $source = [IO.File]::ReadAllText($updateSource)
    $source = $source.Replace('package com.piliang.batch.rusthost;', 'package dev.mygo;')
    $source = $source.Replace('public final class AndroidUpdate', 'final class AndroidUpdate')
    [IO.File]::WriteAllText($updateTarget, $source)

    $arguments = @('build', '-platform', "android/$architecture", '-o', $out)
    if ($Debug) { $arguments += '-debug' }
    & $mygo @arguments
    if ($LASTEXITCODE -ne 0) { throw "MyGo Android $Abi 构建失败" }

    $apk = Join-Path $out "android/$($config.slug)-$($config.version).apk"
    if (!(Test-Path -LiteralPath $apk -PathType Leaf)) { throw "Missing APK: $apk" }
    $badging = & (Join-Path $androidTools 'aapt2.exe') dump badging $apk
    $packageLine = "package: name='$($config.identifier)' versionCode='$versionCode' versionName='$($config.version)'"
    if ($LASTEXITCODE -ne 0 -or !$badging[0].StartsWith($packageLine) -or
        $badging -cnotcontains "native-code: '$Abi'" -or $badging -cnotcontains "minSdkVersion:'26'") {
        throw 'APK package, version, ABI or minimum SDK does not match the release config'
    }
    & (Join-Path $androidTools 'zipalign.exe') -c -P 16 4 $apk
    if ($LASTEXITCODE -ne 0) { throw 'APK alignment verification failed' }
    $signature = & (Join-Path $androidTools 'apksigner.bat') verify --print-certs $apk
    if ($LASTEXITCODE -ne 0 -or
        $signature -cnotcontains "Signer #1 certificate SHA-256 digest: $expectedSigner") {
        throw 'APK signer does not match the installed release signing certificate'
    }
    if ($Debug) {
        Get-FileHash -LiteralPath $apk -Algorithm SHA256
        return
    }

    $releaseDir = Join-Path $project "../../releases/v$($config.version)"
    New-Item -ItemType Directory -Force -Path $releaseDir | Out-Null
    $releaseApk = Join-Path $releaseDir "wanchun-assistant-mygo-$Abi.apk"
    Copy-Item -LiteralPath $apk -Destination $releaseApk
    $hash = Get-FileHash -LiteralPath $releaseApk -Algorithm SHA256
    [ordered]@{
        sha256 = $hash.Hash.ToLowerInvariant()
        versionCode = $versionCode
        version = $config.version
    } | ConvertTo-Json | Set-Content -LiteralPath "$releaseApk.json" -Encoding ASCII
    $hash
} finally {
    Pop-Location
}
