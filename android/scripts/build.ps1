param([ValidateSet('Debug','Test','Instrumented')][string]$Action = 'Debug')
$ErrorActionPreference = 'Stop'
$Source = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$Stage = 'C:\forge-war-build'
$Sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
$StudioJdk = 'C:\Program Files\Android\Android Studio\jbr'
if (!(Test-Path (Join-Path $StudioJdk 'bin\java.exe'))) { throw "Android Studio JDK not found at $StudioJdk" }
if (!(Test-Path (Join-Path $Sdk 'platform-tools\adb.exe'))) { throw "Android SDK not found at $Sdk" }
New-Item -ItemType Directory -Force $Stage | Out-Null
# A file deleted from the project must not survive in the stage and be compiled again.
if (Test-Path (Join-Path $Stage 'app\src')) { Remove-Item (Join-Path $Stage 'app\src') -Recurse -Force }
robocopy $Source $Stage /E /XD build .gradle .kotlin artifacts | Out-Null
if ($LASTEXITCODE -gt 7) { throw "Copy to ASCII build path failed with code $LASTEXITCODE" }
Set-Content -LiteralPath (Join-Path $Stage 'local.properties') -Value "sdk.dir=$($Sdk.Replace('\','/'))" -Encoding ascii
$env:JAVA_HOME = $StudioJdk
$env:ANDROID_HOME = $Sdk
$env:ANDROID_SDK_ROOT = $Sdk
$env:Path = "$StudioJdk\bin;$env:Path"
Push-Location $Stage
try {
    switch ($Action) {
        'Debug' { .\gradlew.bat --no-daemon :app:assembleDebug }
        'Test' { .\gradlew.bat --no-daemon :app:testDebugUnitTest }
        'Instrumented' { .\gradlew.bat --no-daemon :app:connectedDebugAndroidTest }
    }
    if ($LASTEXITCODE -ne 0) { throw "Gradle failed with exit code $LASTEXITCODE" }
} finally { Pop-Location }
if ($Action -eq 'Debug') {
    $Artifact = Join-Path $Stage 'app\build\outputs\apk\debug\app-debug.apk'
    $Version = [regex]::Match([IO.File]::ReadAllText((Join-Path $Source 'app\build.gradle.kts')), 'versionName = "([^"]+)"').Groups[1].Value
    $OutDir = Join-Path $Source 'artifacts'
    New-Item -ItemType Directory -Force $OutDir | Out-Null
    Copy-Item -LiteralPath $Artifact -Destination (Join-Path $OutDir "forge-war-$Version.apk") -Force
    Write-Output "APK: $(Join-Path $OutDir "forge-war-$Version.apk")"
}
