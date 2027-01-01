"""The page for scripts/bench.sh: a long feed that changes all the time, as a chat or a social site does. /ready says it is shown."""
import http.server, sys, time
sent = 0
PAGE = b"""<!doctype html><meta charset=utf-8><meta name=viewport content="width=device-width"><title>feed</title>
<style>body{margin:0;font:16px sans-serif}.c{padding:12px;border-bottom:1px solid #ccc}.on{background:#eef}.i{width:100%;height:120px}.t{transition:background .3s}</style>
<div id=l></div><script>
var l=document.getElementById('l'),n=0,pic='data:image/svg+xml,'+encodeURIComponent('<svg xmlns="http://www.w3.org/2000/svg" width="300" height="120"><rect width="300" height="120" fill="#8ac"/></svg>');
function card(){var d=document.createElement('div');d.className='c t';d.innerHTML='<b class=n>Name '+(++n)+'</b><p title="post">Some words of a message, long enough for two lines on a phone.</p><img class=i src="'+pic+'"><span><i>like</i> <i>share</i></span>';return d;}
for(var i=0;i<300;i++)l.appendChild(card());
setInterval(function(){l.appendChild(card());l.removeChild(l.children[200]);for(var k=0;k<8;k++)l.children[k].classList.toggle('on');},100);
var a=0;(function f(){a++;document.title='feed';requestAnimationFrame(f);})();
requestAnimationFrame(function(){setTimeout(function(){fetch('/ready');},0);});

for(var j=0;j<12;j++){var m=new Image();m.src='/kept'+j+'.jpg';m.style.cssText='width:40px;height:40px';l.parentNode.insertBefore(m,l);}
// As Next.js and others do: the pages behind the links, when the page has settled, unless the user saves data.
addEventListener('load',function(){setTimeout(function(){var c=navigator.connection;if(c&&c.saveData)return;for(var j=0;j<5;j++)fetch('/ahead'+j+'.js?'+Math.random());},1500);});
// for rest-check.py: a page that goes on asking its server, also when nobody sees it
if(/tick/.test(location.search))setInterval(function(){fetch('/tick?'+Date.now());},1000);
</script>"""
ticks = 0
class Site(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        p = self.path.split('?')[0]
        if p == '/ready':
            open(sys.argv[1], 'a').write('%d\n' % (time.time() * 1000))
        global sent, ticks
        if p == '/tick': ticks += 1
        if p == '/ticks': body = b'%d' % ticks
        elif p == '/sent': body = b'%d' % sent
        else: body = PAGE if p == '/' else bytes(20000) if p.startswith(('/kept', '/ahead')) else b''; sent += len(body) + 200
        self.send_response(200 if body or p == '/ready' else 404)
        self.send_header('Content-Type', 'text/html; charset=utf-8'); self.send_header('Content-Length', str(len(body))); self.send_header('Cache-Control', 'max-age=86400' if p.startswith('/kept') else 'no-cache'); self.end_headers()
        self.wfile.write(body)
    def log_message(self, *a): pass
http.server.ThreadingHTTPServer(('0.0.0.0', 8090), Site).serve_forever()
