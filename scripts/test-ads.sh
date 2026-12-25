#!/bin/sh
# Runs the ad blocking tests of the app template and of Wrappli on the running emulator.
set -e
adb install -r -t $(ls shell/build/outputs/apk/debug/*.apk)
adb install -r -t $(ls shell/build/outputs/apk/androidTest/debug/*.apk)
adb install -r -t $(ls manager/build/outputs/apk/debug/*.apk)
adb install -r -t $(ls manager/build/outputs/apk/androidTest/debug/*.apk)
adb logcat -c
bad=0
for t in $(adb shell pm list instrumentation | tr -d '\r' | sed -n 's/^instrumentation:\(net.wzmn.wrappli[^ ]*\) .*/\1/p'); do
  echo "== $t"
  out=$(adb shell am instrument -w -r "$t"); echo "$out" | grep -vE "^INSTRUMENTATION_STATUS: (numtests|id|current|stream=$)" | tail -40
  echo "$out" | grep -q "^OK (" || bad=1
done
adb logcat -d -s WrappliTest Wrappli AndroidRuntime | tail -60
exit $bad
