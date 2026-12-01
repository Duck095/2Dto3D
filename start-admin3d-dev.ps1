$ErrorActionPreference = 'Stop'

$worktree = (Resolve-Path $PSScriptRoot).Path
$backend = Join-Path $worktree '2Dto3D_BE'
$frontend = Join-Path $worktree '2Dto3D_FE'
$workspace = Split-Path -Parent (Split-Path -Parent $worktree)
$logs = Join-Path $workspace '.run\admin3d-dev-runtime'
$branch = (& git -C $worktree branch --show-current).Trim()

if ($branch -ne 'codex/admin3d-mesh-color-catalog-01') {
    throw "Refusing to start Admin3D DEV from unexpected branch: $branch"
}

foreach ($port in @(3002, 8082)) {
    $listener = Get-NetTCPConnection -State Listen -LocalPort $port -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($listener) {
        $owner = Get-CimInstance Win32_Process -Filter "ProcessId = $($listener.OwningProcess)"
        throw "Port $port is already owned by PID $($listener.OwningProcess) ($($owner.Name)); no process was stopped."
    }
}

$database = (& docker exec admin3d-dev-pg16 psql -U postgres -d admin3d_dev -Atc "select current_database()||'|'||(select version from flyway_schema_history where success order by installed_rank desc limit 1)" 2>&1).Trim()
if ($LASTEXITCODE -ne 0 -or $database -ne 'admin3d_dev|32') {
    throw "Admin3D DEV PostgreSQL identity check failed (expected admin3d_dev|32); no runtime was started."
}

$bash = (Get-Command bash.exe -ErrorAction Stop).Source
$node = (Get-Command node.exe -ErrorAction Stop).Source
$null = New-Item -ItemType Directory -Path $logs -Force
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$backendOut = Join-Path $logs "backend-$stamp.out.log"
$backendErr = Join-Path $logs "backend-$stamp.err.log"
$frontendOut = Join-Path $logs "frontend-$stamp.out.log"
$frontendErr = Join-Path $logs "frontend-$stamp.err.log"

$backendProcess = Start-Process -FilePath $bash `
    -ArgumentList './run-admin3d-dev.sh' `
    -WorkingDirectory $backend `
    -WindowStyle Hidden `
    -RedirectStandardOutput $backendOut `
    -RedirectStandardError $backendErr `
    -PassThru

$backendReady = $false
for ($attempt = 0; $attempt -lt 90; $attempt++) {
    if ($backendProcess.HasExited) { break }
    try {
        $response = Invoke-WebRequest -Uri 'http://127.0.0.1:8082/api/auth/ping' -UseBasicParsing -TimeoutSec 2
        if ([int]$response.StatusCode -eq 200 -and $response.Content.Trim() -eq 'ok') {
            $backendReady = $true
            break
        }
    } catch { }
    Start-Sleep -Seconds 1
}
if (-not $backendReady) {
    throw "Admin3D DEV backend did not become healthy. Inspect logs: $backendOut and $backendErr"
}

$oldBackendPort = $env:BACKEND_PORT
$oldDisableOpen = $env:VITE_DISABLE_BROWSER_OPEN
$oldApiBase = $env:VITE_API_BASE_URL
try {
    $env:BACKEND_PORT = '8082'
    $env:VITE_DISABLE_BROWSER_OPEN = 'true'
    Remove-Item Env:VITE_API_BASE_URL -ErrorAction SilentlyContinue
    $frontendProcess = Start-Process -FilePath $node `
        -ArgumentList @('.\node_modules\vite\bin\vite.js', '--host', '127.0.0.1', '--port', '3002', '--strictPort') `
        -WorkingDirectory $frontend `
        -WindowStyle Hidden `
        -RedirectStandardOutput $frontendOut `
        -RedirectStandardError $frontendErr `
        -PassThru
} finally {
    if ($null -eq $oldBackendPort) { Remove-Item Env:BACKEND_PORT -ErrorAction SilentlyContinue } else { $env:BACKEND_PORT = $oldBackendPort }
    if ($null -eq $oldDisableOpen) { Remove-Item Env:VITE_DISABLE_BROWSER_OPEN -ErrorAction SilentlyContinue } else { $env:VITE_DISABLE_BROWSER_OPEN = $oldDisableOpen }
    if ($null -eq $oldApiBase) { Remove-Item Env:VITE_API_BASE_URL -ErrorAction SilentlyContinue } else { $env:VITE_API_BASE_URL = $oldApiBase }
}

$frontendReady = $false
$proxyReady = $false
for ($attempt = 0; $attempt -lt 30; $attempt++) {
    if ($frontendProcess.HasExited) { break }
    try {
        $page = Invoke-WebRequest -Uri 'http://127.0.0.1:3002/admin/products' -UseBasicParsing -TimeoutSec 2
        $proxy = Invoke-WebRequest -Uri 'http://127.0.0.1:3002/api/auth/ping' -UseBasicParsing -TimeoutSec 2
        $frontendReady = [int]$page.StatusCode -eq 200
        $proxyReady = [int]$proxy.StatusCode -eq 200 -and $proxy.Content.Trim() -eq 'ok'
        if ($frontendReady -and $proxyReady) { break }
    } catch { }
    Start-Sleep -Seconds 1
}
if (-not $frontendReady -or -not $proxyReady) {
    throw "Admin3D DEV frontend/proxy check failed. Inspect logs: $frontendOut and $frontendErr"
}

Start-Sleep -Seconds 2
$backendListener = Get-NetTCPConnection -State Listen -LocalPort 8082 -ErrorAction Stop | Select-Object -First 1
$frontendListener = Get-NetTCPConnection -State Listen -LocalPort 3002 -ErrorAction Stop | Select-Object -First 1
if ($backendProcess.HasExited -or $frontendProcess.HasExited) {
    throw 'A DEV process exited immediately after its health checks.'
}

[pscustomobject]@{
    Branch = $branch
    Database = $database
    BackendPid = $backendListener.OwningProcess
    BackendHealth = 'HTTP 200 /api/auth/ping'
    FrontendPid = $frontendListener.OwningProcess
    Frontend = 'HTTP 200 /admin/products'
    FrontendProxy = 'HTTP 200 /api/auth/ping -> backend 8082'
    LogDirectory = $logs
} | Format-List
