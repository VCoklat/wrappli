#!/bin/sh
# YouTube in an app made by Wrappli, on an emulator with as little memory as a cheap phone: does the app stay open, also
# when the engine's process is stopped twice in a row, as Android does when memory runs out? $1: the app, $2: a name.
# $3 = strict: fails when the app was closed. What was seen goes to smoke-youtube/ and into the log.
apk=$1; name=$2; strict=$3
pkg=net.wzmn.wrappli.demo
out=smoke-youtube; mkdir -p $out
adb root >/dev/null 2>&1; sleep 3; adb wait-for-device
adb uninstall $pkg >/dev/null 2>&1
adb install -r "$apk" || exit 1
adb logcat -G 8M; adb logcat -c
size=$(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1); w=${size%x*}; h=${size#*x}
pid() { adb shell pidof $pkg | tr -d '\r' | cut -d' ' -f1; }
sandbox() { adb shell ps -A | grep sandboxed_process | awk '{print $2}' | tr -d '\r'; }
shot() { adb shell screencap -p /sdcard/s.png && adb pull /sdcard/s.png "$out/$name-$1.png" >/dev/null 2>&1; }
mem() { echo "$name $1: app $(adb shell dumpsys meminfo $pkg | grep -m1 'TOTAL' | awk '{print $2}') kB; engine $(for p in $(sandbox); do adb shell cat /proc/$p/smaps_rollup 2>/dev/null | awk '/^Pss:/{print $2}'; done | tr '\n' ' ') kB; free $(adb shell cat /proc/meminfo | awk '/MemAvailable/{print $2}') kB"; }
bad=0
alive() { now=$(pid); if [ "$now" != "$first" ]; then echo "$name $1: THE APP WAS CLOSED (was $first, is '$now')"; bad=1; first=$now; else echo "$name $1: open"; fi; }
start() { adb shell am start -W -n $pkg/net.wzmn.wrappli.shell.MainActivity "$@" | grep -E "Status|TotalTime"; }
adb shell dumpsys webviewupdate | grep -i "current webview"
start; sleep 30; first=$(pid); mem home; shot 1-home; alive home
for i in 1 2 3 4; do adb shell input swipe $((w/2)) $((h*3/4)) $((w/2)) $((h/4)) 300; sleep 3; done; mem scrolled; alive scrolled
start -a android.intent.action.VIEW -d "https://m.youtube.com/watch?v=aqz-KE-bpKQ"; sleep 25; adb shell input tap $((w/2)) $((h/5)); sleep 20; mem video; shot 2-video; alive video
adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 1; sleep 8; adb shell settings put system user_rotation 0; sleep 6; alive turned
adb shell input keyevent KEYCODE_HOME; sleep 10; start; sleep 10; mem back; alive back
adb shell am send-trim-memory $pkg RUNNING_CRITICAL; sleep 3; alive trimmed
# As when memory runs out
for n in 1 2 3; do for p in $(sandbox); do adb shell kill -9 $p; done; sleep 9; alive "engine stopped $n"; shot "3-stopped-$n"; done
# The app itself crashes while in use: the next start offers a note of why
adb shell am crash $pkg; sleep 4; start; sleep 8
how=$(adb logcat -d | grep -o "a note is offered.*" | tail -1 | tr -d '\r'); shot 4-note
case $how in
  *screen) adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml | grep -q -i 'text="share"' || how= ;;
  *notification) adb shell dumpsys notification --noredact | grep -A40 "pkg=$pkg" | grep -q "closed by itself" || how= ;;
esac
if [ -n "$how" ]; then echo "$name note: $how"; else echo "$name note: none"; [ "$name" != now ] || bad=1; fi
adb logcat -d > $out/$name.txt
grep -E "FATAL EXCEPTION|Fatal signal|aw_browser_terminator|wasn't handled|lowmemorykiller.*wrappli|the page's process" $out/$name.txt | head -20
grep -A25 "FATAL EXCEPTION" $out/$name.txt | head -60
for f in $out/$name-*.png; do echo "SHOT ${f#$out/} $(python3 -c "import base64,io,sys
from PIL import Image
i=Image.open(sys.argv[1]).convert('RGB');i.thumbnail((360,640));b=io.BytesIO();i.save(b,'JPEG',quality=55);print(base64.b64encode(b.getvalue()).decode())" "$f")"; done
[ "$strict" != strict ] || exit $bad
