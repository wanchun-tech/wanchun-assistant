# Local acceptance build. Keep production identity and signing separate.
param([ValidatePattern('^\d+\.\d+\.\d+$')][string]$AcceptanceVersion)
$ErrorActionPreference = 'Stop'
$src = Split-Path -Parent $PSScriptRoot
$stage = Join-Path ([IO.Path]::GetTempPath()) ("wanchun-" + [guid]::NewGuid().ToString('N'))
$dest = Join-Path $src '../../delivery'
New-Item -ItemType Directory -Path $stage | Out-Null
New-Item -ItemType Directory -Path $dest -Force | Out-Null
Push-Location $src
try {
    go test -count=1 ./...
    if ($LASTEXITCODE) { throw 'Go tests failed' }
    go build -mod=readonly -o "$stage/mygo.exe" github.com/egoist/mygo/cmd/mygo
    if ($LASTEXITCODE) { throw 'CLI build failed' }
    Get-ChildItem -Exclude build,.gradle,tools | Copy-Item -Destination $stage -Recurse -Force
    $cfg = Join-Path $stage 'mygo.json'
    $config = Get-Content $cfg -Raw -Encoding utf8 | ConvertFrom-Json
    if ($AcceptanceVersion) { $config.version = $AcceptanceVersion }
    $config.identifier = 'com.piliang.batch.acceptance'
    $config.name = '万椿助手·验收'
    $config | ConvertTo-Json -Depth 10 | Set-Content $cfg -Encoding utf8NoBOM
    Set-Location -LiteralPath $stage
    & "$stage/mygo.exe" build -platform android/arm64 -o "$stage/out"
    if ($LASTEXITCODE) { throw 'Android build failed' }
    $apk = "$stage/out/android/$($config.slug)-$($config.version).apk"
    & "$env:ANDROID_HOME/build-tools/36.0.0/apksigner.bat" verify $apk
    if ($LASTEXITCODE) { throw 'Signature verification failed' }
    Copy-Item -LiteralPath $apk -Destination "$dest/Wanchun-$($config.version)-acceptance.apk"
} finally {
    Pop-Location
    $resolved = (Resolve-Path -LiteralPath $stage).Path
    if ($resolved -eq $stage -and (Split-Path -Leaf $resolved) -match '^wanchun-[0-9a-f]{32}$') {
        Remove-Item -LiteralPath $resolved -Recurse -Force
    }
}
