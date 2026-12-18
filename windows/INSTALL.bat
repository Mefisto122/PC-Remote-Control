@echo off
setlocal
cd /d "%~dp0"
set "PY="
where py >nul 2>nul && set "PY=py -3"
if not defined PY (
  where python >nul 2>nul && set "PY=python"
)
if not defined PY (
  echo Python 3 is not installed. Install it from https://www.python.org/downloads/windows/
  echo During installation enable "Add python.exe to PATH".
  pause
  exit /b 1
)
%PY% -m pip install --upgrade pip
if errorlevel 1 goto :error
%PY% -m pip install -r requirements.txt
if errorlevel 1 goto :error
echo.
echo Installation finished. Run START.bat
pause
exit /b 0
:error
echo Installation failed.
pause
exit /b 1
