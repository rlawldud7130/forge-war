param([string]$Path = "$env:USERPROFILE\.forge-war\ds720.access")
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Security
$bytes = [Convert]::FromBase64String([IO.File]::ReadAllText($Path))
$plain = [Security.Cryptography.ProtectedData]::Unprotect($bytes,$null,[Security.Cryptography.DataProtectionScope]::CurrentUser)
$entry = [Text.Encoding]::UTF8.GetString($plain) | ConvertFrom-Json
if ($entry.adminCode) { $adminCode = $entry.adminCode } else { $adminCode = $entry.password }
Write-Host "닉네임은 비워도 됩니다. 코드가 권한을 결정합니다."
Write-Host "관리자 전용 접속코드    $adminCode"
Write-Host "길드 접속 코드 $($entry.code)"
Write-Host '길드원에게는 길드 접속 코드만 알려 주세요. 관리자 코드는 공유하지 마세요.'
