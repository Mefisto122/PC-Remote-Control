# Creates a shortcut in the current user's Startup folder.
$ErrorActionPreference = 'Stop'
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$startup = [Environment]::GetFolderPath('Startup')
$lnkPath = Join-Path $startup 'PC Remote Control Server.lnk'
$ws = New-Object -ComObject WScript.Shell
$lnk = $ws.CreateShortcut($lnkPath)
$exe = Join-Path $here 'PCRemoteServer.exe'
if (Test-Path -LiteralPath $exe) {
    $lnk.TargetPath = $exe
} else {
    $py = (Get-Command py.exe -ErrorAction SilentlyContinue).Source
    if ($py) {
        $lnk.TargetPath = $py
        $lnk.Arguments = "-3 `"$here\server.py`""
    } else {
        $python = (Get-Command python.exe -ErrorAction SilentlyContinue).Source
        if (-not $python) { throw 'Python not found. Run INSTALL.bat first.' }
        $lnk.TargetPath = $python
        $lnk.Arguments = "`"$here\server.py`""
    }
}
$lnk.WorkingDirectory = $here
$lnk.WindowStyle = 7
$lnk.Description = 'PC Remote Control Server'
$lnk.Save()
Write-Host "Autostart installed: $lnkPath"
Write-Host "The server will start minimized at Windows logon."
