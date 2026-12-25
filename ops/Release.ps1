# Build the APK, then copy the relay sources and the APK to the NAS. DSM still has to rebuild the project.
param([string]$Nas = '', [switch]$SkipBuild)
$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $PSScriptRoot
$Log = Join-Path $Root 'release.log'
Start-Transcript -Path $Log -Force | Out-Null
try {
    $Apk = $null
    if (!$SkipBuild) {
        Write-Host '1/3  APK 빌드 중입니다. 몇 분 걸릴 수 있습니다.'
        & (Join-Path $Root 'android\scripts\build.ps1') -Action Debug
        $Apk = Get-ChildItem (Join-Path $Root 'android\artifacts') -Filter 'forge-war-*.apk' | Sort-Object LastWriteTime | Select-Object -Last 1
        Write-Host "APK: $($Apk.FullName)  SHA-256 $((Get-FileHash $Apk.FullName).Hash)"
        # The same signature is required to update the installed app.
        $Signer = Get-ChildItem (Join-Path $env:LOCALAPPDATA 'Android\Sdk\build-tools') -Recurse -Filter 'apksigner.bat' | Sort-Object FullName | Select-Object -Last 1
        if ($Signer) {
            $env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
            Write-Host 'NEW signature'; & $Signer.FullName verify --print-certs $Apk.FullName | Select-String 'certificate SHA-256'
        }
    }
    Write-Host '2/3  NAS 폴더를 찾습니다.'
    $Hosts = @($Nas, 'JYNAS', '192.168.55.131') | Where-Object { $_ }
    $Found = $Hosts | Where-Object { Test-Path -LiteralPath "\\$_\docker\forge-war\.forge-war-managed" } | Select-Object -First 1
    if (!$Found) { Write-Warning 'NAS의 docker 공유 폴더에 접근할 수 없습니다. 파일 탐색기에서 \\JYNAS 에 로그인한 뒤 다시 실행하세요.'; return }
    $Target = "\\$Found\docker\forge-war"
    & (Join-Path $PSScriptRoot 'Stage-Nas.ps1') -Share "\\$Found\docker" -Update
    $Tag = [regex]::Match([IO.File]::ReadAllText((Join-Path $Root 'docker-compose.yml')), 'forge-war-relay:[\w.]+').Value
    foreach ($Name in 'docker-compose.yaml', 'docker-compose.yml', 'compose.yaml', 'compose.yml') {
        $File = Join-Path $Target $Name
        if (Test-Path -LiteralPath $File) {
            $Old = [IO.File]::ReadAllText($File)
            $New = [regex]::Replace($Old, 'forge-war-relay:[\w.]+', $Tag)
            if ($New -ne $Old) { Copy-Item -LiteralPath $File "$File.bak" -Force; [IO.File]::WriteAllText($File, $New) }
            Write-Host "$Name -> $Tag"
        }
    }
    if ($Apk -and (Test-Path -LiteralPath "\\$Found\home")) {
        Copy-Item -LiteralPath $Apk.FullName "\\$Found\home\" -Force
        $Previous = Get-ChildItem "\\$Found\home" -Filter 'forge-war-0.1.3.apk' -ErrorAction SilentlyContinue
        if ($Previous -and $Signer) { Write-Host 'OLD signature (0.1.3)'; & $Signer.FullName verify --print-certs $Previous.FullName | Select-String 'certificate SHA-256' }
        Write-Host "NAS home: $($Apk.Name)"
    }
    Write-Host '3/3  파일 준비 완료. DSM Container Manager에서 forge-war 프로젝트를 다시 빌드하면 적용됩니다.'
} catch { Write-Host "실패: $($_.Exception.Message)" -ForegroundColor Red } finally { Stop-Transcript | Out-Null }
