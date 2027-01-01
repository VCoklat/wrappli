"""python3 profile-site.py <address>...: what keeps a site's page busy and what it fetches, on a slowed-down phone-sized Chromium:
plain, and with the template's scripts for that site. Pages as anybody sees them; where a site asks for a human it stops."""
import collections, re, sys
from playwright.sync_api import sync_playwright
def part(f, name): return re.search(r'const val %s = """(.*?)"""' % name, open(f).read(), re.S).group(1).replace("${'$'}", '$')
A = 'shell/src/main/java/net/wzmn/wrappli/shell/SiteTweaks.kt'
KIND = [('mangaread.org', 'MANGA'), ('reddit.com', 'REDDIT'), ('facebook.com', 'FACEBOOK'), ('instagram.com', 'INSTAGRAM')]
def host(u): return u.split('/')[2] if u.startswith('http') else u[:12]
with sync_playwright() as p:
    b = p.chromium.launch(channel='chromium')
    ua = 'Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/%s.0.0.0 Mobile Safari/537.36' % b.version.split('.')[0]
    for url in sys.argv[1:]:
        for how in ('plain', 'ours'):
            c = b.new_context(viewport={'width': 393, 'height': 780}, is_mobile=True, has_touch=True, device_scale_factor=2, user_agent=ua, locale='id-ID')
            g = c.new_page(); name = next((n for h, n in KIND if h in url), None)
            if how == 'ours':
                if not name: c.close(); continue
                c.add_init_script(part(A, 'COMMON').replace('__ADS__', 'true') + part(A, name) + '\n})();')
                if name == 'MANGA': c.route(re.compile(r'mangaread\.org/wp-content/uploads/.*\.gif'), lambda r: r.fulfill(status=204))
                if name == 'MANGA': c.route(re.compile(r'(pubadx\.one|wpadmngr\.com|magsrv\.com|googletagmanager\.com|mc\.yandex\.)'), lambda r: r.fulfill(status=204))
            d = c.new_cdp_session(g); size, kind, at = collections.Counter(), {}, {}
            d.send('Network.enable'); d.send('Performance.enable'); d.send('Profiler.enable')
            d.on('Network.responseReceived', lambda e: (at.__setitem__(e['requestId'], e['response']['url']), kind.__setitem__(e['response']['url'], e['type'])))
            d.on('Network.loadingFinished', lambda e: size.update({at.get(e['requestId'], '?'): e['encodedDataLength']}))
            d.send('Emulation.setCPUThrottlingRate', {'rate': 4}); d.send('Profiler.setSamplingInterval', {'interval': 1000}); d.send('Profiler.start')
            g.goto(url, wait_until='domcontentloaded', timeout=60000); g.wait_for_timeout(15000)
            m = {x['name']: x['value'] for x in d.send('Performance.getMetrics')['metrics']}
            pr = d.send('Profiler.stop')['profile']; nodes = {n['id']: n for n in pr['nodes']}; self_ = collections.Counter()
            for s, dt in zip(pr['samples'], pr['timeDeltas']): f = nodes[s]['callFrame']; self_[(f['functionName'] or '(anonymous)') + ' ' + f['url'].split('?')[0][-70:]] += dt / 1000
            a0 = m; g.wait_for_timeout(10000); a1 = {x['name']: x['value'] for x in d.send('Performance.getMetrics')['metrics']}
            print('\n==', url, how, {k: round(m[k] * 1000) for k in ('TaskDuration', 'ScriptDuration', 'LayoutDuration', 'RecalcStyleDuration')}, 'ms; then in 10 s with nobody there', round((a1['TaskDuration'] - a0['TaskDuration']) * 1000), 'ms;', round(sum(size.values()) / 1024), 'KB in', len(size), 'files', '| asks for a human' if g.evaluate("!!document.querySelector('#challenge-form,#challenge-running')") else '')
            print('  ', {k: [n, v] for k, (n, v) in {k: (sum(1 for u in size if kind.get(u) == k), round(sum(s for u, s in size.items() if kind.get(u) == k) / 1024)) for k in set(kind.values())}.items()})
            by = collections.Counter()
            for u, s in size.items(): by[host(u)] += s
            print('   from', [(h, round(s / 1024)) for h, s in by.most_common(10)])
            for u, s in size.most_common(14): print('   %5d KB %-10s %s' % (s / 1024, kind.get(u, ''), u[:150]))
            for f, t in [x for x in self_.most_common(16) if '(idle)' not in x[0]]: print('   %6d ms %s' % (t, f))
            print('   moving:', g.evaluate("()=>document.getAnimations().slice(0,12).map(a=>(a.animationName||a.transitionProperty||'')+' '+((a.effect.target||{}).className||'').toString().slice(0,50))"), 'elements', g.evaluate("document.getElementsByTagName('*').length"))
            c.close()
    b.close()
