"""Where the time goes when an app made by Wrappli opens, on the running emulator (adb root): the main thread, sampled.
Usage: profile-start.py demo.apk [mapping.txt]. Prints what takes 4 ms or more, as a tree, for three starts."""
import os, re, struct, subprocess, sys, tempfile, time
PKG = 'net.wzmn.wrappli.demo'
def sh(*a): return subprocess.run(['adb', *a], capture_output=True, text=True, timeout=180).stdout
names, cls = {}, None
if len(sys.argv) > 2:
    for l in open(sys.argv[2]):
        if m := re.match(r'(\S+) -> (\S+):$', l): cls = m; names[m[2]] = m[1]
        elif (m := re.match(r'\s+(?:\d+:\d+:)?\S+ ([\w.$<>]+)\(.*\)(?::\d+)*(?::\d+)? -> (\S+)$', l)) and cls: names.setdefault((cls[2], m[2]), m[1])
def tree(path):
    raw = open(path, 'rb').read(); cut = raw.index(b'*end\n') + 5; head = raw[:cut].decode(errors='replace'); data = raw[cut:]
    meth = {}; main = None; part = ''
    for l in head.splitlines():
        if l.startswith('*'): part = l; continue
        f = l.split('\t')
        if part == '*threads' and f[-1] == 'main': main = int(f[0])
        if part == '*methods': meth[int(f[0], 16)] = (names.get(f[1], f[1]), names.get((f[1], f[2]), f[2]))
    _, ver, off = struct.unpack('<IHH', data[:8]); size = struct.unpack('<H', data[16:18])[0] if ver >= 3 else 9
    root = ['', 0, 0, {}]; stack = [root]; last = 0
    for i in range(off, len(data) - size + 1, size):
        t, m = struct.unpack('<HI', data[i:i + 6]); at = struct.unpack('<I', data[i + size - 4:i + size])[0]
        if t != main: continue
        last = at
        if m & 3 == 0:
            n = stack[-1][3].setdefault(m & ~3, [meth.get(m & ~3, ('?', '?')), 0, 0, {}]); n[2] = at; stack.append(n)
        elif len(stack) > 1: n = stack.pop(); n[1] += at - n[2]
    while len(stack) > 1: n = stack.pop(); n[1] += last - n[2]
    def show(n, d):
        kids = sorted(n[3].values(), key=lambda x: -x[1])
        # A chain of one call in another is one line.
        for k in kids:
            if k[1] < 4000: continue
            own = k[0][0].startswith('net.wzmn') or d < 3 or re.search(r'webkit|chromium|inflate|SharedPref|Bitmap', '.'.join(k[0]))
            if own: print('%s%5.0f ms  %s.%s' % ('  ' * min(d, 25), k[1] / 1000, k[0][0].split('/')[-1].replace('net.wzmn.wrappli.', ''), k[0][1]))
            show(k, d + (1 if own else 0))
    show(root, 0)
work = tempfile.mkdtemp(); server = subprocess.Popen([sys.executable, os.path.join(os.path.dirname(__file__), 'bench-server.py'), work + '/m'])
try:
    sh('root'); time.sleep(3); sh('wait-for-device'); sh('install', '-r', '-g', sys.argv[1])
    print(sh('shell', 'dumpsys webviewupdate | head -5; nproc; getprop ro.build.version.release'))
    act = sh('shell', f'cmd package resolve-activity --brief {PKG}').split()[-1]; print(act)
    for i in range(4):
        sh('shell', f'am force-stop {PKG}'); time.sleep(3); sh('logcat', '-c')
        prof = '' if i == 0 else '--start-profiler /data/local/tmp/s.trace --sampling 1000 '
        print(sh('shell', f'am start -W {prof}-n {act}')); time.sleep(6)
        if i == 0: print(sh('logcat', '-d', '-s', 'chromium:*', 'cr_*:*', 'Wrappli:*', 'AndroidRuntime:E')[-3000:]); continue
        sh('shell', f'am profile stop {PKG}'); time.sleep(4); sh('pull', '/data/local/tmp/s.trace', work + '/s.trace')
        print(f'===== start {i}'); tree(work + '/s.trace')
finally: server.kill()
