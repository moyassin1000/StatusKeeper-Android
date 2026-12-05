@echo off
setlocal
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File "%~dp0sign-release.ps1"
set "RESULT=%ERRORLEVEL%"
if not "%RESULT%"=="0" echo Signing failed. No new key was created.
pause
exit /b %RESULT%
