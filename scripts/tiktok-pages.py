"""python3 tiktok-pages.py: TikTok's pages for a computer on a phone's screen with the template's script: does anything of its own
frame still stand beside the page? It only looks, once at each, and stops where TikTok asks for a human or a log-in."""
import base64, json, re, sys
from playwright.sync_api import sync_playwright
def part(f, name): return re.search(r'const val %s = """(.*?)"""' % name, open(f).read(), re.S).group(1).replace("${'$'}", '$')
A = 'shell/src/main/java/net/wzmn/wrappli/shell/SiteTweaks.kt'
js = (part(A, 'COMMON') + part(A, 'TIKTOK')).replace('__ADS__', 'true') + '\n})();'
SEE = """()=>{var m=document.querySelector('main'),l=[];for(var e=document.elementFromPoint(20,300);e&&e!==document.body;e=e.parentElement){var r=e.getBoundingClientRect(),c=getComputedStyle(e);l.push([e.tagName,e.id,String(e.className).slice(0,70),e.dataset.e2e||'',c.position,c.zIndex,[r.left,r.top,r.width,r.height].map(Math.round),e.contains(m)])}
return {path:location.pathname,attr:[...document.documentElement.attributes].map(a=>a.name).join(' '),main:m&&[...[m.getBoundingClientRect()].map(r=>[r.left,r.top,r.width].map(Math.round))][0],wide:document.documentElement.scrollWidth,navs:[...document.querySelectorAll('[data-e2e^=nav-]')].map(e=>e.dataset.e2e).slice(0,12),hidden:!!document.querySelector('[data-w-nav]'),left:l}}"""
with sync_playwright() as p:
    b = p.chromium.launch(channel='chromium')
    ua = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/%s.0.0.0 Safari/537.36' % b.version.split('.')[0]
    for url in ('/', '/explore', '/@tiktok', '/search?q=kucing'):
        c = b.new_context(viewport={'width': 393, 'height': 780}, screen={'width': 393, 'height': 780}, has_touch=True, device_scale_factor=2, user_agent=ua, locale='en-US')
        c.add_init_script('(function(){var f=function(){' + js + '};if(document.documentElement)f();else{var o=new MutationObserver(function(){if(document.documentElement){o.disconnect();f()}});o.observe(document,{childList:true})}})()')
        g = c.new_page(); g.goto('https://www.tiktok.com' + url, wait_until='domcontentloaded'); g.wait_for_timeout(8000)
        print('==', url, json.dumps(g.evaluate(SEE)))
        print('PIC', re.sub(r'\W', '', url) or 'awal', base64.b64encode(g.screenshot(type='jpeg', quality=45, scale='css')).decode())
        asks = g.evaluate("!!document.querySelector('[id*=captcha],[class*=captcha]')"); c.close()
        if asks: print('it asks for a human: stopped'); break
    b.close()
