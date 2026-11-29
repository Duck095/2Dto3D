$ErrorActionPreference = 'Stop'
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$BackendRoot = Join-Path $RepoRoot '2Dto3D_BE'
$BuildRoot = 'D:\2Dto3D\.test-environment\backend-build'

$FreeMb = [double](Get-Counter '\Memory\Available MBytes').CounterSamples[0].CookedValue
if ($FreeMb -lt 700) { throw "Only $([math]::Round($FreeMb)) MiB RAM is available; defer the backend build and do not stop another service to make room." }
New-Item -ItemType Directory -Force -Path $BuildRoot | Out-Null
$env:MAVEN_OPTS = '-Xms64m -Xmx384m'
Push-Location $BackendRoot
try {
    & .\mvnw.cmd -o -B '-Dmaven.test.skip=true' "-Dqa.build.directory=$BuildRoot" package
    if ($LASTEXITCODE -ne 0) { throw 'TEST backend package failed. Test compilation was intentionally skipped; this is not Maven test-suite evidence.' }
} finally { Pop-Location }

$Jar = Join-Path $BuildRoot 'morphia-3d-0.0.1-SNAPSHOT.jar'
if (-not (Test-Path -LiteralPath $Jar)) { throw 'Expected TEST backend jar was not created.' }
"BACKEND_JAR=$Jar"
