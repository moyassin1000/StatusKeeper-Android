#!/usr/bin/env bash
set -euo pipefail
mkdir -p store-output
adb wait-for-device
adb shell wm size 1080x1920
adb shell wm density 400
# Only on the disposable emulator: suppress background launcher ANR dialogs.
adb shell settings put global hide_error_dialogs 1
adb shell settings put secure anr_show_background 0
adb shell settings put global show_first_crash_dialog 0
adb shell am force-stop com.google.android.apps.nexuslauncher || true
adb shell am force-stop com.android.launcher3 || true
adb shell input keyevent 82
adb shell settings put system screen_off_timeout 1800000
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
adb install -r app/build/outputs/apk/release/app-release.apk
testapk=$(find app/build/outputs/apk/androidTest/release -name '*.apk' | head -n 1)
test -n "$testapk"
adb install -r "$testapk"
adb shell pm grant com.statuskeeper.local android.permission.POST_NOTIFICATIONS || true
# Synthetic source fixture only. No WhatsApp account or user data.
adb shell 'mkdir -p /sdcard/Android/media/com.whatsapp/WhatsApp/Media/.Statuses'
for f in app/src/androidTest/assets/store-demo/*; do
  adb push "$f" "/sdcard/Android/media/com.whatsapp/WhatsApp/Media/.Statuses/$(basename "$f")"
done
set +e
adb shell am instrument -w -e class com.statuskeeper.local.StoreScreenshotTest com.statuskeeper.local.test/androidx.test.runner.AndroidJUnitRunner | tee store-output/capture-log.txt
set -e
adb shell run-as com.statuskeeper.local ls files/store-capture | tr -d '\r' | while read -r name; do
  case "$name" in *.png) adb exec-out run-as com.statuskeeper.local cat "files/store-capture/$name" > "store-output/$name";; esac
done
python3 - <<'PY'
from PIL import Image
from pathlib import Path
files=sorted(Path("store-output").glob("*.png"))
for f in files:
    with Image.open(f) as im:
        im.verify()
    with Image.open(f) as im:
        assert im.size==(1080,1920), (f,im.size)
        assert max(b-a for a,b in im.convert("RGB").getextrema())>40, f
Path("store-output/README.txt").write_text("Authentic UI captured on an Android API 35 emulator from the 2.9.1 release source, using synthetic sample media. Test-only signing and debuggability. No user files or account data. Do not publish the capture-only APK. Review each screenshot before uploading to Google Play.\n",encoding="utf-8")
print("Verified PNG files:",len(files))
assert len(files)>=6, "Fewer than six valid screenshots"
PY
grep -q 'OK (' store-output/capture-log.txt
