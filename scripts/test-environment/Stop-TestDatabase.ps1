$ErrorActionPreference = 'Stop'
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$ComposeFile = Join-Path $RepoRoot 'ops\test-environment\compose.yaml'
$ComposeEnv = 'D:\2Dto3D\.test-environment\secrets\compose.env'
$InspectionModule = Join-Path $PSScriptRoot 'Test-DockerInspection.psm1'
Import-Module $InspectionModule -Force
$ContainerInfo = Get-TestDockerContainerInspection -Name '2dto3d-test-pg16'
$Ownership = '{0}|{1}' -f $ContainerInfo.Config.Labels.'com.2dto3d.task', $ContainerInfo.Config.Labels.'com.2dto3d.environment'
if ($Ownership -ne 'SYS-DB-TEST-FOUNDATION-01|test') { throw 'Refusing to stop a container without the expected TEST ownership labels.' }
& docker compose --project-name 2dto3d-test-environment --file $ComposeFile --env-file $ComposeEnv stop postgres
if ($LASTEXITCODE -ne 0) { throw 'Could not stop only the owned TEST database container.' }
'TEST_DATABASE=STOPPED; named volume preserved'
