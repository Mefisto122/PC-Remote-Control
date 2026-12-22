@echo off
setlocal
cd /d "%~dp0"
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
%PY% -m pip install --upgrade pip
%PY% -m pip install -r requirements.txt pyinstaller
if errorlevel 1 goto :error
%PY% -m PyInstaller --noconfirm --clean --onefile --console --name PCRemoteServer --icon app.ico ^
  --add-data "web;web" ^
  --hidden-import pyscreeze --hidden-import pytweening --hidden-import mouseinfo ^
  --hidden-import pygetwindow --hidden-import pymsgbox --hidden-import pyrect ^
  --hidden-import pyperclip --hidden-import psutil ^
  server.py
if errorlevel 1 goto :error
echo.
echo Built: %~dp0dist\PCRemoteServer.exe
pause
exit /b 0
:error
echo Build failed.
pause
exit /b 1
