#!/bin/sh
# Runs the tests of the app template and of Wrappli that need Android on the running emulator: ad blocking, slow lines.
set -e
# (silent, and gone at the end: the runner waits for whatever still holds its output)
python3 scripts/slow-server.py > /dev/null 2>&1 &
server=$!
trap 'kill $server 2>/dev/null || true' EXIT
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
if [ $bad = 1 ]; then
  echo "== what crashed"
  adb logcat -b crash -d | tail -90
  adb logcat -d | grep -iE "has died|killing|lowmem|am_crash|FATAL|signal [0-9]|tombstone|cr_.*crash" | tail -40
fi
exit $bad
