@echo off
rem Lets Windows users type "mc <command>" in Command Prompt or PowerShell.
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0mc.ps1" %*
