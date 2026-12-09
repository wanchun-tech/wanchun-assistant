# 此入口只供已审核的手动工作流使用。源码、打包脚本和 NSH 分别检出。
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true

function Receive-Archive($Url, $Destination, $Algorithm, $Digest) {
    $name = [IO.Path]::GetFileName(([uri]$Url).AbsolutePath)
    $file = Join-Path $scratch $name
    curl.exe --fail --silent --show-error --location --proto '=https' --max-time 480 --output $file $Url
    if ((Get-FileHash -LiteralPath $file -Algorithm $Algorithm).Hash -ine $Digest) {
        throw "下载校验失败：$name"
    }
    New-Item -ItemType Directory -Path $Destination -Force | Out-Null
    return $file
}

function Install-SdkArchive($Name, $Destination, $Sha1) {
    $file = Receive-Archive "https://dl.google.com/android/repository/$Name" $Destination SHA1 $Sha1
    tar.exe -xf $file -C $Destination --strip-components 1
    Remove-Item -LiteralPath $file
}

function Get-PackageRevision($Directory) {
    $line = Select-String -LiteralPath (Join-Path $Directory 'source.properties') -Pattern '^Pkg\.Revision\s*=\s*(.+)$'
    return $line.Matches[0].Groups[1].Value.Trim()
}

function Replace-NshSource($RelativePath, $Before, $After) {
    $file = Join-Path $nshSource $RelativePath
    $source = [IO.File]::ReadAllText($file).Replace("`r`n", "`n")
    $Before = $Before.Replace("`r`n", "`n")
    $After = $After.Replace("`r`n", "`n")
    $count = [regex]::Matches($source, [regex]::Escape($Before)).Count
    if ($count -ne 1) { throw "固定 NSH 源码的补丁上下文不匹配：$RelativePath" }
    [IO.File]::WriteAllText($file, $source.Replace($Before, $After))
}

$workspace = $env:GITHUB_WORKSPACE
$workflowSource = Join-Path $workspace 'workflow-source'
$candidate = Join-Path $workspace 'candidate-source'
$root = Join-Path $candidate 'batch-scanner/rustApp'
$nshSource = Join-Path $workspace 'nsh-source'
if ((git -C $workflowSource rev-parse HEAD) -cne $env:GITHUB_WORKFLOW_SHA -or
    (git -C $candidate rev-parse HEAD) -cne $env:CANDIDATE_SHA -or
    (git -C $nshSource rev-parse HEAD) -cne $env:NSH_SHA) {
    throw '工作流、冻结候选或 NSH 的检出提交不匹配'
}
if (git -C $candidate status --porcelain) { throw '冻结候选工作区必须干净' }

$scratch = Join-Path $env:RUNNER_TEMP 'wanchun-arm64'
New-Item -ItemType Directory -Path $scratch | Out-Null
$sdk = Join-Path $scratch 'android-sdk'
$platform = Join-Path $sdk 'platforms/android-35'
$buildTools = Join-Path $sdk 'build-tools/35.0.0'
$ndk = Join-Path $sdk 'ndk/28.2.13676358'
# Google 仓库元数据中的 Windows 下载地址和 SHA-1。
# https://dl.google.com/android/repository/repository2-3.xml
Install-SdkArchive 'platform-35_r02.zip' $platform '0bb560a90a7a2cbd0dd8348224d518b638fe7949'
Install-SdkArchive 'build-tools_r35_windows.zip' $buildTools 'af059bb67cf7786f45ee0db85e2d24985df1b4b6'
Install-SdkArchive 'android-ndk-r28c-windows.zip' $ndk '086bba43ff2f5eb0e387b15c8278bb4e0d89ba1d'
$platformRevision = Get-PackageRevision $platform
$buildToolsVersion = Get-PackageRevision $buildTools
$ndkVersion = Get-PackageRevision $ndk
if ($platformRevision -ne '2' -or $buildToolsVersion -ne '35.0.0' -or $ndkVersion -ne '28.2.13676358') {
    throw 'SDK 或 NDK 的实际版本与固定版本不一致'
}

