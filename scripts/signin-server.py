"""A site as gomuks web is: a certificate nobody vouches for, and a page whose script signs in with HTTP Basic."""
import base64, http.server, ssl, sys

PAGE = b"""<!doctype html><meta charset=utf-8><meta name=viewport content="width=device-width"><title>start</title>
<h1 id=h>waiting</h1><script>
var x=new XMLHttpRequest();x.open('POST','auth');x.onload=function(){var s='signin '+x.status;document.title=s;document.getElementById('h').textContent=s;var y=new XMLHttpRequest();y.open('GET','result?'+x.status);y.send();if(x.status===201&&location.protocol==='https:'){['smoke-file.txt','smoke-second.txt'].forEach(function(n,i){setTimeout(function(){var a=document.createElement('a');a.href=URL.createObjectURL(new Blob(['from the page']));a.download=n;document.body.appendChild(a);a.click();},i*300);});}};x.send();
</script>"""
GOOD = 'Basic ' + base64.b64encode(b'tester:right').decode()


class Site(http.server.BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'

    def answer(self, code, body=b'', headers=()):
        self.send_response(code)
        for k, v in headers:
            self.send_header(k, v)
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        self.answer(200 if self.path in ('/', '') or 'result' in self.path else 404, PAGE if self.path == '/' else b'', [('Content-Type', 'text/html')])

    def do_POST(self):
        self.rfile.read(int(self.headers.get('Content-Length') or 0))
        if self.headers.get('Authorization') == GOOD:
            self.answer(201, b'ok')
        else:
            self.answer(401, b'Missing basic auth credentials', [('WWW-Authenticate', 'Basic realm="gomuks web" charset="UTF-8"')])


secure = len(sys.argv) > 2
server = http.server.ThreadingHTTPServer(('0.0.0.0', 8443 if secure else 8000), Site)
if secure:
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(sys.argv[1], sys.argv[2])
    server.socket = context.wrap_socket(server.socket, server_side=True)
server.serve_forever()
