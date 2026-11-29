$ErrorActionPreference = 'Stop'

$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$LocalRoot = 'D:\2Dto3D\.test-environment'
$Secrets = Join-Path $LocalRoot 'secrets'
$ComposeEnv = Join-Path $Secrets 'compose.env'
$DatabaseEnv = Join-Path $Secrets 'database.env'
$ComposeFile = Join-Path $RepoRoot 'ops\test-environment\compose.yaml'
$Container = '2dto3d-test-pg16'
$ExpectedMarker = '2Dto3D persistent TEST database; task SYS-DB-TEST-FOUNDATION-01'
$InspectionModule = Join-Path $PSScriptRoot 'Test-DockerInspection.psm1'
Import-Module $InspectionModule -Force

if (-not (Test-Path -LiteralPath $DatabaseEnv)) { throw 'Run Initialize-TestEnvironment.ps1 first.' }
$ContainerInfo = Get-TestDockerContainerInspection -Name $Container
$Labels = '{0}|{1}|{2}' -f $ContainerInfo.Config.Labels.'com.2dto3d.task', $ContainerInfo.Config.Labels.'com.2dto3d.environment', (ConvertTo-Json -InputObject @($ContainerInfo.Mounts) -Compress)
if ($Labels -notmatch '^SYS-DB-TEST-FOUNDATION-01\|test\|.*2dto3d-test-pg16-data') {
    throw 'Database target does not have the expected TEST container, ownership labels, and volume. No SQL was sent.'
}

$Existing = (& docker exec $Container psql -U postgres -d postgres -Atc "SELECT pg_get_userbyid(datdba) || '|' || COALESCE(shobj_description(oid, 'pg_database'), '') FROM pg_database WHERE datname='morphia3d_test';" 2>$null | Out-String).Trim()
if ($LASTEXITCODE -ne 0) { throw 'Could not verify the TEST database catalog.' }
if ($Existing -and $Existing -ne "test_migrator|$ExpectedMarker") {
    throw 'morphia3d_test already exists without the expected TEST owner and marker. It was not changed.'
}

$Bootstrap = @'
\set ON_ERROR_STOP on
\getenv migrator_password TEST_MIGRATOR_PASSWORD
\getenv runtime_password TEST_RUNTIME_PASSWORD
\getenv provider_admin_password TEST_PROVIDER_ADMIN_PASSWORD

SELECT 'CREATE ROLE test_migrator' WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname='test_migrator') \gexec
ALTER ROLE test_migrator LOGIN NOINHERIT NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD :'migrator_password';

SELECT 'CREATE ROLE app_runtime' WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname='app_runtime') \gexec
ALTER ROLE app_runtime LOGIN INHERIT NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD :'runtime_password';

SELECT 'CREATE ROLE ai_provider_admin' WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname='ai_provider_admin') \gexec
ALTER ROLE ai_provider_admin LOGIN NOINHERIT NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD :'provider_admin_password';

SELECT 'CREATE ROLE payos_trust_owner' WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname='payos_trust_owner') \gexec
ALTER ROLE payos_trust_owner NOLOGIN NOINHERIT NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;
SELECT 'CREATE ROLE admin3d_owner' WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname='admin3d_owner') \gexec
ALTER ROLE admin3d_owner NOLOGIN NOINHERIT NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;
SELECT 'CREATE ROLE admin3d_lock_owner' WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname='admin3d_lock_owner') \gexec
ALTER ROLE admin3d_lock_owner NOLOGIN NOINHERIT NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;
SELECT 'CREATE ROLE admin3d_command_owner' WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname='admin3d_command_owner') \gexec
ALTER ROLE admin3d_command_owner NOLOGIN NOINHERIT NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;
SELECT 'CREATE ROLE ai_provider_control_owner' WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname='ai_provider_control_owner') \gexec
ALTER ROLE ai_provider_control_owner NOLOGIN NOINHERIT NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;

GRANT payos_trust_owner, admin3d_owner, admin3d_lock_owner, admin3d_command_owner, ai_provider_control_owner TO test_migrator WITH ADMIN OPTION;
SELECT format('CREATE DATABASE %I OWNER %I TEMPLATE template0', 'morphia3d_test', 'test_migrator')
WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname='morphia3d_test') \gexec
SELECT format('COMMENT ON DATABASE %I IS %L', 'morphia3d_test', '2Dto3D persistent TEST database; task SYS-DB-TEST-FOUNDATION-01') \gexec

SELECT rolname, rolcanlogin, rolsuper, rolcreatedb, rolcreaterole, rolinherit, rolbypassrls
FROM pg_roles WHERE rolname IN ('test_migrator','app_runtime','ai_provider_admin','payos_trust_owner','admin3d_owner','admin3d_lock_owner','admin3d_command_owner')
ORDER BY rolname;
'@
$Bootstrap | & docker exec -i --env-file $DatabaseEnv $Container psql -U postgres -d postgres -v ON_ERROR_STOP=1
if ($LASTEXITCODE -ne 0) { throw 'TEST role/database provisioning failed. Do not use this instance until reviewed.' }

$Verified = (& docker exec $Container psql -U postgres -d postgres -Atc "SELECT pg_get_userbyid(datdba) || '|' || COALESCE(shobj_description(oid, 'pg_database'), '') FROM pg_database WHERE datname='morphia3d_test';" 2>$null | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or $Verified -ne "test_migrator|$ExpectedMarker") { throw 'Post-provision TEST identity/marker verification failed.' }
$RuntimeMembership = (& docker exec $Container psql -U postgres -d postgres -Atc "SELECT pg_has_role('app_runtime','admin3d_command_owner','MEMBER') OR pg_has_role('app_runtime','admin3d_owner','MEMBER') OR pg_has_role('app_runtime','admin3d_lock_owner','MEMBER') OR pg_has_role('app_runtime','payos_trust_owner','MEMBER') OR pg_has_role('app_runtime','ai_provider_control_owner','MEMBER');" 2>$null | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or $RuntimeMembership -ne 'f') { throw 'Runtime role has unexpected owner-role membership.' }

"TEST_DATABASE=morphia3d_test"
"DATABASE_OWNER=test_migrator"
"RUNTIME_ROLE=app_runtime"
"RUNTIME_OWNER_ROLE_MEMBERSHIP=$RuntimeMembership"
