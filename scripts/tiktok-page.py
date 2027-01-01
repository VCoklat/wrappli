"""python3 tiktok-page.py: the phone layout and the finger on a page of our own that is made like TikTok's for a computer, with the
scripts of both templates. Needs playwright with chromium."""
import re, sys
from playwright.sync_api import sync_playwright
def part(f, name): return re.search(r'const val %s = """(.*?)"""' % name, open(f).read(), re.S).group(1).replace("${'$'}", '$')
A, B = 'shell/src/main/java/net/wzmn/wrappli/shell/SiteTweaks.kt', 'shelllite/src/main/java/net/wzmn/wrappli/lite/AdBlock.kt'
SCRIPTS = {'shell': part(A, 'COMMON') + part(A, 'TIKTOK'), 'lite': part(B, 'TWEAK_COMMON') + part(B, 'TWEAK_TIKTOK')}
PAGE = """<!doctype html><script>%s
})();</script><style>body{margin:0;overflow:hidden}#app{display:flex;height:100vh}.x-DivSide{width:72px;flex:none}main{position:relative;min-width:420px}
.x-anchoring-player-column{position:relative;height:100%%;padding:8px;box-sizing:border-box}#column-list-container{height:100%%;width:404px;overflow:hidden;scroll-snap-type:y mandatory}article{height:100%%;scroll-snap-align:start}
.x-anchoring-chrome-host{position:absolute;left:8px;top:8px;right:8px;bottom:8px;pointer-events:none}.x-anchoring-chrome-host *{pointer-events:auto}.x-anchoring-scroll-controls{position:absolute;right:8px;top:40%%}#say{height:60px;overflow:auto}</style>
<body><div id=app><div class=x-DivSide><a href="/foryou" data-e2e=nav-foryou>F</a><a href="/explore" data-e2e=nav-explore onclick="window.went='explore';return false">E</a></div><main><div class=x-anchoring-player-column><div id=column-list-container></div>
<div class=x-anchoring-chrome-host style="display:flex;align-items:flex-end"><div id=say>text<br>text<br>text<br>text<br>text<br>text</div><div role=toolbar><div id=play>play</div><div><button aria-label="Speed 1.0x">1x</button><button id=vol aria-label=Volume>v</button></div></div></div>
<div class=x-anchoring-scroll-controls><button data-e2e=feed-navigation-prev onclick="go(-1)">^</button><button data-e2e=feed-navigation-next onclick="go(1)">v</button></div></div></main></div>
<script>var l=document.getElementById('column-list-container'),n=0;for(var i=0;i<6;i++){var a=document.createElement('article');a.innerHTML='<section>'+i+'</section>';l.append(a)}
function go(d){n=Math.max(0,Math.min(5,n+d));l.scrollTo(0,n*l.clientHeight)}
function ask(t,close){var d=document.createElement('div');d.className='x-DivModalContainer';d.innerHTML='<div role=dialog style="position:fixed;inset:100px 0">'+t+(close?'<button data-e2e=modal-close-inner-button onclick="this.closest(\\'.x-DivModalContainer\\').remove()">x</button>':'')+'</div>';document.body.append(d)}</script>"""
bad = 0
with sync_playwright() as p:
    b = p.chromium.launch()
    for name, js in SCRIPTS.items():
        def new(w=393, h=780, touch=True):
            c = b.new_context(viewport={'width': w, 'height': h}, screen={'width': w, 'height': h}, has_touch=touch); g = c.new_page(); g.err = []
            g.on('pageerror', lambda e: g.err.append(str(e))); g.route('**/*', lambda r: r.fulfill(body=PAGE % js.replace('__ADS__', 'true'), content_type='text/html'))
            g.goto('https://www.tiktok.com/foryou'); g.wait_for_timeout(1200); g.cdp = c.new_cdp_session(g); return g
        def pull(g, dy, dx=0, y=500, x=190):
            t = lambda k, i: g.cdp.send('Input.dispatchTouchEvent', {'type': k, 'touchPoints': [] if k == 'touchEnd' else [{'x': x + dx * i / 6, 'y': y + dy * i / 6}]})
            t('touchStart', 0); [t('touchMove', i) for i in range(1, 7)]; t('touchEnd', 6); g.wait_for_timeout(250); return g.evaluate('n')
        def say(what, ok, more): 
            global bad; bad += not ok; print('ok ' if ok else 'BAD', name, what, more)
        g = new()
        r = g.evaluate("()=>{var b=s=>{var r=document.querySelector(s).getBoundingClientRect();return [r.left,r.top,r.width,r.height].map(Math.round)};return {side:document.querySelector('.x-DivSide').offsetWidth,video:b('article'),low:b('#w-low'),play:getComputedStyle(play).visibility,vol:getComputedStyle(vol).visibility}}")
        say('layout', r['side'] == 0 and r['video'][:3] == [0, 0, 393] and abs(r['video'][3] - 730) < 2 and r['low'][1] >= 729 and (r['play'], r['vol']) == ('hidden', 'visible') and not g.err, (r, g.err))
        l = [pull(g, -200), pull(g, -200), pull(g, 200), pull(g, -20), pull(g, -60, 200)]
        say('finger', l == [1, 2, 1, 1, 1], l)
        g.locator('#w-low button').nth(1).tap(); say('menu', g.evaluate('window.went') == 'explore', '')
        g.evaluate("ask('Kapan tanggal lahir Anda?', true)"); g.wait_for_timeout(900); say('birthday stays', g.locator('[role=dialog]').is_visible(), '')
        g = new(); g.evaluate("ask('Masuk ke TikTok <div id=loginContainer>QR</div><span>Lewati</span>', false)"); g.wait_for_timeout(900); say('log-in stays', g.locator('#loginContainer').is_visible(), '')
        g = new(); g.evaluate("ask('Get the app', true)"); g.wait_for_timeout(900); say('an offer is closed', g.locator('[role=dialog]').count() == 0, '')
        g = new(); g.evaluate("()=>{document.documentElement.removeAttribute('data-w-feed');document.querySelectorAll('[data-w-nav]').forEach(e=>e.removeAttribute('data-w-nav'));var m=document.querySelector('main'),d=document.createElement('div');d.style.flex='1';d.innerHTML='<div id=more><b>explore</b></div>';m.replaceWith(d);document.body.append(Object.assign(document.createElement('div'),{innerHTML:'<p>x</p>'}))}"); g.wait_for_timeout(900)
        say('Explore without "main"', g.evaluate("document.querySelector('.x-DivSide').offsetWidth===0&&document.getElementById('more').getBoundingClientRect().left===0"), g.err)
        g = new(1280, 800, False); say('a computer is left alone', g.evaluate("!document.getElementById('w-low')&&!document.documentElement.hasAttribute('data-w-phone')"), g.err)
    b.close()
sys.exit(bool(bad))
