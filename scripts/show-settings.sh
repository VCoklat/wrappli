#!/bin/sh
# Pictures of the settings screens, light and dark, on an emulator; each must open. Usage: show-settings.sh <manager.apk>
# They also go into the run's log as base64.
set -u
out=settings-shots; mkdir -p $out; pkg=net.wzmn.wrappli.manager; bad=0
adb install -r -g "$1"
pkg=$(adb shell pm list packages | tr -d '\r' | sed -n 's/^package:\(net\.wzmn\.wrappli[a-z.]*\)$/\1/p' | head -1)
adb shell cmd locale set-app-locales "$pkg" --locales id
dump() { adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml; }
tap() { # by text or description; scrolls down to find it
  for i in 1 2 3 4 5 6 7; do
    # Android's own "Pixel Launcher isn't responding" lies over everything
    b=$(dump | tr '>' '\n' | grep -E 'resource-id="android:id/aerr_(wait|close)"' | tail -1 | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p')
    if [ -n "$b" ]; then echo "closing Android's own message"; w=$1; set -- $b; adb shell input tap $((($1+$3)/2)) $((($2+$4)/2)); set -- "$w"; sleep 3; fi
    b=$(dump | tr '>' '\n' | grep -E "(text|content-desc)=\"$1\"" | head -1 | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p')
    if [ -n "$b" ]; then set -- $b; adb shell input tap $((($1+$3)/2)) $((($2+$4)/2)); sleep 3; return 0; fi
    [ $i -lt 3 ] && sleep 2 || adb shell input swipe 540 1500 540 700 300
  done
  echo "NOT FOUND: $1"; bad=1; return 1
}
shot() { adb shell screencap -p /sdcard/s.png; adb pull /sdcard/s.png $out/$1.png >/dev/null; python3 -c "
import base64,io,sys
from PIL import Image
i=Image.open('$out/$1.png').convert('RGB'); i.thumbnail((540,1200)); b=io.BytesIO(); i.save(b,'JPEG',quality=70); print('SHOT $1',base64.b64encode(b.getvalue()).decode())"; }
adb shell am start -W -n "$(adb shell cmd package resolve-activity --brief -c android.intent.category.LAUNCHER "$pkg" | tail -1 | tr -d '\r')"; sleep 6
tap "Setelan"; shot 1-wrappli
tap "Setelan default aplikasi"; shot 2-groups
adb shell input swipe 540 1700 540 500 400; sleep 1; shot 3-groups-more
tap "Browser dan salinan offline"; shot 4-browser; adb shell input keyevent 4; sleep 2
adb shell input swipe 540 500 540 1900 300; sleep 1
tap "Kecepatan dan hemat data"; shot 5-speed
adb shell cmd uimode night yes; sleep 4; shot 6-speed-dark; adb shell input keyevent 4; sleep 2; shot 7-groups-dark
adb logcat -d -b crash | grep -A12 "FATAL EXC" && bad=1
exit $bad
