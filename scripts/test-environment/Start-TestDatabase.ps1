$ErrorActionPreference = 'Stop'
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$InspectionModule = Join-Path $PSScriptRoot 'Test-DockerInspection.psm1'
Import-Module $InspectionModule -Force
$ComposeFile = Join-Path $RepoRoot 'ops\test-environment\compose.yaml'
$ComposeEnv = 'D:\2Dto3D\.test-environment\secrets\compose.env'
if (-not (Test-Path -LiteralPath $ComposeEnv)) { throw 'Run Initialize-TestEnvironment.ps1 first.' }
$ContainerInspection = Get-TestDockerContainerInspection -Name '2dto3d-test-pg16'
$Ownership = '{0}|{1}' -f $ContainerInspection.Config.Labels.'com.2dto3d.task', $ContainerInspection.Config.Labels.'com.2dto3d.environment'
if ($Ownership -ne 'SYS-DB-TEST-FOUNDATION-01|test') { throw 'Refusing to start a container without the expected TEST ownership labels.' }
& docker compose --project-name 2dto3d-test-environment --file $ComposeFile --env-file $ComposeEnv up -d --pull never postgres
if ($LASTEXITCODE -ne 0) { throw 'Could not start the owned TEST database.' }
$ContainerInspection = Get-TestDockerContainerInspection -Name '2dto3d-test-pg16'
$Health = $ContainerInspection.State.Health.Status
if ($Health -cne 'healthy') { throw "TEST PostgreSQL did not become healthy (state: $Health)." }
"TEST_DATABASE=$Health"
