import {createHash} from 'node:crypto';
import {connect} from 'node:tls';
import {isIP} from 'node:net';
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
 const socket=connect({host,port:443,servername:host,rejectUnauthorized:true,ALPNProtocols:['h2']});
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
