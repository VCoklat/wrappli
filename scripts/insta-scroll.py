"""python3 insta-scroll.py: does a feed keep its place while Instagram locks it for a question, when a post is hidden, and when the page
throws it to the top? A page of our own, with the scripts of both templates. Needs playwright with chromium."""
import re, sys
from playwright.sync_api import sync_playwright
def part(f, name): return re.search(r'const val %s = """(.*?)"""' % name, open(f).read(), re.S).group(1).replace("${'$'}", '$')
A, B = 'shell/src/main/java/net/wzmn/wrappli/shell/SiteTweaks.kt', 'shelllite/src/main/java/net/wzmn/wrappli/lite/AdBlock.kt'
SCRIPTS = {'shell': part(A, 'COMMON') + part(A, 'INSTAGRAM'), 'lite': part(B, 'TWEAK_COMMON') + part(B, 'TWEAK_INSTAGRAM')}
PAGE = """<!doctype html><meta name=viewport content="width=device-width"><script>%s
})();</script><style>body{margin:0;width:100%%}article{height:600px;border-bottom:1px solid}</style><body><main id=m></main>
<script>for(var i=0;i<30;i++){var a=document.createElement('article');a.innerHTML='<header><span>friend '+i+'</span></header><p>text</p>';m.append(a)}
// as Instagram does it: the page is held, with its place in "top", and let go when the question is answered
function lock(){document.body.style.top=-scrollY+'px';document.body.style.position='fixed'}
function free(){var y=-parseInt(document.body.style.top||'0');document.body.style.position='';document.body.style.top='';scrollTo(0,y)}
function ask(text,close){lock();var d=document.createElement('div');d.setAttribute('role','dialog');d.style.cssText='position:fixed;bottom:0;left:0;right:0;height:200px;background:#fff';
d.innerHTML='<div><p>'+text+'</p>'+(close?'<button>Not now</button>':'')+'</div>';if(close)d.querySelector('button').onclick=()=>{d.remove();free()};document.body.append(d);return d}</script>"""
bad = 0
with sync_playwright() as p:
    b = p.chromium.launch()
    for name, js in SCRIPTS.items():
        def new():
            g = b.new_page(viewport={'width': 412, 'height': 820}); g.err = []; g.on('pageerror', lambda e: g.err.append(str(e)))
            g.route('**/*', lambda r: r.fulfill(body=PAGE % js.replace('__ADS__', 'true'), content_type='text/html')); g.goto('https://www.instagram.com/')
            g.wait_for_timeout(500)
            for y in range(300, 5001, 300): g.evaluate('y=>scrollTo(0,y)', y); g.wait_for_timeout(16)
            g.evaluate('scrollTo(0,5000)'); g.wait_for_timeout(300); return g
        # where the reader is: the page's own place, or the one it is held at
        AT = "()=>getComputedStyle(document.body).position=='fixed'?-parseInt(getComputedStyle(document.body).top):Math.round(scrollY)"
        def say(what, g, want=5000):
            global bad; r = g.evaluate(AT); ok = abs(r - want) < 30 and not g.err; bad += not ok; print('ok ' if ok else 'BAD', name, what, r, g.err)
        g = new(); g.evaluate("ask('Use the app: <a href=\"https://play.google.com/x\">Open</a>', true)"); g.wait_for_timeout(2500); say('app question with a way out', g)
        g = new(); g.evaluate("ask('Use the app: <a href=\"https://play.google.com/x\">Open</a>', false)"); g.wait_for_timeout(3500); say('app question without one', g)
        r = g.evaluate("()=>{scrollBy(0,500);return getComputedStyle(document.body).position}"); g.wait_for_timeout(200); bad += r == 'fixed'; print('ok ' if r != 'fixed' else 'BAD', name, 'then it scrolls again', r)
        g = new(); g.evaluate("window.d=ask('Comments of a friend', false)"); g.wait_for_timeout(2500); say('comments open', g); g.evaluate('d.remove();free()'); g.wait_for_timeout(500); say('comments closed', g)
        g = new(); g.evaluate("scrollTo(0,0)"); g.wait_for_timeout(600); say('thrown to the top', g)
        g = new(); g.evaluate("()=>{var b=document.createElement('button');b.id='home';b.textContent='Home';b.style.cssText='position:fixed;bottom:0';b.onclick=()=>scrollTo(0,0);document.body.append(b)}"); g.click('#home'); g.wait_for_timeout(600); say('Home goes to the top', g, 0)
        g = new(); g.evaluate("()=>{var a=document.querySelectorAll('article')[9],s=document.createElement('div');s.innerHTML='<div><span>Bersponsor</span></div>';a.id='ad';a.firstChild.append(s)}"); g.wait_for_timeout(900)
        r = g.evaluate("ad.offsetHeight"); g.evaluate("()=>{ad.innerHTML='<header><span>friend x</span></header><div><p>another post</p></div>'}"); g.wait_for_timeout(900); r2 = g.evaluate("ad.offsetHeight")
        ok = r == 0 and r2 > 0; bad += not ok; print('ok ' if ok else 'BAD', name, 'an ad goes, and its frame shows the next post', r, r2)
    b.close()
sys.exit(bool(bad))
