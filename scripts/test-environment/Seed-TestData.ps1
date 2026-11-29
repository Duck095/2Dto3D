param(
    [switch] $ValidateOnly
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$LocalRoot = 'D:\2Dto3D\.test-environment'
$Secrets = Join-Path $LocalRoot 'secrets'
$AccountsFile = Join-Path $Secrets 'accounts.json'
$BaseUrl = 'http://127.0.0.1:8081'
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$BaseProfileFile = Join-Path $RepoRoot '2Dto3D_BE\src\main\resources\application.properties'
$ProfileFile = Join-Path $RepoRoot '2Dto3D_BE\src\main\resources\application-persistent-test.properties'
$ExternalProfileFile = Join-Path $LocalRoot 'config\application-persistent-test.properties'
$RuntimeEnvFile = Join-Path $Secrets 'runtime.env'
$ConfigDirectory = Join-Path $LocalRoot 'config'
$ExpectedArtifactRoot = Join-Path $LocalRoot 'design-artifacts'
$FixtureRoot = Join-Path $LocalRoot 'fixtures'
$FixtureManifestPath = Join-Path $FixtureRoot 'manifest.json'

Import-Module (Join-Path $PSScriptRoot 'Test-SeedEnvironmentIdentity.psm1') -Force

function Read-TestProperties([string] $Path) {
    $Properties = @{}
    foreach ($Line in Get-Content -LiteralPath $Path) {
        if ($Line -match '^\s*([^#!\s][^=]*?)\s*=\s*(.*?)\s*$') {
            $Properties[$Matches[1].Trim()] = $Matches[2].Trim()
        }
    }
    return $Properties
}

function Get-TestBoolean($Properties, [string] $Key) {
    if (-not $Properties.ContainsKey($Key)) { return $null }
    if ($Properties[$Key] -ceq 'true') { return $true }
    if ($Properties[$Key] -ceq 'false') { return $false }
    return $null
}

if (-not (Test-Path -LiteralPath $AccountsFile)) { throw 'Run Initialize-TestEnvironment.ps1 first.' }
$RequiredPaths = @(
    $RuntimeEnvFile,
    $BaseProfileFile,
    $ProfileFile,
    $ExternalProfileFile,
    (Join-Path $FixtureRoot 'synthetic-front.png'),
    (Join-Path $FixtureRoot 'synthetic-back.png'),
    (Join-Path $FixtureRoot 'synthetic-viewer-triangle.glb'),
    $FixtureManifestPath
)
if ($RequiredPaths | Where-Object { -not (Test-Path -LiteralPath $_) }) { throw 'Seed refused: required TEST configuration or fixture files are missing.' }

$RuntimeSettings = @{}
$RuntimeEnvironmentAllowlisted = $true
$AllowedRuntimeKeys = @('QA_DB_URL', 'QA_DB_USERNAME', 'QA_DB_PASSWORD', 'JWT_SECRET', 'TEST_BACKEND_PORT', 'TEST_ARTIFACT_ROOT', 'APP_QA_MEDIA_LIVE_ENABLED', 'QA_MEDIA_LIVE_APPROVED')
foreach ($Line in Get-Content -LiteralPath $RuntimeEnvFile) {
    if ($Line -match '^([A-Za-z_][A-Za-z0-9_]*)=(.*)$') {
        $RuntimeKey = $Matches[1]
        if ($RuntimeSettings.ContainsKey($RuntimeKey) -or $RuntimeKey -notin $AllowedRuntimeKeys) { $RuntimeEnvironmentAllowlisted = $false }
        $RuntimeSettings[$RuntimeKey] = $Matches[2]
    } else { $RuntimeEnvironmentAllowlisted = $false }
}
$RuntimeEnvironmentAllowlisted = $RuntimeEnvironmentAllowlisted -and $AllowedRuntimeKeys.Count -eq $RuntimeSettings.Count
$BaseProperties = Read-TestProperties $BaseProfileFile
$SourceProperties = Read-TestProperties $ProfileFile
$ExternalProperties = Read-TestProperties $ExternalProfileFile
$EffectiveProperties = @{}
foreach ($Key in $BaseProperties.Keys) { $EffectiveProperties[$Key] = $BaseProperties[$Key] }
foreach ($Key in $SourceProperties.Keys) { $EffectiveProperties[$Key] = $SourceProperties[$Key] }
foreach ($Key in $ExternalProperties.Keys) { $EffectiveProperties[$Key] = $ExternalProperties[$Key] }

$ContainerName = '2dto3d-test-pg16'
$InspectionModule = Join-Path $PSScriptRoot 'Test-DockerInspection.psm1'
Import-Module $InspectionModule -Force
$ContainerInfo = Get-TestDockerContainerInspection -Name $ContainerName
$ContainerRunning = [bool]$ContainerInfo.State.Running
$ContainerLabels = @($ContainerInfo.Config.Labels.'com.2dto3d.task', $ContainerInfo.Config.Labels.'com.2dto3d.environment')
if ($ContainerLabels.Count -ne 2 -or [string]::IsNullOrWhiteSpace([string]$ContainerLabels[0]) -or [string]::IsNullOrWhiteSpace([string]$ContainerLabels[1])) { throw 'Seed refused: TEST database ownership labels could not be verified.' }
$ContainerMounts = @($ContainerInfo.Mounts)
$VolumeNames = @($ContainerMounts | Where-Object { $_.Type -eq 'volume' } | ForEach-Object { $_.Name })
$PublishedDatabasePort = ((& docker port $ContainerName 5432/tcp 2>$null | Out-String).Trim())
if ($LASTEXITCODE -ne 0) { throw 'Seed refused: TEST database loopback port could not be verified.' }

$DatabaseIdentity = ((& docker exec $ContainerName psql -U postgres -d morphia3d_test -v ON_ERROR_STOP=1 -Atc "SELECT current_database() || '|' || COALESCE(shobj_description((SELECT oid FROM pg_database WHERE datname=current_database()), 'pg_database'), '');" 2>$null | Out-String).Trim())
if ($LASTEXITCODE -ne 0 -or $DatabaseIdentity -notmatch '^([^|]+)\|(.*)$') { throw 'Seed refused: TEST database identity could not be verified.' }
$DatabaseName = $Matches[1]
$DatabaseMarker = $Matches[2]
$FlywayVersion = ((& docker exec $ContainerName psql -U postgres -d morphia3d_test -v ON_ERROR_STOP=1 -Atc "SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1;" 2>$null | Out-String).Trim())
if ($LASTEXITCODE -ne 0 -or $FlywayVersion -cne '23') { throw 'Seed refused: Persistent TEST schema version is not the accepted V23 baseline.' }
$RuntimeDatasourceUrl = Resolve-TestProperty -Properties $EffectiveProperties -Key 'spring.datasource.url' -RuntimeValues $RuntimeSettings
$RuntimeDatasourceUsername = Resolve-TestProperty -Properties $EffectiveProperties -Key 'spring.datasource.username' -RuntimeValues $RuntimeSettings
$EffectiveArtifactRoot = Resolve-TestProperty -Properties $EffectiveProperties -Key 'ai-studio.artifacts.root' -RuntimeValues $RuntimeSettings
$ConnectionEvidence = ((& docker exec $ContainerName psql -U postgres -d morphia3d_test -v ON_ERROR_STOP=1 -Atc "SELECT count(*) FILTER (WHERE usename='app_runtime' AND datname='morphia3d_test')||'|'||count(*) FILTER (WHERE usename='app_runtime' AND datname<>'morphia3d_test') FROM pg_stat_activity;" 2>$null | Out-String).Trim())
$DatabaseConnectionEvidenceValid = $false
if ($LASTEXITCODE -eq 0 -and $ConnectionEvidence -match '^(\d+)\|(\d+)$') {
    $DatabaseConnectionEvidenceValid = [int]$Matches[1] -gt 0 -and [int]$Matches[2] -eq 0
}

$PidFile = Join-Path $Secrets 'backend-test.pid'
if (-not (Test-Path -LiteralPath $PidFile)) { throw 'Start the isolated TEST backend first.' }
$LauncherPid = 0
if (-not [int]::TryParse((Get-Content -LiteralPath $PidFile -Raw).Trim(), [ref]$LauncherPid)) { throw 'Seed refused: TEST backend process identity could not be verified.' }
$BackendProcess = Get-CimInstance Win32_Process -Filter "ProcessId = $LauncherPid" -ErrorAction SilentlyContinue
$Listeners = @(Get-NetTCPConnection -State Listen -LocalPort 8081 -ErrorAction SilentlyContinue)
if ($Listeners.Count -ne 1 -or $Listeners[0].LocalAddress -cne '127.0.0.1') { throw 'Seed refused: TEST backend must be the single loopback listener on port 8081.' }
$Listener = Get-CimInstance Win32_Process -Filter "ProcessId = $($Listeners[0].OwningProcess)" -ErrorAction SilentlyContinue
if (-not $BackendProcess -or -not $Listener) { throw 'Seed refused: TEST backend process identity could not be verified.' }
$ProcessOverridesValid = (Test-ExactPersistentTestBackendCommandLine -CommandLine $BackendProcess.CommandLine -ConfigDirectory $ConfigDirectory) `
    -and (Test-ExactPersistentTestBackendCommandLine -CommandLine $Listener.CommandLine -ConfigDirectory $ConfigDirectory)

$ProviderFlags = @{
    AiFeature = (Get-TestBoolean $EffectiveProperties 'app.features.ai.enabled')
    GptImage = (Get-TestBoolean $EffectiveProperties 'ai-studio.providers.gpt-image.enabled')
    Meshy = (Get-TestBoolean $EffectiveProperties 'ai-studio.providers.meshy.enabled')
    LegacyWorker = (Get-TestBoolean $EffectiveProperties 'app.ai-generation.worker-enabled')
    DesignWorker = (Get-TestBoolean $EffectiveProperties 'app.design.worker.enabled')
    MediaReconciliation = (Get-TestBoolean $EffectiveProperties 'media.lifecycle.reconciliation-enabled')
    Commerce = @('app.features.quote.enabled', 'app.features.cart.enabled', 'app.features.order.enabled', 'app.features.checkout.enabled', 'app.features.payment.enabled' | Where-Object { (Get-TestBoolean $EffectiveProperties $_) -ne $false }).Count -gt 0
    CloudinaryConfigured = [bool]($EffectiveProperties['cloudinary.base-url'] -match '^https?://' -and $EffectiveProperties['cloudinary.base-url'] -notmatch '(?i)(localhost|example|invalid|sentinel)')
    CloudinaryUpload = (Get-TestBoolean $EffectiveProperties 'app.features.admin-product-snapshot-upload.enabled')
}
if ($RuntimeSettings['APP_QA_MEDIA_LIVE_ENABLED'] -cne 'false' -or $RuntimeSettings['QA_MEDIA_LIVE_APPROVED'] -cne 'false') {
    $ProviderFlags.CloudinaryConfigured = $true
}
$ArtifactBackend = $EffectiveProperties['ai-studio.artifacts.backend']
if (-not $ArtifactBackend) { $ArtifactBackend = 'unconfigured' }
$ProviderFlags.FilesystemArtifacts = ($ArtifactBackend -ceq 'filesystem')

$SeedTarget = @{
    DatabaseName = $DatabaseName
    DatabaseMarker = $DatabaseMarker
    ContainerRunning = $ContainerRunning
    ContainerTaskLabel = $ContainerLabels[0]
    ContainerEnvironmentLabel = $ContainerLabels[1]
    ContainerVolumeNames = $VolumeNames
    PublishedDatabasePort = $PublishedDatabasePort
    LauncherPid = $LauncherPid
    LauncherCommandLine = $BackendProcess.CommandLine
    ListenerPid = [int]$Listener.ProcessId
    ListenerParentPid = [int]$Listener.ParentProcessId
    ListenerCommandLine = $Listener.CommandLine
    ListenerAddress = [string]$Listeners[0].LocalAddress
    ListenerPort = [int]$Listeners[0].LocalPort
    RuntimeDatabaseUrl = [string]$RuntimeSettings['QA_DB_URL']
    RuntimeUsername = [string]$RuntimeSettings['QA_DB_USERNAME']
    EffectiveDatasourceUrl = $RuntimeDatasourceUrl
    EffectiveDatasourceUsername = $RuntimeDatasourceUsername
    ExpectedConfigDirectory = $ConfigDirectory
    ArtifactRoot = [string]$RuntimeSettings['TEST_ARTIFACT_ROOT']
    ExpectedArtifactRoot = $ExpectedArtifactRoot
    EffectiveArtifactRoot = $EffectiveArtifactRoot
    ProcessOverridesValid = $ProcessOverridesValid
    RuntimeEnvironmentAllowlisted = $RuntimeEnvironmentAllowlisted
    DatabaseConnectionEvidenceValid = $DatabaseConnectionEvidenceValid
    ProviderFlags = $ProviderFlags
}
Assert-PersistentTestSeedTarget @SeedTarget
if ($ValidateOnly) {
    'TEST_TARGET_VALIDATION=PASS'
    return
}

$Accounts = Get-Content -LiteralPath $AccountsFile -Raw | ConvertFrom-Json
$AccountEntries = @{}
foreach ($AccountName in @('customerA', 'customerB')) {
    $Account = $Accounts.$AccountName
    if ([string]::IsNullOrWhiteSpace($Account.email) -or [string]::IsNullOrWhiteSpace($Account.password)) {
        throw "Seed refused: local synthetic credential entry $AccountName is incomplete."
    }
    $AccountEntries[$AccountName] = $Account
}
$FixtureManifest = Get-Content -LiteralPath $FixtureManifestPath -Raw | ConvertFrom-Json
foreach ($FixtureName in @('synthetic-front.png', 'synthetic-back.png', 'synthetic-viewer-triangle.glb')) {
    $FixturePath = Join-Path $FixtureRoot $FixtureName
    $FixtureEntry = @($FixtureManifest | Where-Object { $_.file -ceq $FixtureName })
    $ActualHash = (Get-FileHash -LiteralPath $FixturePath -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($FixtureEntry.Count -ne 1 -or $FixtureEntry[0].sha256 -cne $ActualHash -or [long]$FixtureEntry[0].bytes -ne (Get-Item -LiteralPath $FixturePath).Length) {
        throw "Seed refused: synthetic fixture integrity did not verify for $FixtureName."
    }
}
$SeedManifestPath = Join-Path $FixtureRoot 'seed-manifest.json'
$ExistingProjectManifest = $null
if (Test-Path -LiteralPath $SeedManifestPath) {
    try { $ExistingProjectManifest = Get-Content -LiteralPath $SeedManifestPath -Raw | ConvertFrom-Json }
    catch { throw 'Seed refused: existing project manifest is invalid and will not be replaced.' }
    $ExistingIds = @(
        [string]$ExistingProjectManifest.ownerA.textProjectId,
        [string]$ExistingProjectManifest.ownerA.imageProjectId,
        [string]$ExistingProjectManifest.ownerA.multiProjectId,
        [string]$ExistingProjectManifest.ownerB.textProjectId
    )
    $AllManifestIdsValid = $true
    foreach ($ExistingId in $ExistingIds) { $ParsedId = [guid]::Empty; if (-not [guid]::TryParse($ExistingId, [ref]$ParsedId)) { $AllManifestIdsValid = $false } }
    if ($ExistingProjectManifest.database -cne 'morphia3d_test' -or -not $AllManifestIdsValid) {
        throw 'Seed refused: existing project manifest does not identify valid projects in Persistent TEST.'
    }
}

function Invoke-TestJson([string] $Path, [string] $Method, $Body, [string] $Token = $null) {
    $Headers = @{}
    if ($Token) { $Headers.Authorization = "Bearer $Token" }
    $Json = if ($null -ne $Body) { $Body | ConvertTo-Json -Depth 8 -Compress } else { $null }
    try {
        if ($null -ne $Json) { return Invoke-RestMethod -Uri "$BaseUrl$Path" -Method $Method -ContentType 'application/json' -Headers $Headers -Body $Json -TimeoutSec 15 }
        return Invoke-RestMethod -Uri "$BaseUrl$Path" -Method $Method -Headers $Headers -TimeoutSec 15
    } catch {
        $Status = if ($_.Exception.Response.StatusCode) { [int]$_.Exception.Response.StatusCode } else { 0 }
        throw "TEST API $Method $Path failed with HTTP $Status. Request content was not written to the report."
    }
}

function Get-TestToken($Account, [string] $DisplayName, [bool] $AllowRegistration) {
    try {
        $Auth = Invoke-TestJson '/api/auth/login' 'Post' @{ email = $Account.email; password = $Account.password }
    } catch {
        if ($_ -notmatch 'HTTP 401') { throw }
        if (-not $AllowRegistration) { throw 'Existing TEST project manifest credentials did not authenticate; seed will not recreate the identity.' }
        try { [void](Invoke-TestJson '/api/auth/register' 'Post' @{ name = $DisplayName; email = $Account.email; password = $Account.password }) }
        catch { throw "Could not register synthetic customer $DisplayName through the normal registration API. $_" }
        $Auth = Invoke-TestJson '/api/auth/login' 'Post' @{ email = $Account.email; password = $Account.password }
    }
    if ($Auth.role -ne 'USER' -or $Auth.status -ne 'ACTIVE' -or [string]::IsNullOrWhiteSpace($Auth.token)) {
        throw "Synthetic customer $DisplayName did not receive the default USER/ACTIVE role contract."
    }
    return $Auth.token
}

function Assert-TestProject([object] $Project, [string] $Mode, [int] $ExpectedInputs) {
    if ([string]::IsNullOrWhiteSpace([string]$Project.projectId) -or $Project.productType -ne 'keychain' `
            -or $Project.keychainVariant -ne 'ordinary' -or $Project.styleId -ne 'cartoon' `
            -or $Project.inputMode -ne $Mode -or $Project.status -ne 'DRAFT' `
            -or @($Project.inputs).Count -ne $ExpectedInputs) {
        throw "TEST $Mode project response did not match the current Design Project API contract."
    }
}

