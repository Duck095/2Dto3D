$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$LocalRoot = 'D:\2Dto3D\.test-environment'
$AccountsFile = Join-Path $LocalRoot 'secrets\accounts.json'
$Container = '2dto3d-test-pg16'

& (Join-Path $PSScriptRoot 'Seed-TestData.ps1') -ValidateOnly | Out-Null
if (-not $?) { throw 'Persistent TEST target guard failed.' }
$InspectionModule = Join-Path $PSScriptRoot 'Test-DockerInspection.psm1'
Import-Module $InspectionModule -Force
$ContainerInfo = Get-TestDockerContainerInspection -Name $Container
$containerIdentity = '{0}|{1}|{2}|{3}' -f ([string]$ContainerInfo.State.Running).ToLowerInvariant(), $ContainerInfo.Config.Labels.'com.2dto3d.task', $ContainerInfo.Config.Labels.'com.2dto3d.environment', (ConvertTo-Json -InputObject @($ContainerInfo.Mounts) -Compress)
if ($containerIdentity -notmatch '^true\|SYS-DB-TEST-FOUNDATION-01\|test\|.*2dto3d-test-pg16-data') { throw 'Employee profile provisioning refused: TEST container identity did not verify.' }
$dbIdentity = (& docker exec $Container psql -X -q -U postgres -d morphia3d_test -Atc "SELECT current_database() || '|' || COALESCE(shobj_description((SELECT oid FROM pg_database WHERE datname=current_database()), 'pg_database'), '');" 2>$null | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or $dbIdentity -cne 'morphia3d_test|2Dto3D persistent TEST database; task SYS-DB-TEST-FOUNDATION-01') { throw 'Employee profile provisioning refused: TEST database marker did not verify.' }
$port = (& docker port $Container 5432/tcp 2>$null | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or $port -cne '127.0.0.1:55433') { throw 'Employee profile provisioning refused: TEST database port did not verify.' }
$accounts = Get-Content -LiteralPath $AccountsFile -Raw | ConvertFrom-Json
if ($accounts.admin.email -cne 'admin@2dto3d.test' -or $accounts.employee.email -cne 'employee@2dto3d.test') { throw 'Employee profile provisioning refused: local synthetic identity names did not verify.' }

$privilegeEvidence = (& docker exec $Container psql -X -q -U postgres -d morphia3d_test -Atc "SELECT has_table_privilege('app_runtime','staff_profiles','INSERT')::text || '|' || has_table_privilege('app_runtime','staff_profile_audit','INSERT')::text;" 2>$null | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or $privilegeEvidence -cne 'false|false') { throw 'TEST Employee API denial no longer matches the verified least-privilege contract; no SQL fixture was applied.' }

$sql = @'
BEGIN;
DO $employee_fixture$
DECLARE
    admin_id INTEGER;
    employee_id INTEGER;
    profile_id BIGINT;
    profile_count BIGINT;
    audit_created BIGINT;
    audit_activated BIGINT;
