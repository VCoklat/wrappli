#!/bin/sh
# Opens the demo app on the running emulator against a site with a certificate nobody vouches for and an HTTP Basic
# sign-in (as gomuks web is): the question about the certificate, a wrong password, the right one.
# Usage: smoke-signin.sh demo.apk [plain: over http, port 8000]
apk=$1; kind=$2
pkg=net.wzmn.wrappli.demo
out=smoke-signin; mkdir -p $out
keys=$(mktemp -d)
openssl req -x509 -newkey rsa:2048 -nodes -days 30 -subj "/CN=gomuks" -addext "subjectAltName=IP:10.0.2.2" -keyout "$keys/k.pem" -out "$keys/c.pem" 2>/dev/null
python3 scripts/signin-server.py $([ "$kind" = plain ] || echo "$keys/c.pem" "$keys/k.pem") > $out/server.txt 2>&1 &
server=$!
# The screenshots also go into the run's log, as base64: readable where the artifact cannot be fetched.
finish() {
  kill $server 2>/dev/null
  for f in $out/*.png; do [ -f "$f" ] && echo "SHOT ${f#$out/} $(base64 -w0 "$f")"; done
}
trap finish EXIT

fail() {
  echo "FAILED: $1"
  adb shell screencap -p /sdcard/s.png && adb pull /sdcard/s.png $out/failed.png >/dev/null
  cat $out/server.txt; grep -o '<node[^>]*EditText[^>]*>' $out/ui.xml 2>/dev/null; head -c 4000 $out/ui.xml 2>/dev/null; echo
  adb logcat -b crash -d | tail -40
  adb logcat -d -s Wrappli WrappliLite AndroidRuntime chromium | tail -40
  exit 1
}
open_app() { adb shell monkey -p $pkg -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; }
crashed() { adb logcat -b crash -d | grep -q "Process: $pkg"; }
# The middle of what shows text $1 (or, with "hint:", is a field to type in: the n-th).
where() {
  rm -f $out/ui.xml
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml $out/ui.xml >/dev/null 2>&1
  python3 - "$1" $out/ui.xml <<'P'
import re, sys, xml.etree.ElementTree as E
want = sys.argv[1]
try: nodes = list(E.parse(sys.argv[2]).iter('node'))
except Exception: sys.exit(1)
if want.startswith('field:'):
    found = [n for n in nodes if n.get('class') == 'android.widget.EditText'][int(want[6:]):]
else:
    found = [n for n in nodes if want.lower() == n.get('text', '').lower() or (len(want) > 20 and want.lower() in n.get('text', '').lower())]
    found.sort(key=lambda n: n.get('clickable') != 'true')
if not found: sys.exit(1)
a, b, c, d = map(int, re.findall(r'\d+', found[0].get('bounds')))
print((a + c) // 2, (b + d) // 2)
P
}
await() {
  n=0
  while [ $n -lt 25 ]; do
    crashed && fail "the app crashed (waiting for \"$1\")"
    at=$(where "$1") && return 0
    n=$((n + 1)); sleep 2
  done
  fail "\"$1\" did not show"
}
tap() { await "$1"; adb shell input tap $at; sleep 2; }
# The keyboard moves the dialog up while it opens: a tap may still land on the field before.
into() {
  n=0
  while [ $n -lt 6 ]; do
    tap "field:$1"; where "field:$1" >/dev/null
    python3 - "$1" $out/ui.xml <<'P' && return 0
import sys, xml.etree.ElementTree as E
try: l = [n for n in E.parse(sys.argv[2]).iter('node') if n.get('class') == 'android.widget.EditText']
except Exception: sys.exit(1)
i = int(sys.argv[1]); sys.exit(0 if len(l) > i and l[i].get('focused') == 'true' else 1)
P
    n=$((n + 1))
  done
  fail "field $1 does not take the focus"
}
type_in() { into 0; adb shell input text "$1"; into 1; adb shell input text "$2"; adb shell screencap -p /sdcard/s.png; adb pull /sdcard/s.png "$out/$2.png" >/dev/null; tap "Sign in"; }

adb logcat -c; adb logcat -b crash -c
adb install -r "$apk" || exit 1
open_app
if [ "$kind" != plain ]; then tap "Trust this certificate until it expires"; fi
type_in tester wrong
await "Wrong user name or password."
adb shell screencap -p /sdcard/s.png; adb pull /sdcard/s.png $out/refused.png >/dev/null
type_in tester right
sleep 5
crashed && fail "the app crashed"
grep -q "result?201" $out/server.txt || fail "not signed in"
# Android 6 to 9 ask before files are saved; Android 5 does not.
if [ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" -ge 23 ]; then
  await "Allow"
  # The app stays "started" under Android's question, so the app lock does not take it for left.
  adb shell dumpsys activity $pkg | grep -m1 "mStopped="
  adb shell dumpsys activity $pkg | grep -q "mStopped=true" && fail "the app counts as left while Android asks"
  tap "Allow"
  sleep 3
  # The full template then asks whether they are wanted, once for both.
  [ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" -ge 28 ] && tap "Download"
  sleep 5
  # Two downloads started before the answer: both are kept.
  for f in smoke-file smoke-second; do
    adb shell cat /sdcard/Download/$f.txt | grep -q "from the page" || fail "$f is not in Download/"
  done
  crashed && fail "the app crashed"
fi
# Closed and opened again: the certificate is not asked about again.
adb shell am force-stop $pkg; open_app
[ "$kind" = plain ] || await "Sign in"
crashed && fail "the app crashed on the second start"
echo "Sign-in smoke test passed"
