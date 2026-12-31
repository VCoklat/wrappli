#!/bin/sh
# Uses apps that Wrappli itself made (RealAppsTest: its settings, its key, the real ad lists) on the running emulator, each
# on a real site, as people do: open, scroll, tap, turn, leave and return, open again. An app that closes fails the test.
# Usage: smoke-sites.sh <folder with manager.apk and test.apk> <name for the log>
from=$1; name=$2; out=sites-$name; mkdir -p "$out"
manager=net.wzmn.wrappli
sites=${SITES:-https://mail.yahoo.com/,https://m.youtube.com/,https://www.detik.com/,https://www.instagram.com/,https://m.facebook.com/,https://www.tokopedia.com/,https://x.com/,https://www.reddit.com/}
bad=0
# nothing waits for ever for an emulator that is gone
adb() { timeout 300 adb "$@"; }
adb logcat -G 16M; adb logcat -c; adb logcat -b crash -c
for p in $(adb shell pm list packages | tr -d '\r' | sed -n 's/^package:\(net\.wzmn\.wrappli.*\)/\1/p'); do adb uninstall "$p" >/dev/null 2>&1; done
adb install -r -t "$from/manager.apk" >/dev/null && adb install -r -t "$from/test.apk" >/dev/null || { echo "$name: cannot be installed"; exit 1; }
adb shell am instrument -w -e class net.wzmn.wrappli.manager.RealAppsTest -e sites "$sites" "$manager.test/androidx.test.runner.AndroidJUnitRunner" | tail -5
adb logcat -d -s WrappliTest | tail -2
adb shell dumpsys webviewupdate | grep -i "current webview"
adb shell settings put system accelerometer_rotation 0
size=$(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1); w=${size%x*}; h=${size#*x}
rm -rf "$out/apks"; adb pull "/sdcard/Android/data/$manager/files/made" "$out/apks" >/dev/null 2>&1
made=0
for apk in "$out"/apks/*.apk; do
  [ -f "$apk" ] || continue
  timeout 60 adb shell true || { echo "$name: the emulator itself is gone"; exit 1; }
  made=$((made + 1)); pkg=$(basename "$apk" .apk)
  adb install -r "$apk" >/dev/null || { echo "$name $pkg: cannot be installed"; bad=1; continue; }
  adb logcat -b crash -c
  pid() { adb shell pidof "$pkg" | tr -d '\r' | cut -d' ' -f1; }
  open_it() { adb shell monkey -p "$pkg" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; }
  closed=
  check() {
    now=$(pid)
    if [ -z "$now" ] || [ "$now" != "$first" ]; then
      # Google Play services renew themselves soon after an emulator starts, and Android ends every app that has their
      # fonts open right then (seen 31 December 2026). Only that, in Android's own words, is not the app's doing.
      if adb logcat -b events -d | grep "am_kill" | grep ",$first,$pkg," | grep -q "depends on provider com.google.android.gms/"; then
        echo "$name $pkg: ended with Google Play services ($1), not counted"
      else closed="$closed $1"; fi
      open_it; sleep 6; first=$(pid)
    fi
  }
  open_it; sleep 3; first=$(pid); sleep 17; check opened
  adb shell screencap -p /sdcard/s.png && adb pull /sdcard/s.png "$out/$pkg.png" >/dev/null 2>&1
  for i in 1 2 3; do adb shell input swipe $((w/2)) $((h*3/4)) $((w/2)) $((h/4)) 250; sleep 2; done; check scrolled
  adb shell input tap $((w/2)) $((h/2)); sleep 12; check tapped
  adb shell settings put system user_rotation 1; sleep 5; adb shell settings put system user_rotation 0; sleep 4; check turned
  adb shell input keyevent KEYCODE_HOME; sleep 4; open_it; sleep 6; check returned
  # Opened fresh again and again: what happens while a page begins happens each time.
  for i in 1 2 3; do adb shell am force-stop "$pkg"; open_it; sleep 2; first=$(pid); sleep 9; check "started again ($i)"; done
  crash=$(adb logcat -b crash -d | grep -c -E "FATAL EXCEPTION|Fatal signal|\*\*\* \*\*\*")
  if [ -n "$closed" ] || [ "$crash" -gt 0 ]; then
    bad=1; echo "$name $pkg: CLOSED BY ITSELF:$closed (crash lines: $crash)"
    adb logcat -b crash -d | cut -c1-220 | grep -vE "^--" | head -60
    # who ended it, in Android's own words (the reasons since Android 11, the events before)
    adb shell dumpsys activity exit-info "$pkg" 2>/dev/null | grep -E "timestamp|reason=|description=" | head -40 | cut -c1-260
    adb logcat -b events -d | grep -E "am_kill|am_proc_died|am_crash|am_anr|am_low_memory" | grep -v "empty #" | tail -25 | cut -c1-220
    adb logcat -d | grep -E "$pkg" | grep -iE "kill|died|depends|force stop|obsolete|process .* gone|has died" | tail -20 | cut -c1-260
  else echo "$name $pkg: open all the time"; fi
  adb uninstall "$pkg" >/dev/null 2>&1
done
[ "$made" -ge 1 ] || { echo "$name: no app was made"; adb logcat -d | grep -E "TestRunner|AndroidRuntime|WrappliTest" | tail -30; bad=1; }
echo "$name: $made apps, $([ $bad = 0 ] && echo "none closed" || echo "NOT GOOD")"
for f in "$out"/*.png; do [ -f "$f" ] && echo "SHOT ${f} $(python3 -c "import base64,io,sys
from PIL import Image
i=Image.open(sys.argv[1]).convert('RGB');i.thumbnail((300,540));b=io.BytesIO();i.save(b,'JPEG',quality=50);print(base64.b64encode(b.getvalue()).decode())" "$f")"; done
exit $bad
