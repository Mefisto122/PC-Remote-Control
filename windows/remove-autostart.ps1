# Removes the Startup folder shortcut created by install-autostart.ps1.
$lnkPath = Join-Path ([Environment]::GetFolderPath('Startup')) 'PC Remote Control Server.lnk'
if (Test-Path -LiteralPath $lnkPath) {
    Remove-Item -LiteralPath $lnkPath -Force
    Write-Host "Autostart removed: $lnkPath"
} else {
    Write-Host "Autostart shortcut not found."
}
