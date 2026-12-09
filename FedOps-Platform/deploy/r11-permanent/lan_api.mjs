import https from 'node:https';import http from 'node:http';import {readFileSync} from 'node:fs';import {timingSafeEqual} from 'node:crypto';
const e=process.env,host=e.R11_API_HOST;
const fixedGatewayHost=e.R11_FLOWER_HTTP_GATEWAY_HOST;
const fixedAuthPaths=new Set([
 '/fedops/api/task-releases/flower-gateway/authorize-fixed/flwr.proto.FlowerService/Join',
 '/fedops/api/task-releases/flower-gateway/authorize-fixed/revalidate',
]);
const gatewaySecret=e.R11_FLOWER_HTTP_AUTH_SECRET_FILE ? readFileSync(e.R11_FLOWER_HTTP_AUTH_SECRET_FILE) : null;
if(gatewaySecret && !/^[a-f0-9]{64}$/.test(gatewaySecret.toString('ascii')))throw Error('FLOWER_GATEWAY_HTTP_IDENTITY_INVALID');
function authorizedFixedCheck(req){
 const identity=req.headers['x-fedops-gateway-secret'];
 return gatewaySecret && req.method==='POST' && fixedAuthPaths.has(req.url) &&
  !req.headers['transfer-encoding'] && (!req.headers['content-length'] || req.headers['content-length']==='0') &&
  typeof identity==='string' && /^[a-f0-9]{64}$/.test(identity) &&
  timingSafeEqual(gatewaySecret,Buffer.from(identity,'ascii'));
}

const deny=(res,status=403)=>{res.writeHead(status,{'Cache-Control':'no-store','Content-Length':'0'});res.end();};
const hop=new Set(['connection','proxy-connection','keep-alive','transfer-encoding','upgrade','te','trailer','proxy-authenticate','proxy-authorization']);
function headers(h){const drop=new Set([...hop,...String(h.connection||'').toLowerCase().split(',').map(x=>x.trim())]);return Object.fromEntries(Object.entries(h).filter(([k])=>!drop.has(k)));}
const s=https.createServer({key:readFileSync(e.R11_TLS_KEY),cert:readFileSync(e.R11_TLS_CERT),minVersion:'TLSv1.2'},(req,res)=>{
 const fixedCheck=authorizedFixedCheck(req);
 const approvedFixedHost=fixedGatewayHost && fixedCheck && [fixedGatewayHost,fixedGatewayHost+':443'].includes(req.headers.host);
 if((req.headers.host!==host+':8445'&&!approvedFixedHost)||!req.url?.startsWith('/fedops/api/')||req.url.includes('\\')||req.url.includes('%')&&/%(?:2f|5c|2e)/i.test(req.url.split('?')[0]))return deny(res);
 const p=req.url.split('?')[0];
 if(p.includes('..')||p.includes('//')||req.headers['x-fedops-control'])return deny(res);
 if((p.toLowerCase().includes('/flower-gateway/')||req.headers['x-fedops-gateway-secret'])&&!fixedCheck)return deny(res);
 const h=headers(req.headers);delete h['x-forwarded-for'];delete h['x-forwarded-host'];delete h['x-forwarded-proto'];delete h.forwarded;h.host=host+':8445';h['x-forwarded-proto']='https';
 const checkId=fixedCheck && p.endsWith('/revalidate') && /^\d{1,10}-\d{1,20}$/.test(h['x-fedops-flower-check-id']||'')
  ? h['x-fedops-flower-check-id'] : null;
 if(!checkId)delete h['x-fedops-flower-check-id'];
 const started=performance.now();
 const trace=(event,status)=>{if(checkId)console.info('FLOWER_REVALIDATION_INGRESS',JSON.stringify({
  checkId,event,status,elapsedMs:Math.round(performance.now()-started)
 }));};
 trace('tls_request_received');
 const up=http.request({hostname:'127.0.0.1',port:4000,path:req.url,method:req.method,headers:h,timeout:120000},r=>{
  trace('backend_response',r.statusCode);
  if(fixedCheck)console.log('FLOWER_HTTP_AUTH_CHECK',r.statusCode);
  res.writeHead(r.statusCode||502,headers(r.headers));r.pipe(res);
 });
 up.once('finish',()=>trace('backend_request_sent'));
 up.once('error',()=>trace('backend_transport_failed'));
 up.on('error',()=>{if(!res.headersSent)deny(res,502);else res.destroy();});up.on('timeout',()=>up.destroy());req.on('aborted',()=>up.destroy());res.on('close',()=>{if(!res.writableEnded)up.destroy();});req.pipe(up);
});s.requestTimeout=120000;s.headersTimeout=15000;s.listen(18445,e.R11_WSL_IP,()=>console.log('API_TLS_LISTENING'));
