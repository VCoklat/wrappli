"""python3 tiktok-check.py <folder> [plain]: TikTok's page for a computer on a phone's screen, with the script of the template: how it
looks, what it is made of, and whether a finger brings the next video. Needs playwright with chromium. It only looks: no log-in,
and where TikTok asks for a human it stops."""
import base64, json, re, sys
from playwright.sync_api import sync_playwright
def part(f, name): return re.search(r'const val %s = """(.*?)"""' % name, open(f).read(), re.S).group(1).replace("${'$'}", '$')
A = 'shell/src/main/java/net/wzmn/wrappli/shell/SiteTweaks.kt'
out = sys.argv[1]
js = '' if 'plain' in sys.argv else (part(A, 'COMMON') + part(A, 'TIKTOK')).replace('__ADS__', 'true') + '\n})();'
SHAPE = """()=>{var l=[],see=(e,d)=>{if(d>16||l.length>420)return;var r=e.getBoundingClientRect(),c=getComputedStyle(e);
if(r.width<8||r.height<8||e.tagName=='svg'||e.tagName=='SCRIPT'||e.tagName=='STYLE')return;
l.push(' '.repeat(d)+e.tagName.toLowerCase()+(e.id?'#'+e.id:'')+' .'+String(e.className).replace(/css-\\w+-?/g,'').slice(0,70)+' '+(e.dataset.e2e||'')+' ['+[r.left,r.top,r.width,r.height].map(Math.round)+'] '+c.position+' '+c.display+' of:'+c.overflowY+' snap:'+c.scrollSnapType+' ta:'+c.touchAction+' p:'+c.padding+' m:'+c.margin+(e.scrollHeight>e.clientHeight+20?' scrolls '+e.scrollTop+'/'+e.scrollHeight:''));
for(var x of e.children)see(x,d+1)};see(document.body,0);return l.join('\\n')}"""
NOW = """()=>{var m=innerHeight/2,b=null,a=1e9;document.querySelectorAll('article').forEach((e,i)=>{var r=e.getBoundingClientRect(),d=Math.abs(r.top+r.height/2-m);if(d<a){a=d;b=i}});
return {article:b,of:document.querySelectorAll('article').length,videos:[...document.querySelectorAll('video')].map(v=>[Math.round(v.getBoundingClientRect().top),v.offsetWidth,v.paused]),captcha:!!document.querySelector('[id*=captcha],[class*=captcha]'),dialogs:[...document.querySelectorAll('[role=dialog]')].map(d=>d.textContent.slice(0,80))}}"""
with sync_playwright() as p:
    b = p.chromium.launch(channel='chromium')
    ua = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/%s.0.0.0 Safari/537.36' % b.version.split('.')[0]
    c = b.new_context(viewport={'width': 393, 'height': 780}, has_touch=True, device_scale_factor=2, user_agent=ua)
    # (the template's script runs once there is a document; here it comes a moment earlier)
    if js: c.add_init_script('(function(){var f=function(){' + js + '};if(document.documentElement)f();else{var o=new MutationObserver(function(){if(document.documentElement){o.disconnect();f()}});o.observe(document,{childList:true})}})()')
    g = c.new_page(); err = []
    g.on('pageerror', lambda e: err.append(str(e)[:200]))
    g.goto('https://www.tiktok.com/foryou', wait_until='domcontentloaded'); g.wait_for_selector('#column-list-container video', timeout=30000); g.wait_for_timeout(1500)
    def look(n): print(f'PIC {n} ' + base64.b64encode(g.screenshot(type='jpeg', quality=45, scale='css')).decode())
    look(0)
    print(g.evaluate(SHAPE.replace('see(document.body,0)', "see(document.querySelector('.anchoring-chrome-host')||document.body,0)"))[:14000])
    open(f'{out}/shape.txt', 'w').write(g.evaluate(SHAPE))
    print(json.dumps(g.evaluate(NOW)))
    cdp = c.new_cdp_session(g)
    for i, way in enumerate([-1, -1, -1, -1, -1, 1], 1):
        # its questions (a human, log-in, birthday) are for a person: nothing is answered here
        n = g.evaluate(NOW)
        if n['captcha'] or n['dialogs']: print('it asks something: stopped', n['dialogs']); look('tanya'); break
        cdp.send('Input.synthesizeScrollGesture', {'x': 190, 'y': 560 if way < 0 else 220, 'yDistance': 340 * way, 'speed': 1600, 'gestureSourceType': 'touch'})
        g.wait_for_timeout(1800); print('up' if way < 0 else 'down', json.dumps(g.evaluate(NOW)))
        if i < 3: look(i)
    if js:
        for n, sel in (('komentar', '[data-e2e="comment-icon"],button[aria-label*="omment"],button[aria-label*="omentar"]'), ('jelajah', '#w-low button:nth-child(2)'), ('profil', '#w-low button:nth-child(5)')):
            try: g.locator(sel).first.click(timeout=3000)
            except Exception as e: print(n, str(e)[:200])
            g.wait_for_timeout(4000); print(n, g.url); look(n)
            if n == 'komentar': print(g.evaluate(SHAPE.replace('d>16', 'd>7'))[:9000])
            g.keyboard.press('Escape'); g.wait_for_timeout(600)
    print('errors of the page:', err[:4]); b.close()
