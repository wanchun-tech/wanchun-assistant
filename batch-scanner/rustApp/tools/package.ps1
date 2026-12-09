# 纯 Rust 版打包：nsh package -> apktool 补 Android 权限 -> zipalign(16KB) -> 重签(debug key) -> 校验。
#
# 用法：
#   powershell -ExecutionPolicy Bypass -File batch-scanner/rustApp/tools/package.ps1 -Abi arm64-v8a
#   powershell -ExecutionPolicy Bypass -File batch-scanner/rustApp/tools/package.ps1 -Abi x86_64
#
# 为什么需要这一步：nsh.json 的 android 段只有 targetSdk / usesCleartextTraffic，
# 声明不了 BLUETOOTH_* / NEARBY_WIFI_DEVICES，只能打包后改二进制 manifest 再重签。

param(
    [ValidateSet("arm64-v8a", "armeabi-v7a", "x86_64")]
    [string]$Abi = "arm64-v8a",
    [string]$OutDir = "",
    # 真机预览包：换个包名就能和已装的正式版共存
    [string]$ApplicationId = "com.piliang.batch.preview",
    [string]$Name = ""
)

$ErrorActionPreference = "Stop"
$Abi = $Abi.ToLowerInvariant()

$updatePackageIds = @('com.piliang.batch', 'com.piliang.batch.preview')
if ($ApplicationId -iin $updatePackageIds -and $ApplicationId -cnotin $updatePackageIds) {
    throw '正式版及预览版包名必须使用小写'
}

$root = Split-Path -Parent $PSScriptRoot
$sdk = if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { "$env:LOCALAPPDATA\Android\Sdk" }
$buildTools = (Get-ChildItem "$sdk\build-tools" -Directory | Sort-Object Name -Descending | Select-Object -First 1).FullName
if (-not $buildTools) { throw "找不到 Android build-tools（$sdk\build-tools）" }

$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME "bin\java.exe" } else { "java" }
$keystore = Join-Path $env:USERPROFILE ".android\debug.keystore"
if (-not (Test-Path $keystore)) { throw "缺少 debug keystore：$keystore" }

# 此脚本使用本机密钥库并核对预期证书；公开发行前需按接入方案人工确认签名。
$expectedCert = "7b946b6579869e69bbfb814748c7a400acfae8a0f480f44d8ad5de81e8085d6c"

$hostWorkPath = Join-Path $root ".nsh"
if (-not (Test-Path -LiteralPath $hostWorkPath)) {
    New-Item -ItemType Directory -Path $hostWorkPath | Out-Null
}
$hostWork = Get-Item -LiteralPath $hostWorkPath -Force
if (-not $hostWork.PSIsContainer -or ($hostWork.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
    throw "安卓宿主工作目录必须是工作区内的普通目录"
}
$tools = Join-Path $hostWork.FullName "tools"
$apktool = Join-Path $tools "apktool.jar"
if (-not (Test-Path $apktool)) {
    New-Item -ItemType Directory -Force -Path $tools | Out-Null
    Write-Host "==> 下载 apktool 2.11.1" -ForegroundColor Cyan
    curl.exe -sSL -o $apktool "https://github.com/iBotPeaches/Apktool/releases/download/v2.11.1/apktool_2.11.1.jar"
    if (-not (Test-Path $apktool)) { throw "apktool 下载失败：$apktool" }
}

$out = if ($OutDir) { $OutDir } else { Join-Path $root ".nsh\out-$Abi" }

$platform = Get-ChildItem "$sdk\platforms" -Directory |
    Where-Object { $_.Name -match '^android-\d+$' -and (Test-Path (Join-Path $_.FullName "android.jar")) } |
    Sort-Object { [int]($_.Name -replace '^android-', '') } -Descending |
    Select-Object -First 1
if (-not $platform) { throw "找不到 Android SDK 平台的 android.jar" }
$javac = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME "bin\javac.exe" } else { "javac" }
$jar = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME "bin\jar.exe" } else { "jar" }
& (Join-Path $PSScriptRoot "package-prepare.ps1") -Root $root -Abi $Abi -ApplicationId $ApplicationId `
    -Out $out -BuildTools $buildTools -PlatformJar (Join-Path $platform.FullName "android.jar") `
    -Apktool $apktool -Java $java -Javac $javac -Jar $jar -Name $Name
$aligned = Join-Path $out "patched-aligned.apk"

$suffix = if ($ApplicationId -ceq "com.piliang.batch") { "" } else { "-preview" }
$final = Join-Path $out ("wanchun-assistant-rust-{0}{1}.apk" -f $Abi, $suffix)
Write-Host "==> apksigner 重签" -ForegroundColor Cyan
& "$buildTools\apksigner.bat" sign --ks $keystore --ks-key-alias androiddebugkey --ks-pass pass:android --key-pass pass:android --out $final $aligned
if ($LASTEXITCODE -ne 0) { throw "apksigner 签名失败" }

Write-Host "==> 校验" -ForegroundColor Cyan
$certs = & "$buildTools\apksigner.bat" verify --print-certs $final
if ($LASTEXITCODE -ne 0) { throw "APK 签名校验失败" }
$certLine = ($certs | Select-String "SHA-256 digest").ToString()
if ($certLine -notmatch $expectedCert) { throw "签名证书不一致：$certLine" }

& "$buildTools\zipalign.exe" -c -P 16 -v 4 $final | Out-Null
if ($LASTEXITCODE -ne 0) { throw "16KB 对齐校验失败" }

$badging = & "$buildTools\aapt2.exe" dump badging $final
if ($LASTEXITCODE -ne 0) { throw "读取签名 APK 元数据失败" }
$packageLine = ($badging | Select-String "^package:").ToString()
$abiLine = ($badging | Select-String "native-code:").ToString()
$apkPackage = [regex]::Match($packageLine, "^package: name='([^']+)'").Groups[1].Value
if ($apkPackage -cne $ApplicationId) { throw "包名不对：$packageLine" }
$apkVersion = [regex]::Match($packageLine, " versionName='([^']*)'").Groups[1].Value
$apkBuild = [regex]::Match($packageLine, " versionCode='([0-9]+)'").Groups[1].Value
$config = Get-Content (Join-Path $root "nsh.json") -Raw -Encoding UTF8 | ConvertFrom-Json
if ($apkVersion -cne $config.version -or $apkBuild -cne [string]$config.build) { throw "APK 版本不对：$packageLine" }
if ($abiLine.Trim() -ne "native-code: '$Abi'") { throw "ABI 不对：$abiLine" }

$size = (Get-Item $final).Length
$sha = (Get-FileHash $final -Algorithm SHA256).Hash.ToLower()
[IO.File]::WriteAllText("$final.json", (@{
    version = $apkVersion
    versionCode = [long]$apkBuild
    sizeBytes = [long]$size
    sha256 = $sha
} | ConvertTo-Json))
Write-Host ""
Write-Host "OK  $final" -ForegroundColor Green
Write-Host "    $packageLine"
Write-Host "    size=$size  sha256=$sha"
Write-Host "    cert=$($expectedCert.Substring(0,16))…  zipalign -P 16: pass"
