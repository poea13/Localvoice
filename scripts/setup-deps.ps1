$ErrorActionPreference = "Stop"

$projectRoot = Split-Path -Parent $PSScriptRoot
$libsDir = Join-Path $projectRoot "app\libs"
$aarPath = Join-Path $libsDir "sherpa-onnx-static-link-onnxruntime-2.0.4.aar"
$url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-static-link-onnxruntime-2.0.4.aar"
$expectedSha256 = "0A8A733AEEC4DA28F0A22375606EE1C7D8B9C7125BABD707A9A0D4E3A3975087"

New-Item -ItemType Directory -Force -Path $libsDir | Out-Null

if (-not ((Test-Path $aarPath) -and ((Get-Item $aarPath).Length -gt 1000000))) {
    Write-Host ">>> Downloading sherpa-onnx-static-link-onnxruntime-2.0.4.aar..." -ForegroundColor Cyan
    curl.exe -L --retry 3 -o $aarPath $url
    if ($LASTEXITCODE -ne 0) {
        Write-Error "Failed to download sherpa-onnx AAR from $url"
    }
}

$actualSha256 = (Get-FileHash $aarPath -Algorithm SHA256).Hash.ToUpperInvariant()
if ($actualSha256 -ne $expectedSha256) {
    Remove-Item -Force $aarPath -ErrorAction SilentlyContinue
    Write-Error "SHA-256 mismatch for sherpa-onnx AAR! Expected=$expectedSha256 Actual=$actualSha256"
}

Write-Host "Verified sherpa-onnx AAR (SHA-256 OK): $aarPath" -ForegroundColor Green
