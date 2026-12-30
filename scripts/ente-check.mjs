import fs from 'fs';import vm from 'vm';
const src=fs.readFileSync(process.argv[2],'utf8').match(/SCRIPT = """([\s\S]*?)"""/)[1];
const store=new Map();let mode='ok',calls=0;const DIFF='https://api.ente.io/authenticator/entity/diff?sinceTime=0&limit=2500';
function start(onLine=true){const w={};Object.assign(w,{top:w,localStorage:{getItem:k=>store.has(k)?store.get(k):null,setItem:(k,v)=>store.set(k,String(v))},navigator:{onLine},location:{href:'https://auth.ente.com/auth'},URL,Response,Promise,setTimeout:(f,ms)=>setTimeout(f,ms>=4000?20:ms),clearTimeout,JSON,Object,Error,addEventListener(){},
fetch:async(u)=>{calls++;if(mode==='gone')throw new TypeError('Failed to fetch');if(mode==='hang')return new Promise(()=>{});if(mode==='500')return new Response('x',{status:502});if(mode==='401')return new Response('{}',{status:401});return new Response(JSON.stringify({diff:[{id:'a'}],timestamp:123}),{status:200})}});w.window=w;vm.runInNewContext(src,w);return w}
const ok=(n,c)=>{console.log((c?'ok ':'BAD ')+n);if(!c)process.exitCode=1};
let w=start();mode='gone';await w.fetch(DIFF).then(()=>ok('nothing kept: fails',false),()=>ok('nothing kept: fails',true));
mode='ok';let r=await (await w.fetch(DIFF,{headers:{}})).json();ok('online: the time is there',r.timestamp===123);await new Promise(r=>setTimeout(r,30));
for(const m of ['gone','hang','500']){mode=m;w=start();r=await (await w.fetch(DIFF)).json();ok(m+': kept, without time',r.diff.length===1&&!('timestamp' in r))}
mode='ok';calls=0;r=await (await start(false).fetch(DIFF)).json();ok('no connection: not asked',calls===0&&!('timestamp' in r));
mode='401';ok('signed out elsewhere is told',(await start().fetch(DIFF)).status===401);
mode='gone';await start().fetch(DIFF,{method:'POST'}).then(()=>ok('POST',false),()=>ok('POST not kept',true));
