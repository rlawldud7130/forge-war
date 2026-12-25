param(
  [string]$Share,
  [string]$Python='python',
  [string]$Wheelhouse,
  [string]$AccessFile="$env:USERPROFILE\.forge-war\ds720.access",
  [string]$Origin='http://127.0.0.1:18765',
  [switch]$Update
)
$ErrorActionPreference='Stop'
if (!$Share) { throw 'Specify the NAS docker share with -Share' }
$base=Split-Path -Parent $PSScriptRoot
$target=Join-Path $Share 'forge-war'
if (!(Test-Path -LiteralPath $Share -PathType Container)) { throw 'NAS share missing' }
if ($Update) {
  if (!(Test-Path -LiteralPath "$target\.forge-war-managed")) { throw 'Unrecognized project' }
} else {
  if ((Test-Path -LiteralPath $target) -or (Test-Path -LiteralPath $AccessFile)) { throw 'Already configured. Refusing to overwrite.' }
  New-Item -ItemType Directory -Path $target | Out-Null
  & $Python "$PSScriptRoot\provision.py" "$target\relay.env" "$AccessFile" --origin $Origin
  if ($LASTEXITCODE) { throw 'Provisioning failed' }
  Set-Content -LiteralPath "$target\.forge-war-managed" -Value 'forge-war-v1' -Encoding ascii
}
foreach ($dir in 'web','server','wheels') {
  if (!(Test-Path -LiteralPath "$target\$dir")) {New-Item -ItemType Directory -Path "$target\$dir" | Out-Null}
}
function Copy-CheckedProjectFile([string]$SourceFile,[string]$TargetFile) {
  Copy-Item -LiteralPath $SourceFile -Destination $TargetFile
  if ((Get-FileHash -LiteralPath $SourceFile).Hash -ne (Get-FileHash -LiteralPath $TargetFile).Hash) {throw "Verification failed for $TargetFile"}
}
foreach ($file in 'Dockerfile','requirements.txt','.dockerignore','wheels\.keep') {
  Copy-CheckedProjectFile "$base\$file" "$target\$file"
}
foreach ($dir in 'web','server') {
  foreach ($file in Get-ChildItem -LiteralPath "$base\$dir" -File) {
    if ($file.Extension -in '.py','.css','.js','.html','.mp3','.svg','.png','.json') {Copy-CheckedProjectFile $file.FullName (Join-Path "$target\$dir" $file.Name)}
  }
}
if ($Wheelhouse) {
  foreach ($file in Get-ChildItem -LiteralPath $Wheelhouse -Filter '*.whl' -File) {
    Copy-CheckedProjectFile $file.FullName (Join-Path "$target\wheels" $file.Name)
  }
}
if (!$Update) {Copy-CheckedProjectFile "$base\docker-compose.yml" "$target\docker-compose.yaml"}
Write-Output "Verified project sources on $target"
