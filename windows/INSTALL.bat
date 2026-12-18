@echo off
setlocal
cd /d %~dp0
where py >nul 2>nul
if errorlevel 1 (
  echo Python 3 is not installed. Install it from https://www.python.org/downloads/windows/
  pause
  exit /b 1
)
py -3 -m pip install --upgrade pip
if errorlevel 1 goto :error
py -3 -m pip install -r requirements.txt
if errorlevel 1 goto :error
echo.
echo Installation finished. Run START.bat
pause
exit /b 0
:error
echo Installation failed.
pause
exit /b 1
