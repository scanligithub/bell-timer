#!/bin/bash
# Emulator smoke test, run inside the emulator step of the workflow
# (adb is already connected to a booted emulator).
#
# What this proves: the APK installs and launches on stock Android,
# the activity comes to the foreground, and the process survives a
# screen-off + forced-Doze cycle without crashing.
# What it cannot prove: nubia MyOS background freezing on the real
# phone — that still needs the on-device diagnostic log.
set -euo pipefail
PKG=com.li.belltimer

echo "== install =="
adb install -r bell-timer.apk
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS || true

echo "== launch =="
adb shell am start -n "$PKG/.MainActivity"
sleep 5
adb shell dumpsys activity activities | grep -m1 -E "topResumedActivity|mResumedActivity" || true
PID=$(adb shell pidof "$PKG" | tr -d '\r')
[ -n "$PID" ] || { echo "FAIL: process not running after launch"; exit 1; }
echo "process running, pid=$PID"

echo "== screen off + force doze =="
adb shell input keyevent 223   # KEYCODE_SLEEP
adb shell dumpsys deviceidle force-idle || true
sleep 10
adb shell dumpsys deviceidle unforce || true
adb shell input keyevent 224   # KEYCODE_WAKEUP
sleep 2

echo "== relaunch after doze =="
adb shell am start -n "$PKG/.MainActivity"
sleep 3
PID2=$(adb shell pidof "$PKG" | tr -d '\r')
[ -n "$PID2" ] || { echo "FAIL: process gone after doze cycle"; exit 1; }
echo "process alive after doze, pid=$PID2"

echo "== crash check =="
if adb logcat -d | grep -E "FATAL EXCEPTION" -A5 | grep -q "$PKG"; then
  echo "FAIL: fatal exception for $PKG in logcat"
  adb logcat -d | grep -E "FATAL EXCEPTION" -A15 | head -40
  exit 1
fi
echo "smoke test passed"
