# Installs the SYSTEM unlock agent as a scheduled task that starts at boot.
# The agent lets the phone unlock the PC on the Windows logon / lock screen
# and enables automatic Windows sign-in. Run as administrator.
$ErrorActionPreference = 'Stop'
$principal = New-Object Security.Principal.WindowsPrincipal([Security.Principal.WindowsIdentity]::GetCurrent())
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    throw 'Run this script as Administrator (INSTALL-UNLOCK-AGENT.bat does it automatically).'
}
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$exe = Join-Path $here 'PCRemoteServer.exe'
if (Test-Path -LiteralPath $exe) {
    $action = New-ScheduledTaskAction -Execute $exe -Argument '--unlock-agent'
} else {
    $py = (Get-Command python.exe -ErrorAction SilentlyContinue).Source
    if (-not $py) { $py = (Get-Command py.exe -ErrorAction SilentlyContinue).Source }
    if (-not $py) { throw 'PCRemoteServer.exe or Python not found.' }
    $action = New-ScheduledTaskAction -Execute $py -Argument "`"$(Join-Path $here 'server.py')`" --unlock-agent"
}
$trigger = New-ScheduledTaskTrigger -AtStartup
$taskPrincipal = New-ScheduledTaskPrincipal -UserId 'SYSTEM' -LogonType ServiceAccount -RunLevel Highest
$settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries `
    -ExecutionTimeLimit ([TimeSpan]::Zero) -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 1) `
    -MultipleInstances IgnoreNew
Register-ScheduledTask -TaskName 'PCRemoteUnlockAgent' -Action $action -Trigger $trigger `
    -Principal $taskPrincipal -Settings $settings -Description 'PC Remote Control: unlock on the logon screen' -Force | Out-Null
Start-ScheduledTask -TaskName 'PCRemoteUnlockAgent'
Write-Host 'Unlock agent installed and started (task PCRemoteUnlockAgent, runs as SYSTEM at boot).'
Write-Host 'Now open the phone app: PC tab -> set the Windows password and enable automatic sign-in.'
