#!/bin/bash
# Runs the walkthrough on a connected emulator. Usage: emulator.sh name WxH density
mkdir -p out
adb shell wm size "$2"; adb shell wm density "$3"
adb shell settings put global hidden_api_policy 1
adb shell cmd immersive_mode confirm 2>/dev/null
adb shell settings put secure immersive_mode_confirmations confirmed
adb shell settings put system accelerometer_rotation 0
adb shell settings put global hide_error_dialogs 1
adb shell input keyevent 82
sleep 25   # let the system settle after the resolution change
adb install -r -g "$(find apks -name 'app-debug.apk')" && adb install -r -g "$(find apks -name '*androidTest.apk')"
adb logcat -c
adb shell am instrument -w com.inkspire.studio.test/androidx.test.runner.AndroidJUnitRunner | tee out/result.txt
adb exec-out screencap -p > out/final.png
adb logcat -d > out/logcat.txt
adb pull /sdcard/Android/data/com.inkspire.studio/files/shots out/ || true
adb shell dumpsys meminfo com.inkspire.studio > out/meminfo.txt
echo "--- test log"; grep -E "InkTest|Inkspire|FATAL|ANR in|has died|am_crash|AndroidRuntime|DEBUG   :|libinkengine" out/logcat.txt | cut -c20-260 | head -150
grep -E "TOTAL PSS|Native Heap|Graphics" out/meminfo.txt
grep -q "^OK" out/result.txt
