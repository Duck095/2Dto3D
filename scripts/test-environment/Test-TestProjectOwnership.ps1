$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$LocalRoot = 'D:\2Dto3D\.test-environment'
$Secrets = Join-Path $LocalRoot 'secrets'
$FixtureRoot = Join-Path $LocalRoot 'fixtures'
$AccountsFile = Join-Path $Secrets 'accounts.json'
$ManifestPath = Join-Path $FixtureRoot 'seed-manifest.json'
$BaseUrl = 'http://127.0.0.1:8081'
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path

$TargetValidation = @(& (Join-Path $PSScriptRoot 'Seed-TestData.ps1') -ValidateOnly 2>&1)
if ($LASTEXITCODE -ne 0 -or $TargetValidation -notcontains 'TEST_TARGET_VALIDATION=PASS') {
    throw 'HTTP ownership checks refused: Persistent TEST target validation failed.'
}
if (-not (Test-Path -LiteralPath $AccountsFile) -or -not (Test-Path -LiteralPath $ManifestPath)) {
    throw 'HTTP ownership checks require the authorized synthetic TEST seed and manifest.'
}
$Accounts = Get-Content -LiteralPath $AccountsFile -Raw | ConvertFrom-Json
$Manifest = Get-Content -LiteralPath $ManifestPath -Raw | ConvertFrom-Json
if ($Manifest.database -cne 'morphia3d_test') { throw 'HTTP ownership checks refused: seed manifest target did not verify.' }

