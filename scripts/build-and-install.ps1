$ErrorActionPreference = "Stop"

$projectRoot = Split-Path -Parent $PSScriptRoot
$gradleBat = "$env:USERPROFILE\.gradle89\gradle-8.9\bin\gradle.bat"
$adbExe = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"

if (-not (Test-Path $gradleBat)) {
    Write-Error "Gradle 8.9 not found: $gradleBat"
}

Push-Location $projectRoot
try {
    Write-Host ">>> Running unit tests..." -ForegroundColor Cyan
    & $gradleBat :app:testDebugUnitTest --console=plain
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    Write-Host ">>> Building Debug APK..." -ForegroundColor Cyan
    & $gradleBat :app:assembleDebug --console=plain
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    $apkPath = Join-Path $projectRoot "app\build\outputs\apk\debug\app-debug.apk"
    if (-not (Test-Path $apkPath)) {
        Write-Error "APK not generated: $apkPath"
    }
    Write-Host "APK build succeeded: $apkPath" -ForegroundColor Green

    if (Test-Path $adbExe) {
        $devicesOut = & $adbExe devices
        $online = $devicesOut | Select-String -Pattern "\tdevice$"
        if ($online) {
            Write-Host ">>> Android device detected, installing APK..." -ForegroundColor Cyan
            & $adbExe install -r $apkPath
            if ($LASTEXITCODE -eq 0) {
                Write-Host "Install succeeded! Open LocalVoice IME on your phone, grant mic permission and enable IME." -ForegroundColor Green
            }
        } else {
            Write-Host "No ADB device connected. Connect phone with USB debugging and run:" -ForegroundColor Yellow
            Write-Host "  `"$adbExe`" install -r `"$apkPath`""
        }
    }
} finally {
    Pop-Location
}
