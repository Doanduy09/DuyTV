@echo off
chcp 65001 >nul
powershell -ExecutionPolicy Bypass -File "%~dp0setup_samsung_super_tvbox.ps1" %*
pause
