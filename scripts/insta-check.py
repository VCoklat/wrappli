"""python3 insta-check.py: Instagram's "open the app" over a blurred post, on a page of our own, with the scripts of both
templates. Needs playwright with chromium."""
import re, sys
from playwright.sync_api import sync_playwright
def part(f, name): return re.search(r'const val %s = """(.*?)"""' % name, open(f).read(), re.S).group(1)
A, B = 'shell/src/main/java/net/wzmn/wrappli/shell/SiteTweaks.kt', 'shelllite/src/main/java/net/wzmn/wrappli/lite/AdBlock.kt'
SCRIPTS = {'shell': part(A, 'COMMON') + part(A, 'INSTAGRAM'), 'lite': part(B, 'TWEAK_COMMON') + part(B, 'TWEAK_INSTAGRAM')}
PAGE = """<!doctype html><meta name=viewport content="width=device-width"><style>.b{filter:blur(12px);opacity:.3}@keyframes k{from{opacity:0}to{opacity:1}}.a{animation:k 2s}
.s{filter:blur(20px);width:400px;height:400px}</style><body><main id=m><article id=p style="height:700px"><header>name</header><div id=s class=s>sensitive<svg></svg></div><svg></svg><svg></svg><svg></svg></article></main>
<script>window.ended=0;addEventListener('animationend',()=>ended++);function ask(close){m.className='b';var d=document.createElement('div');d.setAttribute('role','dialog');
d.innerHTML='<div><a href="https://play.google.com/x">Open</a>'+(close?'<button>Not now</button>':'')+'</div>';if(close)d.querySelector('button').onclick=()=>{m.className='';d.remove();window.answered=1};document.body.append(d)}</script>"""
bad = 0
with sync_playwright() as p:
    b = p.chromium.launch()
    for name, js in SCRIPTS.items():
        for case in ('close', 'no close', 'blur only'):
            g = b.new_page(viewport={'width': 412, 'height': 820}); err = []
            g.on('pageerror', lambda e: err.append(str(e)))
            page = PAGE.replace('<style>', '<script>' + js.replace('__ADS__', 'true') + '\n})();</script><style>', 1)
            g.route('**/*', lambda r: r.fulfill(body=page, content_type='text/html'))
            g.goto('https://www.instagram.com/p/x/')
            if case == 'blur only': g.evaluate("m.className='b'"); g.mouse.click(200, 700)
            else: g.evaluate('c=>ask(c)', case == 'close')
            g.evaluate("p.className='a'"); g.wait_for_timeout(1900)
            r = g.evaluate("""()=>({f:getComputedStyle(m).filter,o:getComputedStyle(m).opacity,s:getComputedStyle(s).filter,ended,closed:window.answered||0,d:[...document.querySelectorAll('[role=dialog]')].filter(e=>e.offsetHeight).length})""")
            ok = r['f'] == 'none' and r['o'] == '1' and 'blur' in r['s'] and r['ended'] >= 1 and not r['d'] and not err and (case != 'close' or r['closed'])
            bad += not ok; print('ok ' if ok else 'BAD', name, case, r, err)
        g = b.new_page(viewport={'width': 412, 'height': 820}); err = []
        g.on('pageerror', lambda e: err.append(str(e)))
        html = '<!doctype html><script>' + js.replace('__ADS__', 'true') + '''\n})();</script><body><header style="display:flex;justify-content:space-between;height:50px"><b>Post</b><button id=w>Worst</button></header>
<main><article id=mine><header><span>friend</span></header><button id=t style="margin-left:330px">Worst</button><p>text</p></article><article id=ad><header><span>shop</span></header></article><article id=ad2><span>shop2</span></article></main><nav><a id=r href="/reels/">Reels</a></nav>'''
        g.route('**/*', lambda r: r.fulfill(body=html, content_type='text/html')); g.goto('https://www.instagram.com/'); g.wait_for_timeout(600)
        g.evaluate("()=>{var s=document.createElement('div');s.innerHTML='<div><span>Bersponsor</span></div>';ad.firstChild.append(s);var c=document.createElement('div');c.innerHTML='<div><span dir=auto>Ad</span></div>';ad2.append(c)}"); g.wait_for_timeout(900)
        r = g.evaluate("()=>Object.fromEntries(['w','t','mine','ad','ad2','r'].map(i=>[i,document.getElementById(i).offsetHeight>0]))")
        ok = r == {'w': False, 't': r['t'], 'mine': True, 'ad': False, 'ad2': False, 'r': True} and not err
        bad += not ok; print('ok ' if ok else 'BAD', name, 'feed', r, err)
        # the quality switch over the heart, a sheet that asks for the app, and a friend's video beside a black bar
        for how in ('div', 'shadow'):
            g = b.new_page(viewport={'width': 393, 'height': 736}); err = []
            g.on('pageerror', lambda e: err.append(str(e)))
            html = '<!doctype html><script>' + js.replace('__ADS__', 'true') + """\n})();</script><style>body{margin:0;background:#000}</style><body>
<button id=heart style="position:fixed;right:10px;top:12px;width:40px;height:40px;z-index:5" onclick="window.liked=1">h</button>
<div id=view style="position:relative;width:356px;height:627px;overflow:hidden"><video id=v style="width:356px;height:627px;object-fit:contain"></video><button id=like style="position:absolute;left:340px;top:300px;width:40px">L</button></div><p id=said>Auto</p>"""
            g.route('**/*', lambda r: r.fulfill(body=html, content_type='text/html')); g.goto('https://www.instagram.com/stories/x/'); g.wait_for_timeout(300)
            g.evaluate("""how=>{var q=document.createElement('div');q.id='q';q.style.cssText='position:fixed;right:13px;top:9px;width:62px;height:28px;z-index:99';
if(how=='shadow')q.attachShadow({mode:'open'}).innerHTML='<span>Auto</span>';else q.innerHTML='<span>Worst</span>';document.documentElement.append(q);
var s=document.createElement('div');s.id='sheet';s.style.cssText='position:fixed;bottom:0;left:0;right:0;height:200px;background:#fff';s.innerHTML='<div><p>See more in the Instagram app</p><button>Not now</button></div>';s.querySelector('button').onclick=()=>s.remove();document.body.append(s)}""", how)
            g.wait_for_timeout(1900); g.mouse.click(363, 32)
            r = g.evaluate("()=>({q:q.offsetHeight>0,liked:window.liked||0,sheet:!!document.getElementById('sheet'),w:view.offsetWidth,vw:v.offsetWidth,said:said.offsetHeight>0})")
            ok = r == {'q': False, 'liked': 1, 'sheet': False, 'w': 393, 'vw': 393, 'said': True} and not err
            bad += not ok; print('ok ' if ok else 'BAD', name, 'viewer', how, r, err)
    b.close()
sys.exit(bool(bad))
