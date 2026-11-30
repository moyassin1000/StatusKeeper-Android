#!/usr/bin/env sh
# Standalone fallback launcher (Gradle 8.13 is required).
# Android Studio can import this project and configure Gradle automatically.
if command -v gradle >/dev/null 2>&1; then
  exec gradle "$@"
fi
echo "Gradle is not installed. Open this project in Android Studio, or install Gradle 8.13." >&2
exit 1
