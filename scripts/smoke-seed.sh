#!/bin/sh
# The very APK of the release, started for the first time: its packed ad lists are there, unpacked and whole, within a minute.
# Usage: smoke-seed.sh wrappli.apk (on an emulator that allows adb root)
pkg=net.wzmn.wrappli; d=/data/data/$pkg/files/adblock; t=$(mktemp -d)
unzip -q "$1" 'assets/adblock/*' -d "$t" && for f in domains rules; do xz -dk "$t/assets/adblock/$f.bin.xz"; done
adb root >/dev/null; sleep 3; adb wait-for-device; adb install -r "$1" >/dev/null || { echo "not installed"; exit 1; }
adb shell monkey -p $pkg -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
# (adb before Android 7 does not say whether a command failed)
n=0; while [ $n -lt 60 ] && adb shell ls $d/rules.bin 2>&1 | grep -q "No such"; do n=$((n + 1)); sleep 1; done; sleep 2
for f in domains rules; do
  adb pull "$d/$f.bin" "$t/$f.now" >/dev/null 2>&1 && cmp "$t/$f.now" "$t/assets/adblock/$f.bin" || { echo "::error::$f.bin is not there, or damaged"; adb logcat -d | grep -E "Wrappli|AndroidRuntime" | tail -40; exit 1; }
done
echo "ad lists unpacked after $n s: $(wc -c < "$t/domains.now") + $(wc -c < "$t/rules.now") bytes"
