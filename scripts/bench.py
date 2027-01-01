"""How much work an app made by each Wrappli build is for the phone, on the running emulator (adb root).
Usage: bench.py <folder of <name>.apk> [rounds] [--gate old new]
The emulator does less and less by itself as it runs, some hundred ms a second over an hour. So the rounds go in pairs, each
in an order of chance and then the same backwards: every build is measured as early as it is late. The middle value counts.
  start   ms from the tap until the page is drawn
  busy    CPU ms a second with a page open that changes all the time (what a battery pays for)
  scroll  the same while scrolling
  away    the same with the app in the background
  data    KB fetched from the site at a start, from the second on, and in the seconds after it
  mem     MB (PSS) of the app and its page
--gate: fails when <new> is clearly less efficient than <old>.
--save <file>: what was measured; bench.py --merge <files> --gate old new: the rounds of several emulators as one."""
import glob, json, os, random, statistics, subprocess, sys, tempfile, time, urllib.request
PKG = 'net.wzmn.wrappli.demo'
def adb(*a, t=60):
    try: return subprocess.run(['adb', *a], capture_output=True, text=True, timeout=t).stdout
    except subprocess.TimeoutExpired: sys.exit('the emulator itself is gone')
def sh(c): return adb('shell', c)
def cpu():
    """CPU ticks of the app's process and of the page's (WebView's sandboxed one), and their ids."""
    ids = [l.split(None, 1) for l in sh("ps -A -o PID,NAME").splitlines()[1:]]
    ids = [p for p, n in ids if n.strip().startswith(PKG) or 'sandboxed_process' in n]
    if not ids: return 0, []
    s = sh('cat ' + ' '.join(f'/proc/{p}/stat' for p in ids) + ' 2>/dev/null')
    return sum(sum(map(int, l.rsplit(')', 1)[1].split()[11:13])) for l in s.splitlines() if ')' in l), ids
def rate(seconds, during=None):
    a, _ = cpu(); t = time.time()
    while time.time() - t < seconds:
        during() if during else time.sleep(.5)
    b, _ = cpu(); return (b - a) * 10 / (time.time() - t)
merge = sys.argv[2:sys.argv.index('--gate')] if sys.argv[1] == '--merge' else []
if merge:
    got, rounds = {}, 0
    for f in merge:
        d = json.load(open(f)); rounds += d['rounds']
        for n, g in d['got'].items():
            for k, v in g.items(): got.setdefault(n, {}).setdefault(k, []).extend(v)
    names = sorted(got)
else: folder, rounds = sys.argv[1], int(sys.argv[2]) if len(sys.argv) > 2 and sys.argv[2].isdigit() else 3
if not merge:
    apks = sorted(glob.glob(folder + '/*.apk')); names = [os.path.basename(a)[:-4] for a in apks]
    mark = tempfile.mktemp()
    server = subprocess.Popen([sys.executable, os.path.join(os.path.dirname(__file__), 'bench-server.py'), mark])
    got = {n: {k: [] for k in ('start', 'busy', 'scroll', 'away', 'data', 'mem')} for n in names}
    adb('root'); time.sleep(3); adb('wait-for-device')
    sh('settings put global window_animation_scale 0; settings put global transition_animation_scale 0')
    def sent(): return int(urllib.request.build_opener(urllib.request.ProxyHandler({})).open('http://127.0.0.1:8090/sent').read())
    def shown():
        try: return [int(x) for x in open(mark).read().split()]
        except OSError: return []
    def start():
        sh(f'am force-stop {PKG}'); time.sleep(1.5); n = len(shown()); t = time.time() * 1000
        sh(f'monkey -p {PKG} -c android.intent.category.LAUNCHER 1')
        for _ in range(200):
            if len(shown()) > n: return shown()[n] - t
            time.sleep(.05)
        return None
    try:
        for r in range(rounds + rounds % 2):
            order = random.sample(list(zip(names, apks)), len(apks)) if r % 2 == 0 else order[::-1]
            for n, apk in order:
                sh(f'pm uninstall {PKG}'); out = adb('install', '-g', apk, t=180); g = got[n]
                if start() is None: print(n, 'did not show its page', out[-200:]); continue   # the first start sets things up
                time.sleep(3)
                for _ in range(3):
                    before = sent(); v = start()
                    if v: g['start'].append(v)
                    time.sleep(4); g['data'].append((sent() - before) / 1000)
                time.sleep(3); g['busy'].append(rate(14))
                g['scroll'].append(rate(9, lambda: sh('input swipe 500 1500 500 500 250')))
                _, ids = cpu(); pss = [l.split()[1] for p in ids for l in sh(f'cat /proc/{p}/smaps_rollup 2>/dev/null || cat /proc/{p}/smaps 2>/dev/null').splitlines() if l.startswith('Pss:')]
                g['mem'].append(sum(map(int, pss)) / 1024)
                sh('input keyevent 3'); time.sleep(4); g['away'].append(rate(9))
                print(r + 1, n, {k: round(v[-1]) for k, v in g.items() if v}, flush=True)
    finally: server.kill()
    if '--save' in sys.argv:
        json.dump({'rounds': rounds, 'got': got}, open(sys.argv[sys.argv.index('--save') + 1], 'w')); sys.exit()
