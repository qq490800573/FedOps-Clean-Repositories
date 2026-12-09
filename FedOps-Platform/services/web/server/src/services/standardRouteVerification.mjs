import {createHash} from 'node:crypto';
import {connect} from 'node:tls';
import {request as httpsRequest} from 'node:https';
import {UNIFIED_FLOWER_AUDIENCE} from './flowerJoinGrant.mjs';
import {isIP} from 'node:net';
import {readFileSync} from 'node:fs';
import {gatewayConfig} from './standardGatewayTemplate.mjs';
const need=(ok,code)=>{if(!ok)throw Object.assign(Error('FLOWER_JOIN_'+code),{status:503});};
const hex=/^[a-f0-9]{64}$/;
const canonical=o=>JSON.stringify(o, null, 0); // ordered separately for configuration objects
function sorted(o){return Array.isArray(o)?o.map(sorted):o&&typeof o==='object'?Object.fromEntries(Object.keys(o).sort().map(k=>[k,sorted(o[k])])):o;}
const hash=o=>createHash('sha256').update(canonical(sorted(o))).digest('hex');
const eq=(a,b)=>hash(a)===hash(b);
export async function boundedJson(url,{headers={},timeout=8000,fetchImpl=fetch,maxBytes=2*1024*1024}={}){
 const r=await fetchImpl(url,{headers,redirect:'error',signal:AbortSignal.timeout(timeout)});
 need(r.status===200&&r.body,'PROVIDER_UNAVAILABLE');
 const reader=r.body.getReader();let size=0;const chunks=[];
 try {while(true){const {done,value}=await reader.read();if(done)break;size+=value.byteLength;need(size<=maxBytes,'PROVIDER_RESPONSE_LIMIT');chunks.push(Buffer.from(value));}}
 finally{await reader.cancel().catch(()=>{});reader.releaseLock();}
 return JSON.parse(Buffer.concat(chunks).toString('utf8'));
}
export function verifyManagerRoute(row,{runtimeKey,runId,releaseId,bundleSha256},now=Date.now()){
 need(row?.schemaVersion==='standard-runtime-route-v1'&&row.scope==='standard-communication-observation'&&row.runtimeKey===runtimeKey&&row.campaignRunId===runId&&row.releaseId===releaseId&&hex.test(bundleSha256||'')&&row.bundleSha256===bundleSha256,'RUNTIME_SCOPE_MISMATCH');
 need(Number.isSafeInteger(row.observedAtMs)&&now-row.observedAtMs>=-2000&&now-row.observedAtMs<=15000,'RUNTIME_OBSERVATION_EXPIRED');
 need(['deploymentUid','podUid','containerId','serviceUid','endpointUid'].every(k=>typeof row[k]==='string'&&row[k].length>0&&row[k].length<=256),'RUNTIME_IDENTITY_MISSING');
 need(Number.isSafeInteger(row.generation)&&row.generation>0&&Number.isSafeInteger(row.restartCount)&&row.restartCount>=0,'RUNTIME_IDENTITY_INVALID');
 need(/^fl-server-service-[a-z0-9-]+\.[a-z0-9-]+\.svc\.cluster\.local$/.test(row.serviceHost)&&row.servicePort===80&&row.targetPort===8080,'RUNTIME_ROUTE_INVALID');
 need(Number.isSafeInteger(row.pid)&&row.pid>0&&/^[0-9]+$/.test(row.startTicks||'')&&isIP(row.serviceClusterIp)&&isIP(row.podIp),'RUNTIME_PROCESS_IDENTITY_INVALID');
 const fields=['runtimeKey','campaignRunId','releaseId','bundleSha256','deploymentUid','generation','podUid','containerId','restartCount','serviceUid','endpointUid','serviceHost','servicePort','targetPort','serviceClusterIp','podIp','pid','startTicks'];
 return Object.fromEntries(fields.map(k=>[k,row[k]]));
}
// Callers supply identity from the current server-owned Campaign and Registry.
export async function observeManagerRoute(scope, {
 managerUrl,
 controlSecret=process.env.FEDOPS_CONTROL_SECRET,
 fetchImpl=fetch,
}={}){
 let base;
 try{base=new URL(managerUrl);}catch{need(false,'MANAGER_CONFIG_INVALID');}
 need(['http:','https:'].includes(base.protocol)&&base.pathname==='/'&&!base.username&&!base.password&&!base.search&&!base.hash,'MANAGER_CONFIG_INVALID');
 need(typeof controlSecret==='string'&&controlSecret.length>0&&!/[\r\n]/.test(controlSecret),'MANAGER_AUTH_PENDING');
 const {runtimeKey,runId,releaseId}=scope;
 const url=new URL('/internal/standard-runtime-route/'+encodeURIComponent(runtimeKey),base);
 url.searchParams.set('runId',runId);
 url.searchParams.set('releaseId',releaseId);
 const result=await boundedJson(url,{
  headers:{'x-fedops-control':controlSecret,accept:'application/json'},
  fetchImpl,maxBytes:65536
 });
 return {runtime:verifyManagerRoute(result,scope),observedAtMs:result.observedAtMs};
}
function cleanResource(o){const copy=structuredClone(o);delete copy['@type'];return copy;}
function normalizeListener(o){
 const copy=cleanResource(o);
 const chain=copy.filter_chains?.[0];
 const authz=chain?.filters?.[0]?.typed_config?.http_filters?.[0]?.typed_config;
 // Protobuf JSON omits a false scalar. Explicit true, null, or other values still fail equality.
 if(authz&&authz.failure_mode_allow===undefined)authz.failure_mode_allow=false;
 // Envoy admin redacts sensitive private_key fields. Accept ONLY the documented
 // exact sentinel at this exact path, or the pinned template filename. The dump
 // cannot attest the hidden filename/key bytes; verify deployment bytes and TLS separately.
 const key=chain?.transport_socket?.typed_config?.common_tls_context?.tls_certificates?.[0]?.private_key;
 if(key&&typeof key==='object'&&!Array.isArray(key)&&Object.keys(key).length===1&&
    (key.filename==='/run/fedops-flower-tls/tls.key'||key.filename==='[redacted]')){
  key.filename='[redacted]';
 }
 return copy;
}
export function verifyGatewayDump(dump,host,service){
 const configs=dump?.configs;need(Array.isArray(configs),'GATEWAY_CONFIG_INVALID');
 const listenerDumps=configs.filter(c=>c['@type']==='type.googleapis.com/envoy.admin.v3.ListenersConfigDump');
 const clusterDumps=configs.filter(c=>c['@type']==='type.googleapis.com/envoy.admin.v3.ClustersConfigDump');
 need(listenerDumps.length===1&&clusterDumps.length===1,'GATEWAY_CONFIG_UNAVAILABLE');
 const l=listenerDumps[0],c=clusterDumps[0];
 need(!(l.dynamic_listeners||[]).length&&!(c.dynamic_active_clusters||[]).length&&!(c.dynamic_warming_clusters||[]).length,'GATEWAY_DYNAMIC_CONFIG_UNSUPPORTED');
 // Dedicated static Gateway only. Reject every unknown listener/cluster or route/filter override.
 const expected=gatewayConfig(host,service).static_resources;
 need(l.static_listeners?.length===1&&c.static_clusters?.length===2,'GATEWAY_CONFIG_SCOPE');
 const active=normalizeListener(l.static_listeners[0].listener);
 const clusters=c.static_clusters.map(x=>cleanResource(x.cluster)).sort((a,b)=>a.name.localeCompare(b.name));
 const want=expected.clusters.map(cleanResource).sort((a,b)=>a.name.localeCompare(b.name));
 need(eq(active,normalizeListener(expected.listeners[0]))&&eq(clusters,want),'GATEWAY_ROUTE_CONFIG_MISMATCH');
 return hash({active,clusters});
}
export function checkTls(host,timeout=4000){return new Promise((resolve,reject)=>{
 const caFile=process.env.FEDOPS_FLOWER_GATEWAY_CA_FILE;
 const suffix=process.env.FEDOPS_FLOWER_GATEWAY_DNS_SUFFIX;
 // This anchor applies only to a verified dynamic Flower hostname, never process-wide.
 let ca;
 if(caFile){
  const match=/^rt-[a-f0-9]{12}-[a-f0-9]{12}\.([a-z0-9.-]+)$/.exec(host);
  need(match&&suffix&&match[1]===suffix,'GATEWAY_CA_SCOPE_MISMATCH');
  ca=readFileSync(caFile);
 }
 const socket=connect({host,port:443,servername:host,rejectUnauthorized:true,ALPNProtocols:['h2'],...(ca&&{ca})});
 const timer=setTimeout(()=>socket.destroy(Error('FLOWER_JOIN_GATEWAY_TLS_TIMEOUT')),timeout);
 socket.once('secureConnect',()=>{const ok=socket.authorized&&socket.alpnProtocol==='h2';clearTimeout(timer);socket.destroy();ok?resolve():reject(Error('FLOWER_JOIN_GATEWAY_TLS_INVALID'));});
 socket.once('error',e=>{clearTimeout(timer);reject(e);});
 });}
