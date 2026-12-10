param(
    [string]$Tag = 'v0.7.9',
    [string]$Asset = 'wanchun-assistant-mygo-arm64-v8a.apk',
    [string[]]$Prefix,
    [int]$TimeoutSeconds = 10
)

# 探测更新下载源：对每个前缀 + 真实发行附件地址发 Range: bytes=0-262143，
# 记录状态码、是否 206、Content-Length、首 256 KiB 的 SHA-256 和耗时。
# 只有返回 206、长度正好 256 KiB 且摘要与 GitHub 直连一致的源，才可以放进
# batch-scanner/rustApp/android/AndroidUpdate.java 的 DOWNLOAD_SOURCES。
# 用法：pwsh -NoProfile -File probe-update-sources.ps1 -Tag v0.7.9
#       pwsh -NoProfile -File probe-update-sources.ps1 -Prefix '', 'https://example.com/'

$ErrorActionPreference = 'Continue'
$target = "https://github.com/wanchun-tech/wanchun-assistant/releases/download/$Tag/$Asset"
$range = 'bytes=0-262143'
$expected = 262144

if (!$Prefix) {
    $Prefix = @(
        '',
        'https://gh-proxy.com/',
        'https://hub.ddayh.com/',
        'https://gh.idayer.com/',
        'https://ghproxy.icu/',
        'https://gh-proxy.org/',
        'https://ghfast.top/',
        'https://ghproxy.net/'
    )
}

$tmp = Join-Path $env:TEMP ("probe-" + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Force -Path $tmp | Out-Null
$rows = @()
try {
    foreach ($candidate in $Prefix) {
        $url = $candidate + $target
        $name = if ($candidate) { $candidate } else { '(direct)' }
        $file = Join-Path $tmp 'body.bin'
        $headers = Join-Path $tmp 'headers.txt'
        Remove-Item -LiteralPath $file, $headers -Force -ErrorAction SilentlyContinue
        $watch = [System.Diagnostics.Stopwatch]::StartNew()
        $code = & curl.exe -sS -L --max-redirs 5 --max-time $TimeoutSeconds --connect-timeout 6 `
            -H "Range: $range" -D $headers -o $file -w '%{http_code}' $url 2>$null
        $watch.Stop()
        $size = if (Test-Path -LiteralPath $file) { (Get-Item -LiteralPath $file).Length } else { 0 }
        $sha = if ($size -gt 0) { (Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash.ToLowerInvariant() } else { '' }
        $contentLength = ''
        if (Test-Path -LiteralPath $headers) {
            foreach ($line in Get-Content -LiteralPath $headers) {
                if ($line -match '^(?i)content-length:\s*(\d+)') { $contentLength = $Matches[1] }
            }
        }
        $rows += [pscustomobject]@{
            source = $name
            code = $code
            ms = [int]$watch.ElapsedMilliseconds
            bytes = $size
            contentLength = $contentLength
            sha256 = $sha
        }
        Write-Output ("{0,-28} code={1,-4} ms={2,-6} bytes={3,-8} cl={4,-10} sha={5}" -f
            $name, $code, [int]$watch.ElapsedMilliseconds, $size, $contentLength, $sha)
    }
} finally {
    Remove-Item -LiteralPath $tmp -Recurse -Force -ErrorAction SilentlyContinue
}

$direct = $rows | Where-Object { $_.source -eq '(direct)' } | Select-Object -First 1
if ($direct -and $direct.sha256) {
    Write-Output ''
    Write-Output "与 GitHub 直连首 256 KiB 摘要一致："
    $rows | Where-Object { $_.code -eq '206' -and $_.bytes -eq $expected -and $_.sha256 -eq $direct.sha256 } |
        ForEach-Object { Write-Output ("  {0}  {1} ms" -f $_.source, $_.ms) }
}