$env:ANDROID_HOME = $sdk
$env:ANDROID_SDK_ROOT = $sdk
$env:ANDROID_NDK_HOME = $ndk
$env:ANDROID_NDK_ROOT = $ndk
$env:NDK_HOME = $ndk
$llvm = Join-Path $ndk 'toolchains/llvm/prebuilt/windows-x86_64'
$bin = Join-Path $llvm 'bin'
$sysroot = (Join-Path $llvm 'sysroot').Replace('\', '/')
$platformJar = Join-Path $platform 'android.jar'
$java = Join-Path $env:JAVA_HOME 'bin/java.exe'
$javac = Join-Path $env:JAVA_HOME 'bin/javac.exe'
$jar = Join-Path $env:JAVA_HOME 'bin/jar.exe'
$llvmHost = Join-Path $env:ProgramFiles 'LLVM/bin'
$clangInclude = @(Get-ChildItem -Path (Join-Path $llvm 'lib/clang/*/include') -Directory)
if ($clangInclude.Count -ne 1) { throw '无法唯一定位 NDK Clang 标准头文件' }
$include = $clangInclude[0].FullName.Replace('\', '/')
$env:CC_aarch64_linux_android = Join-Path $bin 'clang.exe'
$env:CXX_aarch64_linux_android = Join-Path $bin 'clang++.exe'
$env:AR_aarch64_linux_android = Join-Path $bin 'llvm-ar.exe'
$env:CC_SHELL_ESCAPED_FLAGS = '1'
$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER = $env:CC_aarch64_linux_android
$env:CFLAGS_aarch64_linux_android = "--target=aarch64-linux-android26 --sysroot=`"$sysroot`""
$env:CXXFLAGS_aarch64_linux_android = $env:CFLAGS_aarch64_linux_android
# NDK 的 Clang 驱动从自身安装位置定位 sysroot。Rust 参数只补充默认目标/API。
$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS = '-C link-arg=--target=aarch64-linux-android26'
$env:BINDGEN_EXTRA_CLANG_ARGS_aarch64_linux_android = "$env:CFLAGS_aarch64_linux_android -idirafter `"$include`""
$env:LIBCLANG_PATH = $llvmHost
foreach ($path in @($env:CC_aarch64_linux_android, $env:CXX_aarch64_linux_android, $env:AR_aarch64_linux_android,
        (Join-Path $bin 'llvm-strip.exe'), (Join-Path $llvmHost 'libclang.dll'), $platformJar, $java, $javac, $jar)) {
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { throw "缺少构建工具或 SDK 文件：$path" }
}

# Java 将属性和版本写入 stderr，pwsh 仍按原生命令的退出码处理失败。
$jdkOutput = (& $java -XshowSettings:properties -version 2>&1 | Out-String).Trim()
$expectedJdkProperties = [ordered]@{
    'java.vendor' = 'Eclipse Adoptium'
    'os.arch' = 'amd64'
    'java.runtime.version' = '21.0.11+10-LTS'
    'java.vm.name' = 'OpenJDK 64-Bit Server VM'
}
foreach ($property in $expectedJdkProperties.Keys) {
    $expected = [regex]::Escape("$property = $($expectedJdkProperties[$property])")
    if ($jdkOutput -cnotmatch ('(?m)^[ \t]*{0}\r?$' -f $expected)) {
        throw "JDK 属性不匹配：$property 应为 $($expectedJdkProperties[$property])"
    }
}
$jdkVersion = ([regex]::Matches($jdkOutput, '(?m)^(?:openjdk version |OpenJDK ).*') |
    ForEach-Object { $_.Value.TrimEnd() }) -join "`n"
$clangVersion = (& $env:CC_aarch64_linux_android --version | Out-String).Trim()
$bindgenClangVersion = (& (Join-Path $llvmHost 'clang.exe') --version | Out-String).Trim()
rustup toolchain install $env:RUSTUP_TOOLCHAIN --profile minimal --target aarch64-linux-android
$rustVersion = (rustc -Vv | Out-String).Trim()
$cargoVersion = (cargo -V).Trim()
if ($rustVersion -notmatch '(?m)^release: 1\.100\.0\s*$') { throw "Rust 实际版本不匹配：$rustVersion" }

$env:CARGO_TARGET_DIR = Join-Path $scratch 'candidate-target'
Write-Host '检查冻结候选的 Android ARM64 类型'
cargo check --locked --target aarch64-linux-android --lib --manifest-path (Join-Path $root 'Cargo.toml')

# 固定上游源码中的 APK 默认走调试签名。工作流专用 CLI 跳过该步骤，
# 拒绝安装选项，并让 Android 子 Cargo 继承本文件提供的交叉工具和参数。
$androidSource = 'crates/nsh-cli/src/android.rs'
$packageSource = 'crates/nsh-cli/src/package.rs'
Replace-NshSource $androidSource 'pub(crate) enum Signing {' @'
pub(crate) enum Signing {
    Unsigned,
'@
Replace-NshSource $androidSource '    Ok(match signing {' @'
    Ok(match signing {
        Signing::Unsigned => anyhow::bail!("unsigned APK mode cannot load a keystore"),
'@
Replace-NshSource $androidSource '    sign(sdk, &apk.signing, &aligned)?;' @'
    if !matches!(&apk.signing, Signing::Unsigned) {
        sign(sdk, &apk.signing, &aligned)?;
    }
'@
$overrides = @'
        cmd.env(format!("CC_{env_triple}"), &clang)
            .env(format!("AR_{env_triple}"), bin.join("llvm-ar"))
            .env(
                format!("CARGO_TARGET_{}_LINKER", env_triple.to_uppercase()),
                &clang,
            )
            .env(format!("BINDGEN_EXTRA_CLANG_ARGS_{env_triple}"), extra);
'@
$inherited = @'
        if !cfg!(windows) || triple != "aarch64-linux-android" {
            cmd.env(format!("CC_{env_triple}"), &clang)
                .env(format!("AR_{env_triple}"), bin.join("llvm-ar"))
                .env(
                    format!("CARGO_TARGET_{}_LINKER", env_triple.to_uppercase()),
                    &clang,
                )
                .env(format!("BINDGEN_EXTRA_CLANG_ARGS_{env_triple}"), extra);
        }
'@
Replace-NshSource $androidSource $overrides $inherited
$signingSetup = @'
    let signing = match options.keystore {
        Some((path, alias, password)) => Signing::Keystore {
            path: path.to_path_buf(),
            alias: alias.to_owned(),
            password: password.to_owned(),
        },
        None => {
            ui::warn("signing with the debug key: pass --keystore for store releases");
            Signing::Debug
        }
    };
'@
Replace-NshSource $packageSource $signingSetup '    let signing = Signing::Unsigned;'
Replace-NshSource $packageSource '    use crate::android::{self, Apk, Signing};' @'
    use crate::android::{self, Apk, Signing};
    if options.run || options.keystore.is_some() || options.format != android::Format::Apk {
        anyhow::bail!("CI only supports unsigned APK output");
    }
'@
git -C $nshSource diff --check
$nshTarget = Join-Path $scratch 'nsh-target'
Push-Location $nshSource
try {
    cargo build --release --locked -p nsh-cli --target x86_64-pc-windows-msvc --target-dir $nshTarget
} finally { Pop-Location }
$nsh = Join-Path $nshTarget 'x86_64-pc-windows-msvc/release/nsh.exe'
$nshVersion = (& $nsh --version).Trim()
if ($nshVersion -cne 'nsh 0.7.2 (0c29b5e)') { throw "NSH 实际版本不匹配：$nshVersion" }

$releaseRoot = Join-Path $scratch 'nsh-runtime'
$runtimeUrl = 'https://github.com/longbridge/nsh/releases/download/v0.7.2/nsh-android.tar.gz'
$runtimeDigest = 'd42ba80050fd0d179bab9efc0d7b637411003a781ba29634ff95da4dd2c5cb89'
$archive = Receive-Archive $runtimeUrl $releaseRoot SHA256 $runtimeDigest
tar.exe -xf $archive -C $releaseRoot
Remove-Item -LiteralPath $archive
$env:NSH_RUNTIME = Join-Path $releaseRoot 'runtime'
if (-not (Test-Path -LiteralPath (Join-Path $env:NSH_RUNTIME 'android/release/classes.dex'))) {
    throw 'NSH 发行资产缺少 Android Java 运行时'
}

$apktoolUrl = 'https://repo.maven.apache.org/maven2/org/apktool/apktool-cli/2.11.1/apktool-cli-2.11.1.jar'
$apktoolDigest = '4920d21254ab9275d402f8cc30e5cef55a4e726c434daeaa487a238457efbfb5'
$apktool = Receive-Archive $apktoolUrl $scratch SHA256 $apktoolDigest
$apktoolVersion = (& $java -jar $apktool --version).Trim()
if ($apktoolVersion -cne '2.11.1') { throw "apktool 实际版本不匹配：$apktoolVersion" }

$packageScript = Join-Path $workflowSource 'batch-scanner/rustApp/tools/package-prepare.ps1'
$intermediate = Join-Path $scratch 'intermediate'
& $packageScript -Root $root -Abi 'arm64-v8a' -ApplicationId 'com.piliang.batch' -Out $intermediate `
    -BuildTools $buildTools -PlatformJar $platformJar -Apktool $apktool -Java $java -Javac $javac -Jar $jar -Nsh $nsh
$aligned = Join-Path $intermediate 'patched-aligned.apk'
& (Join-Path $buildTools 'zipalign.exe') -c -P 16 -v 4 $aligned
$badging = & (Join-Path $buildTools 'aapt2.exe') dump badging $aligned
$package = [string]($badging | Where-Object { $_ -like 'package:*' })
$native = [string]($badging | Where-Object { $_ -like 'native-code:*' })
if ($package -cnotmatch "^package: name='com\.piliang\.batch' versionCode='15' versionName='0\.7\.6'( |$)" -or
    $native.Trim() -cne "native-code: 'arm64-v8a'") {
    throw "APK 的包名、版本或 ABI 不匹配：$package $native"
}

# 对照 NSH 本次构建的 Rust 库，防止误用发行运行时中的预编译库。
$generatedRoot = Join-Path $root '.nsh/rust'
$nativeLibrary = Join-Path $generatedRoot 'android-rust-release/lib/arm64-v8a/libnsh.so'
$nativeHash = (Get-FileHash -LiteralPath $nativeLibrary -Algorithm SHA256).Hash.ToLowerInvariant()
$zip = [IO.Compression.ZipFile]::OpenRead($aligned)
try {
    if ($zip.Entries | Where-Object { $_.FullName -match '^META-INF/([^/]+\.(SF|RSA|DSA|EC)|SIG-[^/]+)$' }) {
        throw '未签名产物中出现 JAR 签名文件'
    }
    $entry = $zip.GetEntry('lib/arm64-v8a/libnsh.so')
    if (-not $entry) { throw 'APK 缺少 ARM64 Rust 库' }
    $stream = $entry.Open()
    try {
        $apkNativeHash = (Get-FileHash -InputStream $stream -Algorithm SHA256).Hash.ToLowerInvariant()
    } finally { $stream.Dispose() }
    if ($apkNativeHash -cne $nativeHash) { throw 'APK 中的 Rust 库与本次构建不一致' }
} finally { $zip.Dispose() }

if (git -C $candidate status --porcelain --untracked-files=no) { throw '候选的受跟踪文件在构建中发生变动' }
$output = Join-Path $scratch 'output'
New-Item -ItemType Directory -Path $output | Out-Null
$apk = Join-Path $output 'wanchun-assistant-rust-arm64-v8a-unsigned.apk'
Copy-Item -LiteralPath $aligned -Destination $apk
$digest = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash.ToLowerInvariant()
[ordered]@{
    status = 'unsigned-intermediate'
    apk = [IO.Path]::GetFileName($apk)
    applicationId = 'com.piliang.batch'
    abi = 'arm64-v8a'
    version = '0.7.6'
    versionCode = 15
    sha256 = $digest
    sizeBytes = (Get-Item -LiteralPath $apk).Length
    nativeSha256 = $nativeHash
    repository = $env:GITHUB_REPOSITORY
    candidateSha = $env:CANDIDATE_SHA
    candidateCargoLockSha256 = (Get-FileHash -LiteralPath (Join-Path $root 'Cargo.lock')).Hash.ToLowerInvariant()
    generatedCargoLockSha256 = (Get-FileHash -LiteralPath (Join-Path $generatedRoot 'Cargo.lock')).Hash.ToLowerInvariant()
    workflowSha = $env:GITHUB_WORKFLOW_SHA
    workflowRef = $env:GITHUB_WORKFLOW_REF
    workflowRun = "$env:GITHUB_SERVER_URL/$env:GITHUB_REPOSITORY/actions/runs/$env:GITHUB_RUN_ID/attempts/$env:GITHUB_RUN_ATTEMPT"
    packagingScript = 'batch-scanner/rustApp/tools/package-prepare.ps1'
    runnerImage = $env:ImageVersion
    toolchain = [ordered]@{
        jdk = $jdkVersion
        sdkPlatform = "android-35 rev $platformRevision"
        sdkBuildTools = $buildToolsVersion
        androidNdk = $ndkVersion
        ndkClang = $clangVersion
        bindgenClang = $bindgenClangVersion
        rust = $rustVersion
        cargo = $cargoVersion
        nsh = $nshVersion
        nshSourceSha = $env:NSH_SHA
        nshAndroidRuntimeSha256 = $runtimeDigest
        apktool = $apktoolVersion
        apktoolSha256 = $apktoolDigest
    }
} | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath (Join-Path $output 'provenance.json') -Encoding utf8
Write-Host "未签名中间产物 SHA-256：$digest"
Get-Content -LiteralPath (Join-Path $output 'provenance.json')
