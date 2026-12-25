param([string]$Path = "$env:USERPROFILE\.forge-war\ds720.access")
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Security
$bytes = [Convert]::FromBase64String([IO.File]::ReadAllText($Path))
$plain = [Security.Cryptography.ProtectedData]::Unprotect($bytes,$null,[Security.Cryptography.DataProtectionScope]::CurrentUser)
$entry = [Text.Encoding]::UTF8.GetString($plain) | ConvertFrom-Json
if ($entry.adminCode) { $adminCode = $entry.adminCode } else { $adminCode = $entry.password }
Write-Host "점수판과 앱은 코드 없이 열립니다. 관리 화면(/admin)에서만 관리자 코드를 사용합니다."
Write-Host "관리자 전용 접속코드    $adminCode"
Write-Host '간부 코드는 관리 화면에서 발급합니다. 관리자 코드는 공유하지 마세요.'
