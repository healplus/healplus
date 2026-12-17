import http from 'node:http';
import {createReadStream,statSync} from 'node:fs';
import {extname} from 'node:path';
import {fileURLToPath} from 'node:url';
import { pipeline } from 'node:stream/promises';

const types={'.ttf':'font/ttf','.js':'text/javascript','.css':'text/css','.html':'text/html','.json':'application/json','.svg':'image/svg+xml','.png':'image/png','.jpg':'image/jpeg','.jpeg':'image/jpeg','.webp':'image/webp','.woff2':'font/woff2','.webmanifest':'application/manifest+json'};
export function serve(req,res,headers,project){
  const path=req.url.split('?')[0];
  const docs=path.startsWith('/swagger/') || path==='/openapi.json';
  const file=path==='/openapi.json'?'/swagger/openapi.json':path==='/swagger/'?'/swagger/index.html':docs?path:'/web'+(extname(path)?path:'/index.html');
  const asset = file.startsWith('/web/') ? new URL('../../../../apps/heal_plus/web/dist' + file.slice(4), import.meta.url)
    : /^\/swagger\/swagger-ui(?:-bundle\.js|\.css)$/.test(file) ? new URL('./node_modules/swagger-ui-dist/' + file.split('/').pop(), import.meta.url)
    : new URL('.' + file, import.meta.url);
  const type=types[extname(file)];
  if(!type || !/^\/[\w./ -]+$/.test(file) || file.includes('..') || !statSync(fileURLToPath(asset),{throwIfNoEntry:false})?.isFile()){
    res.writeHead(404,headers);res.end();return;
  }
  const connect=docs?"'self'":"'self' "+project+" "+project.replace('https:', 'wss:');
  const csp="default-src 'self'; base-uri 'none'; frame-ancestors 'none'; object-src 'none'; style-src 'self' 'unsafe-inline' https://fonts.googleapis.com; font-src 'self' https://fonts.gstatic.com data:; img-src 'self' data: blob: "+project+"; worker-src 'self' blob:; connect-src "+connect;
  res.writeHead(200,{...headers,'Content-Type':type,'Content-Security-Policy':csp});
  createReadStream(asset).on('error',()=>res.destroy()).pipe(res);
}
export function clinical(req,res,headers){
  const path=req.url.slice('/api/clinical'.length);
  if(path==='/neural-analysis')return neural(req,res,headers);
  if(!/^\/(health|auth\/logout|ai-analysis|generate-pdf|analyze|wound-analyses(?:\/[\w-]+)?)$/.test(path) ||
    !['GET','POST','DELETE'].includes(req.method) ||
    (req.headers.origin && req.headers.origin!=='http://'+req.headers.host)){
    res.writeHead(403,headers);res.end();return;
  }
  const forward={};
  for(const k of ['authorization','content-type','content-length','accept','idempotency-key']) if(req.headers[k])forward[k]=req.headers[k];
  const upstream=http.request({hostname:'127.0.0.1',port:5000,path:'/api/v1'+path,method:req.method,headers:forward},reply=>{
    const out={...headers};
    for(const k of ['content-type','content-disposition','x-idempotent-replay','retry-after','deprecation','location','link']) if(reply.headers[k])out[k]=reply.headers[k].replaceAll('/api/v1/','/api/clinical/');
    res.writeHead(reply.statusCode,out);
    reply.on('error',()=>res.destroy()).pipe(res);
  });
  upstream.setTimeout(120000,()=>upstream.destroy());
  upstream.on('error',()=>{if(!res.headersSent)res.writeHead(502,headers);res.end()});
  req.on('aborted',()=>upstream.destroy()).pipe(upstream);
}

// The Java API validates the Supabase session. The worker never receives a token.
let inFlight=0;
async function neural(req,res,headers){
  const reject=(status)=>{res.writeHead(status,{...headers,'Content-Type':'application/json'});res.end(JSON.stringify({status}));};
  if(req.method!=='POST')return reject(405);
  if(req.headers.origin && req.headers.origin!=='http://'+req.headers.host)return reject(403);
  const authorization=req.headers.authorization;
  if(!/^Bearer [A-Za-z0-9._-]{20,3000}$/.test(authorization||''))return reject(401);
  if(req.headers['x-research-consent']!=='true')return reject(403);
  const mime=req.headers['content-type'];
  if(!['image/png','image/jpeg','image/webp'].includes(mime))return reject(415);
  const bytes=Number(req.headers['content-length']);
  if(!Number.isSafeInteger(bytes)||bytes<=0)return reject(400);
  if(bytes>10485760)return reject(413);
  if(inFlight>=3)return reject(429);
  inFlight++;
  const controller=new AbortController();
  const timer=setTimeout(()=>controller.abort(),45000);
  res.on('close',()=>controller.abort());
  try{
    const options={redirect:'error',signal:controller.signal};
    const auth=await fetch('http://127.0.0.1:5000/api/v1/wound-analyses/capabilities',{...options,headers:{authorization}});
    if(!auth.ok){await auth.body?.cancel();return reject([401,403,429].includes(auth.status)?auth.status:503)}
    if((await auth.json()).resource!=='wound_analysis')return reject(503);
    const response=await fetch('http://127.0.0.1:5077/infer',{...options,method:'POST',duplex:'half',body:req,
      headers:{'Content-Type':mime,'Content-Length':String(bytes),'X-Research-Consent':'true'}});
    if(!response.ok){await response.body?.cancel();return reject([413,415,422].includes(response.status)?response.status:503)}
    res.writeHead(200,{...headers,'Content-Type':'application/x-ndjson'});
    await pipeline(response.body, res, {signal:controller.signal});
  }catch{
    if(!res.headersSent)reject(503);
    else res.destroy();
  }finally{inFlight--;clearTimeout(timer)}
}
