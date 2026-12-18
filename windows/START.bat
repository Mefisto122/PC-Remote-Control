@echo off
setlocal
cd /d "%~dp0"
if exist "%~dp0PCRemoteServer.exe" (
  "%~dp0PCRemoteServer.exe" %*
  goto :end
)
set "PY="
where py >nul 2>nul && set "PY=py -3"
if not defined PY (
  where python >nul 2>nul && set "PY=python"
)
if not defined PY (
  echo Python 3 is not installed. Run INSTALL.bat first.
  pause
  exit /b 1
)
%PY% server.py %*
:end
if errorlevel 1 pause
