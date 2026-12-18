param(
    [string]$DownloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09.tar.bz2",
    [string]$ExpectedSha256 = ""
)

$ErrorActionPreference = "Stop"

$officialUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09.tar.bz2"
$officialSha256 = "7305F7905BFCF77FA0B39388A313F3DA35C68D971661A65475B56FB2162C8E63"

$projectRoot = Split-Path -Parent $PSScriptRoot
$cacheDir = Join-Path $projectRoot ".model_cache"
$archivePath = Join-Path $cacheDir "sensevoice-int8.tar.bz2"
$extractDir = Join-Path $cacheDir "extracted"
$adbExe = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"

if (-not (Test-Path $adbExe)) {
    Write-Error "adb.exe not found: $adbExe"
}

$online = (& $adbExe devices) | Select-String -Pattern "\tdevice$"
if (-not $online) {
    Write-Error "No connected Android device found. Enable USB debugging and try again."
}

New-Item -ItemType Directory -Force -Path $cacheDir | Out-Null
New-Item -ItemType Directory -Force -Path $extractDir | Out-Null

if (-not (Test-Path $archivePath)) {
    Write-Host ">>> Downloading SenseVoice int8 model (~158MB)..." -ForegroundColor Cyan
    curl.exe -L --retry 3 -o $archivePath $DownloadUrl
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}

$verifyHash = if ($ExpectedSha256) { $ExpectedSha256.ToUpperInvariant() } elseif ($DownloadUrl -eq $officialUrl) { $officialSha256 } else { "" }
if ($verifyHash) {
    $actualHash = (Get-FileHash $archivePath -Algorithm SHA256).Hash.ToUpperInvariant()
    if ($actualHash -ne $verifyHash) {
        Remove-Item -Force $archivePath -ErrorAction SilentlyContinue
        Write-Error "SHA-256 mismatch for model archive! Expected=$verifyHash Actual=$actualHash"
    }
    Write-Host "Model archive SHA-256 verified." -ForegroundColor Green
}

Write-Host ">>> Extracting model archive..." -ForegroundColor Cyan
tar -xjf $archivePath -C $extractDir
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$modelFile = Get-ChildItem -Path $extractDir -Recurse -Filter "model.int8.onnx" | Select-Object -First 1
$tokensFile = Get-ChildItem -Path $extractDir -Recurse -Filter "tokens.txt" | Select-Object -First 1

if (-not $modelFile -or -not $tokensFile) {
    Write-Error "model.int8.onnx or tokens.txt not found after extraction"
}

$remoteDir = "/sdcard/Android/data/com.localvoice.ime/files/models/sensevoice"
Write-Host ">>> Pushing model files to phone: $remoteDir" -ForegroundColor Cyan
& $adbExe shell "mkdir -p $remoteDir"
& $adbExe push $modelFile.FullName "$remoteDir/model.int8.onnx"
& $adbExe push $tokensFile.FullName "$remoteDir/tokens.txt"

Write-Host "Model push completed! Reopen or resume app to use offline ASR." -ForegroundColor Green
