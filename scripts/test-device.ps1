param(
    [string]$Serial = "emulator-5554",
    [string]$Adb = "adb"
)
$ErrorActionPreference = "Stop"
if (-not $Serial.StartsWith("emulator-")) {
    throw "Use a disposable emulator. This suite temporarily replaces app-local test data."
}
$projectRoot = Split-Path -Parent $PSScriptRoot
Push-Location $projectRoot
try {
    & $Adb -s $Serial install -r app/build/outputs/apk/debug/app-debug.apk
    if ($LASTEXITCODE -ne 0) { throw "App installation failed." }
    & $Adb -s $Serial install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
    if ($LASTEXITCODE -ne 0) { throw "Test APK installation failed." }
    $output = & $Adb -s $Serial shell am instrument -w com.mail4all.app.test/com.mail4all.app.SmokeRunner
    $exitCode = $LASTEXITCODE
    $output | Tee-Object -FilePath build/device-test-results.txt
    if ($exitCode -ne 0 -or ($output -join "`n") -notmatch "Mail4All device regressions: 6 run, 0 failures\.") {
        throw "Device regressions failed or did not complete. See build/device-test-results.txt."
    }
} finally {
    Pop-Location
}
