@echo off
cd /d %~dp0
py -3 wol_relay.py
if errorlevel 1 (
  echo.
  echo Relay stopped with an error. Check README.md and wol_relay_config.json.
  pause
)
