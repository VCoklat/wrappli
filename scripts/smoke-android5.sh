#!/bin/sh
# Installs the demo app on the running emulator, opens it and its second screen state, and fails
# when it crashed or is no longer running. Screenshots and the log go to smoke/.
apk=$1
pkg=net.wzmn.wrappli.demo
mkdir -p smoke
adb logcat -c
adb install -r "$apk" > smoke/install.txt 2>&1
cat smoke/install.txt
grep -q Success smoke/install.txt || exit 1

open_app() { adb shell am start -W -n "$pkg/net.wzmn.wrappli.shell.MainActivity"; }
shot() { adb shell screencap -p /sdcard/s.png && adb pull /sdcard/s.png "smoke/$1.png" >/dev/null; }

open_app; sleep 25; shot 1-first-open
# Away and back, and a rotation: the screens' other paths.
adb shell input keyevent KEYCODE_HOME; sleep 3; open_app; sleep 5; shot 2-back
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 1; sleep 6; shot 3-rotated
adb shell settings put system user_rotation 0; sleep 3
# Closed for good and opened again.
adb shell am force-stop "$pkg"; open_app; sleep 10; shot 4-again

adb logcat -d > smoke/logcat.txt
if grep -A30 "FATAL EXCEPTION" smoke/logcat.txt; then exit 1; fi
if grep -E "(VerifyError|NoSuchMethodError|NoClassDefFoundError|NoSuchFieldError).*wrappli|wrappli.*(VerifyError|NoSuchMethodError|NoClassDefFoundError|NoSuchFieldError)" smoke/logcat.txt; then exit 1; fi
adb shell ps | grep -q "$pkg" || { echo "$pkg is not running"; exit 1; }
echo "Android 5 smoke test passed"
