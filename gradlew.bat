@echo off
where gradle >nul 2>nul
if %ERRORLEVEL% EQU 0 (
  gradle %*
) else (
  echo Gradle is not installed. Open this project in Android Studio or install Gradle 8.13.
  exit /b 1
)
