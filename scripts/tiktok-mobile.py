"""python3 tiktok-mobile.py <folder> [plain]: TikTok's own page for phones, with the script of the template: what stands over the
feed after some videos, and where the page wants to go by itself. It only looks: no log-in, nothing is answered, and where TikTok
asks for a human it stops. Needs playwright with chromium."""
import base64, json, re, sys
from playwright.sync_api import sync_playwright
def part(f, name): return re.search(r'const val %s = """(.*?)"""' % name, open(f).read(), re.S).group(1).replace("${'$'}", '$')
A = 'shell/src/main/java/net/wzmn/wrappli/shell/SiteTweaks.kt'
out, plain = sys.argv[1], 'plain' in sys.argv
js = '' if plain else (part(A, 'COMMON') + part(A, 'TIKTOK')).replace('__ADS__', 'true') + '\n})();'
OVER = """()=>{var l=[],w=innerWidth,h=innerHeight;document.querySelectorAll('body *').forEach(e=>{var c=getComputedStyle(e),r=e.getBoundingClientRect();
if(c.position!=='fixed'&&!(c.position==='absolute'&&+c.zIndex>50))return;if(r.width<30||r.height<20||c.display==='none'||c.visibility==='hidden')return;
l.push({tag:e.tagName,id:e.id,cls:String(e.className).slice(0,90),e2e:e.dataset.e2e||'',role:e.getAttribute('role')||'',z:c.zIndex,at:[r.left,r.top,r.width,r.height].map(Math.round),text:(e.textContent||'').trim().slice(0,110)})});return l.slice(0,24)}"""
STORE = re.compile(r'play\.google\.com|apps\.apple\.com|onelink|app\.link|^(intent|market|snssdk)')
with sync_playwright() as p:
    b = p.chromium.launch(channel='chromium')
    ua = 'Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/%s.0.0.0 Mobile Safari/537.36' % b.version.split('.')[0]
    c = b.new_context(viewport={'width': 393, 'height': 780}, is_mobile=True, has_touch=True, device_scale_factor=2, user_agent=ua, locale='en-US')
    if js: c.add_init_script('(function(){var f=function(){' + js + '};if(document.documentElement)f();else{var o=new MutationObserver(function(){if(document.documentElement){o.disconnect();f()}});o.observe(document,{childList:true})}})()')
    g = c.new_page(); err = []; went = []
    g.on('pageerror', lambda e: err.append(str(e)[:160]))
    def nav(r):
        u = r.request.url
        if r.request.is_navigation_request():
            went.append(u[:160])
            if STORE.search(u): print('WANTS TO GO TO', u[:300]); return r.abort()
        r.continue_()
    c.route(re.compile(r'play\.google\.com|apple\.com|onelink|app\.link|tiktok\.com/(link|download|@|foryou|$)'), nav)
    g.on('framenavigated', lambda f: f == g.main_frame and print('AT', f.url[:160]))
    c.on('page', lambda x: print('NEW WINDOW', x.url[:200]))
    c.add_init_script("""(function(){if(window.top!==window)return;Error.stackTraceLimit=40;var say=function(k,u){console.log('LEAVES '+k+' '+String(u).slice(0,200)+' | '+(new Error().stack||'').split('\\n').slice(2,34).map(function(x){return (x.match(/[^\\/]+js:\\d+:\\d+/)||[x.trim().slice(0,60)])[0]}).join(' < '))};
if(window.navigation)navigation.addEventListener('navigate',function(e){if(!e.destination.sameDocument)say('navigate',e.destination.url)});var o=window.open;window.open=function(u){say('open',u);return o.apply(window,arguments)};
var k=HTMLAnchorElement.prototype.click;HTMLAnchorElement.prototype.click=function(){say('a.click',this.href);return k.apply(this,arguments)}})()""")
    left, code = [], {}
    def heard(m):
        if m.text.startswith('LEAVES'): left.append(m.text); print(m.text[:2600])
    g.on('console', heard)
    def got(r):
        if r.url.split('?')[0].endswith('.js') and 'tiktokcdn' in r.url and plain:
            try: code[r.url] = r.text()
            except Exception: pass
    g.on('response', got)
    g.goto('https://www.tiktok.com/', wait_until='domcontentloaded'); g.wait_for_timeout(7000)
    def look(n): print(f'PIC {n} ' + base64.b64encode(g.screenshot(type='jpeg', quality=45, scale='css')).decode())
    look(0); cdp = c.new_cdp_session(g)
    POP = "document.querySelector('[data-e2e=\"fyp-launch-popup\"]')"
    print('OPEN APP', g.evaluate("()=>[...document.querySelectorAll('body *')].filter(e=>/^(Open app|Buka aplikasi)$/i.test((e.textContent||'').trim())).map(e=>e.outerHTML.replace(/ (d|style|src)=\"[^\"]{60,}\"/g,'').slice(0,260)).slice(0,4)"))
    if plain:
        print('THE POPUP', re.sub(r'(d|src|style)="[^"]{70,}"', r'\1=..', g.evaluate("()=>{var p=%s;return p?p.outerHTML:''}" % POP))[:5000])
        # closed as a person would: with its own cross
        r = g.evaluate("()=>{var p=%s;if(!p)return null;var e=document.elementFromPoint(38,38);return e?[e.outerHTML.slice(0,300),(e.closest('button,[role=button]')||{}).outerHTML||'',e.parentElement.outerHTML.slice(0,300)]:null}" % POP); print('ITS CROSS', r)
        g.touchscreen.tap(38, 38); g.wait_for_timeout(1500); print('after the cross:', g.evaluate("()=>!!%s" % POP)); look('ditutup')
    for i in range(1, 12):
        try: over = g.evaluate(OVER)
        except Exception as e: print('gone:', str(e)[:200]); break
        print('== video', i, json.dumps(g.evaluate("()=>({u:location.pathname,ov:[getComputedStyle(document.body).overflow,getComputedStyle(document.documentElement).overflow],who:[...document.querySelectorAll('[data-e2e=video-author-uniqueid],[data-e2e*=author]')].map(e=>e.textContent.slice(0,24)).slice(0,3),v:[...document.querySelectorAll('video')].map(v=>[Math.round(v.getBoundingClientRect().top),v.offsetWidth,v.offsetHeight,v.paused])})")))
        for o in [o for o in over if o['at'][1] < 780 and o['text']]: print('  ', json.dumps(o, ensure_ascii=False))
        if g.evaluate("!!document.querySelector('[id*=captcha],[class*=captcha]')"): print('it asks for a human: stopped'); look('tanya'); break
        t = lambda k, y=0: cdp.send('Input.dispatchTouchEvent', {'type': k, 'touchPoints': [] if k == 'touchEnd' else [{'x': 190, 'y': y}]})
        t('touchStart', 600)
        for y in range(560, 180, -40): t('touchMove', y); g.wait_for_timeout(12)
        t('touchEnd'); g.wait_for_timeout(2600)
        if plain: g.evaluate("()=>{var b=document.querySelector('[data-e2e=bottom-cta-cancel-btn]');if(b)b.click()}"); g.wait_for_timeout(500)
        print('now', g.evaluate("()=>[...document.querySelectorAll('video')].map(v=>(v.currentSrc||'').slice(-60)).concat([...document.querySelectorAll('[data-e2e=video-desc],[class*=DivVideoDesc],[class*=DivDesc]')].map(e=>e.textContent.slice(0,40))).slice(0,4)"))
        if i in (1, 3, 5, 8, 11): look(i)
    if plain:
        seen = set()
        for l in left[:2]:
            for name, col in re.findall(r'([\w.-]+js):1:(\d+)', l):
                col = int(col)
                if (name, col // 1500) in seen or len(seen) > 14: continue
                seen.add((name, col // 1500))
                src = next((v for k, v in code.items() if k.split('?')[0].endswith(name)), '')
                print('CODE', name, col, src[max(0, col - 900):col + 500].replace(chr(10), ' '))
    open(f'{out}/halaman.html', 'w').write(g.content())
    bad = [u for u in went if STORE.search(u)]; print('went', went[:12]); print('errors of the page:', err[:4]); b.close()
    if js and bad: sys.exit('it still leaves for the store')
