$ErrorActionPreference = 'Stop'

$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$LocalRoot = 'D:\2Dto3D\.test-environment'
$Secrets = Join-Path $LocalRoot 'secrets'
$ComposeFile = Join-Path $RepoRoot 'ops\test-environment\compose.yaml'
$ComposeEnv = Join-Path $Secrets 'compose.env'
$DatabaseEnv = Join-Path $Secrets 'database.env'
$RuntimeEnv = Join-Path $Secrets 'runtime.env'
$FlywayConfig = Join-Path $Secrets 'flyway.test.conf'
$AccountsFile = Join-Path $Secrets 'accounts.json'

function New-RandomHex([int] $ByteCount = 32) {
    $Bytes = New-Object byte[] $ByteCount
    [System.Security.Cryptography.RandomNumberGenerator]::Fill($Bytes)
    return [Convert]::ToHexString($Bytes).ToLowerInvariant()
}

function Write-PrivateFile([string] $Path, [string] $Content) {
    $Utf8NoBom = [System.Text.UTF8Encoding]::new($false)
    [System.IO.File]::WriteAllText($Path, $Content, $Utf8NoBom)
}

$SecretsExisted = Test-Path -LiteralPath $Secrets
if (-not (Test-Path -LiteralPath $ComposeFile)) { throw "TEST compose file missing: $ComposeFile" }
New-Item -ItemType Directory -Force -Path $LocalRoot, $Secrets, (Join-Path $LocalRoot 'config'), (Join-Path $LocalRoot 'design-artifacts'), (Join-Path $LocalRoot 'media'), (Join-Path $LocalRoot 'fixtures'), (Join-Path $LocalRoot 'evidence'), (Join-Path $LocalRoot 'logs'), (Join-Path $LocalRoot 'backend-build') | Out-Null

$CurrentSid = [System.Security.Principal.WindowsIdentity]::GetCurrent().User
$SystemSid = [System.Security.Principal.SecurityIdentifier]::new('S-1-5-18')
if (-not $SecretsExisted) {
    $DirectoryAcl = [System.Security.AccessControl.DirectorySecurity]::new()
    $DirectoryAcl.SetOwner($CurrentSid)
    $DirectoryAcl.SetAccessRuleProtection($true, $false)
    foreach ($Sid in @($CurrentSid, $SystemSid)) {
        $Rule = [System.Security.AccessControl.FileSystemAccessRule]::new($Sid, 'FullControl', 'ContainerInherit,ObjectInherit', 'None', 'Allow')
        [void] $DirectoryAcl.AddAccessRule($Rule)
    }
    Set-Acl -LiteralPath $Secrets -AclObject $DirectoryAcl
} else {
    $CurrentAcl = Get-Acl -LiteralPath $Secrets
    $AllowedSids = @($CurrentSid.Value, $SystemSid.Value)
    $UnexpectedAcl = @($CurrentAcl.Access | Where-Object { $_.IsInherited -or $_.IdentityReference.Translate([System.Security.Principal.SecurityIdentifier]).Value -notin $AllowedSids -or $_.FileSystemRights -ne [System.Security.AccessControl.FileSystemRights]::FullControl })
    if (-not $CurrentAcl.AreAccessRulesProtected -or $UnexpectedAcl.Count -gt 0) { throw 'Existing TEST secrets directory ACL is not restricted to the current user and SYSTEM; no secrets were changed.' }
}

$Required = @($ComposeEnv, $DatabaseEnv, $RuntimeEnv, $FlywayConfig, $AccountsFile, (Join-Path $Secrets 'postgres-admin-password.txt'))
$Existing = @($Required | Where-Object { Test-Path -LiteralPath $_ }).Count
if ($Existing -gt 0 -and $Existing -lt $Required.Count) {
    throw 'TEST secret/config set is incomplete. Preserve it and review the missing files before retrying; no secret was replaced.'
}

