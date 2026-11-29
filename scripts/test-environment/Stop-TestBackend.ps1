$ErrorActionPreference = 'Stop'
$PidFile = 'D:\2Dto3D\.test-environment\secrets\backend-test.pid'
$ListenerPidFile = 'D:\2Dto3D\.test-environment\secrets\backend-test-listener.pid'
$ModeFile = 'D:\2Dto3D\.test-environment\secrets\backend-test-mode.txt'
if (-not (Test-Path -LiteralPath $PidFile)) { 'TEST_BACKEND=NOT_RUNNING'; exit 0 }
$LauncherPid = [int](Get-Content -LiteralPath $PidFile -Raw).Trim()
if (-not (Test-Path -LiteralPath $ListenerPidFile)) { throw 'TEST listener PID evidence is missing; no process was stopped.' }
$ListenerPid = [int](Get-Content -LiteralPath $ListenerPidFile -Raw).Trim()
$Launcher = Get-CimInstance Win32_Process -Filter "ProcessId = $LauncherPid" -ErrorAction SilentlyContinue
$Listener = Get-CimInstance Win32_Process -Filter "ProcessId = $ListenerPid" -ErrorAction SilentlyContinue
$CurrentListener = (Get-NetTCPConnection -State Listen -LocalPort 8081 -ErrorAction SilentlyContinue |
        Select-Object -First 1 -ExpandProperty OwningProcess)
if (-not $Launcher -or -not $Listener) { throw 'TEST backend process evidence is incomplete; no process was stopped.' }
$StopIdentityValid = $Launcher.CommandLine -match 'morphia-3d-0\.0\.1-SNAPSHOT\.jar' `
    -and $Launcher.CommandLine -match 'spring\.profiles\.active=persistent-test' `
    -and $Launcher.CommandLine -match 'spring\.config\.additional-location' `
    -and $Launcher.CommandLine -match '8081' `
    -and $Listener.CommandLine -match 'morphia-3d-0\.0\.1-SNAPSHOT\.jar' `
    -and $Listener.CommandLine -match 'spring\.profiles\.active=persistent-test' `
    -and $Listener.ParentProcessId -eq $LauncherPid -and $CurrentListener -eq $ListenerPid
if (-not $StopIdentityValid) {
    throw 'Saved PID does not match the TEST backend identity; no process was stopped.'
}
Stop-Process -Id $ListenerPid
Wait-Process -Id $ListenerPid -Timeout 20 -ErrorAction SilentlyContinue
if (Get-Process -Id $ListenerPid -ErrorAction SilentlyContinue) { throw 'TEST listener did not stop cleanly; launcher was left untouched.' }
Stop-Process -Id $LauncherPid
Wait-Process -Id $LauncherPid -Timeout 20 -ErrorAction SilentlyContinue
if (Get-Process -Id $LauncherPid -ErrorAction SilentlyContinue) { throw 'TEST launcher did not stop cleanly; no other process was touched.' }
$PortReleaseDeadline = (Get-Date).AddSeconds(10)
do {
    $RemainingListener = Get-NetTCPConnection -State Listen -LocalPort 8081 -ErrorAction SilentlyContinue
    if (-not $RemainingListener) { break }
    if ((Get-Date) -ge $PortReleaseDeadline) { throw 'Port 8081 remains occupied after stopping the owned TEST backend.' }
    Start-Sleep -Milliseconds 250
} while ($true)
Remove-Item -LiteralPath $PidFile -Force
Remove-Item -LiteralPath $ListenerPidFile -Force
Remove-Item -LiteralPath $ModeFile -Force -ErrorAction SilentlyContinue
'TEST_BACKEND=STOPPED'
