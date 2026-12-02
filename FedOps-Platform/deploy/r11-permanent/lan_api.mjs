import https from 'node:https';import http from 'node:http';import {readFileSync} from 'node:fs';
const e=process.env,host=e.R11_API_HOST;
const deny=(res,status=403)=>{res.writeHead(status,{'Cache-Control':'no-store','Content-Length':'0'});res.end();};
const hop=new Set(['connection','proxy-connection','keep-alive','transfer-encoding','upgrade','te','trailer','proxy-authenticate','proxy-authorization']);
function headers(h){const drop=new Set([...hop,...String(h.connection||'').toLowerCase().split(',').map(x=>x.trim())]);return Object.fromEntries(Object.entries(h).filter(([k])=>!drop.has(k)));}
const s=https.createServer({key:readFileSync(e.R11_TLS_KEY),cert:readFileSync(e.R11_TLS_CERT),minVersion:'TLSv1.2'},(req,res)=>{
 if(req.headers.host!==host+':8445'||!req.url?.startsWith('/fedops/api/')||req.url.includes('\\')||req.url.includes('%')&&/%(?:2f|5c|2e)/i.test(req.url.split('?')[0]))return deny(res);
 const p=req.url.split('?')[0];if(p.includes('..')||p.includes('//')||p.includes('/flower-gateway/')||req.headers['x-fedops-control']||req.headers['x-fedops-gateway-secret'])return deny(res);
 const h=headers(req.headers);delete h['x-forwarded-for'];delete h['x-forwarded-host'];delete h['x-forwarded-proto'];delete h.forwarded;h.host=host+':8445';h['x-forwarded-proto']='https';
 const up=http.request({hostname:'127.0.0.1',port:4000,path:req.url,method:req.method,headers:h,timeout:120000},r=>{res.writeHead(r.statusCode||502,headers(r.headers));r.pipe(res);});
 up.on('error',()=>{if(!res.headersSent)deny(res,502);else res.destroy();});up.on('timeout',()=>up.destroy());req.on('aborted',()=>up.destroy());res.on('close',()=>{if(!res.writableEnded)up.destroy();});req.pipe(up);
});s.requestTimeout=120000;s.headersTimeout=15000;s.listen(18445,e.R11_WSL_IP,()=>console.log('API_TLS_LISTENING'));
