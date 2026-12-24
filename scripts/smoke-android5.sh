#!/bin/sh
# Installs the demo app (made from :shelllite) on the running emulator and uses it against a page
# served from this machine: load, download, pull to refresh, rotation, and a start with the server
# gone (the cache). Fails when something is missing or the app crashed. Screenshots and log go to smoke/.
apk=$1
pkg=net.wzmn.wrappli.demo
mkdir -p smoke
site=$(mktemp -d)
cat > "$site/index.html" <<'HTML'
<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width">
<title>Lite smoke</title><body style="background:#fff;color:#000"><h1>Lite smoke</h1><p>Wrappli Lite on Android 5</p>
<script>if(!localStorage.getItem('d')){localStorage.setItem('d','1');setTimeout(function(){location.href='/smoke.bin'},4000)}</script>
HTML
echo "downloaded" > "$site/smoke.bin"
python3 -m http.server 8000 --directory "$site" > smoke/server.txt 2>&1 &
server=$!
# The screenshots also go into the run's log, as base64: readable where the artifact cannot be fetched.
finish() {
  kill $server 2>/dev/null
  for f in smoke/*.png; do [ -f "$f" ] && echo "SHOT ${f#smoke/} $(base64 -w0 "$f")"; done
}
trap finish EXIT

adb logcat -c
adb install -r "$apk" > smoke/install.txt 2>&1
cat smoke/install.txt
grep -q Success smoke/install.txt || exit 1

open_app() { adb shell am start -W -n "$pkg/net.wzmn.wrappli.lite.MainActivity"; }
shot() { adb shell screencap -p /sdcard/s.png && adb pull /sdcard/s.png "smoke/$1.png" >/dev/null; }
loads() { adb logcat -d -s WrappliLite | grep -c "loaded: Lite smoke"; }
fail() { echo "FAILED: $1"; adb logcat -d > smoke/logcat.txt; cat smoke/server.txt; grep -E "WrappliLite|AndroidRuntime" smoke/logcat.txt | tail -40; exit 1; }

open_app; sleep 25; shot 1-first-open
[ "$(loads)" -ge 1 ] || fail "the page did not load"
sleep 10
adb shell ls /sdcard/Download/ | tee smoke/downloads.txt
grep -q "smoke" smoke/downloads.txt || fail "the download is not in Download/"

# Pull down at the top of the page.
size=$(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1)
w=${size%x*}; h=${size#*x}
before=$(loads)
adb shell input swipe $((w / 2)) $((h / 5)) $((w / 2)) $((h * 9 / 10)) 400; sleep 8; shot 2-pulled
[ "$(loads)" -gt "$before" ] || fail "pull to refresh did not load the page again"

# Away and back, and a rotation.
adb shell input keyevent KEYCODE_HOME; sleep 3; open_app; sleep 5
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 1; sleep 6; shot 3-rotated
adb shell settings put system user_rotation 0; sleep 3

# The server gone, the app closed for good and opened again: the page comes from the cache.
kill $server; sleep 2
adb logcat -d > smoke/logcat-before.txt
adb shell am force-stop "$pkg"; adb logcat -c; open_app; sleep 15; shot 4-offline
[ "$(loads)" -ge 1 ] || fail "the page did not come from the cache"

adb logcat -d > smoke/logcat.txt
if grep -A30 "FATAL EXCEPTION" smoke/logcat-before.txt smoke/logcat.txt; then exit 1; fi
if grep -hE "(VerifyError|NoSuchMethodError|NoClassDefFoundError|NoSuchFieldError).*wrappli|wrappli.*(VerifyError|NoSuchMethodError|NoClassDefFoundError|NoSuchFieldError)" smoke/logcat-before.txt smoke/logcat.txt; then exit 1; fi
adb shell ps | grep -q "$pkg" || { echo "$pkg is not running"; exit 1; }
echo "Android 5 smoke test passed"