export function verifyGatewayCluster(data,serviceClusterIp){
 const rows=data?.cluster_statuses?.filter(x=>x.name==='flower_upstream');
 need(rows?.length===1&&rows[0].host_statuses?.length===1,'GATEWAY_UPSTREAM_UNAVAILABLE');
 const h=rows[0].host_statuses[0], a=h.address?.socket_address;
 need(a?.address===serviceClusterIp&&a.port_value===80,'GATEWAY_UPSTREAM_TARGET_MISMATCH');
 // Explicit failing health states block. Static DNS cluster may have no active health checker.
 need(!h.health_status?.failed_active_health_check&&!h.health_status?.failed_outlier_check&&!h.health_status?.failed_eds_health,'GATEWAY_UPSTREAM_UNHEALTHY');
}
export async function inspectGateway({host,serviceHost,serviceClusterIp,adminUrl=process.env.FEDOPS_STANDARD_GATEWAY_ADMIN_URL}){
 let u;try{u=new URL(adminUrl);}catch{need(false,'GATEWAY_ADMIN_PENDING');}
 need(u.protocol==='http:'&&['127.0.0.1','[::1]'].includes(u.hostname)&&u.port&&u.pathname==='/'&&!u.username&&!u.password&&!u.search&&!u.hash,'GATEWAY_ADMIN_CONFIG_INVALID');
 const ready=await fetch(new URL('/ready',u),{redirect:'error',signal:AbortSignal.timeout(2000)});need(ready.status===200,'GATEWAY_NOT_READY');await ready.body?.cancel();
 const dump=await boundedJson(new URL('/config_dump',u),{timeout:3000});
 const revision=verifyGatewayDump(dump,host,serviceHost);
 verifyGatewayCluster(await boundedJson(new URL('/clusters?format=json',u),{timeout:2000}),serviceClusterIp);
 await checkTls(host);
 return revision;
}
export function routeRevision(runtime,host,gatewayRevision){need(hex.test(gatewayRevision||''),'GATEWAY_REVISION_INVALID');return hash({runtime,host,gatewayRevision});}


