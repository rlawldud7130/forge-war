# Walks through the app on the project emulator and saves a picture of every page.
# Captures in -Frames are shown in place of the game, so the resource scan runs for real.
param([string]$Frames = '', [string]$Out = '', [switch]$SkipBuild)
$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $PSScriptRoot
if (!$Out) { $Out = Join-Path $Root 'tour' }
New-Item -ItemType Directory -Force $Out | Out-Null
Start-Transcript -Path (Join-Path $Out 'tour.log') -Force | Out-Null
$Sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
$Adb = Join-Path $Sdk 'platform-tools\adb.exe'
$Serial = 'emulator-5580'
$App = 'kr.forgewar.app'
$Started = $null
function Adb { $ErrorActionPreference = 'Continue'; & $Adb -s $Serial @args 2>&1 | ForEach-Object { "$_" } }
function Shot([string]$Name) {
    Adb shell screencap -p /sdcard/tour.png | Out-Null
    Adb pull /sdcard/tour.png (Join-Path $Out "$Name.png") | Out-Null
}
function Tap([string]$Text) {
    foreach ($Try in 1..4) {
        Adb shell uiautomator dump /sdcard/ui.xml | Out-Null
        $Xml = (Adb exec-out cat /sdcard/ui.xml) -join ''
        $Hit = [regex]::Match($Xml, 'text="' + [regex]::Escape($Text) + '"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"')
        if ($Hit.Success) {
            $N = 1..4 | ForEach-Object { [int]$Hit.Groups[$_].Value }
            Adb shell input tap ([int](($N[0] + $N[2]) / 2)) ([int](($N[1] + $N[3]) / 2)) | Out-Null
            return $true
        }
        Start-Sleep 1
    }
    Write-Host "not found: $Text"
    $false
}
try {
    [Console]::OutputEncoding = [Text.Encoding]::UTF8
    # The project emulator lives in the build folder. Other emulators on this PC are only read for their system image.
    $Avds = 'C:\forge-war-build\avd'
    $Own = Join-Path $Avds 'forge_war_test.avd'
    if (!(Test-Path "$Own\config.ini")) {
        $Image = Get-ChildItem (Join-Path $Sdk 'system-images') -Recurse -Filter 'system.img' | Where-Object { $_.FullName -match 'x86_64' } | Sort-Object FullName | Select-Object -Last 1
        if (!$Image) { throw 'no x86_64 system image' }
        $Folder = $Image.DirectoryName.Substring($Sdk.Length + 1)
        $Parts = $Folder -split '\\'
        Write-Host "image: $Folder"
        New-Item -ItemType Directory -Force $Own | Out-Null
        $Play = if ($Parts[2] -match 'playstore') { 'yes' } else { 'no' }
        @("avd.ini.encoding=UTF-8", "path=$Own", "target=$($Parts[1])") | Set-Content "$Avds\forge_war_test.ini" -Encoding ascii
        @("AvdId=forge_war_test", "PlayStore.enabled=$Play", "abi.type=$($Parts[3])", "avd.ini.encoding=UTF-8", "disk.dataPartition.size=3G", "hw.cpu.arch=x86_64", "hw.cpu.ncore=4",
            "hw.gpu.enabled=yes", "hw.gpu.mode=auto", "hw.keyboard=yes", "hw.lcd.density=420", "hw.lcd.height=2340", "hw.lcd.width=1080", "hw.ramSize=3072", "image.sysdir.1=$Folder\",
            "tag.id=$($Parts[2])") | Set-Content "$Own\config.ini" -Encoding ascii
    }
    $env:ANDROID_AVD_HOME = $Avds
    if (!$SkipBuild) {
    & (Join-Path $Root 'android\scripts\build.ps1') -Action Debug
    Push-Location 'C:\forge-war-build'
    $env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
    $env:ANDROID_HOME = $Sdk
    & .\gradlew.bat --no-daemon :app:assembleDebugAndroidTest
    Pop-Location
    }
    $Started = Start-Process (Join-Path $Sdk 'emulator\emulator.exe') '-avd forge_war_test -port 5580 -no-window -no-audio -no-boot-anim -no-snapshot-save' -PassThru -WindowStyle Hidden
    foreach ($I in 1..150) { if ((Adb shell getprop sys.boot_completed) -eq '1') { break }; Start-Sleep 2 }
    Write-Host "Android $(Adb shell getprop ro.build.version.release)"
    Start-Sleep 5
    Adb shell wm size 1080x2340
    Adb shell wm density 420
    Adb uninstall $App | Out-Null
    Adb install -r 'C:\forge-war-build\app\build\outputs\apk\debug\app-debug.apk'
    Adb install -r 'C:\forge-war-build\app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk'
    Adb shell am instrument -w -e class "$App.RosterScannerTest,$App.RankTest" "$App.test/androidx.test.runner.AndroidJUnitRunner"
    Adb shell appops set $App SYSTEM_ALERT_WINDOW allow
    Adb shell appops set $App PROJECT_MEDIA allow
    Adb shell settings put secure immersive_mode_confirmations confirmed | Out-Null
    # The last run ended offline, and the emulator remembers that.
    Adb shell cmd connectivity airplane-mode disable | Out-Null
    # On the home network the public address is only reachable through the app's home route.
    $Prefs = Join-Path $env:TEMP 'forge-tour-prefs.xml'
    [IO.File]::WriteAllText($Prefs, '<map><boolean name="preferHomeWifi" value="true"/></map>')
    Adb push $Prefs /data/local/tmp/forge.xml | Out-Null
    Adb shell chmod 644 /data/local/tmp/forge.xml
    Adb shell run-as $App mkdir -p shared_prefs
    Adb shell run-as $App cp /data/local/tmp/forge.xml shared_prefs/forge.xml
    Adb shell run-as $App cat shared_prefs/forge.xml
    Adb shell rm /data/local/tmp/forge.xml
    Adb logcat -c
    foreach ($Tab in 0..3) {
        Adb shell am start -n "$App/.MainActivity" --ei tab $Tab | Out-Null
        Start-Sleep 7
        Shot "tab$Tab"
    }
    if (Tap '사용법') { Start-Sleep 7; Shot 'guide'; Adb shell input keyevent BACK | Out-Null; Start-Sleep 1 }
    if ($Frames) {
        Adb shell am start -n "$App/.MainActivity" --ei tab 1 | Out-Null
        Start-Sleep 1
        Tap '스캔 시작' | Out-Null
        Start-Sleep 3
        Shot 'scan0'
        foreach ($File in Get-ChildItem $Frames -File | Sort-Object Name) {
            Adb push $File.FullName "/data/local/tmp/$($File.Name)" | Out-Null
            Adb shell chmod 644 "/data/local/tmp/$($File.Name)"
            Adb shell am start -n "$App.test/$App.FrameActivity" --es file "/data/local/tmp/$($File.Name)" | Out-Null
            Start-Sleep 5
            Shot "scan-$($File.BaseName)"
            Adb shell rm "/data/local/tmp/$($File.Name)"
        }
        # Finishing uploads by itself. A test must never write to the real table, so the network goes off first.
        Adb shell cmd connectivity airplane-mode enable | Out-Null
        Start-Sleep 4
        $Net = (Adb shell ping -c 1 -W 2 8.8.8.8) -join ' '
        $Mode = "$(Adb shell settings get global airplane_mode_on)".Trim()
        if ($Mode -ne '1' -or $Net -match ' 0% packet loss') { throw 'network is still on, not finishing the scan' }
        # The floating window is not part of the accessibility dump, so its frame comes from the window manager.
        $Boxes = [regex]::Matches(((Adb shell dumpsys window windows) -join "`n"), '(?s)ty=APPLICATION_OVERLAY.*?\bframe=\[(\d+),(\d+)\]\[(\d+),(\d+)\]')
        foreach ($Box in $Boxes) {
            $N = 1..4 | ForEach-Object { [int]$Box.Groups[$_].Value }
            Write-Host "overlay $N"
            if ($N[2] - $N[0] -in 500..700) { Adb shell input tap ($N[2] - 95) ($N[1] + 63) | Out-Null; break }
        }
        Start-Sleep 4
        Start-Sleep 8
        Shot 'scan9'
        Adb shell run-as $App cat shared_prefs/resource.xml
        Adb shell input swipe 540 1800 540 500 300
        Start-Sleep 1
        Shot 'scan9b'
        # A second scan, still offline: the nickname is known now, so the list is one shorter and starts at the left.
        Adb shell am start -n "$App/.MainActivity" --ei tab 1 | Out-Null
        Adb shell input swipe 540 700 540 2000 200
        Start-Sleep 1
        Tap '스캔 시작' | Out-Null
        Start-Sleep 3
        foreach ($File in Get-ChildItem $Frames -File | Where-Object { $_.BaseName -match 'home|skill|pet$' } | Sort-Object Name) {
            Adb push $File.FullName "/data/local/tmp/$($File.Name)" | Out-Null
            Adb shell chmod 644 "/data/local/tmp/$($File.Name)"
            Adb shell am start -n "$App.test/$App.FrameActivity" --es file "/data/local/tmp/$($File.Name)" | Out-Null
            Start-Sleep 5
            Shot "again-$($File.BaseName)"
            Adb shell rm "/data/local/tmp/$($File.Name)"
        }
        Adb shell am force-stop $App
    }
    Adb shell am start -n "$App/.MainActivity" --ei tab 0 | Out-Null
    Start-Sleep 1
    Tap '점수 수신 시작' | Out-Null
    Start-Sleep 5
    Shot 'receiver'
    Adb logcat -d -b crash | Set-Content (Join-Path $Out 'crash.txt') -Encoding utf8
    Adb logcat -d | Select-String 'forgewar|FATAL|chromium' | Select-Object -Last 150 | Set-Content (Join-Path $Out 'logcat.txt') -Encoding utf8
    Write-Host 'TOUR DONE'
} catch { Write-Host "TOUR FAILED: $($_.Exception.Message)" } finally {
    if ($Started) { Adb emu kill | Out-Null }
    Stop-Transcript | Out-Null
}