function Get-Sha256Hex([byte[]] $Bytes) {
    return [Convert]::ToHexString([System.Security.Cryptography.SHA256]::HashData($Bytes)).ToLowerInvariant()
}

function Assert-TestArtifact([string] $Token, [object] $Project, [int] $InputOrder, [string] $FileName, [string] $ExpectedSlot) {
    $Input = @($Project.inputs | Where-Object { [int]$_.order -eq $InputOrder })
    if ($Input.Count -ne 1) { throw 'TEST project input metadata did not match its uploaded fixture.' }
    $Input = $Input[0]
    $Path = Join-Path $FixtureRoot $FileName
    $ExpectedBytes = [System.IO.File]::ReadAllBytes($Path)
    $ExpectedHash = Get-Sha256Hex $ExpectedBytes
    if ($Input.mimeType -ne 'image/png' -or [long]$Input.byteSize -ne $ExpectedBytes.Length `
            -or $Input.sha256 -cne $ExpectedHash -or $Input.clientSlot -cne $ExpectedSlot -or $Input.viewHint -cne $ExpectedSlot) {
        throw "TEST input metadata did not match fixture $FileName."
    }

    $Request = [System.Net.Http.HttpRequestMessage]::new([System.Net.Http.HttpMethod]::Get,
        "$BaseUrl/api/ai-studio/projects/$($Project.projectId)/inputs/$($Input.inputId)/content")
    $Request.Headers.Authorization = [System.Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer', $Token)
    $Client = [System.Net.Http.HttpClient]::new()
    try {
        $Response = $Client.SendAsync($Request).GetAwaiter().GetResult()
        if ([int]$Response.StatusCode -ne 200 -or $Response.Content.Headers.ContentType.MediaType -ne 'image/png') {
            throw 'TEST artifact read did not return the expected private PNG response.'
        }
        $StoredBytes = $Response.Content.ReadAsByteArrayAsync().GetAwaiter().GetResult()
        if ((Get-Sha256Hex $StoredBytes) -cne $ExpectedHash) { throw 'TEST artifact content checksum did not match its upload.' }
    } catch {
        if ($_ -match 'TEST artifact') { throw }
        throw 'TEST artifact read failed; response content was not written to the report.'
    } finally {
        $Client.Dispose(); $Request.Dispose()
    }
}

function Assert-TestProjectReadPaths([string] $Token, [object] $Project, [string[]] $ExpectedFixtureFiles = @()) {
    $ProjectId = [string]$Project.projectId
    $Detail = Invoke-TestJson "/api/ai-studio/projects/$ProjectId" 'Get' $null $Token
    $Timeline = Invoke-TestJson "/api/ai-studio/projects/$ProjectId/timeline" 'Get' $null $Token
    $Pipeline = Invoke-TestJson "/api/ai-studio/projects/$ProjectId/pipeline" 'Get' $null $Token
    if ($Detail.projectId -ne $Project.projectId -or $Detail.productType -ne $Project.productType `
            -or $Detail.keychainVariant -ne $Project.keychainVariant -or $Detail.styleId -ne $Project.styleId `
            -or $Detail.inputMode -ne $Project.inputMode -or $Detail.originalIdea -ne $Project.originalIdea `
            -or $Detail.status -ne $Project.status -or @($Detail.inputs).Count -ne @($Project.inputs).Count `
            -or $Timeline.projectId -ne $Project.projectId -or @($Timeline.events).Count -lt 1 `
            -or $Pipeline.projectId -ne $Project.projectId -or $Pipeline.projectStatus -ne 'DRAFT' `
            -or @($Pipeline.jobs).Count -ne 0 -or @($Pipeline.referenceVersions).Count -ne 0 `
            -or @($Pipeline.modelVersions).Count -ne 0) {
        throw 'TEST project detail, timeline, or pipeline status did not match the initial saved state.'
    }
    $ExpectedInputs = @()
    for ($Index = 0; $Index -lt $ExpectedFixtureFiles.Count; $Index++) {
        $FixturePath = Join-Path $FixtureRoot $ExpectedFixtureFiles[$Index]
        $Bytes = [System.IO.File]::ReadAllBytes($FixturePath)
        $Slot = if ($Index -eq 0) { 'front' } else { 'back' }
        $ExpectedInputs += [pscustomobject]@{
            order = $Index; mimeType = 'image/png'; byteSize = $Bytes.Length
            sha256 = Get-Sha256Hex $Bytes; clientSlot = $Slot; viewHint = $Slot
        }
    }
    if (-not (Test-TestProjectInputMetadata -ActualInputs @($Detail.inputs) -ExpectedInputs $ExpectedInputs)) {
        throw 'TEST project detail input metadata differed from its verified synthetic fixtures.'
    }
}

