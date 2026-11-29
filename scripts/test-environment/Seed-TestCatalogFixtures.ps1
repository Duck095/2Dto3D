$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$LocalRoot = 'D:\2Dto3D\.test-environment'
$AccountsFile = Join-Path $LocalRoot 'secrets\accounts.json'
$BaseUrl = 'http://127.0.0.1:8081'

& (Join-Path $PSScriptRoot 'Seed-TestData.ps1') -ValidateOnly | Out-Null
if (-not $?) { throw 'Persistent TEST target guard failed.' }
$accounts = Get-Content -LiteralPath $AccountsFile -Raw | ConvertFrom-Json
try { $auth = Invoke-RestMethod -Uri "$BaseUrl/api/auth/login" -Method Post -ContentType 'application/json' -Body (@{ email = $accounts.admin.email; password = $accounts.admin.password } | ConvertTo-Json -Compress) -TimeoutSec 10 }
catch { throw 'TEST Admin login failed; catalog fixtures were not changed.' }
if ($auth.role -cne 'ADMIN' -or $auth.status -cne 'ACTIVE' -or [string]::IsNullOrWhiteSpace([string]$auth.token)) { throw 'Catalog fixture operation requires the TEST ADMIN/ACTIVE identity.' }
$headers = @{ Authorization = "Bearer $($auth.token)" }

function Invoke-CatalogApi([string] $Path, [string] $Method, $Body = $null) {
    $params = @{ Uri = "$BaseUrl$Path"; Method = $Method; Headers = $headers; TimeoutSec = 15 }
    if ($null -ne $Body) { $params.ContentType = 'application/json'; $params.Body = ConvertTo-Json -InputObject $Body -Depth 8 -Compress }
    try {
        $result = Invoke-RestMethod @params
        if ($null -eq $result) { return }
        if ($result -is [System.Collections.IEnumerable] -and $result -isnot [string] -and $result -isnot [System.Collections.IDictionary]) {
            foreach ($item in $result) { $item }
        } else { $result }
    }
    catch {
        $status = if ($_.Exception.Response.StatusCode) { [int]$_.Exception.Response.StatusCode } else { 0 }
        throw "TEST catalog API $Method $Path failed with HTTP $status; response content was withheld."
    }
}

$colors = @(Invoke-CatalogApi '/api/colors/' 'Get')
$colorFixtures = @(
    @{ name = 'TEST Ocean Blue'; hexCode = '#247BA0' },
    @{ name = 'TEST Citrus Yellow'; hexCode = '#F3C969' }
)
foreach ($fixture in $colorFixtures) {
    $matches = @($colors | Where-Object { $_.name -ceq $fixture.name })
    if ($matches.Count -gt 1) { throw "Duplicate TEST color fixture exists: $($fixture.name)." }
    if ($matches.Count -eq 1) {
        if ($matches[0].hexCode -cne $fixture.hexCode) { throw "Existing TEST color fixture differs: $($fixture.name). No update was applied." }
    } else {
        [void](Invoke-CatalogApi '/api/colors/create' 'Post' $fixture)
    }
}
$colors = @(Invoke-CatalogApi '/api/colors/' 'Get')
$colorIds = @{}
foreach ($fixture in $colorFixtures) {
    $matches = @($colors | Where-Object { $_.name -ceq $fixture.name -and $_.hexCode -ceq $fixture.hexCode })
    if ($matches.Count -ne 1 -or [int]$matches[0].colorId -le 0) { throw "TEST color fixture read-back failed: $($fixture.name)." }
    $colorIds[$fixture.name] = [int]$matches[0].colorId
}

$materials = @(Invoke-CatalogApi '/api/materials/' 'Get')
$materialFixtures = @(
    @{ name = 'TEST PLA'; type = 'PLA'; pricePerGram = 0.05; stockQuantity = 0.0; unit = 'g'; colors = @(@{ colorId = $colorIds['TEST Ocean Blue']; quantity = 0.0 }, @{ colorId = $colorIds['TEST Citrus Yellow']; quantity = 0.0 }) },
    @{ name = 'TEST Resin'; type = 'Resin'; pricePerGram = 0.08; stockQuantity = 0.0; unit = 'g'; colors = @(@{ colorId = $colorIds['TEST Ocean Blue']; quantity = 0.0 }) }
)
foreach ($fixture in $materialFixtures) {
    $matches = @($materials | Where-Object { $_.name -ceq $fixture.name })
    if ($matches.Count -gt 1) { throw "Duplicate TEST material fixture exists: $($fixture.name)." }
    if ($matches.Count -eq 1) {
        $actual = $matches[0]
        if ($actual.type -cne $fixture.type -or [double]$actual.pricePerGram -ne [double]$fixture.pricePerGram -or [double]$actual.stockQuantity -ne 0 -or $actual.unit -cne 'g' -or $actual.isAvailable -cne 'AVAILABLE') {
            throw "Existing TEST material fixture differs: $($fixture.name). No update was applied."
        }
        $expectedColorIds = @($fixture.colors | ForEach-Object { [int]$_.colorId } | Sort-Object)
        $actualColorIds = @($actual.colors | ForEach-Object { [int]$_.colorId } | Sort-Object)
        if (($expectedColorIds -join ',') -cne ($actualColorIds -join ',')) { throw "Existing TEST material-color relationships differ: $($fixture.name)." }
    } else {
        [void](Invoke-CatalogApi '/api/materials/create' 'Post' $fixture)
    }
}

$materialReadback = @(Invoke-CatalogApi '/api/materials/' 'Get')
foreach ($fixture in $materialFixtures) {
    $matches = @($materialReadback | Where-Object { $_.name -ceq $fixture.name })
    if ($matches.Count -ne 1 -or @($matches[0].colors).Count -ne @($fixture.colors).Count) { throw "TEST material fixture read-back failed: $($fixture.name)." }
}
"TEST_COLORS=$($colorFixtures.Count)"
"TEST_MATERIALS=$($materialFixtures.Count)"
"TEST_MATERIAL_COLOR_RELATIONSHIPS=3"
"TEST_CATALOG_PUBLIC_READBACK=PASS"
"TEST_CATALOG_RERUN_POLICY=CREATE_MISSING_ONLY_NEVER_UPDATE_EXISTING"
