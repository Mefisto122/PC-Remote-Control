# Removes the SYSTEM unlock agent scheduled task and stops the agent process.
$ErrorActionPreference = 'SilentlyContinue'
Stop-ScheduledTask -TaskName 'PCRemoteUnlockAgent'
Unregister-ScheduledTask -TaskName 'PCRemoteUnlockAgent' -Confirm:$false
Get-CimInstance Win32_Process -Filter "Name='PCRemoteServer.exe'" | Where-Object { $_.CommandLine -match '--unlock-agent' } |
    ForEach-Object { Stop-Process -Id $_.ProcessId -Force }
Get-CimInstance Win32_Process -Filter "Name='python.exe'" | Where-Object { $_.CommandLine -match '--unlock-agent' } |
    ForEach-Object { Stop-Process -Id $_.ProcessId -Force }
Write-Host 'Unlock agent removed.'