// Operator-owned pin for the fixed ingress. The live TLS response must carry
// the same revision that Envoy enforces and Manager must still see that worker.
export function fixedGatewayPolicy(pin, {readProof=readFixedProof,clock=Date.now}={}){
 const {host,address,port,caFile,runtimeKey,campaignRunId,releaseId,runtimeDigest,gatewayRevision,expiresAt}=pin;
 need(typeof host==='string'&&host.length<=253&&/^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$/.test(host)&&
  isIP(address)&&Number.isInteger(port)&&port>=1&&port<=65535&&typeof caFile==='string'&&caFile.startsWith('/')&&
  [runtimeKey,campaignRunId,releaseId].every(v=>typeof v==='string'&&v.length>0&&v.length<=128)&&
  hex.test(runtimeDigest)&&hex.test(gatewayRevision)&&Number.isSafeInteger(expiresAt),'FIXED_GATEWAY_PIN_INVALID');
 const endpoint=Object.freeze({host,tlsServerName:host,port:443,security:'tls',protocol:'grpc',
  audience:UNIFIED_FLOWER_AUDIENCE,purpose:'endpoint-location-only',expiresAt:new Date(expiresAt).toISOString()});
 async function observe(){
  const now=clock();
  need(expiresAt>now&&expiresAt<=now+10*60*1000,'FIXED_GATEWAY_PIN_EXPIRED');
  const proof=await readProof({host,address,port,caFile});
  need(proof?.schemaVersion==='fixed-flower-proof-v1'&&proof.runtimeDigest===runtimeDigest&&
   proof.gatewayRevision===gatewayRevision&&proof.host===host,'FIXED_GATEWAY_PROOF_MISMATCH');
  return proof;
 }
 return Object.freeze({
  fixedHostname:host,
  matchesRuntime:key=>key===runtimeKey,
  async readEndpoint(scope){
   if(scope.runtimeKey!==runtimeKey||scope.campaignRunId!==campaignRunId||scope.releaseId!==releaseId)return null;
   await observe();
   return endpoint;
  },
  async verifyGateway({host:requested,runtime}){
   need(requested===host&&runtime?.runtimeKey===runtimeKey&&runtime.campaignRunId===campaignRunId&&
    runtime.releaseId===releaseId&&hash(runtime)===runtimeDigest,'FIXED_GATEWAY_RUNTIME_MISMATCH');
   const proof=await observe();
   need(proof.routeRevision===routeRevision(runtime,host,gatewayRevision),'FIXED_GATEWAY_REVISION_MISMATCH');
   return gatewayRevision;
  },
 });
}
function readFixedProof({host,address,port,caFile}){
 return new Promise((resolve,reject)=>{
  const req=httpsRequest({hostname:address,port,servername:host,ca:readFileSync(caFile),
   rejectUnauthorized:true,agent:false,path:'/.well-known/fedops-flower-proof',
   headers:{host,accept:'application/json'},signal:AbortSignal.timeout(1200)},res=>{
   let size=0;
   const chunks=[];
   if(res.statusCode!==200){res.resume();reject(Error('FLOWER_JOIN_FIXED_GATEWAY_UNAVAILABLE'));return;}
   res.on('data',chunk=>{
    size+=chunk.length;
    if(size>4096)req.destroy(Error('FLOWER_JOIN_FIXED_GATEWAY_PROOF_TOO_LARGE'));
    else chunks.push(chunk);
   });
   res.once('error',reject);
   res.once('end',()=>{
    try{resolve(JSON.parse(Buffer.concat(chunks).toString('utf8')));}catch(error){reject(error);}
   });
  });
  req.once('error',reject);
  req.end();
 });
}
