#!/bin/sh
# Ente Auth without internet, in an app made for auth.ente.com: opened once online, then with its server gone and with no
# network at all. The site is a stand-in on this computer (ente-server.py); nothing goes to the real one.
# Usage: smoke-ente.sh demo.apk. Needs an emulator that allows adb root, and sudo here (port 443 goes to 8446).
pkg=net.wzmn.wrappli.demo; out=smoke-ente; mkdir -p $out
keys=$(mktemp -d)
sudo iptables -t nat -A OUTPUT -o lo -p tcp --dport 443 -j REDIRECT --to-ports 8446
openssl req -x509 -newkey rsa:2048 -nodes -days 30 -subj "/CN=Test CA" -keyout "$keys/ca.key" -out "$keys/ca.pem" 2>/dev/null
openssl req -newkey rsa:2048 -nodes -subj "/CN=ente" -keyout "$keys/k.pem" -out "$keys/r.pem" 2>/dev/null
printf 'subjectAltName=DNS:auth.ente.com,DNS:api.ente.io\nbasicConstraints=CA:FALSE\n' > "$keys/x"
openssl x509 -req -in "$keys/r.pem" -CA "$keys/ca.pem" -CAkey "$keys/ca.key" -CAcreateserial -days 30 -extfile "$keys/x" -out "$keys/c.pem" 2>/dev/null
serve() { sudo python3 "$PWD/scripts/ente-server.py" "$keys/c.pem" "$keys/k.pem" >> $out/server.txt 2>&1 & n=0; while [ $n -lt 40 ] && ! curl -sko /dev/null --noproxy 127.0.0.1 https://127.0.0.1/; do n=$((n + 1)); sleep 1; done; }
gone() { sudo pkill -f scripts/ente-server.py; sleep 1; }
trap gone EXIT
shot() { adb shell screencap -p /sdcard/s.png; adb pull /sdcard/s.png "$out/$1.png" >/dev/null; }
ui() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml; }
fail() { echo "FAILED: $1"; shot failed; cat $out/server.txt; ui | grep -oE 'text="[^"]+"'; adb logcat -d -b crash | tail -40; adb logcat -d | grep -iE "wrappli|chromium|am_|ActivityManager.*Kill|ActivityTaskManager" | tail -60; exit 1; }
await() {
  n=0
  while [ $n -lt 30 ]; do ui | grep -qi "text=\"$1\"" && return 0; n=$((n + 1)); sleep 2; done
  fail "\"$1\" did not show ($2)"
}
# (closed from the home screen, as people do: else the app asks why it was closed)
open_app() { adb shell input keyevent 3; sleep 3; adb shell am force-stop $pkg; sleep 2; adb shell monkey -p $pkg -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; }

adb root >/dev/null; sleep 3; adb wait-for-device
hash=$(openssl x509 -in "$keys/ca.pem" -noout -subject_hash_old)
adb shell mkdir -p /data/misc/user/0/cacerts-added
adb push "$keys/ca.pem" /data/misc/user/0/cacerts-added/$hash.0 >/dev/null
adb shell "chown -R system:system /data/misc/user/0/cacerts-added; chmod 755 /data/misc/user/0/cacerts-added; chmod 644 /data/misc/user/0/cacerts-added/$hash.0"
printf '127.0.0.1 localhost\n10.0.2.2 auth.ente.com\n10.0.2.2 api.ente.io\n' > "$keys/hosts"
adb push "$keys/hosts" /data/local/tmp/hosts >/dev/null
adb shell "chmod 644 /data/local/tmp/hosts; chcon u:object_r:system_file:s0 /data/local/tmp/hosts; mount -o bind /data/local/tmp/hosts /system/etc/hosts"
# Else the test would ask the real site.
adb shell ping -c 1 -W 2 auth.ente.com | grep -q "10.0.2.2" || fail "the name does not lead to the stand-in"

serve
adb uninstall $pkg >/dev/null 2>&1; adb install -r "$1" >/dev/null || fail "not installed"
open_app; await "key made" "the key from the password, in the app"; adb logcat -d -s Wrappli | grep "key from" ; await "codes online" "first start"; sleep 12; shot online
gone; open_app; await "codes kept" "server gone"; shot server-gone
adb shell svc wifi disable; adb shell svc data disable; sleep 4
open_app; await "codes kept" "no network"; shot no-network
adb shell svc wifi enable; adb shell svc data enable; sleep 10; serve
open_app; await "codes online" "online again"
echo "Ente Auth offline test passed"
