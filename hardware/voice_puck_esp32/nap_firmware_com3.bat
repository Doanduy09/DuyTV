@echo off
echo [SECURITY] Pre-compiled firmware.bin has been removed from git.
echo Copy secrets.h.example to secrets.h, fill your Wi-Fi credentials, then compile:
echo   pio run -t upload --upload-port COM3
pause
