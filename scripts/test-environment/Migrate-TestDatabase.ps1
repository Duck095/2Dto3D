$ErrorActionPreference = 'Stop'

$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$BackendRoot = Join-Path $RepoRoot '2Dto3D_BE'
$LocalRoot = 'D:\2Dto3D\.test-environment'
$Secrets = Join-Path $LocalRoot 'secrets'
$FlywayConfig = Join-Path $Secrets 'flyway.test.conf'
$Container = '2dto3d-test-pg16'
$ExpectedMarker = '2Dto3D persistent TEST database; task SYS-DB-TEST-FOUNDATION-01'
$InspectionModule = Join-Path $PSScriptRoot 'Test-DockerInspection.psm1'
Import-Module $InspectionModule -Force

if (-not (Test-Path -LiteralPath $FlywayConfig)) { throw 'Run Initialize-TestEnvironment.ps1 and Provision-TestDatabase.ps1 first.' }
$ContainerInfo = Get-TestDockerContainerInspection -Name $Container
$Labels = '{0}|{1}' -f $ContainerInfo.Config.Labels.'com.2dto3d.task', $ContainerInfo.Config.Labels.'com.2dto3d.environment'
if ($Labels -ne 'SYS-DB-TEST-FOUNDATION-01|test') { throw 'Flyway target container is not the owned TEST instance.' }
$DatabaseMarker = (& docker exec $Container psql -U postgres -d postgres -Atc "SELECT COALESCE(shobj_description(oid, 'pg_database'), '') FROM pg_database WHERE datname='morphia3d_test';" 2>$null | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or $DatabaseMarker -ne $ExpectedMarker) { throw 'Flyway target database identity marker did not match TEST.' }

$MigrationFiles = Get-ChildItem (Join-Path $BackendRoot 'src\main\resources\db\migration') -Filter 'V*__*.sql'
$Versions = foreach ($File in $MigrationFiles) { if ($File.BaseName -match '^V(\d+)__') { [int]$Matches[1] } }
$ExpectedVersion = ($Versions | Measure-Object -Maximum).Maximum
if (-not $ExpectedVersion) { throw 'No versioned Flyway migrations found.' }

$env:MAVEN_OPTS = '-Xms64m -Xmx320m -Duser.timezone=Asia/Ho_Chi_Minh'
Push-Location $BackendRoot
try {
    & .\mvnw.cmd -o -B "-Dflyway.configFiles=$FlywayConfig" 'org.flywaydb:flyway-maven-plugin:12.4.0:info'
    if ($LASTEXITCODE -ne 0) { throw 'Flyway info failed against the verified TEST database.' }

    $HistoryExists = (& docker exec $Container psql -U postgres -d morphia3d_test -Atc "SELECT to_regclass('public.flyway_schema_history') IS NOT NULL;" 2>$null | Out-String).Trim()
    if ($LASTEXITCODE -ne 0) { throw 'Could not inspect Flyway history in TEST.' }
    $CurrentVersion = 0
    if ($HistoryExists -eq 't') {
        $VersionText = (& docker exec $Container psql -U postgres -d morphia3d_test -Atc "SELECT COALESCE(max(version::int), 0) FROM flyway_schema_history WHERE success;" 2>$null | Out-String).Trim()
        if ($LASTEXITCODE -ne 0) { throw 'Could not read current TEST schema version.' }
        $CurrentVersion = [int]$VersionText
    }

    # V15 assumes its NOLOGIN owner can create in public and reference the V1/V2 tables.
    # Apply migrations through V14 first on an empty database, then establish those narrow TEST-only rights.
    if ($CurrentVersion -lt 14) {
        & .\mvnw.cmd -o -B "-Dflyway.configFiles=$FlywayConfig" '-Dflyway.target=14' 'org.flywaydb:flyway-maven-plugin:12.4.0:migrate'
        if ($LASTEXITCODE -ne 0) { throw 'Flyway migration through V14 failed on the verified TEST database.' }
    }
    if ($CurrentVersion -lt 15) {
        $PrerequisiteGrants = @'
GRANT USAGE, CREATE ON SCHEMA public TO admin3d_owner;
GRANT REFERENCES ON TABLE public.model_3d, public.media_asset, public.materials, public.users TO admin3d_owner;
'@
        $PrerequisiteGrants | & docker exec -i $Container psql -U postgres -d morphia3d_test -v ON_ERROR_STOP=1
        if ($LASTEXITCODE -ne 0) { throw 'Could not grant the narrow TEST-only V15 owner prerequisites.' }
    }

    foreach ($Goal in @('migrate', 'validate', 'info')) {
        & .\mvnw.cmd -o -B "-Dflyway.configFiles=$FlywayConfig" "org.flywaydb:flyway-maven-plugin:12.4.0:$Goal"
        if ($LASTEXITCODE -ne 0) { throw "Flyway $Goal failed against the verified TEST database." }
    }
} finally { Pop-Location }

$History = (& docker exec $Container psql -U postgres -d morphia3d_test -Atc "SELECT max(version::int)::text || '|' || count(*) FILTER (WHERE success)::int || '|' || count(*) FILTER (WHERE NOT success)::int FROM flyway_schema_history;" 2>$null | Out-String).Trim()
if ($LASTEXITCODE -ne 0) { throw 'Could not read Flyway history from TEST.' }
$Parts = $History.Split('|')
if ($Parts.Count -ne 3 -or [int]$Parts[0] -ne $ExpectedVersion -or [int]$Parts[1] -ne $ExpectedVersion -or [int]$Parts[2] -ne 0) {
    throw "Flyway history mismatch: observed '$History'; expected latest $ExpectedVersion with every migration successful."
}

"DATABASE=morphia3d_test"
"FLYWAY_LATEST_VERSION=$($Parts[0])"
"SUCCESSFUL_MIGRATIONS=$($Parts[1])"
"FAILED_MIGRATIONS=$($Parts[2])"
