@echo off
setlocal
cd /d "%~dp0"
if not "%~1"=="" goto single

if not exist "%~dp0PCRemoteServer.exe" goto python_loop
:loop
"%~dp0PCRemoteServer.exe"
echo.
echo Server stopped (exit code %errorlevel%). Restarting in 3 seconds... Press Ctrl+C to exit.
timeout /t 3 /nobreak >nul
goto loop

:python_loop
set "PY="
where py >nul 2>nul && set "PY=py -3"
if not defined PY (where python >nul 2>nul && set "PY=python")
if not defined PY (
  echo Python 3 is not installed. Run INSTALL.bat first.
  pause
  exit /b 1
)
:ploop
%PY% server.py
echo.
echo Server stopped (exit code %errorlevel%). Restarting in 3 seconds... Press Ctrl+C to exit.
timeout /t 3 /nobreak >nul
goto ploop

:single
if exist "%~dp0PCRemoteServer.exe" (
  "%~dp0PCRemoteServer.exe" %*
  goto end
)
set "PY="
where py >nul 2>nul && set "PY=py -3"
if not defined PY (where python >nul 2>nul && set "PY=python")
if not defined PY (
  echo Python 3 is not installed. Run INSTALL.bat first.
  pause
  exit /b 1
)
%PY% server.py %*
:end
if errorlevel 1 pause
