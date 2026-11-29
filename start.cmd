@echo off
setlocal
"%SystemRoot%\System32\WindowsPowerShell\v1.0\powershell.exe" -NoLogo -NoProfile -ExecutionPolicy Bypass -File "%~dp0portable.ps1" %*
set "TONGXI_EXIT=%ERRORLEVEL%"
if not "%TONGXI_EXIT%"=="0" (
  echo.
  echo Startup failed. Read the messages above. Press any key to close.
  pause >nul
)
exit /b %TONGXI_EXIT%
