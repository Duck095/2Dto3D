[CmdletBinding()]
param(
    [switch]$EnableGptImageCapability,
    [switch]$EnableMeshyCapability
)

function Invoke-TestBackendStart {
    param(
        [switch]$EnableGptImageCapability,
        [switch]$EnableMeshyCapability
    )
    $ErrorActionPreference = 'Stop'
    $OriginalEnvironment = @{}
    foreach ($Variable in Get-ChildItem Env:) { $OriginalEnvironment[$Variable.Name] = $Variable.Value }
    try {
$LocalRoot = 'D:\2Dto3D\.test-environment'
$Secrets = Join-Path $LocalRoot 'secrets'
$RuntimeEnv = Join-Path $Secrets 'runtime.env'
$OpenAiKeyFile = Join-Path $Secrets 'openai-api-key.txt'
$MeshyKeyFile = Join-Path $Secrets 'meshy-api-key.txt'
$ModeFile = Join-Path $Secrets 'backend-test-mode.txt'
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$PersistentTestProperties = Join-Path $RepoRoot '2Dto3D_BE\src\main\resources\application-persistent-test.properties'
$LocalPersistentTestProperties = Join-Path $LocalRoot 'config\application-persistent-test.properties'
$Jar = Join-Path $LocalRoot 'backend-build\morphia-3d-0.0.1-SNAPSHOT.jar'
$PidFile = Join-Path $Secrets 'backend-test.pid'
$ListenerPidFile = Join-Path $Secrets 'backend-test-listener.pid'
$Logs = Join-Path $LocalRoot 'logs'
$InspectionModule = Join-Path $PSScriptRoot 'Test-DockerInspection.psm1'
Import-Module $InspectionModule -Force

if (-not (Test-Path -LiteralPath $RuntimeEnv)) { throw 'Run Initialize-TestEnvironment.ps1 first.' }
if (-not (Test-Path -LiteralPath $Jar)) { throw 'Run Build-TestBackend.ps1 first.' }
$ContainerInspection = Get-TestDockerContainerInspection -Name '2dto3d-test-pg16'
$ContainerRunning = [bool]$ContainerInspection.State.Running
$ContainerLabels = '{0}|{1}' -f $ContainerInspection.Config.Labels.'com.2dto3d.task', $ContainerInspection.Config.Labels.'com.2dto3d.environment'
$ContainerMounts = @($ContainerInspection.Mounts)
$DatabasePort = (& docker port 2dto3d-test-pg16 5432/tcp 2>$null | Out-String).Trim()
$DatabasePortExitCode = $LASTEXITCODE
$ContainerVerified = $DatabasePortExitCode -eq 0 -and $ContainerRunning `
    -and $ContainerLabels -eq 'SYS-DB-TEST-FOUNDATION-01|test' `
    -and [bool]($ContainerMounts | Where-Object { $_.Type -eq 'volume' -and $_.Name -eq '2dto3d-test-pg16-data' }) `
    -and $DatabasePort -eq '127.0.0.1:55433'
if (-not $ContainerVerified) {
    throw 'TEST backend start refused: TEST container, volume, ownership labels, or bound port did not verify.'
}
$DbMarker = (& docker exec 2dto3d-test-pg16 psql -U postgres -d postgres -Atc "SELECT COALESCE(shobj_description(oid, 'pg_database'), '') FROM pg_database WHERE datname='morphia3d_test';" 2>$null | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or $DbMarker -ne '2Dto3D persistent TEST database; task SYS-DB-TEST-FOUNDATION-01') { throw 'TEST backend start refused: database identity was not verified.' }
if (-not (Test-Path -LiteralPath $PersistentTestProperties) -or -not (Test-Path -LiteralPath $LocalPersistentTestProperties)) {
    throw 'Persistent TEST profile properties are missing; no fallback profile will be used.'
}
foreach ($Line in Get-Content -LiteralPath $RuntimeEnv) {
    if ($Line -match '^([A-Za-z_][A-Za-z0-9_]*)=(.*)$') { Set-Item -Path "Env:$($Matches[1])" -Value $Matches[2] }
}
if ($env:QA_DB_URL -cne 'jdbc:postgresql://127.0.0.1:55433/morphia3d_test' `
        -or $env:QA_DB_USERNAME -cne 'app_runtime' -or [string]::IsNullOrWhiteSpace($env:QA_DB_PASSWORD)) {
    throw 'TEST backend start refused: runtime datasource is not the isolated morphia3d_test target.'
}
if ($env:AI_PROVIDER_ADMIN_DB_ENABLED -cne 'true' `
        -or $env:AI_PROVIDER_ADMIN_DB_URL -cne 'jdbc:postgresql://127.0.0.1:55433/morphia3d_test' `
        -or $env:AI_PROVIDER_ADMIN_DB_USERNAME -cne 'ai_provider_admin' `
        -or [string]::IsNullOrWhiteSpace($env:AI_PROVIDER_ADMIN_DB_PASSWORD)) {
    throw 'TEST backend start refused: privileged provider datasource is not isolated or configured.'
}
if ($env:TEST_BACKEND_PORT -cne '8081' -or [string]::IsNullOrWhiteSpace($env:TEST_ARTIFACT_ROOT) `
        -or -not [System.IO.Path]::IsPathRooted($env:TEST_ARTIFACT_ROOT)) {
    throw 'TEST backend start refused: port or absolute artifact root did not verify.'
}
$ExpectedArtifactRoot = [System.IO.Path]::GetFullPath((Join-Path $LocalRoot 'design-artifacts'))
$ConfiguredArtifactRoot = [System.IO.Path]::GetFullPath($env:TEST_ARTIFACT_ROOT)
if (-not $ConfiguredArtifactRoot.Equals($ExpectedArtifactRoot, [System.StringComparison]::OrdinalIgnoreCase)) {
    throw 'TEST backend start refused: artifact root is outside the isolated TEST directory.'
}

if (Test-Path -LiteralPath $PidFile) {
    $SavedPid = [int](Get-Content -LiteralPath $PidFile -Raw).Trim()
    $Existing = Get-CimInstance Win32_Process -Filter "ProcessId = $SavedPid" -ErrorAction SilentlyContinue
    if ($Existing) {
        if ($Existing.CommandLine -notmatch 'morphia-3d-0\.0\.1-SNAPSHOT\.jar' -or $Existing.CommandLine -notmatch 'spring\.profiles\.active=persistent-test' -or $Existing.CommandLine -notmatch 'spring\.config\.additional-location' -or $Existing.CommandLine -notmatch '8081') {
            throw 'Saved PID belongs to a process that does not match the TEST backend identity; it was not changed.'
        }
        $ListenerPid = (Get-NetTCPConnection -State Listen -LocalPort 8081 -ErrorAction SilentlyContinue |
                Select-Object -First 1 -ExpandProperty OwningProcess)
        $Listener = if ($ListenerPid) { Get-CimInstance Win32_Process -Filter "ProcessId = $ListenerPid" -ErrorAction SilentlyContinue }
        $ExistingListenerValid = $null -ne $Listener -and $Listener.ParentProcessId -eq $SavedPid `
            -and $Listener.CommandLine -match 'morphia-3d-0\.0\.1-SNAPSHOT\.jar' `
            -and $Listener.CommandLine -match 'spring\.profiles\.active=persistent-test'
        if (-not $ExistingListenerValid) {
            throw 'Saved TEST backend process does not own the verified 8081 listener; no process was changed.'
        }
        $RequestedMode = if ($EnableGptImageCapability -and $EnableMeshyCapability) { 'provider-capabilities' }
            elseif ($EnableGptImageCapability) { 'gpt-image-capability' }
            elseif ($EnableMeshyCapability) { 'meshy-capability' }
            else { 'standard' }
        $RunningMode = if (Test-Path -LiteralPath $ModeFile) { (Get-Content -LiteralPath $ModeFile -Raw).Trim() } else { 'unknown' }
        if ($RunningMode -ne $RequestedMode) {
            throw 'TEST backend is already running in a different mode; stop it before changing provider activation.'
        }
        [System.IO.File]::WriteAllText($ListenerPidFile, [string]$ListenerPid)
        "TEST_BACKEND_PID=$ListenerPid"
        "TEST_BACKEND_MODE=$RunningMode"
        return
    }
    Remove-Item -LiteralPath $PidFile -Force
    Remove-Item -LiteralPath $ListenerPidFile -Force -ErrorAction SilentlyContinue
}

if (Get-NetTCPConnection -State Listen -LocalPort 8081 -ErrorAction SilentlyContinue) { throw 'Port 8081 is occupied; TEST backend was not started.' }
New-Item -ItemType Directory -Force -Path $Logs | Out-Null
$ConfigLocation = "file:$($LocalRoot.Replace('\','/'))/config/"
$OverridePatterns = @('^SPRING_', '^JAVA_TOOL_OPTIONS$', '^JDK_JAVA_OPTIONS$', '^_JAVA_OPTIONS$', '^JAVA_OPTS$',
    '^APP_', '^AI_STUDIO_', '^AISTUDIO_', '^MEDIA_', '^CLOUDINARY_', '^CLOUD_NAME$', '^API_KEY$', '^API_SECRET$',
    '^DB_URL$', '^DB_USERNAME$', '^DB_PASSWORD$', '^QA_MEDIA_', '^QA_CLOUDINARY_', '^SERVER_',
    '^VNPAY_', '^MOMO_', '^PAYOS_', '^JWT_EXPIRATION$')
$SavedOverrides = @{}
foreach ($Variable in Get-ChildItem Env:) {
    if ($OverridePatterns | Where-Object { $Variable.Name -match $_ }) {
        $SavedOverrides[$Variable.Name] = $Variable.Value
        Remove-Item -Path "Env:$($Variable.Name)"
    }
}
$OpenAiApiKey = $null
try {
    Set-Item -Path 'Env:AISTUDIO_PROVIDERS_GPTIMAGE_ENABLED' -Value 'false'
    Set-Item -Path 'Env:AISTUDIO_PROVIDERS_MESHY_ENABLED' -Value 'false'
    Set-Item -Path 'Env:APP_DESIGN_WORKER_ENABLED' -Value 'false'
    Set-Item -Path 'Env:APP_AI_GENERATION_WORKER_ENABLED' -Value 'false'
    $OpenAiApiKey = $null
    $MeshyApiKey = $null
    if ($EnableGptImageCapability) {
        if (-not (Test-Path -LiteralPath $OpenAiKeyFile -PathType Leaf)) {
            throw 'TEST backend start refused: dedicated OpenAI TEST key file is missing.'
        }
        $SecretDirectoryAcl = Get-Acl -LiteralPath $Secrets
        $SecretFileAcl = Get-Acl -LiteralPath $OpenAiKeyFile
        $AllowedSecretPrincipals = @([System.Security.Principal.WindowsIdentity]::GetCurrent().Name, 'NT AUTHORITY\SYSTEM')
        $UnexpectedSecretRules = @($SecretFileAcl.Access | Where-Object { $_.IdentityReference.Value -notin $AllowedSecretPrincipals })
        $OwnerHasFullControl = @($SecretFileAcl.Access | Where-Object {
            $_.IdentityReference.Value -eq $AllowedSecretPrincipals[0] -and $_.AccessControlType -eq 'Allow' -and
            $_.FileSystemRights.ToString() -eq 'FullControl'
        }).Count -gt 0
        $SystemHasFullControl = @($SecretFileAcl.Access | Where-Object {
            $_.IdentityReference.Value -eq 'NT AUTHORITY\SYSTEM' -and $_.AccessControlType -eq 'Allow' -and
            $_.FileSystemRights.ToString() -eq 'FullControl'
        }).Count -gt 0
        if (-not $SecretDirectoryAcl.AreAccessRulesProtected -or $UnexpectedSecretRules.Count -gt 0 -or
            -not $OwnerHasFullControl -or -not $SystemHasFullControl) {
            throw 'TEST backend start refused: OpenAI TEST key ACL is not restricted to the owner and SYSTEM.'
        }
        $OpenAiApiKey = [System.IO.File]::ReadAllText($OpenAiKeyFile).Trim()
        if ([string]::IsNullOrWhiteSpace($OpenAiApiKey)) {
            throw 'TEST backend start refused: OpenAI TEST key file is empty.'
        }
        Set-Item -Path 'Env:AISTUDIO_PROVIDERS_GPTIMAGE_APIKEY' -Value $OpenAiApiKey
        Set-Item -Path 'Env:AISTUDIO_PROVIDERS_GPTIMAGE_ENABLED' -Value 'true'
        Set-Item -Path 'Env:AISTUDIO_PROVIDERS_GPTIMAGE_BASEURL' -Value 'https://api.openai.com'
        Set-Item -Path 'Env:AISTUDIO_PROVIDERS_GPTIMAGE_MODEL' -Value 'gpt-image-2.6-sunburst'
        Set-Item -Path 'Env:AISTUDIO_PROVIDERS_GPTIMAGE_SIZE' -Value '1024x1024'
        Set-Item -Path 'Env:AISTUDIO_PROVIDERS_GPTIMAGE_QUALITY' -Value 'medium'
        Set-Item -Path 'Env:AISTUDIO_PROVIDERS_GPTIMAGE_RESPONSETIMEOUT' -Value 'PT180S'
    }
    if ($EnableMeshyCapability) {
        if (-not (Test-Path -LiteralPath $MeshyKeyFile -PathType Leaf)) {
            throw 'TEST backend start refused: dedicated Meshy TEST key file is missing.'
        }
        $SecretDirectoryAcl = Get-Acl -LiteralPath $Secrets
        $SecretFileAcl = Get-Acl -LiteralPath $MeshyKeyFile
        $AllowedSecretPrincipals = @([System.Security.Principal.WindowsIdentity]::GetCurrent().Name, 'NT AUTHORITY\SYSTEM')
        $UnexpectedSecretRules = @($SecretFileAcl.Access | Where-Object { $_.IdentityReference.Value -notin $AllowedSecretPrincipals })
        $OwnerHasFullControl = @($SecretFileAcl.Access | Where-Object {
            $_.IdentityReference.Value -eq $AllowedSecretPrincipals[0] -and $_.AccessControlType -eq 'Allow' -and
            $_.FileSystemRights.ToString() -eq 'FullControl'
        }).Count -gt 0
        $SystemHasFullControl = @($SecretFileAcl.Access | Where-Object {
            $_.IdentityReference.Value -eq 'NT AUTHORITY\SYSTEM' -and $_.AccessControlType -eq 'Allow' -and
            $_.FileSystemRights.ToString() -eq 'FullControl'
        }).Count -gt 0
        if (-not $SecretDirectoryAcl.AreAccessRulesProtected -or $UnexpectedSecretRules.Count -gt 0 -or
            -not $OwnerHasFullControl -or -not $SystemHasFullControl) {
            throw 'TEST backend start refused: Meshy TEST key ACL is not restricted to the owner and SYSTEM.'
        }
        $MeshyApiKey = [System.IO.File]::ReadAllText($MeshyKeyFile).Trim()
        if ([string]::IsNullOrWhiteSpace($MeshyApiKey)) {
            throw 'TEST backend start refused: Meshy TEST key file is empty.'
        }
        Set-Item -Path 'Env:AISTUDIO_PROVIDERS_MESHY_APIKEY' -Value $MeshyApiKey
        Set-Item -Path 'Env:AISTUDIO_PROVIDERS_MESHY_ENABLED' -Value 'true'
        Set-Item -Path 'Env:AISTUDIO_PROVIDERS_MESHY_BASEURL' -Value 'https://api.meshy.ai'
        Set-Item -Path 'Env:AISTUDIO_PROVIDERS_MESHY_MODEL' -Value 'meshy-7.1'
    }
    if ($EnableGptImageCapability -or $EnableMeshyCapability) {
        Set-Item -Path 'Env:APP_DESIGN_WORKER_ENABLED' -Value 'true'
    }
    $JavaArguments = @('-Xms96m','-Xmx384m','-Duser.timezone=Asia/Ho_Chi_Minh','-jar',"`"$Jar`"",'--spring.profiles.active=persistent-test',"--spring.config.additional-location=$ConfigLocation",'--server.port=8081','--server.address=127.0.0.1')
    if ($EnableGptImageCapability) { $JavaArguments += '--ai-studio.providers.gpt-image.enabled=true' }
    if ($EnableMeshyCapability) { $JavaArguments += '--ai-studio.providers.meshy.enabled=true' }
    if ($EnableGptImageCapability -or $EnableMeshyCapability) { $JavaArguments += '--app.design.worker.enabled=true' }
    $Process = Start-Process -FilePath 'java' -ArgumentList $JavaArguments -WorkingDirectory $LocalRoot -WindowStyle Hidden -RedirectStandardOutput (Join-Path $Logs 'backend-test.stdout.log') -RedirectStandardError (Join-Path $Logs 'backend-test.stderr.log') -PassThru
} finally {
    foreach ($Name in @('AISTUDIO_PROVIDERS_GPTIMAGE_APIKEY','AISTUDIO_PROVIDERS_GPTIMAGE_ENABLED',
        'AISTUDIO_PROVIDERS_GPTIMAGE_BASEURL','AISTUDIO_PROVIDERS_GPTIMAGE_MODEL',
        'AISTUDIO_PROVIDERS_GPTIMAGE_SIZE','AISTUDIO_PROVIDERS_GPTIMAGE_QUALITY',
        'AISTUDIO_PROVIDERS_GPTIMAGE_RESPONSETIMEOUT','AISTUDIO_PROVIDERS_MESHY_APIKEY',
        'AISTUDIO_PROVIDERS_MESHY_ENABLED','AISTUDIO_PROVIDERS_MESHY_BASEURL','AISTUDIO_PROVIDERS_MESHY_MODEL',
        'APP_DESIGN_WORKER_ENABLED','APP_AI_GENERATION_WORKER_ENABLED')) {
        Remove-Item -Path "Env:$Name" -ErrorAction SilentlyContinue
    }
    foreach ($Name in $SavedOverrides.Keys) { Set-Item -Path "Env:$Name" -Value $SavedOverrides[$Name] }
    $OpenAiApiKey = $null
    $MeshyApiKey = $null
}

$Deadline = (Get-Date).AddSeconds(90)
do {
    if ($Process.HasExited) {
        Remove-Item -LiteralPath $PidFile -Force -ErrorAction SilentlyContinue
        Remove-Item -LiteralPath $ListenerPidFile -Force -ErrorAction SilentlyContinue
        throw 'TEST backend exited during startup; inspect the task-owned logs.'
    }
    try {
        $Ping = Invoke-WebRequest -Uri 'http://127.0.0.1:8081/api/auth/ping' -UseBasicParsing -TimeoutSec 3
        if ($Ping.StatusCode -eq 200) { break }
    } catch { }
    if ((Get-Date) -ge $Deadline) { throw 'TEST backend startup timed out; inspect the task-owned logs.' }
    Start-Sleep -Seconds 2
} while ($true)

$Products = Invoke-WebRequest -Uri 'http://127.0.0.1:8081/api/products?page=0&size=1' -UseBasicParsing -TimeoutSec 8
if ($Products.StatusCode -ne 200) { throw "TEST backend responded to ping but catalog/database smoke returned $($Products.StatusCode)." }
$AiGate = Invoke-WebRequest -Uri 'http://127.0.0.1:8081/api/ai-studio/projects' -Method Get -UseBasicParsing -SkipHttpErrorCheck -TimeoutSec 8
if ($AiGate.StatusCode -ne 401) { throw "TEST AI route must remain enabled and authentication protected; expected unauthenticated HTTP 401, got $($AiGate.StatusCode)." }
$ListenerPid = (Get-NetTCPConnection -State Listen -LocalPort 8081 -ErrorAction SilentlyContinue |
        Select-Object -First 1 -ExpandProperty OwningProcess)
$Listener = if ($ListenerPid) { Get-CimInstance Win32_Process -Filter "ProcessId = $ListenerPid" -ErrorAction SilentlyContinue }
$ListenerIdentityValid = $null -ne $Listener -and $Listener.ParentProcessId -eq $Process.Id `
    -and $Listener.CommandLine -match 'morphia-3d-0\.0\.1-SNAPSHOT\.jar' `
    -and $Listener.CommandLine -match 'spring\.profiles\.active=persistent-test' `
    -and $Listener.CommandLine -match 'spring\.config\.additional-location' `
    -and $Listener.CommandLine -match '8081'
if (-not $ListenerIdentityValid) { throw 'TEST backend startup succeeded but the port listener process identity did not verify.' }
[System.IO.File]::WriteAllText($PidFile, [string]$Process.Id)
[System.IO.File]::WriteAllText($ListenerPidFile, [string]$ListenerPid)
$ModeValue = if ($EnableGptImageCapability -and $EnableMeshyCapability) { 'provider-capabilities' }
    elseif ($EnableGptImageCapability) { 'gpt-image-capability' }
    elseif ($EnableMeshyCapability) { 'meshy-capability' }
    else { 'standard' }
[System.IO.File]::WriteAllText($ModeFile, [string]$ModeValue)
"TEST_BACKEND_PID=$ListenerPid"
"TEST_BACKEND_LAUNCHER_PID=$($Process.Id)"
"TEST_BACKEND_PORT=8081"
"TEST_BACKEND_MODE=$ModeValue"
"GPT_IMAGE_DEPLOYMENT_CAPABILITY=$(if ($EnableGptImageCapability) { 'CONFIGURED' } else { 'DISABLED' })"
"MESHY_DEPLOYMENT_CAPABILITY=$(if ($EnableMeshyCapability) { 'CONFIGURED' } else { 'DISABLED' })"
"BACKEND_PING=PASS"
"CATALOG_DATABASE_READ=PASS"
"AI_GATE=ON_AND_AUTHENTICATION_REQUIRED"
    } finally {
        $OriginalNames = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::OrdinalIgnoreCase)
        foreach ($Name in $OriginalEnvironment.Keys) { [void]$OriginalNames.Add($Name) }
        foreach ($Variable in Get-ChildItem Env:) {
            if (-not $OriginalNames.Contains($Variable.Name)) { Remove-Item -Path "Env:$($Variable.Name)" -ErrorAction SilentlyContinue }
        }
        foreach ($Name in $OriginalEnvironment.Keys) { Set-Item -Path "Env:$Name" -Value $OriginalEnvironment[$Name] }
    }
}

Invoke-TestBackendStart -EnableGptImageCapability:$EnableGptImageCapability -EnableMeshyCapability:$EnableMeshyCapability
