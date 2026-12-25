$ErrorActionPreference='Stop'
$root=Split-Path -Parent $PSScriptRoot
$venv=Join-Path $env:LOCALAPPDATA 'Packages\PythonSoftwareFoundation.Python.3.12_qbz5n2kfra8p0\LocalCache\Local\ForgeWar\venv\Scripts\python.exe'
if (!(Test-Path $venv)){ $venv=Join-Path $root '.venv\Scripts\python.exe' }
if (!(Test-Path $venv)){throw 'Python dependency environment missing'}
Push-Location $root
try {
    Write-Host '127.0.0.1:18767  |  TEST ONLY  |  code: example-code'
    & $venv -m tests.preview
} finally {Pop-Location}
