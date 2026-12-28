#!/bin/sh
# An app with the app lock on the running emulator (Android 9): the screen lock's PIN is asked for, Back leaves the app
# covered, and the PIN opens it. Usage: smoke-lock.sh demo-locked.apk
apk=$1; pkg=net.wzmn.wrappli.demo2; out=smoke-lock; mkdir -p $out
finish() {
  adb shell locksettings clear --old 1234 >/dev/null 2>&1
  for f in $out/*.png; do [ -f "$f" ] && echo "SHOT lock-${f#$out/} $(base64 -w0 "$f")"; done
}
trap finish EXIT
shot() { adb shell screencap -p /sdcard/s.png; adb pull /sdcard/s.png "$out/$1.png" >/dev/null; }
fail() { echo "FAILED: $1"; shot failed; top; adb logcat -b crash -d | tail -40; adb logcat -d -s Wrappli AndroidRuntime | tail -20; exit 1; }
top() { adb shell dumpsys activity activities | grep -E "mResumedActivity|ResumedActivity:" | head -2; }
crashed() { adb logcat -b crash -d | grep -q "Process: $pkg"; }
dump_ui() {
  for _i in 1 2 3; do
    if adb shell "rm -f /sdcard/ui.xml && uiautomator dump /sdcard/ui.xml" >/dev/null 2>&1; then
      ui_xml=$(adb shell cat /sdcard/ui.xml 2>/dev/null)
      case "$ui_xml" in
        *'<hierarchy'*) printf '%s' "$ui_xml"; return 0 ;;
      esac
    fi
    sleep 1
  done
  echo "WARN: uiautomator dump failed" >&2
  return 1
}
# 0 = covered, 1 = not covered, 2 = screen could not be read
lock_state() {
  ui=$(dump_ui) || return 2
  printf '%s' "$ui" | grep -qi 'text="Unlock"'
}
# Waits until the screen in front is of package $1.
front() {
  n=0
  while [ $n -lt 15 ]; do crashed && fail "the app crashed"; top | grep -q "$1" && return 0; n=$((n + 1)); sleep 2; done
  fail "$1 did not come to the front"
}
adb logcat -b crash -c
adb shell locksettings set-pin 1234
adb install -r "$apk" || exit 1
adb shell monkey -p $pkg -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
front com.android.settings; shot asked
adb shell input keyevent KEYCODE_BACK; sleep 1
top | grep -q com.android.settings && adb shell input keyevent KEYCODE_BACK
front $pkg; sleep 3
top | grep -q $pkg || fail "asked again without being told to"
n=0; until lock_state; do n=$((n + 1)); [ $n -gt 8 ] && fail "not covered after Back"; sleep 2; done
shot covered
adb shell am force-stop $pkg; adb shell monkey -p $pkg -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
front com.android.settings; sleep 1
adb shell input text 1234; adb shell input keyevent KEYCODE_ENTER
front $pkg; sleep 4; shot opened
lock_state; st=$?
[ "$st" -eq 0 ] && fail "still covered after the PIN"
[ "$st" -eq 2 ] && fail "could not read the screen after the PIN"
crashed && fail "the app crashed"
echo "App lock smoke test passed"
