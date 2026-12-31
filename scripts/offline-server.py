"""A site with a service worker that keeps a page for when the server is gone, as HomeSuite's Office does."""
import base64, http.server, ssl, sys

PAGES = {
    '/': ('text/html', """<!doctype html><meta charset=utf-8><meta name=viewport content="width=device-width"><title>start</title><h1 id=h>start</h1><script src=/packed.js></script><script>
function say(s){if(!window.packed)s='packed script broken';document.title=s;document.getElementById('h').textContent=s;}
navigator.serviceWorker.register('/sw.js').then(function(){return navigator.serviceWorker.ready;}).then(function(){say('worker ready');},function(e){say('worker refused');});
</script>"""),
    '/copy': ('text/html', '<!doctype html><meta charset=utf-8><meta name=viewport content="width=device-width"><title>offline copy</title><h1>offline copy</h1>'),
    '/sw.js': ('text/javascript', """
self.addEventListener('install',function(e){e.waitUntil(caches.open('a').then(function(c){return c.add('/copy');}));});
self.addEventListener('activate',function(e){e.waitUntil(self.clients.claim());});
self.addEventListener('fetch',function(e){if(e.request.mode==='navigate')e.respondWith(fetch(e.request).catch(function(){return caches.match('/copy');}));});
"""),
}

# scripts/offline-server.py cannot pack Brotli itself: "window.packed = true", in a few words more, packed once
PACKED = base64.b64decode('G5sAIIyULhfEgbgt1bXz9GNUHrS1gyjIDQU9Wcj99sZsusBGzUqlN3wetaAkDyJjxqw1ghmSkWHxKYj6WO/Wzs5u9GDnzISLf7CXLLqAUweyyUAIle/G6Oau5/cwjaIriDpaRQSgGA==')


class Site(http.server.BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'

    def do_GET(self):
        kind, text = PAGES.get(self.path.split('?')[0], ('text/plain', None))
        body = (text or '').encode()
        if self.path == '/packed.js':
            br = 'br' in self.headers.get('Accept-Encoding', '')
            print('packed.js asked for with', self.headers.get('Accept-Encoding'), flush=True)
            kind, text, body = 'text/javascript', '', PACKED if br else b'window.packed = true;'
        self.send_response(404 if text is None else 200)
        self.send_header('Content-Type', kind)
        self.send_header('Cache-Control', 'no-cache')
        if body is PACKED:
            self.send_header('Content-Encoding', 'br')
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)


server = http.server.ThreadingHTTPServer(('0.0.0.0', 8443), Site)
context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
context.load_cert_chain(sys.argv[1], sys.argv[2])
server.socket = context.wrap_socket(server.socket, server_side=True)
server.serve_forever()
