$ErrorActionPreference = 'Stop'
$LocalRoot = 'D:\2Dto3D\.test-environment'
$PidPath = Join-Path $LocalRoot 'secrets\frontend-test.pid'
if (-not (Test-Path -LiteralPath $PidPath)) { 'TEST_FRONTEND=NOT_RUNNING'; return }
$frontendPid = 0
if (-not [int]::TryParse((Get-Content -LiteralPath $PidPath -Raw).Trim(), [ref]$frontendPid) -or $frontendPid -le 0) { throw 'TEST Frontend PID record is invalid; no process was stopped.' }
$process = Get-CimInstance Win32_Process -Filter "ProcessId = $frontendPid" -ErrorAction SilentlyContinue
if (-not $process) { Remove-Item -LiteralPath $PidPath -Force; 'TEST_FRONTEND=ALREADY_STOPPED'; return }
if ($process.CommandLine -notmatch 'vite\.js.*--host\s+127\.0\.0\.1.*--port\s+3001') { throw 'Recorded PID is not the isolated TEST Frontend; no process was stopped.' }
Stop-Process -Id $frontendPid -Force
Remove-Item -LiteralPath $PidPath -Force
'TEST_FRONTEND=STOPPED'
