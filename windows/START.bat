@echo off
setlocal
cd /d %~dp0
if "%PCREMOTE_PIN%"=="" set /p PCREMOTE_PIN=Enter a PIN with 6-12 digits (leave blank for a random PIN): 
if not "%PCREMOTE_PIN%"=="" set PCREMOTE_PIN=%PCREMOTE_PIN%
set PCREMOTE_PORT=8765
py -3 server.py
pause
