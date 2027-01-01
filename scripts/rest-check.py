"""python3 rest-check.py demo.apk: does an app that was left come to rest (BackgroundRest.kt)? Its page (bench-server.py?tick) asks
its server every second. Five minutes after the app was left that has to end, and to go on when it is opened again."""
import os, subprocess, sys, tempfile, time, urllib.request
PKG = 'net.wzmn.wrappli.demo'
def sh(c): return subprocess.run(['adb', 'shell', c], capture_output=True, text=True, timeout=60).stdout
def ticks(): return int(urllib.request.build_opener(urllib.request.ProxyHandler({})).open('http://127.0.0.1:8090/ticks').read())
def rate(s): a = ticks(); time.sleep(s); return ticks() - a
server = subprocess.Popen([sys.executable, os.path.join(os.path.dirname(__file__), 'bench-server.py'), tempfile.mktemp()])
try:
    subprocess.run(['adb', 'install', '-r', '-g', sys.argv[1]], check=True, timeout=200)
    sh(f'monkey -p {PKG} -c android.intent.category.LAUNCHER 1'); time.sleep(15)
    seen = rate(10); sh('input keyevent 3'); time.sleep(320)
    left = rate(40); sh(f'monkey -p {PKG} -c android.intent.category.LAUNCHER 1'); time.sleep(6); again = rate(10)
    print(f'in sight {seen} in 10 s, left for five minutes {left} in 40 s, opened again {again} in 10 s')
    sys.exit(0 if seen >= 6 and left <= 1 and again >= 6 else 'an app that was left does not rest, or does not wake')
finally: server.kill()
