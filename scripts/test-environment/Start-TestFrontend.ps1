$ErrorActionPreference = 'Stop'
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$FrontendRoot = Join-Path $RepoRoot '2Dto3D_FE'
$LocalRoot = 'D:\2Dto3D\.test-environment'
$PidPath = Join-Path $LocalRoot 'secrets\frontend-test.pid'
$LogPath = Join-Path $LocalRoot 'logs\frontend-test.log'
$ErrorLogPath = Join-Path $LocalRoot 'logs\frontend-test-error.log'
$ViteCli = Join-Path $FrontendRoot 'node_modules\vite\bin\vite.js'

if (-not (Test-Path -LiteralPath $ViteCli)) { throw 'Frontend dependencies are missing; install them before starting TEST Frontend.' }
if (Test-Path -LiteralPath $PidPath) {
    $existingPid = 0
    if ([int]::TryParse((Get-Content -LiteralPath $PidPath -Raw).Trim(), [ref]$existingPid)) {
        $existing = Get-CimInstance Win32_Process -Filter "ProcessId = $existingPid" -ErrorAction SilentlyContinue
        if ($existing -and $existing.CommandLine -match 'vite\.js.*--port\s+3001') { throw 'TEST Frontend is already running on port 3001.' }
    }
}
$active3000 = @(Get-NetTCPConnection -State Listen -LocalPort 3000 -ErrorAction SilentlyContinue)
if ($active3000.Count -gt 0) { 'EXISTING_FRONTEND_3000=UNCHANGED' }
$active3001 = @(Get-NetTCPConnection -State Listen -LocalPort 3001 -ErrorAction SilentlyContinue)
if ($active3001.Count -gt 0) { throw 'Port 3001 is occupied; TEST Frontend was not started.' }
try { $backend = Invoke-WebRequest -Uri 'http://127.0.0.1:8081/api/products?page=0&size=1' -TimeoutSec 5 } catch { throw 'Persistent TEST Backend at 127.0.0.1:8081 is not reachable.' }
if ([int]$backend.StatusCode -ne 200) { throw 'Persistent TEST Backend readiness check failed.' }

$oldBackendPort = $env:BACKEND_PORT
$oldApiBaseUrl = $env:VITE_API_BASE_URL
$oldDemoMode = $env:VITE_DEMO_MODE
$oldStudioFlag = $env:VITE_FEATURE_AI_STUDIO
$oldCartFlag = $env:VITE_FEATURE_CART
$oldCheckoutFlag = $env:VITE_FEATURE_CHECKOUT
$oldQuoteFlag = $env:VITE_FEATURE_PRINT_QUOTE
$oldDisableOpen = $env:VITE_DISABLE_BROWSER_OPEN
try {
    $env:BACKEND_PORT = '8081'
    $env:VITE_API_BASE_URL = '/api'
    $env:VITE_DEMO_MODE = 'false'
    $env:VITE_FEATURE_AI_STUDIO = 'true'
    $env:VITE_FEATURE_CART = 'false'
    $env:VITE_FEATURE_CHECKOUT = 'false'
    $env:VITE_FEATURE_PRINT_QUOTE = 'false'
    $env:VITE_DISABLE_BROWSER_OPEN = 'true'
    $arguments = '"{0}" --host 127.0.0.1 --port 3001 --strictPort' -f $ViteCli
    $process = Start-Process -FilePath 'node.exe' -ArgumentList $arguments -WorkingDirectory $FrontendRoot -PassThru -WindowStyle Hidden -RedirectStandardOutput $LogPath -RedirectStandardError $ErrorLogPath
} finally {
    $env:BACKEND_PORT = $oldBackendPort
    $env:VITE_API_BASE_URL = $oldApiBaseUrl
    $env:VITE_DEMO_MODE = $oldDemoMode
    $env:VITE_FEATURE_AI_STUDIO = $oldStudioFlag
    $env:VITE_FEATURE_CART = $oldCartFlag
    $env:VITE_FEATURE_CHECKOUT = $oldCheckoutFlag
    $env:VITE_FEATURE_PRINT_QUOTE = $oldQuoteFlag
    $env:VITE_DISABLE_BROWSER_OPEN = $oldDisableOpen
}
Set-Content -LiteralPath $PidPath -Value $process.Id -NoNewline
$deadline = (Get-Date).AddSeconds(30)
do {
    Start-Sleep -Milliseconds 500
    $process.Refresh()
    if ($process.HasExited) { Remove-Item -LiteralPath $PidPath -Force -ErrorAction SilentlyContinue; throw 'TEST Frontend exited during startup; inspect the TEST Frontend error log.' }
    try { $page = Invoke-WebRequest -Uri 'http://127.0.0.1:3001/' -TimeoutSec 2; break } catch { }
} while ((Get-Date) -lt $deadline)
if (-not $page -or [int]$page.StatusCode -ne 200) { throw 'TEST Frontend did not become ready on port 3001.' }
"TEST_FRONTEND_URL=http://127.0.0.1:3001"
"TEST_FRONTEND_PID=$($process.Id)"
"TEST_FRONTEND_BACKEND_PORT=8081"
"TEST_FRONTEND_AI_STUDIO=true"
