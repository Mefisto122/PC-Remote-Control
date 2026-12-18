@echo off
cd /d %~dp0
setlocal
set "TAILSCALE=%ProgramFiles%\Tailscale IPN\tailscale-ipn.exe"
set "RUSTDESK=%ProgramFiles%\RustDesk\rustdesk.exe"
if not exist "%TAILSCALE%" set "TAILSCALE=%ProgramFiles(x86)%\Tailscale IPN\tailscale-ipn.exe"
if not exist "%RUSTDESK%" set "RUSTDESK=%LOCALAPPDATA%\Programs\RustDesk\rustdesk.exe"
if exist "%TAILSCALE%" start "" "%TAILSCALE%"
if exist "%RUSTDESK%" start "" "%RUSTDESK%"
if not exist "%TAILSCALE%" echo Start Tailscale from the Windows Start menu.
if not exist "%RUSTDESK%" echo Start RustDesk from the Windows Start menu.
echo.
echo Keep Tailscale and RustDesk running on the PC. Never configure router port forwarding.
pause
