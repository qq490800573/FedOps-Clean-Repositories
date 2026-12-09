import http from 'node:http';
import {pathToFileURL} from 'node:url';
import {parseJoinRequest} from './flowerJoinGrant.mjs';
export function createAuthorizer({verify}){
 return http.createServer(async(req,res)=>{
  res.setHeader('Cache-Control','no-store');let allow=false;
  try{
   // Envoy HTTP ext_authz must preserve original :authority, :path, method and
   // Authorization. No x-forwarded-host or client-controlled route override.
   if(req.headers.host?.endsWith(':443'))req.headers.host=req.headers.host.slice(0,-4);
   const r={host:req.headers.host,path:req.url,method:req.method,authorization:req.headers.authorization};
   parseJoinRequest(r);allow=await verify(r)===true;
  }catch{allow=false;}
  res.writeHead(allow?200:403,{'Content-Length':'0'});res.end();
 });
}
export function backendVerifier({url,secret,fetcher=fetch}){
 const u=new URL(url);
 if(!((u.protocol==='https:')||(u.protocol==='http:'&&['127.0.0.1','localhost','[::1]'].includes(u.hostname)))||u.username||u.password||u.search||u.hash||u.pathname!=='/fedops/api/task-releases/flower-gateway/authorize'||!/^[a-f0-9]{64}$/.test(secret||''))throw Error('FLOWER_AUTHZ_CONFIG_INVALID');
 return async ({host,path,method,authorization})=>{
  const r=await fetcher(u,{method:'POST',redirect:'error',signal:AbortSignal.timeout(15000),headers:{'Content-Type':'application/json','Authorization':authorization,'X-FedOps-Gateway-Secret':secret},body:JSON.stringify({host,path,method})});return r.status===204;
 };
}
if(process.argv[1]&&import.meta.url===pathToFileURL(process.argv[1]).href){
 if(process.env.FEDOPS_FLOWER_AUTHZ_ENABLED!=='true')throw Error('FLOWER_AUTHZ_DISABLED');
 const verify=backendVerifier({url:process.env.FEDOPS_FLOWER_VERIFY_URL,secret:process.env.FEDOPS_FLOWER_JOIN_INTERNAL_SECRET});
 // Local-only by default; do not expose directly to public clients. Deploy with
 // network policy/mTLS permitting only dedicated ingress after live proof tests.
 const bind=process.env.FEDOPS_FLOWER_AUTHZ_BIND||'127.0.0.1';
 const port=Number(process.env.FEDOPS_FLOWER_AUTHZ_PORT||18091);
 if(!Number.isInteger(port)||port<1||port>65535)throw Error('FLOWER_AUTHZ_PORT_INVALID');
 createAuthorizer({verify}).listen(port,bind,()=>console.log('FLOWER_AUTHZ_LISTENING'));
}
