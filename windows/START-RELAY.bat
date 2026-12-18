@echo off
setlocal
cd /d "%~dp0"
set "CFGDIR=%APPDATA%\PCRemote"
if not exist "%CFGDIR%" mkdir "%CFGDIR%"
if exist "%~dp0PCRemoteRelay.exe" (
  "%~dp0PCRemoteRelay.exe" --port 9443 --cert "%CFGDIR%\relay-cert.pem" --key "%CFGDIR%\relay-key.pem" %*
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
%PY% "%~dp0..\relay\relay_server.py" --port 9443 --cert "%CFGDIR%\relay-cert.pem" --key "%CFGDIR%\relay-key.pem" %*
:end
if errorlevel 1 pause
