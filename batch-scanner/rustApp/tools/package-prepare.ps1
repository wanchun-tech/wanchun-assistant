# 共用的 APK 组装阶段。调用方提供工具路径、业务源码目录及产物目录。
param(
    [Parameter(Mandatory)][string]$Root,
    [Parameter(Mandatory)][string]$Abi,
    [Parameter(Mandatory)][string]$ApplicationId,
    [Parameter(Mandatory)][string]$Out,
    [Parameter(Mandatory)][string]$BuildTools,
    [Parameter(Mandatory)][string]$PlatformJar,
    [Parameter(Mandatory)][string]$Apktool,
    [Parameter(Mandatory)][string]$Java,
    [Parameter(Mandatory)][string]$Javac,
    [Parameter(Mandatory)][string]$Jar,
    [string]$Name = "",
    [string]$Nsh = "nsh"
)

$ErrorActionPreference = "Stop"
$stableUpdate = $ApplicationId -ceq 'com.piliang.batch' -and $Abi -ceq 'arm64-v8a'

$hostWorkPath = Join-Path $root ".nsh"
if (-not (Test-Path -LiteralPath $hostWorkPath)) {
    New-Item -ItemType Directory -Path $hostWorkPath | Out-Null
}
$hostWork = Get-Item -LiteralPath $hostWorkPath -Force
if (-not $hostWork.PSIsContainer -or ($hostWork.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
    throw "安卓宿主工作目录必须是工作区内的普通目录"
}
$work = Join-Path $hostWork.FullName "apktool-$Abi"
New-Item -ItemType Directory -Force -Path $out | Out-Null

$classes = Join-Path $hostWork.FullName ("host-classes-" + [Guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Path $classes | Out-Null
try {
    $hostSources = @('ExportDocument.java', 'AndroidUpdate.java') | ForEach-Object { Join-Path $root "android\$_" }
    & $javac --release 8 -encoding UTF-8 -classpath $PlatformJar -d $classes @hostSources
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
    & $Nsh @packageArgs
    if ($LASTEXITCODE -ne 0) { throw "nsh package 失败" }
} finally { Pop-Location }

$built = Get-ChildItem $out -Filter *.apk | Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $built) { throw "nsh package 没有产出 APK：$out" }

Write-Host "==> apktool d" -ForegroundColor Cyan
if (Test-Path -LiteralPath $work) {
    $oldWork = Get-Item -LiteralPath $work -Force
    if (-not $oldWork.PSIsContainer -or $oldWork.Parent.FullName -cne $hostWork.FullName -or
        ($oldWork.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw "APK 解包目录必须是工作区内的普通目录"
    }
    Remove-Item -LiteralPath $oldWork.FullName -Recurse -Force
}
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
if ($stableUpdate) {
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
[void]$application.SetAttribute("icon", $androidNamespace, "@drawable/wanchun_launcher")
[void]$application.SetAttribute("roundIcon", $androidNamespace, "@drawable/wanchun_launcher")
if ($stableUpdate) {
    $metadata = $manifestXml.CreateElement('meta-data')
    [void]$metadata.SetAttribute('name', $androidNamespace, 'com.piliang.batch.update.ABI')
    [void]$metadata.SetAttribute('value', $androidNamespace, $Abi)
    [void]$application.AppendChild($metadata)
}
$manifestXml.Save($manifestPath)

Write-Host "==> apktool b" -ForegroundColor Cyan
$unsigned = Join-Path $out "patched-unsigned.apk"
& $java -jar $apktool b $work -o $unsigned | Out-Null
if ($LASTEXITCODE -ne 0) { throw "apktool b 失败" }

$aligned = Join-Path $out "patched-aligned.apk"
& "$buildTools\zipalign.exe" -P 16 -f 4 $unsigned $aligned
if ($LASTEXITCODE -ne 0) { throw "zipalign 失败" }