BEGIN
    SELECT user_id INTO admin_id FROM users
      WHERE email = 'admin@2dto3d.test' AND name = 'Synthetic TEST Admin'
        AND role = 'ADMIN' AND status = 'ACTIVE' FOR UPDATE;
    IF admin_id IS NULL THEN RAISE EXCEPTION 'Guarded synthetic TEST Admin identity missing'; END IF;

    SELECT user_id INTO employee_id FROM users
      WHERE email = 'employee@2dto3d.test' AND name = 'Synthetic TEST Employee'
        AND role = 'USER' AND status = 'ACTIVE' FOR UPDATE;
    IF employee_id IS NULL THEN RAISE EXCEPTION 'Guarded synthetic TEST Employee USER identity missing'; END IF;

    SELECT count(*) INTO profile_count FROM staff_profiles WHERE user_id = employee_id;
    IF profile_count > 1 THEN RAISE EXCEPTION 'Duplicate employee profiles exist'; END IF;
    IF profile_count = 1 THEN
        SELECT id INTO profile_id FROM staff_profiles WHERE user_id = employee_id;
        IF NOT EXISTS (
            SELECT 1 FROM staff_profiles
             WHERE id = profile_id AND employee_number = 'TEST-EMP-0001'
               AND department = 'TEST Operations' AND job_title = 'Synthetic Test Employee'
               AND joined_at = DATE '2026-01-01' AND status = 'ACTIVE'
               AND created_by = admin_id AND updated_by = admin_id
        ) THEN RAISE EXCEPTION 'Existing synthetic TEST Employee profile differs from fixture'; END IF;
        SELECT count(*) INTO audit_created FROM staff_profile_audit
          WHERE staff_profile_id = profile_id AND actor_user_id = admin_id AND action = 'CREATED'
            AND previous_status IS NULL AND new_status = 'PENDING'
            AND reason IS NULL AND previous_department IS NULL AND new_department = 'TEST Operations'
            AND previous_job_title IS NULL AND new_job_title = 'Synthetic Test Employee'
            AND previous_joined_at IS NULL AND new_joined_at = DATE '2026-01-01';
        SELECT count(*) INTO audit_activated FROM staff_profile_audit
          WHERE staff_profile_id = profile_id AND actor_user_id = admin_id AND action = 'STATUS_CHANGED'
            AND previous_status = 'PENDING' AND new_status = 'ACTIVE'
            AND reason = 'Activate synthetic TEST Employee fixture for isolated acceptance.'
            AND previous_department = 'TEST Operations' AND new_department = 'TEST Operations'
            AND previous_job_title = 'Synthetic Test Employee' AND new_job_title = 'Synthetic Test Employee'
            AND previous_joined_at = DATE '2026-01-01' AND new_joined_at = DATE '2026-01-01';
        IF audit_created <> 1 OR audit_activated <> 1 OR
           (SELECT count(*) FROM staff_profile_audit WHERE staff_profile_id = profile_id) <> 2 THEN
            RAISE EXCEPTION 'Existing profile audit evidence does not match the expected creation and activation sequence';
        END IF;
        RAISE NOTICE 'EMPLOYEE_PROFILE_REUSED';
    ELSE
        IF EXISTS (SELECT 1 FROM staff_profiles WHERE lower(employee_number) = lower('TEST-EMP-0001')) THEN
            RAISE EXCEPTION 'Synthetic TEST employee number is already assigned';
        END IF;
        INSERT INTO staff_profiles (user_id, employee_number, department, job_title, status, joined_at, created_by, updated_by, created_at, updated_at, version)
        VALUES (employee_id, 'TEST-EMP-0001', 'TEST Operations', 'Synthetic Test Employee', 'PENDING', DATE '2026-01-01', admin_id, admin_id, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)
        RETURNING id INTO profile_id;

        INSERT INTO staff_profile_audit (staff_profile_id, actor_user_id, action, reason, previous_status, new_status,
                previous_department, new_department, previous_job_title, new_job_title, previous_joined_at, new_joined_at, occurred_at)
        VALUES (profile_id, admin_id, 'CREATED', NULL, NULL, 'PENDING', NULL, 'TEST Operations', NULL,
                'Synthetic Test Employee', NULL, DATE '2026-01-01', CURRENT_TIMESTAMP);
        UPDATE staff_profiles SET status = 'ACTIVE', updated_by = admin_id,
                updated_at = CURRENT_TIMESTAMP, version = version + 1
          WHERE id = profile_id AND status = 'PENDING';
        IF NOT FOUND THEN RAISE EXCEPTION 'Synthetic TEST Employee activation transition failed'; END IF;
        INSERT INTO staff_profile_audit (staff_profile_id, actor_user_id, action, reason, previous_status, new_status,
                previous_department, new_department, previous_job_title, new_job_title, previous_joined_at, new_joined_at, occurred_at)
        VALUES (profile_id, admin_id, 'STATUS_CHANGED', 'Activate synthetic TEST Employee fixture for isolated acceptance.', 'PENDING', 'ACTIVE',
                'TEST Operations', 'TEST Operations', 'Synthetic Test Employee', 'Synthetic Test Employee', DATE '2026-01-01', DATE '2026-01-01', CURRENT_TIMESTAMP);
        RAISE NOTICE 'EMPLOYEE_PROFILE_INSERTED_WITH_AUDIT';
    END IF;
END
$employee_fixture$;
COMMIT;
'@
$start = [System.Diagnostics.ProcessStartInfo]::new()
$start.FileName = 'docker'
foreach ($arg in @('exec', '-i', $Container, 'psql', '-X', '-q', '-v', 'ON_ERROR_STOP=1', '-U', 'postgres', '-d', 'morphia3d_test')) { $start.ArgumentList.Add($arg) }
$start.UseShellExecute = $false
$start.CreateNoWindow = $true
$start.RedirectStandardInput = $true
$start.RedirectStandardOutput = $true
$start.RedirectStandardError = $true
$process = [System.Diagnostics.Process]::new()
$process.StartInfo = $start
[void]$process.Start()
$process.StandardInput.Write($sql)
$process.StandardInput.Close()
$stdout = $process.StandardOutput.ReadToEnd()
$stderr = $process.StandardError.ReadToEnd()
$process.WaitForExit()
$output = $stdout + "`n" + $stderr
if ($process.ExitCode -ne 0 -or $output -notmatch 'EMPLOYEE_PROFILE_(INSERTED_WITH_AUDIT|REUSED)') { throw 'Guarded TEST Employee fixture SQL failed; raw database output was withheld.' }
$result = $Matches[0]
"EMPLOYEE_PROFILE_FIXTURE=$result"
"EMPLOYEE_USER_ROLE=USER_UNCHANGED"
"EMPLOYEE_AUDIT=CREATED_AND_ACTIVATED"
"APP_RUNTIME_PRIVILEGES=UNCHANGED"
