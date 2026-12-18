@echo off
cd /d %~dp0
setlocal
where winget >nul 2>nul
if errorlevel 1 (
  echo Windows Package Manager winget is required. Install "App Installer" from Microsoft Store, then retry.
  pause
  exit /b 1
)
echo This setup installs the official Tailscale and RustDesk packages via winget.
echo No inbound router ports are configured.
choice /C YN /M "Continue"
if errorlevel 2 exit /b 0
winget install --id Tailscale.Tailscale --exact --source winget --accept-package-agreements --accept-source-agreements
if errorlevel 1 goto failed
winget install --id RustDesk.RustDesk --exact --source winget --accept-package-agreements --accept-source-agreements
if errorlevel 1 goto failed
choice /C YN /M "Install Python 3.12 for the optional home WoL relay"
if errorlevel 2 goto done
winget install --id Python.Python.3.12 --exact --source winget --accept-package-agreements --accept-source-agreements
if errorlevel 1 goto failed
:done
echo.
echo Installation finished. Review README.md before connecting devices.
pause
exit /b 0
:failed
echo.
echo Installation did not finish. Check the winget message above and retry.
pause
exit /b 1
