"""What real sites cost in an app made by Wrappli, on the running emulator (adb root, a userdebug Android: its engine lets
itself be asked). Usage: measure-sites.py <folder of <build>--<site>.apk> [rounds]. For each site the first opening and the
next ones: ms until something is drawn (fcp) and until it is loaded, KB fetched, CPU ms in 15 s, and in 10 s with nobody
touching it. The last opening also tells who the KB and the work go to. Pages as anybody sees them, without an account."""
import collections, glob, json, os, re, statistics, subprocess, sys, time, urllib.request
import websocket
PKG = 'net.wzmn.wrappli.demo'
def adb(*a, t=90):
    try: return subprocess.run(['adb', *a], capture_output=True, text=True, errors='replace', timeout=t).stdout
    except subprocess.TimeoutExpired: return ''
def sh(c): return adb('shell', c)
def cpu():
    ids = [l.split(None, 1) for l in sh('ps -A -o PID,NAME').splitlines()[1:]]
    ids = [p for p, n in ids if n.strip().startswith(PKG) or 'sandboxed_process' in n]
    s = sh('cat ' + ' '.join(f'/proc/{p}/stat' for p in ids) + ' 2>/dev/null') if ids else ''
    return 10 * sum(sum(map(int, l.rsplit(')', 1)[1].split()[11:13])) for l in s.splitlines() if ')' in l)
def net():
    """KB that came in on the emulator's lines (nothing else is fetched meanwhile)."""
    return sum(int(l.split(':', 1)[1].split()[0]) for l in sh('cat /proc/net/dev').splitlines() if re.match(r'\s*(wlan0|eth0|radio0)', l)) / 1024
def ask(js):
    pid = sh(f'pidof {PKG}').split()
    if not pid: return None
    adb('forward', 'tcp:9333', f'localabstract:webview_devtools_remote_{pid[0]}')
    try:
        pages = json.load(urllib.request.build_opener(urllib.request.ProxyHandler({})).open('http://127.0.0.1:9333/json', timeout=8))
        page = [p for p in pages if p.get('type') == 'page' and p['url'].startswith('http')][0]
        w = websocket.create_connection(page['webSocketDebuggerUrl'], timeout=15, suppress_origin=True)
        out = []
        for i, (m, p) in enumerate((('Performance.enable', {}), ('Performance.getMetrics', {}), ('Runtime.evaluate', {'expression': js, 'returnByValue': True})), 1):
            w.send(json.dumps({'id': i, 'method': m, 'params': p}))
            while True:
                r = json.loads(w.recv())
                if r.get('id') == i: out.append(r.get('result', {})); break
        w.close()
        return {m['name']: m['value'] for m in out[1].get('metrics', [])}, out[2].get('result', {}).get('value'), page['url']
    except Exception as e: return {}, None, f'({type(e).__name__}: {e})'
LOOK = """(function(){var n=performance.getEntriesByType('navigation')[0]||{},p=performance.getEntriesByName('first-contentful-paint')[0];
return {fcp:p?p.startTime:0,ready:n.domContentLoadedEventEnd,load:n.loadEventEnd,title:document.title.slice(0,60),nodes:document.getElementsByTagName('*').length,text:(document.body&&document.body.innerText||'').slice(0,120),
sw:!!(navigator.serviceWorker&&navigator.serviceWorker.controller),
files:performance.getEntriesByType('resource').map(function(e){return [e.name.slice(0,140),e.initiatorType,Math.round(e.transferSize/1024),Math.round(e.decodedBodySize/1024),Math.round(e.duration)]})}})()"""
folder, rounds = sys.argv[1], int(sys.argv[2]) if len(sys.argv) > 2 else 4
os.makedirs('situs-ukur', exist_ok=True)
adb('root'); time.sleep(4); adb('wait-for-device')
got, sites = collections.defaultdict(lambda: collections.defaultdict(list)), collections.defaultdict(dict)
for f in glob.glob(folder + '/*.apk'):
    b, s = os.path.basename(f)[:-4].split('--'); sites[s][b] = f
for site, builds in sorted(sites.items()):
    for build, apk in sorted(builds.items()):
        sh(f'pm uninstall {PKG}'); adb('install', '-g', apk, t=240)
        for r in range(rounds + 1):
            sh('input keyevent 3'); time.sleep(1); sh(f'am force-stop {PKG}'); time.sleep(3)
            n0 = net(); sh(f'monkey -p {PKG} -c android.intent.category.LAUNCHER 1')
            time.sleep(2); c0 = 0; time.sleep(13); c1 = cpu(); n1 = net()
            time.sleep(10); c2 = cpu()
            m, v, url = ask(LOOK) or ({}, None, '(closed)')
            v = v or {}
            row = dict(fcp=v.get('fcp') or 0, load=v.get('load') or 0, kb=n1 - n0, cpu=c1, idle=c2 - c1)
            print(site, build, 'first' if r == 0 else r, {k: round(x) for k, x in row.items()}, v.get('title') or url, flush=True)
            if r == 0: got[site, build]['first'] = row
            else:
                for k, x in row.items(): got[site, build][k].append(x)
        sh('screencap -p /sdcard/s.png'); adb('pull', '/sdcard/s.png', f'situs-ukur/{site}-{build}.png')
        files = v.get('files') or []
        print(f"  {url[:100]} | {v.get('nodes')} elements | service worker {v.get('sw')} | {len(files)} files | text: {(v.get('text') or '')[:100]!r}")
        print('  work:', {k: round(m[k] * 1000) for k in ('ScriptDuration', 'LayoutDuration', 'RecalcStyleDuration', 'TaskDuration') if k in m}, {k: round(m[k]) for k in ('JSHeapUsedSize', 'Nodes', 'JSEventListeners') if k in m})
        by = collections.Counter(); n = collections.Counter()
        for u, kind, kb, whole, ms in files: h = u.split('/')[2] if u.startswith('http') else u[:20]; by[h] += kb; n[h] += 1
        print('  from:', ', '.join(f'{h} {k} KB/{n[h]}' for h, k in by.most_common(12)))
        for u, kind, kb, whole, ms in sorted(files, key=lambda f: -f[2])[:10]: print(f'    {kb:5} KB ({whole} KB) {kind:8} {ms:5} ms {u}')
print('\n%-14s %-14s %7s %7s %8s %8s %8s   first: ms KB' % ('SITE', 'BUILD', 'fcp', 'load', 'KB', 'CPU ms', 'idle'))
for (site, build), g in sorted(got.items()):
    print('%-14s %-14s' % (site, build), *('%7.0f' % statistics.median(g[k]) for k in ('fcp', 'load', 'kb', 'cpu', 'idle')), '  %5.0f %6.0f' % (g['first']['fcp'], g['first']['kb']))