function Invoke-Project([string] $Token, [string] $Mode, [string] $Key, [string[]] $ImageFiles = @()) {
    $Data = New-TestDesignProjectRequestData -Mode $Mode
    $Multipart = [System.Net.Http.MultipartFormDataContent]::new()
    $DataJson = $Data | ConvertTo-Json -Depth 6 -Compress
    $DataPart = [System.Net.Http.StringContent]::new($DataJson, [System.Text.Encoding]::UTF8, 'application/json')
    $Multipart.Add($DataPart, 'data')
    foreach ($FileName in $ImageFiles) {
        $Bytes = [System.IO.File]::ReadAllBytes((Join-Path $FixtureRoot $FileName))
        $ImagePart = [System.Net.Http.ByteArrayContent]::new($Bytes)
        $ImagePart.Headers.ContentType = [System.Net.Http.Headers.MediaTypeHeaderValue]::new('image/png')
        $Multipart.Add($ImagePart, 'images', $FileName)
    }
    $Request = [System.Net.Http.HttpRequestMessage]::new([System.Net.Http.HttpMethod]::Post, "$BaseUrl/api/ai-studio/projects")
    $Request.Headers.Authorization = [System.Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer', $Token)
    $Request.Headers.Add('Idempotency-Key', $Key)
    $Request.Content = $Multipart
    $Client = [System.Net.Http.HttpClient]::new()
    try {
        $Response = $Client.SendAsync($Request).GetAwaiter().GetResult()
        $ResponseBody = $Response.Content.ReadAsStringAsync().GetAwaiter().GetResult()
        if ([int]$Response.StatusCode -ne 200) { throw "TEST project $Mode request failed with HTTP $([int]$Response.StatusCode). Response content was not written to the report." }
        return ($ResponseBody | ConvertFrom-Json)
    } finally {
        $Client.Dispose(); $Request.Dispose(); $Multipart.Dispose()
    }
}

$CustomerAToken = Get-TestToken $AccountEntries.customerA 'Synthetic TEST Customer A' (-not [bool]$ExistingProjectManifest)
$CustomerBToken = Get-TestToken $AccountEntries.customerB 'Synthetic TEST Customer B' (-not [bool]$ExistingProjectManifest)
$CustomerAIdentity = Invoke-TestJson '/api/v1/me' 'Get' $null $CustomerAToken
$CustomerBIdentity = Invoke-TestJson '/api/v1/me' 'Get' $null $CustomerBToken
if ($CustomerAIdentity.role -ne 'USER' -or $CustomerAIdentity.accountStatus -ne 'ACTIVE' `
        -or $CustomerBIdentity.role -ne 'USER' -or $CustomerBIdentity.accountStatus -ne 'ACTIVE' `
        -or $CustomerAIdentity.id -eq $CustomerBIdentity.id) {
    throw 'Synthetic TEST customer identities did not resolve to two distinct active USER accounts.'
}
if ($ExistingProjectManifest) {
    $PriorA = @(
        @{ Id = [string]$ExistingProjectManifest.ownerA.textProjectId; Mode = 'text' },
        @{ Id = [string]$ExistingProjectManifest.ownerA.imageProjectId; Mode = 'image' },
        @{ Id = [string]$ExistingProjectManifest.ownerA.multiProjectId; Mode = 'multi' }
    )
    foreach ($PriorProject in $PriorA) {
        $PriorDetail = Invoke-TestJson "/api/ai-studio/projects/$($PriorProject.Id)" 'Get' $null $CustomerAToken
        Assert-TestProject $PriorDetail $PriorProject.Mode $(if ($PriorProject.Mode -eq 'text') { 0 } elseif ($PriorProject.Mode -eq 'image') { 1 } else { 2 })
    }
    $PriorB = Invoke-TestJson "/api/ai-studio/projects/$([string]$ExistingProjectManifest.ownerB.textProjectId)" 'Get' $null $CustomerBToken
    Assert-TestProject $PriorB 'text' 0
}
$Text = Invoke-Project $CustomerAToken 'text' 'persistent-test-customer-a-text-v1'
$Image = Invoke-Project $CustomerAToken 'image' 'persistent-test-customer-a-image-v1' @('synthetic-front.png')
$Multi = Invoke-Project $CustomerAToken 'multi' 'persistent-test-customer-a-multi-v1' @('synthetic-front.png','synthetic-back.png')
$OtherOwner = Invoke-Project $CustomerBToken 'text' 'persistent-test-customer-b-text-v1'

Assert-TestProject $Text 'text' 0
Assert-TestProject $Image 'image' 1
Assert-TestProject $Multi 'multi' 2
Assert-TestProject $OtherOwner 'text' 0
Assert-TestProjectReadPaths $CustomerAToken $Text
Assert-TestProjectReadPaths $CustomerAToken $Image @('synthetic-front.png')
Assert-TestProjectReadPaths $CustomerAToken $Multi @('synthetic-front.png', 'synthetic-back.png')
Assert-TestProjectReadPaths $CustomerBToken $OtherOwner
Assert-TestArtifact $CustomerAToken $Image 0 'synthetic-front.png' 'front'
Assert-TestArtifact $CustomerAToken $Multi 0 'synthetic-front.png' 'front'
Assert-TestArtifact $CustomerAToken $Multi 1 'synthetic-back.png' 'back'

$CustomerAHistory = Invoke-TestJson '/api/ai-studio/projects?page=0&size=50' 'Get' $null $CustomerAToken
$CustomerBHistory = Invoke-TestJson '/api/ai-studio/projects?page=0&size=50' 'Get' $null $CustomerBToken
$ExpectedAIds = @([string]$Text.projectId, [string]$Image.projectId, [string]$Multi.projectId)
$ExpectedBIds = @([string]$OtherOwner.projectId)
if ([long]$CustomerAHistory.totalElements -ne 3 -or [long]$CustomerBHistory.totalElements -ne 1) {
    throw 'Persistent TEST history totals did not match the four idempotent seed projects.'
}
foreach ($ProjectId in $ExpectedAIds) {
    if (@($CustomerAHistory.content | Where-Object { [string]$_.projectId -eq $ProjectId }).Count -ne 1) {
        throw 'Customer A project history did not contain each seeded project exactly once.'
    }
    if (@($CustomerBHistory.content | Where-Object { [string]$_.projectId -eq $ProjectId }).Count -ne 0) {
        throw 'Customer B project history included a Customer A project.'
    }
}
foreach ($ProjectId in $ExpectedBIds) {
    if (@($CustomerBHistory.content | Where-Object { [string]$_.projectId -eq $ProjectId }).Count -ne 1) {
        throw 'Customer B project history did not contain its seeded project exactly once.'
    }
    if (@($CustomerAHistory.content | Where-Object { [string]$_.projectId -eq $ProjectId }).Count -ne 0) {
        throw 'Customer A project history included a Customer B project.'
    }
}

$SeedManifestPath = Join-Path $FixtureRoot 'seed-manifest.json'
if (Test-Path -LiteralPath $SeedManifestPath) {
    $ExistingProjectManifest = Get-Content -LiteralPath $SeedManifestPath -Raw | ConvertFrom-Json
    if ($ExistingProjectManifest.database -cne 'morphia3d_test' `
            -or [string]$ExistingProjectManifest.ownerA.textProjectId -cne [string]$Text.projectId `
            -or [string]$ExistingProjectManifest.ownerA.imageProjectId -cne [string]$Image.projectId `
            -or [string]$ExistingProjectManifest.ownerA.multiProjectId -cne [string]$Multi.projectId `
            -or [string]$ExistingProjectManifest.ownerB.textProjectId -cne [string]$OtherOwner.projectId) {
        throw 'Seed rerun refused to replace a manifest that does not match the idempotent TEST projects.'
    }
    $ManifestResult = 'PRESERVED_EXISTING_MANIFEST'
} else {
    $ProjectManifest = [ordered]@{
        database = 'morphia3d_test'
        ownerA = [ordered]@{ textProjectId = $Text.projectId; imageProjectId = $Image.projectId; multiProjectId = $Multi.projectId }
        ownerB = [ordered]@{ textProjectId = $OtherOwner.projectId }
        fixtureManifest = 'manifest.json'
        note = 'Projects remain in their workflow-created initial state; no provider success is fabricated.'
        generatedAt = (Get-Date).ToUniversalTime().ToString('o')
    }
    $TemporaryManifestPath = "$SeedManifestPath.tmp"
    ($ProjectManifest | ConvertTo-Json -Depth 6) | Set-Content -LiteralPath $TemporaryManifestPath -Encoding utf8NoBOM
    Move-Item -LiteralPath $TemporaryManifestPath -Destination $SeedManifestPath
    $ManifestResult = 'CREATED'
}

"CUSTOMER_A=READY"
"CUSTOMER_B=READY"
"TEXT_PROJECT=$($Text.projectId)"
"IMAGE_PROJECT=$($Image.projectId)"
"MULTI_PROJECT=$($Multi.projectId)"
"CROSS_OWNER_FIXTURE=$($OtherOwner.projectId)"
"PROJECT_HISTORY=PASS"
"PROJECT_DETAIL_TIMELINE_PIPELINE=PASS"
"ARTIFACT_UPLOAD_READ_SHA256=PASS"
"SEED_MANIFEST=$ManifestResult"
