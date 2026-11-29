[CmdletBinding(SupportsShouldProcess = $true, ConfirmImpact = 'High')]
param([switch] $ConfirmReset)

$ErrorActionPreference = 'Stop'
if (-not $ConfirmReset) { throw 'Reset is destructive and requires the explicit -ConfirmReset switch.' }
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$ComposeFile = Join-Path $RepoRoot 'ops\test-environment\compose.yaml'
$LocalRoot = 'D:\2Dto3D\.test-environment'
$ComposeEnv = Join-Path $LocalRoot 'secrets\compose.env'
$Container = '2dto3d-test-pg16'
$Volume = '2dto3d-test-pg16-data'
$ExpectedMarker = '2Dto3D persistent TEST database; task SYS-DB-TEST-FOUNDATION-01'
$InspectionModule = Join-Path $PSScriptRoot 'Test-DockerInspection.psm1'
Import-Module $InspectionModule -Force

if (-not (Test-Path -LiteralPath $ComposeEnv)) { throw 'TEST environment ownership metadata is missing; no reset was attempted.' }
$ContainerInfo = Get-TestDockerContainerInspection -Name $Container
$ContainerIdentity = '{0}|{1}|{2}' -f $ContainerInfo.Config.Labels.'com.2dto3d.task', $ContainerInfo.Config.Labels.'com.2dto3d.environment', (ConvertTo-Json -InputObject @($ContainerInfo.Mounts) -Compress)
if ($ContainerIdentity -notmatch '^SYS-DB-TEST-FOUNDATION-01\|test\|.*2dto3d-test-pg16-data') { throw 'Container ownership/volume identity could not be verified; no reset was attempted.' }
$DatabaseMarker = (& docker exec $Container psql -U postgres -d postgres -Atc "SELECT COALESCE(shobj_description(oid, 'pg_database'), '') FROM pg_database WHERE datname='morphia3d_test';" 2>$null | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or $DatabaseMarker -ne $ExpectedMarker) { throw 'Database TEST marker did not match; no reset was attempted.' }
$VolumeInfo = Get-TestDockerVolumeInspection -Name $Volume
$VolumeIdentity = '{0}|{1}' -f $VolumeInfo.Labels.'com.2dto3d.task', $VolumeInfo.Labels.'com.2dto3d.environment'
if ($VolumeIdentity -ne 'SYS-DB-TEST-FOUNDATION-01|test') { throw 'Volume ownership could not be verified; no reset was attempted.' }

if ($PSCmdlet.ShouldProcess("$Container / $Volume / TEST artifact directory", 'Stop and remove only task-owned persistent TEST data')) {
    & (Join-Path $PSScriptRoot 'Stop-TestBackend.ps1')
    & docker compose --project-name 2dto3d-test-environment --file $ComposeFile --env-file $ComposeEnv down --volumes
    if ($LASTEXITCODE -ne 0) { throw 'Compose failed to remove the verified TEST database resources.' }
    $ArtifactRoot = (Resolve-Path -LiteralPath (Join-Path $LocalRoot 'design-artifacts') -ErrorAction SilentlyContinue).Path
    if ($ArtifactRoot) {
        $ResolvedRoot = (Resolve-Path -LiteralPath $LocalRoot).Path
        if (-not $ArtifactRoot.StartsWith($ResolvedRoot + '\', [System.StringComparison]::OrdinalIgnoreCase)) { throw 'Artifact cleanup path escaped the TEST root.' }
        Remove-Item -LiteralPath $ArtifactRoot -Recurse -Force
        New-Item -ItemType Directory -Path $ArtifactRoot | Out-Null
    }
    'TEST_DATABASE=RESET; credentials, scripts, and fixtures preserved'
}
