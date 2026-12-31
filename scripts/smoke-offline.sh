#!/bin/sh
# A site that opens offline by its own service worker (HomeSuite's Office) in the app on the running emulator:
# with a certificate only accepted in the app the engine takes no service worker; with the home certificate authority
# installed on the phone the site opens again after its server is gone. Usage: smoke-offline.sh demo.apk…
# (the same package each time, for instance without and with the offline mode). Needs an emulator that allows adb root.
pkg=net.wzmn.wrappli.demo; out=smoke-offline; mkdir -p $out
keys=$(mktemp -d)
openssl req -x509 -newkey rsa:2048 -nodes -days 30 -subj "/CN=Home CA" -keyout "$keys/ca.key" -out "$keys/ca.pem" 2>/dev/null
openssl req -newkey rsa:2048 -nodes -subj "/CN=home" -keyout "$keys/k.pem" -out "$keys/r.pem" 2>/dev/null
printf 'subjectAltName=IP:10.0.2.2\nbasicConstraints=CA:FALSE\n' > "$keys/x"
openssl x509 -req -in "$keys/r.pem" -CA "$keys/ca.pem" -CAkey "$keys/ca.key" -CAcreateserial -days 30 -extfile "$keys/x" -out "$keys/c.pem" 2>/dev/null
server=
serve() { python3 scripts/offline-server.py "$keys/c.pem" "$keys/k.pem" >> $out/server.txt 2>&1 & server=$!; sleep 1; }
finish() {
  kill $server 2>/dev/null
  for f in $out/*.png; do [ -f "$f" ] && echo "SHOT offline-${f#$out/} $(base64 -w0 "$f")"; done
}
trap finish EXIT
shot() { adb shell screencap -p /sdcard/s.png; adb pull /sdcard/s.png "$out/$1.png" >/dev/null; }
ui() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml; }
fail() { echo "FAILED: $1"; shot failed; cat $out/server.txt; ui | grep -oE 'text="[^"]+"'; adb logcat -d -s Wrappli AndroidRuntime chromium cr_X509Util | tail -40; exit 1; }
# The page's title, which the app's bar shows.
await() {
  n=0
  while [ $n -lt 25 ]; do ui | grep -qi "text=\"$1\"" && return 0; n=$((n + 1)); sleep 2; done
  fail "\"$1\" did not show ($2)"
}
tap() {
  await "$1" tap
  at=$(ui | grep -oiE "text=\"$1\"[^>]*bounds=\"[^\"]*\"" | tail -1 | sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/')
  set -- $at; adb shell input tap $((($1 + $3) / 2)) $((($2 + $4) / 2))
}
open_app() { adb shell am force-stop $pkg; adb shell monkey -p $pkg -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; }
fresh() { adb uninstall $pkg >/dev/null 2>&1; adb install -r "$1" >/dev/null || fail "not installed"; open_app; }

serve
fresh "$1"
tap "Trust this certificate until it expires"
await "worker refused" "certificate only accepted in the app"
echo "only accepted in the app: no service worker, so no offline copy"; shot accepted

adb root >/dev/null; adb wait-for-device; sleep 2
hash=$(openssl x509 -in "$keys/ca.pem" -noout -subject_hash_old)
adb shell mkdir -p /data/misc/user/0/cacerts-added
adb push "$keys/ca.pem" /data/misc/user/0/cacerts-added/$hash.0 >/dev/null
adb shell "chown -R system:system /data/misc/user/0/cacerts-added; chmod 755 /data/misc/user/0/cacerts-added; chmod 644 /data/misc/user/0/cacerts-added/$hash.0"
i=0
for apk in "$@"; do
  i=$((i + 1))
  kill -0 $server 2>/dev/null || serve
  fresh "$apk"
  await "worker ready" "$apk, certificate installed"
  kill $server; sleep 1; open_app
  await "offline copy" "$apk, server gone"; shot "server-gone-$i"
  adb shell svc wifi disable; adb shell svc data disable; sleep 4; open_app
  await "offline copy" "$apk, no network"; shot "no-network-$i"
  adb shell svc wifi enable; adb shell svc data enable; sleep 8
  echo "$apk: opens offline with the certificate installed"
done
echo "Offline smoke test passed"
grep "packed.js asked" $out/server.txt | sort | uniq -c
# The second app keeps offline copies: it fetches scripts itself, packed with Brotli.
[ -z "$2" ] || grep -q "asked for with br" $out/server.txt || fail "no script was asked for with Brotli"