function Get-TestToken($Account) {
    try {
        $Auth = Invoke-RestMethod -Uri "$BaseUrl/api/auth/login" -Method Post -ContentType 'application/json' `
            -Body (@{ email = $Account.email; password = $Account.password } | ConvertTo-Json -Compress) -TimeoutSec 15
    } catch {
        throw 'HTTP ownership checks could not authenticate a synthetic TEST customer.'
    }
    if ([string]::IsNullOrWhiteSpace($Auth.token) -or $Auth.role -ne 'USER' -or $Auth.status -ne 'ACTIVE') {
        throw 'HTTP ownership checks require two active USER customer identities.'
    }
    return $Auth.token
}

function Get-TestStatus([string] $Method, [string] $Path, [string] $Token = $null, $Body = $null,
        [string] $IdempotencyKey = $null) {
    $Headers = @{}
    if ($Token) { $Headers.Authorization = "Bearer $Token" }
    if ($IdempotencyKey) { $Headers['Idempotency-Key'] = $IdempotencyKey }
    $Request = @{ Uri = "$BaseUrl$Path"; Method = $Method; Headers = $Headers; TimeoutSec = 15; SkipHttpErrorCheck = $true }
    if ($null -ne $Body) {
        $Request.ContentType = 'application/json'
        $Request.Body = $Body | ConvertTo-Json -Depth 6 -Compress
    }
    try {
        return [int](Invoke-WebRequest @Request).StatusCode
    } catch {
        throw "HTTP ownership request $Method $Path did not produce an HTTP response."
    }
}

function Assert-ExpectedStatus([string] $Name, [int] $Expected, [string] $Method, [string] $Path,
        [string] $Token = $null, $Body = $null, [string] $IdempotencyKey = $null) {
    $Actual = Get-TestStatus $Method $Path $Token $Body $IdempotencyKey
    if ($Actual -ne $Expected) { throw "$Name expected HTTP $Expected; received HTTP $Actual." }
    "$Name=$Actual"
}

function Get-DesignStateCounts {
    $Sql = "SELECT (SELECT count(*) FROM design_pipeline_jobs)||'|'||(SELECT count(*) FROM design_reference_approvals);"
    $CountLine = (& docker exec 2dto3d-test-pg16 psql -U postgres -d morphia3d_test -v ON_ERROR_STOP=1 -Atc $Sql 2>$null | Out-String).Trim()
    if ($LASTEXITCODE -ne 0 -or $CountLine -notmatch '^\d+\|\d+$') { throw 'Could not verify that the HTTP probe left design state unchanged.' }
    return $CountLine
}

$TokenA = Get-TestToken $Accounts.customerA
$TokenB = Get-TestToken $Accounts.customerB
$IdentityA = Invoke-RestMethod -Uri "$BaseUrl/api/v1/me" -Method Get -Headers @{ Authorization = "Bearer $TokenA" } -TimeoutSec 15
$IdentityB = Invoke-RestMethod -Uri "$BaseUrl/api/v1/me" -Method Get -Headers @{ Authorization = "Bearer $TokenB" } -TimeoutSec 15
if ($IdentityA.role -ne 'USER' -or $IdentityA.accountStatus -ne 'ACTIVE' -or $IdentityA.id -eq $IdentityB.id) {
    throw 'HTTP ownership checks did not resolve Customer A and Customer B as distinct active USER identities.'
}

$ProjectA = [string]$Manifest.ownerA.imageProjectId
$ProjectB = [string]$Manifest.ownerB.textProjectId
$DetailA = Invoke-RestMethod -Uri "$BaseUrl/api/ai-studio/projects/$ProjectA" -Method Get -Headers @{ Authorization = "Bearer $TokenA" } -TimeoutSec 15
$DetailB = Invoke-RestMethod -Uri "$BaseUrl/api/ai-studio/projects/$ProjectB" -Method Get -Headers @{ Authorization = "Bearer $TokenB" } -TimeoutSec 15
$InputIdA = [string](@($DetailA.inputs | Where-Object { [int]$_.order -eq 0 } | Select-Object -First 1).inputId)
if ([string]::IsNullOrWhiteSpace($InputIdA)) { throw 'Customer A IMAGE project did not expose its saved input metadata.' }

$BeforeState = Get-DesignStateCounts
Assert-ExpectedStatus 'OWNER_A_DETAIL' 200 'Get' "/api/ai-studio/projects/$ProjectA" $TokenA
Assert-ExpectedStatus 'OWNER_B_DETAIL' 200 'Get' "/api/ai-studio/projects/$ProjectB" $TokenB
Assert-ExpectedStatus 'CROSS_DETAIL_A_TO_B' 404 'Get' "/api/ai-studio/projects/$ProjectB" $TokenA
Assert-ExpectedStatus 'CROSS_DETAIL_B_TO_A' 404 'Get' "/api/ai-studio/projects/$ProjectA" $TokenB
Assert-ExpectedStatus 'CROSS_TIMELINE_A_TO_B' 404 'Get' "/api/ai-studio/projects/$ProjectB/timeline" $TokenA
Assert-ExpectedStatus 'CROSS_TIMELINE_B_TO_A' 404 'Get' "/api/ai-studio/projects/$ProjectA/timeline" $TokenB
Assert-ExpectedStatus 'CROSS_PIPELINE_A_TO_B' 404 'Get' "/api/ai-studio/projects/$ProjectB/pipeline" $TokenA
Assert-ExpectedStatus 'CROSS_PIPELINE_B_TO_A' 404 'Get' "/api/ai-studio/projects/$ProjectA/pipeline" $TokenB
Assert-ExpectedStatus 'CROSS_ARTIFACT_INPUT_A_TO_B' 404 'Get' "/api/ai-studio/projects/$ProjectA/inputs/$InputIdA/content" $TokenB
Assert-ExpectedStatus 'UNAUTHENTICATED_PROJECT' 401 'Get' "/api/ai-studio/projects/$ProjectA"
Assert-ExpectedStatus 'UNAUTHENTICATED_TIMELINE' 401 'Get' "/api/ai-studio/projects/$ProjectA/timeline"
Assert-ExpectedStatus 'UNAUTHENTICATED_PIPELINE' 401 'Get' "/api/ai-studio/projects/$ProjectA/pipeline"
Assert-ExpectedStatus 'UNAUTHENTICATED_ARTIFACT' 401 'Get' "/api/ai-studio/projects/$ProjectA/inputs/$InputIdA/content"
Assert-ExpectedStatus 'USER_ADMIN_ENDPOINT' 403 'Get' '/api/admin/staff?page=0&size=1' $TokenA

# Approval requires an existing reference version. This structurally valid cross-owner probe uses
# an absent version id; the owner check must reject the project before any approval state can change.
$ProbeVersionId = [guid]::NewGuid().ToString()
Assert-ExpectedStatus 'CROSS_OWNER_APPROVAL_MUTATION' 404 'Post' "/api/ai-studio/projects/$ProjectA/references/$ProbeVersionId/approval" `
    $TokenB @{ decision = 'APPROVED'; feedback = 'Synthetic TEST owner-isolation check.' } 'persistent-test-cross-owner-approval-v1'
$AfterState = Get-DesignStateCounts
if ($AfterState -cne $BeforeState) { throw 'Cross-owner HTTP probes changed pipeline job or approval row counts.' }
'CROSS_OWNER_MUTATION_STATE=UNCHANGED'
