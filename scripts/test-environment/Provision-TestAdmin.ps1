param()

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$LocalRoot = 'D:\2Dto3D\.test-environment'
$Secrets = Join-Path $LocalRoot 'secrets'
$AccountsFile = Join-Path $Secrets 'accounts.json'
$Container = '2dto3d-test-pg16'
$Database = 'morphia3d_test'
$ToolRoot = Join-Path $LocalRoot 'tools'
$JavaSource = Join-Path $ToolRoot 'BCryptFromStdin.java'
$Classes = Join-Path $ToolRoot 'classes'

function New-TestPassword {
    $bytes = [byte[]]::new(36)
    [System.Security.Cryptography.RandomNumberGenerator]::Fill($bytes)
    return [Convert]::ToBase64String($bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_')
}

function Write-PrivateJson([string] $Path, [object] $Value) {
    $json = ConvertTo-Json -InputObject $Value -Depth 8
    [System.IO.File]::WriteAllText($Path, $json, [System.Text.UTF8Encoding]::new($false))
}

function Protect-TestAccountsFile([string] $Path, [string[]] $AllowedSids) {
    $fileAcl = Get-Acl -LiteralPath $Path
    $fileRules = @($fileAcl.Access | ForEach-Object {
        [pscustomobject]@{
            Sid = $_.IdentityReference.Translate([System.Security.Principal.SecurityIdentifier]).Value
            Rights = $_.FileSystemRights
        }
    })
    if (@($fileRules | Where-Object { $_.Sid -notin $AllowedSids -or $_.Rights -ne [System.Security.AccessControl.FileSystemRights]::FullControl }).Count -gt 0) {
        throw 'Admin provisioning refused: TEST accounts file has an unexpected access rule.'
    }
    if (-not $fileAcl.AreAccessRulesProtected) {
        $fileAcl.SetAccessRuleProtection($true, $true)
        Set-Acl -LiteralPath $Path -AclObject $fileAcl
    }
    $verifiedAcl = Get-Acl -LiteralPath $Path
    $verifiedRules = @($verifiedAcl.Access | ForEach-Object { $_.IdentityReference.Translate([System.Security.Principal.SecurityIdentifier]).Value })
    if (-not $verifiedAcl.AreAccessRulesProtected -or @($verifiedRules | Where-Object { $_ -notin $AllowedSids }).Count -gt 0 -or @($AllowedSids | Where-Object { $_ -notin $verifiedRules }).Count -gt 0) {
        throw 'Admin provisioning refused: TEST accounts file ACL could not be restricted to the current user and SYSTEM.'
    }
}

function Get-TestBcryptHash([string] $Password) {
    $cryptoJar = Join-Path $env:USERPROFILE '.m2\repository\org\springframework\security\spring-security-crypto\7.1.0\spring-security-crypto-7.1.0.jar'
    $coreJar = Join-Path $env:USERPROFILE '.m2\repository\org\springframework\spring-core\7.0.8\spring-core-7.0.8.jar'
    $loggingJar = Join-Path $env:USERPROFILE '.m2\repository\commons-logging\commons-logging\1.3.5\commons-logging-1.3.5.jar'
    if (-not (Test-Path $cryptoJar) -or -not (Test-Path $coreJar) -or -not (Test-Path $loggingJar) -or -not (Test-Path $JavaSource)) { throw 'Required local BCrypt helper dependencies are missing.' }
    New-Item -ItemType Directory -Force -Path $Classes | Out-Null
    $classPath = "$cryptoJar;$coreJar;$loggingJar"
    $compile = Start-Process -FilePath 'javac' -ArgumentList @('-cp', $classPath, '-d', $Classes, $JavaSource) -NoNewWindow -Wait -PassThru -RedirectStandardOutput (Join-Path $ToolRoot 'javac.stdout') -RedirectStandardError (Join-Path $ToolRoot 'javac.stderr')
    if ($compile.ExitCode -ne 0) { throw 'BCrypt helper compilation failed.' }
    $start = [System.Diagnostics.ProcessStartInfo]::new()
    $start.FileName = 'java'
    $start.ArgumentList.Add('-cp')
    $start.ArgumentList.Add("$Classes;$classPath")
    $start.ArgumentList.Add('BCryptFromStdin')
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardInput = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    $process = [System.Diagnostics.Process]::new()
    $process.StartInfo = $start
    [void]$process.Start()
    $process.StandardInput.WriteLine($Password)
    $process.StandardInput.Close()
    $hash = $process.StandardOutput.ReadToEnd().Trim()
    $errorText = $process.StandardError.ReadToEnd()
    $process.WaitForExit()
    if ($process.ExitCode -ne 0 -or $hash -notmatch '^\$2a\$10\$[./A-Za-z0-9]{53}$') { throw 'BCrypt helper did not return a valid Spring BCrypt hash.' }
    return $hash
}

function Invoke-TestPsql([string] $Sql) {
    $start = [System.Diagnostics.ProcessStartInfo]::new()
    $start.FileName = 'docker'
    foreach ($arg in @('exec', '-i', $Container, 'psql', '-X', '-q', '-v', 'ON_ERROR_STOP=1', '-U', 'postgres', '-d', $Database)) { $start.ArgumentList.Add($arg) }
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardInput = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    $process = [System.Diagnostics.Process]::new()
    $process.StartInfo = $start
    [void]$process.Start()
    $process.StandardInput.Write($Sql)
    $process.StandardInput.Close()
    $stdout = $process.StandardOutput.ReadToEnd()
    $stderr = $process.StandardError.ReadToEnd()
    $process.WaitForExit()
    $combinedOutput = $stdout + "`n" + $stderr
    if ($process.ExitCode -ne 0 -or $combinedOutput -notmatch 'ADMIN_TEST_(INSERTED|REUSED)') { throw 'Guarded TEST Admin provisioning SQL failed; raw database output was withheld.' }
    return $Matches[0]
}

# Reuse the full backend, datasource, container, volume, marker, port, and provider guard.
& (Join-Path $PSScriptRoot 'Seed-TestData.ps1') -ValidateOnly | Out-Null
if (-not $?) { throw 'Persistent TEST target guard failed.' }
$InspectionModule = Join-Path $PSScriptRoot 'Test-DockerInspection.psm1'
Import-Module $InspectionModule -Force
$ContainerInfo = Get-TestDockerContainerInspection -Name $Container
$containerIdentity = '{0}|{1}|{2}|{3}' -f ([string]$ContainerInfo.State.Running).ToLowerInvariant(), $ContainerInfo.Config.Labels.'com.2dto3d.task', $ContainerInfo.Config.Labels.'com.2dto3d.environment', (ConvertTo-Json -InputObject @($ContainerInfo.Mounts) -Compress)
if ($containerIdentity -notmatch '^true\|SYS-DB-TEST-FOUNDATION-01\|test\|.*2dto3d-test-pg16-data') { throw 'Admin provisioning refused: TEST container identity did not verify.' }
$dbIdentity = (& docker exec $Container psql -X -q -U postgres -d $Database -Atc "SELECT current_database() || '|' || COALESCE(shobj_description((SELECT oid FROM pg_database WHERE datname=current_database()), 'pg_database'), '');" 2>$null | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or $dbIdentity -cne 'morphia3d_test|2Dto3D persistent TEST database; task SYS-DB-TEST-FOUNDATION-01') { throw 'Admin provisioning refused: TEST database marker did not verify.' }
$port = (& docker port $Container 5432/tcp 2>$null | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or $port -cne '127.0.0.1:55433') { throw 'Admin provisioning refused: TEST database port did not verify.' }

$acl = Get-Acl -LiteralPath $Secrets
$currentSid = [System.Security.Principal.WindowsIdentity]::GetCurrent().User.Value
$allowedSids = @($currentSid, 'S-1-5-18')
$unexpectedAcl = @($acl.Access | Where-Object { $_.IsInherited -or $_.IdentityReference.Translate([System.Security.Principal.SecurityIdentifier]).Value -notin $allowedSids -or $_.FileSystemRights -ne [System.Security.AccessControl.FileSystemRights]::FullControl })
if (-not $acl.AreAccessRulesProtected -or $unexpectedAcl.Count -gt 0) { throw 'Admin provisioning refused: local TEST secrets ACL is not restricted.' }
Protect-TestAccountsFile -Path $AccountsFile -AllowedSids $allowedSids
$accounts = Get-Content -LiteralPath $AccountsFile -Raw | ConvertFrom-Json
if ($accounts.admin -is [string]) {
    $accounts.admin = [ordered]@{ email = 'admin@2dto3d.test'; password = (New-TestPassword) }
    Write-PrivateJson $AccountsFile $accounts
}
if ($accounts.admin.email -cne 'admin@2dto3d.test' -or [string]::IsNullOrWhiteSpace([string]$accounts.admin.password) -or [string]$accounts.admin.password -match '[\r\n]') { throw 'Admin provisioning refused: local TEST Admin credential record is invalid.' }

$passwordHash = Get-TestBcryptHash ([string]$accounts.admin.password)
$escapedHash = $passwordHash.Replace("'", "''")
$sql = @"
BEGIN;
DO `$bootstrap`$
DECLARE existing users%ROWTYPE;
BEGIN
    SELECT * INTO existing FROM users WHERE email = 'admin@2dto3d.test' FOR UPDATE;
    IF FOUND THEN
        IF existing.name <> 'Synthetic TEST Admin' OR existing.role <> 'ADMIN' OR existing.status <> 'ACTIVE' THEN
            RAISE EXCEPTION 'Existing TEST Admin identity does not match the guarded contract';
        END IF;
        RAISE NOTICE 'ADMIN_TEST_REUSED';
    ELSE
        INSERT INTO users (name, email, password, role, status)
        VALUES ('Synthetic TEST Admin', 'admin@2dto3d.test', '$escapedHash', 'ADMIN', 'ACTIVE');
        RAISE NOTICE 'ADMIN_TEST_INSERTED';
    END IF;
END
`$bootstrap`$;
COMMIT;
"@
$result = Invoke-TestPsql $sql
try {
    $login = Invoke-RestMethod -Uri 'http://127.0.0.1:8081/api/auth/login' -Method Post -ContentType 'application/json' -Body (@{ email = [string]$accounts.admin.email; password = [string]$accounts.admin.password } | ConvertTo-Json -Compress) -TimeoutSec 10
} catch { throw 'Admin row is present but the local TEST Admin credentials did not authenticate; the script did not modify its password.' }
if ($login.role -cne 'ADMIN' -or $login.status -cne 'ACTIVE' -or [string]::IsNullOrWhiteSpace([string]$login.token)) { throw 'TEST Admin login did not return the expected ADMIN/ACTIVE contract.' }
"ADMIN_TEST=$result"
"ADMIN_TEST_ROLE_STATUS=ADMIN/ACTIVE"
"ADMIN_TEST_LOGIN=PASS"
"ADMIN_TEST_RERUN_POLICY=CREATE_ONCE_NEVER_UPDATE_PASSWORD_OR_ROLE"
