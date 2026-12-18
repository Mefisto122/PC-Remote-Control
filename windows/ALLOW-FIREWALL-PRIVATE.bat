@echo off
setlocal
netsh advfirewall firewall add rule name="PC Remote Control 8765" dir=in action=allow protocol=TCP localport=8765 profile=private
if errorlevel 1 echo Could not add the firewall rule. Run this file as Administrator.
if not errorlevel 1 echo Rule added for the Private network profile only.
pause