mid = {n: {k: statistics.median(v) for k, v in g.items()} for n, g in got.items() if all(g.values())}
print('\n%-22s %8s %8s %8s %8s %8s %8s' % ('MIDDLE', 'start', 'busy', 'scroll', 'away', 'data', 'mem'))
for n in names:
    if n in mid: print('%-22s' % n, *('%8.0f' % mid[n][k] for k in ('start', 'busy', 'scroll', 'away', 'data', 'mem')))
if '--gate' in sys.argv:
    old, new = sys.argv[sys.argv.index('--gate') + 1:][:2]
    if old not in mid or new not in mid: sys.exit('one of the two did not run')
    bad = 0
    # (how much more, in percent, and at least this much) is more than what two runs of one build differ
    for k, pc, least in (('start', 15, 120), ('busy', 10, 15), ('scroll', 12, 25), ('away', 25, 15), ('data', 5, 10), ('mem', 10, 15)):
        a, b = mid[old][k], mid[new][k]
        # Both took turns on one emulator: each time is compared with its neighbour there, not with another computer's.
        x, y = got[old][k], got[new][k]
        if len(x) == len(y): b = a + statistics.median(q - p for p, q in zip(x, y))
        worse = b > a * (1 + pc / 100) and b - a > least; bad += worse
        print('%-7s %7.0f -> %7.0f  %+5.0f%%  %s' % (k, a, b, (b - a) / max(a, 1) * 100, 'LESS EFFICIENT' if worse else 'ok'))
    # for the release's own page
    said = (('start', 'Waktu buka', 'ms'), ('busy', 'Kerja prosesor, halaman dibuka', 'ms per detik'), ('scroll', 'Kerja prosesor, menggulir', 'ms per detik'),
            ('away', 'Kerja prosesor, di latar belakang', 'ms per detik'), ('data', 'Data sekali buka', 'KB'), ('mem', 'RAM', 'MB'))
    rows = []
    for k, title, unit in said:
        a, b = mid[old][k], mid[new][k]; pc = (b - a) / max(a, 1) * 100
        # what two runs of one and the same build differ
        word = 'sama' if abs(pc) <= 5 or abs(b - a) < 3 else 'lebih ringan' if b < a else 'lebih berat'
        if k == 'start' and word != 'sama': word = 'lebih cepat' if b < a else 'lebih lambat'
        rows.append(f'| {title} | {a:.0f} {unit} | {b:.0f} {unit} | {pc:+.0f}% | {word} |')
    with open('hemat.md', 'w') as f:
        f.write('\n'.join(['### Dibanding rilis sebelumnya' + (f' ({os.environ["LAST"]})' if os.environ.get('LAST') else ''), '',
                           '| | Sebelumnya | Rilis ini | Beda | |', '|---|---:|---:|---:|---|', *rows, '',
                           f'Lebih kecil lebih baik. Nilai tengah dari {rounds} putaran bergantian di emulator Android 9 dengan halaman uji yang sama; di HP angkanya lain. Beda sampai 5% dianggap sama, karena build yang sama pun berbeda sebanyak itu.']) + '\n')
    if bad: sys.exit('::error::less efficient than the last release: not published. Tell the owner first.')