if ($Existing -eq 0) {
    $AdminPassword = New-RandomHex
    $MigratorPassword = New-RandomHex
    $RuntimePassword = New-RandomHex
    $ProviderAdminPassword = New-RandomHex
    $JwtSecret = New-RandomHex 48
    $CustomerAPassword = New-RandomHex
    $CustomerBPassword = New-RandomHex

    Write-PrivateFile (Join-Path $Secrets 'postgres-admin-password.txt') $AdminPassword
    Write-PrivateFile $ComposeEnv @"
TEST_ENV_ROOT=D:/2Dto3D/.test-environment
TEST_DB_PORT=55433
"@
    Write-PrivateFile $DatabaseEnv @"
TEST_MIGRATOR_PASSWORD=$MigratorPassword
TEST_RUNTIME_PASSWORD=$RuntimePassword
TEST_PROVIDER_ADMIN_PASSWORD=$ProviderAdminPassword
"@
    Write-PrivateFile $RuntimeEnv @"
QA_DB_URL=jdbc:postgresql://127.0.0.1:55433/morphia3d_test
QA_DB_USERNAME=app_runtime
QA_DB_PASSWORD=$RuntimePassword
AI_PROVIDER_ADMIN_DB_ENABLED=true
AI_PROVIDER_ADMIN_DB_URL=jdbc:postgresql://127.0.0.1:55433/morphia3d_test
AI_PROVIDER_ADMIN_DB_USERNAME=ai_provider_admin
AI_PROVIDER_ADMIN_DB_PASSWORD=$ProviderAdminPassword
JWT_SECRET=$JwtSecret
TEST_BACKEND_PORT=8081
TEST_ARTIFACT_ROOT=D:/2Dto3D/.test-environment/design-artifacts
APP_QA_MEDIA_LIVE_ENABLED=false
QA_MEDIA_LIVE_APPROVED=false
"@
    Write-PrivateFile $FlywayConfig @"
flyway.url=jdbc:postgresql://127.0.0.1:55433/morphia3d_test
flyway.user=test_migrator
flyway.password=$MigratorPassword
flyway.locations=filesystem:$($RepoRoot.Replace('\','/'))/2Dto3D_BE/src/main/resources/db/migration
flyway.baselineOnMigrate=false
flyway.cleanDisabled=true
flyway.validateOnMigrate=true
flyway.outOfOrder=false
flyway.createSchemas=false
flyway.connectRetries=3
"@
    $Accounts = [ordered]@{
        purpose = 'TEST_ONLY customer accounts; not production identities'
        customerA = [ordered]@{ email = 'customer-a@2dto3d.test'; password = $CustomerAPassword }
        customerB = [ordered]@{ email = 'customer-b@2dto3d.test'; password = $CustomerBPassword }
        admin = 'Not provisioned: use only an approved bootstrap contract; no role bypass is permitted.'
        employee = 'Not provisioned: requires the approved staff creation flow.'
    }
    Write-PrivateFile $AccountsFile ($Accounts | ConvertTo-Json -Depth 5)
}

$QaOverrides = Join-Path $LocalRoot 'config\application-qa.properties'
if (-not (Test-Path -LiteralPath $QaOverrides)) {
    Write-PrivateFile $QaOverrides @'
server.port=8081
spring.jpa.hibernate.ddl-auto=validate
spring.flyway.enabled=false
app.features.ai.enabled=false
app.features.quote.enabled=false
app.features.cart.enabled=false
app.features.order.enabled=false
app.features.checkout.enabled=false
app.features.payment.enabled=false
app.features.admin-product-snapshot-upload.enabled=false
ai-studio.providers.gpt-image.enabled=false
ai-studio.providers.meshy.enabled=false
app.design.worker.enabled=false
ai-studio.artifacts.backend=filesystem
ai-studio.artifacts.root=${TEST_ARTIFACT_ROOT}
app.qa-media.live-enabled=false
app.qa-media.live-approved=false
jwt.secret=${JWT_SECRET}
media.lifecycle.reconciliation-enabled=false
'@
}

$PersistentTestOverrides = Join-Path $LocalRoot 'config\application-persistent-test.properties'
if (-not (Test-Path -LiteralPath $PersistentTestOverrides)) {
    Write-PrivateFile $PersistentTestOverrides @'
server.address=127.0.0.1
server.port=${TEST_BACKEND_PORT:8081}
jwt.secret=${JWT_SECRET}
ai-studio.artifacts.root=${TEST_ARTIFACT_ROOT}
'@
}

if (-not (Get-Command docker -ErrorAction SilentlyContinue)) { throw 'Docker CLI is unavailable.' }
& docker compose --project-name 2dto3d-test-environment --file $ComposeFile --env-file $ComposeEnv config --quiet
if ($LASTEXITCODE -ne 0) { throw 'Docker Compose validation failed.' }

$Container = '2dto3d-test-pg16'
$Volume = '2dto3d-test-pg16-data'
$InspectionModule = Join-Path $PSScriptRoot 'Test-DockerInspection.psm1'
Import-Module $InspectionModule -Force
$ExistingContainer = (& docker inspect $Container 2>$null | Out-String).Trim()
$ExistingContainerExitCode = $LASTEXITCODE
if ($ExistingContainerExitCode -eq 0 -and $ExistingContainer) {
    $ExistingContainerInfo = Get-TestDockerContainerInspection -Name $Container
    $Ownership = '{0}|{1}|{2}' -f $ExistingContainerInfo.Config.Labels.'com.2dto3d.task', $ExistingContainerInfo.Config.Labels.'com.2dto3d.environment', (ConvertTo-Json -InputObject @($ExistingContainerInfo.Mounts) -Compress)
    if ($Ownership -notmatch '^SYS-DB-TEST-FOUNDATION-01\|test\|.*2dto3d-test-pg16-data') {
        throw 'Container name is occupied by a resource without the expected TEST ownership labels and volume. It was not changed.'
    }
} else {
    $NamedVolume = (& docker volume inspect $Volume 2>$null | Out-String).Trim()
    if ($LASTEXITCODE -eq 0 -and $NamedVolume) { throw 'The TEST volume name exists without its verified TEST container. It was not reused.' }
    $PortUse = Get-NetTCPConnection -State Listen -LocalPort 55433 -ErrorAction SilentlyContinue
    if ($PortUse) { throw 'Port 55433 is occupied; TEST container was not started.' }
}

& docker compose --project-name 2dto3d-test-environment --file $ComposeFile --env-file $ComposeEnv up -d --pull never
if ($LASTEXITCODE -ne 0) { throw 'TEST PostgreSQL container failed to start.' }

$Deadline = (Get-Date).AddSeconds(90)
do {
    $Health = (& docker inspect --format '{{.State.Health.Status}}' $Container 2>$null | Out-String).Trim()
    if ($Health -eq 'healthy') { break }
    if ((Get-Date) -ge $Deadline) { throw "TEST PostgreSQL health check timed out; current state: $Health" }
    Start-Sleep -Seconds 3
} while ($true)

"TEST_CONTAINER=$Container"
"TEST_PORT=127.0.0.1:55433"
"TEST_VOLUME=$Volume"
"TEST_ENV_ROOT=$LocalRoot"
"HEALTH=$Health"
