"""Stands in for auth.ente.com and api.ente.io in a test: a page that asks its server for encrypted codes and the time."""
import http.server, json, ssl, sys, time

HTML = '<!doctype html><meta charset=utf-8><meta name=viewport content="width=device-width"><title>start</title><h1 id=h>start</h1><script>window.__NEXT_DATA__={buildId:"b1"}</script><script src="/_next/static/%s.js"></script>'
MAIN = """
function say(s){document.title=s;document.getElementById('h').textContent=s;}
function api(p){return fetch('https://api.ente.io'+p,{headers:{'X-Auth-Token':'t','X-Client-Package':'io.ente.auth.web'}}).then(function(r){if(!r.ok)throw new Error(r.status);return r.json();});}
window.codes=function(){
  api('/authenticator/key').then(function(k){return api('/authenticator/entity/diff?sinceTime=0&limit=2500').then(function(d){
    if(!k.encryptedKey||d.diff.length!==1)return say('codes missing');
    if(!d.timestamp)return say('codes kept');
    // the key from the password, as the site asks its worker for it, where the worker has too little memory (SlowKey.kt)
    if(!window.keyed){window.keyed=1;return key();}
    say(Math.abs(Math.floor(d.timestamp/1e3)-Date.now())<9000?'codes online':'codes wrong');
  });}).catch(function(e){say('no codes');});
};
function key(){
  var w=new Worker('/_next/static/worker.js'),c=new MessageChannel();w.postMessage(0,[c.port2]);
  c.port1.addEventListener('message',function(e){if(e.data.id!=='q')return;say(e.data.value==='XqXcTkDFdJSIgTHZiNO2BLhs6hKtODUX6mjRFgynifA='?'key made':'no key');{setTimeout(window.codes,12000);}});c.port1.start();
  c.port1.postMessage({id:'q',type:'APPLY',path:['deriveKey'],argumentList:['sandi \\u00e9','AAECAwQFBgcICQoLDA0ODw==',3,268435456].map(function(v){return{type:'RAW',value:v};})});
}
// As the site does: the part that asks for the password is only loaded at the next start.
if(localStorage.getItem('user')){var s=document.createElement('script');s.src='/_next/static/credentials.js';s.onerror=function(){say('no password page');};document.head.appendChild(s);}
else{localStorage.setItem('user','1');window.codes();}
"""
WORKER = "onmessage=function(e){var p=e.ports[0];p.onmessage=function(m){p.postMessage({id:m.data.id,type:'HANDLER',name:'throw',value:{isError:true,value:{message:'no memory',name:'Error'}}});};};"
FILES = {'/_next/static/worker.js': WORKER, '/_next/static/main.js': MAIN, '/_next/static/credentials.js': 'window.codes&&window.codes();'}


class Site(http.server.BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'

    def answer(self, kind, text, code=200):
        body = text.encode()
        self.send_response(code)
        self.send_header('Content-Type', kind)
        self.send_header('Access-Control-Allow-Origin', '*')
        self.send_header('Access-Control-Allow-Headers', 'X-Auth-Token, X-Client-Package')
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_OPTIONS(self):
        self.answer('text/plain', '', 200)

    def do_GET(self):
        path = self.path.split('?')[0]
        if self.headers.get('Host', '').startswith('api.'):
            if self.headers.get('X-Auth-Token') != 't':
                return self.answer('application/json', '{}', 401)
            if path == '/authenticator/key':
                return self.answer('application/json', '{"encryptedKey":"x","header":"y"}')
            return self.answer('application/json', json.dumps({
                'diff': [{'id': 'a', 'encryptedData': 'x', 'header': 'y', 'isDeleted': False, 'updatedAt': 1}],
                'timestamp': int(time.time() * 1e6)}))
        if path in FILES:
            return self.answer('text/javascript', FILES[path])
        if path in ('/', '/login', '/credentials', '/auth'):
            return self.answer('text/html', HTML % ('credentials' if path == '/credentials' else 'main'))
        self.answer('text/plain', '', 404)


# (not 443 itself: the machine now and then has that one for a while, seen on 31 December 2026 and 1 January 2027; smoke-ente.sh
# leads it here)
for left in range(30, -1, -1):
    try:
        server = http.server.ThreadingHTTPServer(('0.0.0.0', 8446), Site)
        break
    except OSError:
        if not left:
            raise
        time.sleep(1)
context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
context.load_cert_chain(sys.argv[1], sys.argv[2])
server.socket = context.wrap_socket(server.socket, server_side=True)
server.serve_forever()
