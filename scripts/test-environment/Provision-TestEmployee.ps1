$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$LocalRoot = 'D:\2Dto3D\.test-environment'
$Secrets = Join-Path $LocalRoot 'secrets'
$AccountsFile = Join-Path $Secrets 'accounts.json'
$BaseUrl = 'http://127.0.0.1:8081'

function New-TestPassword {
    $bytes = [byte[]]::new(36)
    [System.Security.Cryptography.RandomNumberGenerator]::Fill($bytes)
    return [Convert]::ToBase64String($bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_')
}

function Protect-TestAccounts {
    $currentSid = [System.Security.Principal.WindowsIdentity]::GetCurrent().User.Value
    $allowed = @($currentSid, 'S-1-5-18')
    $directoryAcl = Get-Acl -LiteralPath $Secrets
    $directoryRules = @($directoryAcl.Access | Where-Object { $_.IsInherited -or $_.IdentityReference.Translate([System.Security.Principal.SecurityIdentifier]).Value -notin $allowed -or $_.FileSystemRights -ne [System.Security.AccessControl.FileSystemRights]::FullControl })
    if (-not $directoryAcl.AreAccessRulesProtected -or $directoryRules.Count -gt 0) { throw 'Employee provisioning refused: TEST secrets directory ACL is not restricted.' }
    $fileAcl = Get-Acl -LiteralPath $AccountsFile
    $fileRules = @($fileAcl.Access | ForEach-Object { $_.IdentityReference.Translate([System.Security.Principal.SecurityIdentifier]).Value })
    if (@($fileAcl.Access | Where-Object { $_.IdentityReference.Translate([System.Security.Principal.SecurityIdentifier]).Value -notin $allowed -or $_.FileSystemRights -ne [System.Security.AccessControl.FileSystemRights]::FullControl }).Count -gt 0) { throw 'Employee provisioning refused: TEST accounts file has an unexpected access rule.' }
    if (-not $fileAcl.AreAccessRulesProtected) { $fileAcl.SetAccessRuleProtection($true, $true); Set-Acl -LiteralPath $AccountsFile -AclObject $fileAcl }
    $fileAcl = Get-Acl -LiteralPath $AccountsFile
    $fileRules = @($fileAcl.Access | ForEach-Object { $_.IdentityReference.Translate([System.Security.Principal.SecurityIdentifier]).Value })
    if (-not $fileAcl.AreAccessRulesProtected -or @($fileRules | Where-Object { $_ -notin $allowed }).Count -gt 0 -or @($allowed | Where-Object { $_ -notin $fileRules }).Count -gt 0) { throw 'Employee provisioning refused: TEST accounts file ACL could not be restricted.' }
}

function Invoke-TestApi([string] $Path, [string] $Method, $Body = $null, [string] $Token = $null) {
    $headers = @{}
    if ($Token) { $headers.Authorization = "Bearer $Token" }
    $parameters = @{ Uri = "$BaseUrl$Path"; Method = $Method; Headers = $headers; TimeoutSec = 15 }
    if ($null -ne $Body) { $parameters.ContentType = 'application/json'; $parameters.Body = ConvertTo-Json -InputObject $Body -Depth 6 -Compress }
    try { return Invoke-RestMethod @parameters }
    catch {
        $status = if ($_.Exception.Response.StatusCode) { [int]$_.Exception.Response.StatusCode } else { 0 }
        throw "TEST API $Method $Path failed with HTTP $status; response content was withheld."
    }
}

& (Join-Path $PSScriptRoot 'Seed-TestData.ps1') -ValidateOnly | Out-Null
if (-not $?) { throw 'Persistent TEST target guard failed.' }
Protect-TestAccounts
$accounts = Get-Content -LiteralPath $AccountsFile -Raw | ConvertFrom-Json
if ($accounts.employee -is [string]) {
    $accounts.employee = [ordered]@{ email = 'employee@2dto3d.test'; password = (New-TestPassword) }
    [System.IO.File]::WriteAllText($AccountsFile, (ConvertTo-Json -InputObject $accounts -Depth 8), [System.Text.UTF8Encoding]::new($false))
}
if ($accounts.employee.email -cne 'employee@2dto3d.test' -or [string]::IsNullOrWhiteSpace([string]$accounts.employee.password) -or [string]$accounts.employee.password -match '[\r\n]') { throw 'Employee provisioning refused: local TEST Employee credential record is invalid.' }

$admin = $accounts.admin
$adminAuth = Invoke-TestApi '/api/auth/login' 'Post' @{ email = $admin.email; password = $admin.password }
if ($adminAuth.role -cne 'ADMIN' -or $adminAuth.status -cne 'ACTIVE' -or [string]::IsNullOrWhiteSpace([string]$adminAuth.token)) { throw 'TEST Admin credential did not resolve to ADMIN/ACTIVE.' }
$adminStaff = Invoke-TestApi '/api/admin/staff?page=0&size=100' 'Get' $null $adminAuth.token
if ($null -eq $adminStaff.content) { throw 'TEST Admin staff read endpoint returned an unexpected response.' }

$employee = $accounts.employee
try { $employeeAuth = Invoke-TestApi '/api/auth/login' 'Post' @{ email = $employee.email; password = $employee.password } }
catch {
    if ($_ -notmatch 'HTTP 401') { throw 'TEST Employee login failed; registration was not attempted.' }
    [void](Invoke-TestApi '/api/auth/register' 'Post' @{ name = 'Synthetic TEST Employee'; email = $employee.email; phone = ''; password = $employee.password })
    $employeeAuth = Invoke-TestApi '/api/auth/login' 'Post' @{ email = $employee.email; password = $employee.password }
}
if ($employeeAuth.role -cne 'USER' -or $employeeAuth.status -cne 'ACTIVE' -or [string]::IsNullOrWhiteSpace([string]$employeeAuth.token)) { throw 'TEST Employee did not retain the normal USER/ACTIVE registration contract.' }
$employeeIdentity = Invoke-TestApi '/api/v1/me' 'Get' $null $employeeAuth.token
if ($employeeIdentity.role -cne 'USER' -or $employeeIdentity.accountStatus -cne 'ACTIVE') { throw 'TEST Employee identity contract failed.' }

$matches = @($adminStaff.content | Where-Object { $_.email -ceq $employee.email })
if ($matches.Count -gt 1) { throw 'TEST Employee has duplicate staff profiles; no profile was changed.' }
if ($matches.Count -eq 0) {
    $profile = Invoke-TestApi '/api/admin/staff' 'Post' @{
        userId = [int]$employeeIdentity.id
        employeeNumber = 'TEST-EMP-0001'
        department = 'TEST Operations'
        jobTitle = 'Synthetic Test Employee'
        joinedAt = '2026-01-01'
    } $adminAuth.token
    $profileStatus = [string]$profile.status
} else {
    $profile = $matches[0]
    if ([int]$profile.userId -ne [int]$employeeIdentity.id -or $profile.role -cne 'USER' -or $profile.accountStatus -cne 'ACTIVE') { throw 'Existing TEST Employee staff profile has a mismatched identity; it was not changed.' }
    $profileStatus = [string]$profile.status
}
if ($profileStatus -eq 'PENDING') {
    $profile = Invoke-TestApi "/api/admin/staff/$($profile.id)/status" 'Patch' @{ status = 'ACTIVE'; reason = 'Activate synthetic TEST Employee fixture for isolated acceptance.' } $adminAuth.token
    $profileStatus = [string]$profile.status
}
if ($profileStatus -cne 'ACTIVE') { throw 'TEST Employee staff profile is not ACTIVE; no existing non-pending status was changed.' }
$employeeProfile = Invoke-TestApi '/api/v1/me/staff-profile' 'Get' $null $employeeAuth.token
if ($employeeProfile.status -cne 'ACTIVE' -or $employeeProfile.employeeNumber -cne 'TEST-EMP-0001') { throw 'TEST Employee staff profile did not resolve through the employee identity API.' }

$userDenied = $false
try { [void](Invoke-TestApi '/api/admin/staff?page=0&size=1' 'Get' $null $employeeAuth.token) }
catch { if ($_ -match 'HTTP 403') { $userDenied = $true } else { throw } }
if (-not $userDenied) { throw 'USER account unexpectedly accessed an ADMIN staff endpoint.' }
"EMPLOYEE_TEST=READY"
"EMPLOYEE_ROLE=USER"
"EMPLOYEE_PROFILE=ACTIVE"
"EMPLOYEE_SELF_CONTEXT=PASS"
"USER_ADMIN_DENIAL=403"
"ADMIN_STAFF_READ=PASS"
