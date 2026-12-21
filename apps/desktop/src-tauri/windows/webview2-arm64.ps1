# Run on the build machine, only when bundling the offline ARM64 installer.
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

$source = 'https://go.microsoft.com/fwlink/?linkid=2099616'
$name = 'MicrosoftEdgeWebView2RuntimeInstallerARM64.exe'
$target = Join-Path $PSScriptRoot '..\target'
$null = New-Item -ItemType Directory -Force -Path $target
$header = Invoke-WebRequest -UseBasicParsing -Uri $source -Method Head
$url = $header.BaseResponse.ResponseUri
if (-not $url) { $url = $header.BaseResponse.RequestMessage.RequestUri }
if ($url.Scheme -ne 'https' -or $url.Host -ne 'msedge.sf.dl.delivery.mp.microsoft.com' -or $url.Segments[-1] -ne $name) {
    throw 'The WebView2 link did not resolve to the Microsoft ARM64 standalone installer.'
}

$download = Join-Path $target ("webview2-" + [guid]::NewGuid() + ".exe")
try {
    Invoke-WebRequest -UseBasicParsing -Uri $url -MaximumRedirection 0 -OutFile $download
    $signature = Get-AuthenticodeSignature -FilePath $download
    if ($signature.Status -ne 'Valid' -or $signature.SignerCertificate.GetNameInfo('SimpleName', $false) -ne 'Microsoft Corporation') {
        throw 'The WebView2 installer does not have a valid Microsoft signature.'
    }
    Move-Item -LiteralPath $download -Destination (Join-Path $target $name) -Force
} finally {
    if (Test-Path -LiteralPath $download) { Remove-Item -LiteralPath $download }
}
