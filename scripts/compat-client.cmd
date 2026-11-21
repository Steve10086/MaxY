@echo off
rem Runs compat-client.ps1 without depending on the PowerShell execution policy (this process only).
rem Usage: scripts\compat-client.cmd -Set tb [-ForceVanilla]
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0compat-client.ps1" %*
