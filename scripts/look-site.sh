#!/bin/sh
# How one site looks and moves in an app made by Wrappli, on the running emulator: pictures after opening and after each swipe.
# It only looks: nothing is filled in or answered. Usage: look-site.sh demo.apk [swipes]
pkg=net.wzmn.wrappli.demo; out=lihat; mkdir -p $out
size=$(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1); w=${size%x*}; h=${size#*x}
shot() {
  adb shell screencap -p /sdcard/s.png; adb pull /sdcard/s.png "$out/$1.png" >/dev/null
  echo "PIC $1 $(python3 -c "import base64,io,sys
from PIL import Image
i=Image.open(sys.argv[1]).convert('RGB');i.thumbnail((360,720));b=io.BytesIO();i.save(b,'JPEG',quality=50);print(base64.b64encode(b.getvalue()).decode())" "$out/$1.png")"
}
adb shell dumpsys webviewupdate | grep -i "current webview"
adb shell settings put system accelerometer_rotation 0
adb install -r "$1" >/dev/null || exit 1
adb logcat -c; adb shell monkey -p $pkg -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
sleep 25; shot 0
i=0; while [ $i -lt "${2:-5}" ]; do
  i=$((i + 1)); adb shell input swipe $((w / 2)) $((h * 3 / 4)) $((w / 2)) $((h / 4)) 200; sleep 5; shot $i
done
adb logcat -d | grep -iE "Wrappli|chromium.*(error|console)" | cut -c1-260 | tail -30
