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
    [string]$Name = "",
    [string]$UpdateManifestUrl = "",
    [string]$UpdateFeishuHost = ""
)

$ErrorActionPreference = "Stop"

$updatePackageIds = @('com.piliang.batch', 'com.piliang.batch.preview')
if ($ApplicationId -iin $updatePackageIds -and $ApplicationId -cnotin $updatePackageIds) {
    throw '正式版及预览版包名必须使用小写'
}

if ($UpdateManifestUrl -or $UpdateFeishuHost) {
    if ($ApplicationId -cne 'com.piliang.batch') { throw '仅正式包可以配置正式更新入口' }
    if ($UpdateManifestUrl.Length -gt 2048 -or $UpdateManifestUrl -cnotmatch '\Ahttps://[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?(?::443)?/(?:[A-Za-z0-9_-]+/)*[A-Za-z0-9_.-]+\.json\z') {
        throw '请提供固定 HTTPS JSON 清单地址，路径不含认证参数、查询或片段'
    }
    $manifestUri = [Uri]::new($UpdateManifestUrl, [UriKind]::Absolute)
    if ($manifestUri.HostNameType -ne [UriHostNameType]::Dns -or $manifestUri.Host -cnotmatch '\A[a-z0-9-]+(?:\.[a-z0-9-]+)*\.[a-z][a-z0-9-]*\z') {
        throw '更新清单需要使用已获准的域名'
    }
    if ($UpdateFeishuHost -cnotmatch '\A[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.feishu\.cn\z') {
        throw '请提供已确认的飞书发行页域名，仅填写完整主机名'
    }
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
New-Item -ItemType Directory -Force -Path $out | Out-Null
$work = Join-Path $root ".nsh\apktool-$Abi"

$platform = Get-ChildItem "$sdk\platforms" -Directory |
    Where-Object { $_.Name -match '^android-\d+$' -and (Test-Path (Join-Path $_.FullName "android.jar")) } |
    Sort-Object { [int]($_.Name -replace '^android-', '') } -Descending |
    Select-Object -First 1
if (-not $platform) { throw "找不到 Android SDK 平台的 android.jar" }
$javac = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME "bin\javac.exe" } else { "javac" }
$jar = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME "bin\jar.exe" } else { "jar" }
$classes = Join-Path $hostWork.FullName ("host-classes-" + [Guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Path $classes | Out-Null
try {
    $hostSources = @('ExportDocument.java', 'AndroidUpdate.java') | ForEach-Object { Join-Path $root "android\$_" }
    & $javac --release 8 -encoding UTF-8 -classpath (Join-Path $platform.FullName "android.jar") -d $classes @hostSources
    if ($LASTEXITCODE -ne 0) { throw "编译安卓宿主桥接失败" }
    & $jar --create --file (Join-Path $hostWork.FullName "export-host.jar") -C $classes "com/piliang/batch/rusthost"
    if ($LASTEXITCODE -ne 0) { throw "生成安卓宿主桥接库失败" }
} finally {
    $cleanupRoot = Get-Item -LiteralPath $hostWork.FullName -Force
    $cleanupTarget = Get-Item -LiteralPath $classes -Force
    if (-not $cleanupTarget.PSIsContainer -or $cleanupTarget.FullName -cne $classes -or
        $cleanupTarget.Parent.FullName -cne $hostWork.FullName -or
        (($cleanupRoot.Attributes -bor $cleanupTarget.Attributes) -band [IO.FileAttributes]::ReparsePoint)) {
        throw "安卓宿主类目录路径已变化，需人工清理：$classes"
    }
    Remove-Item -LiteralPath $cleanupTarget.FullName -Recurse -Force
}

Write-Host "==> nsh package ($Abi)" -ForegroundColor Cyan
Push-Location $root
try {
    $packageArgs = @("package", "--target", "android", "--abi", $Abi, "-o", $out)
    $packageArgs += @("--id", $ApplicationId)
    if ($Name) { $packageArgs += @("--name", $Name) }
    & nsh @packageArgs
    if ($LASTEXITCODE -ne 0) { throw "nsh package 失败" }
} finally { Pop-Location }

$built = Get-ChildItem $out -Filter *.apk | Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $built) { throw "nsh package 没有产出 APK：$out" }

Write-Host "==> apktool d" -ForegroundColor Cyan
if (Test-Path $work) { Remove-Item -Recurse -Force $work }
& $java -jar $apktool d $built.FullName -o $work -f | Out-Null
if ($LASTEXITCODE -ne 0) { throw "apktool d 失败" }

$manifestPath = Join-Path $work "AndroidManifest.xml"
$manifest = Get-Content $manifestPath -Raw -Encoding UTF8
$permissions = @(
    '<uses-permission android:name="android.permission.INTERNET"/>',
    '<uses-permission android:name="android.permission.BLUETOOTH_SCAN" android:usesPermissionFlags="neverForLocation"/>',
    '<uses-permission android:name="android.permission.BLUETOOTH_CONNECT"/>',
    '<uses-permission android:name="android.permission.BLUETOOTH" android:maxSdkVersion="30"/>',
    '<uses-permission android:name="android.permission.BLUETOOTH_ADMIN" android:maxSdkVersion="30"/>',
    '<uses-permission android:name="android.permission.NEARBY_WIFI_DEVICES" android:usesPermissionFlags="neverForLocation"/>',
    '<uses-permission android:name="android.permission.ACCESS_FINE_LOCATION"/>',
    '<uses-permission android:name="android.permission.ACCESS_COARSE_LOCATION"/>',
    '<uses-permission android:name="android.permission.ACCESS_WIFI_STATE"/>',
    '<uses-permission android:name="android.permission.CHANGE_WIFI_STATE"/>'
)
if ($ApplicationId -ceq 'com.piliang.batch.preview') {
    $permissions += @(
        '<uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES"/>',
        ('<permission android:name="{0}.UPDATE_RESULT" android:protectionLevel="signature"/>' -f $ApplicationId),
        ('<uses-permission android:name="{0}.UPDATE_RESULT"/>' -f $ApplicationId)
    )
}
$missing = $permissions | Where-Object {
    $declaration = [regex]::Match($_, '^<[^ ]+ android:name="[^"]+"').Value
    $manifest -notmatch [regex]::Escape($declaration)
}
if ($missing.Count -gt 0) {
    Write-Host "==> 补 $($missing.Count) 条权限声明" -ForegroundColor Cyan
    $block = ($missing | ForEach-Object { "    $_" }) -join "`n"
    $manifest = $manifest.Replace('</manifest>', "$block`n</manifest>")
}

$iconSource = Join-Path $root "android/wanchun_launcher.png"
$drawableDir = Join-Path $work "res/drawable-xxxhdpi"
New-Item -ItemType Directory -Force -Path $drawableDir | Out-Null
Copy-Item -LiteralPath $iconSource -Destination (Join-Path $drawableDir "wanchun_launcher.png")

$manifestXml = [System.Xml.XmlDocument]::new()
$manifestXml.PreserveWhitespace = $true
$manifestXml.LoadXml($manifest)
$androidNamespace = "http://schemas.android.com/apk/res/android"
$application = $manifestXml.SelectSingleNode("/manifest/application")
$application.SetAttribute("icon", $androidNamespace, "@drawable/wanchun_launcher")
$application.SetAttribute("roundIcon", $androidNamespace, "@drawable/wanchun_launcher")
if ($UpdateManifestUrl) {
    $updateMetadata = @{
        'com.piliang.batch.update.MANIFEST_URL' = $UpdateManifestUrl
        'com.piliang.batch.update.FEISHU_HOST' = $UpdateFeishuHost
        'com.piliang.batch.update.ABI' = $Abi
    }
    foreach ($entry in $updateMetadata.GetEnumerator()) {
        $metadata = $manifestXml.CreateElement('meta-data')
        $metadata.SetAttribute('name', $androidNamespace, $entry.Key)
        $metadata.SetAttribute('value', $androidNamespace, $entry.Value)
        [void]$application.AppendChild($metadata)
    }
}
$manifestXml.Save($manifestPath)

Write-Host "==> apktool b" -ForegroundColor Cyan
$unsigned = Join-Path $out "patched-unsigned.apk"
& $java -jar $apktool b $work -o $unsigned | Out-Null
if ($LASTEXITCODE -ne 0) { throw "apktool b 失败" }

$aligned = Join-Path $out "patched-aligned.apk"
& "$buildTools\zipalign.exe" -P 16 -f 4 $unsigned $aligned
if ($LASTEXITCODE -ne 0) { throw "zipalign 失败" }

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
    sha256 = $sha
} | ConvertTo-Json))
Write-Host ""
Write-Host "OK  $final" -ForegroundColor Green
Write-Host "    $packageLine"
Write-Host "    size=$size  sha256=$sha"
Write-Host "    cert=$($expectedCert.Substring(0,16))…  zipalign -P 16: pass"
