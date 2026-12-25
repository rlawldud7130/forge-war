# Build the APK and publish it. Every installed app then offers the update by itself.
# The relay and web files are deployed from GitHub, never from here. See docs/자동배포.md.
param([string]$Nas = '', [string]$Notes = '', [switch]$SkipBuild)
$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $PSScriptRoot
$Board = 'https://jy7130.synology.me:8444'
Start-Transcript -Path (Join-Path $Root 'release.log') -Force | Out-Null
try {
    $Gradle = [IO.File]::ReadAllText((Join-Path $Root 'android\app\build.gradle.kts'))
    $Code = [int][regex]::Match($Gradle, 'versionCode = (\d+)').Groups[1].Value
    $Version = [regex]::Match($Gradle, 'versionName = "([^"]+)"').Groups[1].Value
    if (!$SkipBuild) {
        Write-Host "1/4  APK $Version 빌드 중입니다. 몇 분 걸릴 수 있습니다."
        & (Join-Path $Root 'android\scripts\build.ps1') -Action Debug
    }
    $Apk = Get-Item (Join-Path $Root "android\artifacts\forge-war-$Version.apk")
    $Hash = (Get-FileHash $Apk.FullName -Algorithm SHA256).Hash.ToLower()

    Write-Host '2/4  NAS 폴더를 찾습니다.'
    $Found = @($Nas, 'JYNAS', '192.168.55.131') | Where-Object { $_ } |
        Where-Object { Test-Path -LiteralPath "\\$_\docker\forge-war\.forge-war-managed" } | Select-Object -First 1
    if (!$Found) { throw 'NAS의 docker 공유 폴더에 접근할 수 없습니다. 파일 탐색기에서 \\JYNAS 에 로그인한 뒤 다시 실행하세요.' }
    $Web = "\\$Found\docker\forge-war\web\app"
    New-Item -ItemType Directory -Force $Web | Out-Null

    Write-Host '3/4  서명을 확인합니다. 서명이 다르면 설치된 앱을 업데이트할 수 없습니다.'
    $Signer = Get-ChildItem (Join-Path $env:LOCALAPPDATA 'Android\Sdk\build-tools') -Recurse -Filter 'apksigner.bat' | Sort-Object FullName | Select-Object -Last 1
    $env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
    function Get-Signature([string]$File) {
        $Text = (& $Signer.FullName verify --print-certs $File | Out-String)
        $Match = [regex]::Match($Text, 'SHA-256 digest: ([0-9a-f]{64})')
        if (!$Match.Success) { throw "서명을 읽을 수 없습니다: $File" }
        $Match.Groups[1].Value
    }
    # The previously published APK, or the last one that was handed out by file.
    $Previous = @(Get-ChildItem $Web -Filter 'forge-war-*.apk') + @(Get-ChildItem "\\$Found\home" -Filter 'forge-war-0.1.6.apk' -ErrorAction SilentlyContinue) |
        Where-Object { $_.Name -ne $Apk.Name } | Sort-Object LastWriteTime | Select-Object -Last 1
    if (!$Previous) { throw '비교할 이전 APK가 없습니다.' }
    # apksigner is a Java program and reads local paths most reliably.
    $Copy = Join-Path $env:TEMP 'forge-war-previous.apk'
    Copy-Item -LiteralPath $Previous.FullName $Copy -Force
    if ((Get-Signature $Copy) -ne (Get-Signature $Apk.FullName)) { throw "서명이 $($Previous.Name)과 다릅니다. 올리지 않았습니다." }
    Write-Host "서명 일치: $($Previous.Name)"

    Write-Host '4/4  APK를 올립니다.'
    # latest.json comes last, so an app never sees a version whose file is still being copied.
    foreach ($Name in $Apk.Name, 'forge-war.apk') {
        Copy-Item -LiteralPath $Apk.FullName "$Web\$Name.new" -Force
        if ((Get-FileHash -LiteralPath "$Web\$Name.new").Hash.ToLower() -ne $Hash) { throw "복사한 파일이 다릅니다: $Name" }
        Move-Item -LiteralPath "$Web\$Name.new" "$Web\$Name" -Force
    }
    $Json = [ordered]@{ code = $Code; name = $Version; file = $Apk.Name; size = $Apk.Length; sha256 = $Hash; notes = $Notes } | ConvertTo-Json
    [IO.File]::WriteAllText("$Web\latest.json.new", $Json)
    Move-Item -LiteralPath "$Web\latest.json.new" "$Web\latest.json" -Force
    Get-ChildItem $Web -Filter 'forge-war-*.apk' | Sort-Object LastWriteTime -Descending | Select-Object -Skip 3 | Remove-Item

    [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
    $Seen = Invoke-RestMethod "$Board/static/app/latest.json"
    $Check = Join-Path $env:TEMP 'forge-war-check.apk'
    $Reply = Invoke-WebRequest "$Board/static/app/$($Apk.Name)" -OutFile $Check -PassThru -UseBasicParsing
    $Same = $Seen.code -eq $Code -and (Get-FileHash $Check).Hash.ToLower() -eq $Hash
    Write-Host "완료: 버전 $Version  코드 $Code  크기 $($Apk.Length)  SHA-256 $Hash"
    Write-Host "점수판 주소로 받은 파일 일치: $Same  형식: $($Reply.Headers['Content-Type'])"
    Write-Host "처음 설치 주소: $Board/static/app/forge-war.apk"
} catch { Write-Host "실패: $($_.Exception.Message)" -ForegroundColor Red } finally { Stop-Transcript | Out-Null }
