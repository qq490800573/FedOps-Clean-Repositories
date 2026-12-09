import {observeCurrentFixedFlowerRoute} from '../../services/fixedFlowerPinAuthority.mjs';
import {inspectFlowerCampaignWindow} from '../../services/flowerCampaignWindow.mjs';
import {createServer as createHttp2Server} from 'node:http2';
import {activeCampaignMatches} from '../../lib/campaignReleaseBinding.js';
/** PFIT34-C1: intentionally disabled production adapter until native FL certification,
 * a paired execution protocol, and a live route revision provider are implemented.
 * A test fixture or an environment flag cannot substitute for those providers.
 */
import {requireCurrentNativeEvidence} from './nativeEvidence.ctrl.js';
import {inspectCurrentLegacyRuntime} from '../../services/legacyRuntimeProvider.js';
import Task from '../../models/task.js';
import CampaignRun from '../../models/campaign_run.js';
import { androidFlAdmission } from '../../services/androidFlAdmission.js';
import { readVerifiedFlowerEndpoint } from '../../services/flowerEndpointCatalog.mjs';
import { makeFlowerJoinGrants, installScope, err, safeEqual, checkedScope, JOIN_PATH, UNIFIED_FLOWER_AUDIENCE } from '../../services/flowerJoinGrant.mjs';

import {relayAuthorizedFlowerStream} from '../../services/flowerStreamLease.mjs';
import {inspectStandardCommunication} from "../../services/standardCommunication.mjs";
import {standardAccountEnabled as standard} from "../../services/standardCommunicationPolicy.mjs";
const renewEnabled=()=>process.env.FEDOPS_FLOWER_RENEWABLE_ROUTE_A==='true';
const enabled=()=>process.env.FEDOPS_FLOWER_JOIN_ENABLED==='true';
const secret=()=>process.env.FEDOPS_FLOWER_JOIN_INTERNAL_SECRET;
async function gate(fixed = false, scope) {
 const file = process.env.FEDOPS_FLOWER_CAMPAIGN_WINDOW_FILE;
 const product = process.env.FEDOPS_FLOWER_CAMPAIGN_MODE==='product';
 if(product && (!fixed || !file))throw err('FLOWER_JOIN_DISABLED',503);
 if (file && fixed) {
  const window=inspectFlowerCampaignWindow(file,scope);
  if ((window.schemaVersion===2)!==product)throw err('FLOWER_JOIN_DISABLED',503);
  const run=await CampaignRun.findOne({runId:window.campaignRunId,runtimeKey:window.runtimeKey,releaseId:window.releaseId,status:'running'}).select('taskId').lean();
  if (!run || (window.schemaVersion === 2 && String(run.taskId) !== window.taskId) || !(await Task.exists({_id:run.taskId,currentCampaignRunId:window.campaignRunId,currentPublishedReleaseId:window.releaseId})))
   throw err('FLOWER_JOIN_DISABLED',503);
  return window;
 }
 if (file || !enabled()) throw err('FLOWER_JOIN_DISABLED',503);
 return Infinity;
}
function response(ctx,e){ctx.status=Number.isInteger(e?.status)&&e.status>=400&&e.status<=599?e.status:503;ctx.body={code:typeof e?.message==='string'&&/^FLOWER_JOIN_[A-Z0-9_]+$/.test(e.message)?e.message:'FLOWER_JOIN_UNAVAILABLE'};}
function headers(ctx){ctx.set('Cache-Control','no-store');ctx.set('X-Content-Type-Options','nosniff');}
async function observe(taskId,user,p,readEndpoint=readVerifiedFlowerEndpoint,trace=()=>{},admissionOptions){
 const a=await androidFlAdmission({taskId,user,...p},trace,admissionOptions);
 trace('admission_resolved');
 if(a.admissionReady!==true)throw err('FLOWER_JOIN_ADMISSION_BLOCKED',409);
 const task=await Task.findById(taskId).lean();
 const run=task?.currentCampaignRunId?await CampaignRun.findOne({taskId:task._id,runId:task.currentCampaignRunId}).lean():null;
 if(!activeCampaignMatches(task,run,p.releaseId)||run.runId!==a.campaignRunId)throw err('FLOWER_JOIN_SCOPE_CHANGED',409);
 trace('campaign_resolved');
 const endpoint=await readEndpoint({runtimeKey:run.runtimeKey,campaignRunId:run.runId,releaseId:p.releaseId});
 trace('endpoint_resolved');
 if(!endpoint)throw err('FLOWER_JOIN_ROUTE_NOT_VERIFIED',503);
 return {task,run,endpoint,admission:a};
}
// Evidence verification is not a device certification, paired execution contract, or live route proof.
// Recheck persisted signed evidence against current Registry/installation and witness on every attempt.
async function executionEvidence(observation,installation,accountId,user,verifyGateway,trace,routeObservation){
 if(standard()) return inspectStandardCommunication({observation,installation,accountId,user,verifyGateway,routeObservation},trace);
 try {
  await requireCurrentNativeEvidence({accountId,taskId:String(observation.task._id),selection:installation});
 } catch {
  throw err('FLOWER_JOIN_CURRENT_NATIVE_EVIDENCE_REQUIRED',409);
 }
 // Optional server-owned runtime integration; still diagnostic, not authorization.
 if(process.env.FEDOPS_I4_LEGACY_BINDING_ENABLED==='1' && observation.run.allocationId==null){
  try {
   await inspectCurrentLegacyRuntime({taskId:String(observation.task._id),user,runId:observation.run.runId,releaseId:observation.run.releaseId});
  } catch {throw err('FLOWER_JOIN_RUNTIME_BINDING_UNAVAILABLE',503);}
 }
 // Do not manufacture certified/routeVerified/contractVerified booleans from an evidence receipt.
 throw err('FLOWER_JOIN_PAIRED_EXECUTION_AND_LIVE_ROUTE_PENDING',503);
}
function service({fixedHostname,readEndpoint,verifyGateway}={},trace=()=>{},admissionOptions,renewable=false){
 const collection=Task.db.collection('fl.flower_join_grant_v1');
 const store={insert:row=>collection.insertOne(row),get:key=>collection.findOne({_id:key}),consume:async(key,scope,now,authorizedUntil,sessionDeadline,campaignLease)=>{
  const filter={_id:key,consumedAt:null,revokedAt:null,expiresAt:{$gt:now}};
  for(const [k,v] of Object.entries(scope))filter['scope.'+k]=v;
  return (await collection.updateOne(filter,{$set:{consumedAt:now,authorizedUntil,...(sessionDeadline?{sessionDeadline}:{}),...(campaignLease?{campaignLease:true}:{})}})).modifiedCount===1;
 },renew:async(key,row,now,authorizedUntil)=>{
  const filter={_id:key,consumedAt:row.consumedAt,scope:row.scope,...(row.campaignLease===true?{campaignLease:true,sessionDeadline:{$exists:false}}:{sessionDeadline:{$eq:row.sessionDeadline,$gt:now}}),authorizedUntil:{$eq:row.authorizedUntil,$gt:now},revokedAt:null};
  return (await collection.updateOne(filter,{$set:{authorizedUntil}})).matchedCount===1;
 }};
 return makeFlowerJoinGrants({store,fixedHostname,renewable,authorizationMode:standard()?"standard-account":"trusted",checkLive:async s=>{
  // Do not synthesize a user or an admin role from a bearer claim. The registered
  // User model must be available and the account must still exist.
  const User=Task.db.models.User;
  if(!User)throw err('FLOWER_JOIN_ACCOUNT_PROVIDER_PENDING',503);
  const user=await User.findById(s.accountId).lean();if(!user)throw err('FLOWER_JOIN_ACCOUNT_REVOKED',403);
  trace('account_resolved');
  const p=installScope(Object.fromEntries(['deviceId','requestId','releaseId','artifactSetId','manifestSha256'].map(k=>[k,s[k]])));
  const parallelRoute = admissionOptions?.singleInstallationProof && fixedHostname && standard();
  const [o,routeObservation]=await Promise.all([
   observe(s.taskId,user,p,readEndpoint,trace,admissionOptions),
   parallelRoute ? observeCurrentFixedFlowerRoute(s) : undefined,
  ]);
  const e=await executionEvidence(o,p,s.accountId,user,verifyGateway,trace,routeObservation);
  trace('execution_evidence_resolved');
  const publication=await gate(Boolean(fixedHostname),s);
  const windowEnd=publication?.expiresAt;
  return {...e,campaignLifecycle:publication?.schemaVersion===2,...(Number.isFinite(windowEnd)?{authorizationExpiresAt:Math.min(e.authorizationExpiresAt,windowEnd)}:{}),scope:checkedScope({accountId:s.accountId,taskId:s.taskId,runtimeKey:o.run.runtimeKey,campaignRunId:o.run.runId,host:o.endpoint.host,routeRevision:e.routeRevision,...(fixedHostname?{audience:UNIFIED_FLOWER_AUDIENCE}:{}),...p},{fixedHostname})};
 }});
}
export async function issueFlowerJoin(ctx){headers(ctx);try{
 await gate(true);const user=ctx.state.user;if(!user?._id)throw err('FLOWER_JOIN_LOGIN_REQUIRED',401);
 const p=installScope(ctx.request.body);if(p.deviceId!==ctx.get('X-FedOps-Device-ID'))throw err('FLOWER_JOIN_DEVICE_MISMATCH',403);
 const task=await Task.findById(ctx.params.taskId).select('runtimeKey title').lean();
 const fixed=ctx.app?.context?.fixedFlowerHttpPolicy;
 const policy=fixed?.matchesRuntime(task?.runtimeKey||task?.title)?fixed:undefined;
 if(process.env.FEDOPS_FLOWER_CAMPAIGN_WINDOW_FILE && !policy)throw err('FLOWER_JOIN_DISABLED',503);
 const o=await observe(ctx.params.taskId,user,p,policy?.readEndpoint);const e=await executionEvidence(o,p,String(user._id),user,policy?.verifyGateway);
 const grant=await service(policy).issue({accountId:String(user._id),taskId:String(o.task._id),runtimeKey:o.run.runtimeKey,campaignRunId:o.run.runId,host:o.endpoint.host,routeRevision:e.routeRevision,...(policy?{audience:UNIFIED_FLOWER_AUDIENCE}:{}),...p});
 ctx.status=201;ctx.body={schemaVersion:'1.0.0',...grant};
 }catch(e){response(ctx,e);}}
export async function authorizeFlowerJoin(ctx){headers(ctx);try{
 await gate();const key=secret();if(typeof key!=='string'||!/^[a-f0-9]{64}$/.test(key)||!safeEqual(ctx.get('X-FedOps-Gateway-Secret'),key))throw err('FLOWER_JOIN_GATEWAY_AUTH_REQUIRED',403);
 const b=ctx.request.body;if(!b||Object.keys(b).length!==3||!['host','path','method'].every(k=>typeof b[k]==='string'))throw err('FLOWER_JOIN_GATEWAY_INPUT_INVALID',400);
 await service().authorize({...b,authorization:ctx.get('Authorization')});ctx.status=204;
 }catch(e){response(ctx,e);}}

// Used by the direct Envoy route only after the deployment supplies its live
// fixed-ingress proofs. The configured Envoy route must enforce this revision.
export async function authorizeFixedFlowerHttp(ctx){
 headers(ctx);
 try{
  const key=secret();
  if(typeof key!=='string'||!/^[a-f0-9]{64}$/.test(key)||!safeEqual(ctx.get('X-FedOps-Gateway-Secret'),key))throw err('FLOWER_JOIN_GATEWAY_AUTH_REQUIRED',403);
  await gate(true);
  const policy=ctx.app.context.fixedFlowerHttpPolicy;
  if(!standard()||!policy?.fixedHostname||typeof policy.readEndpoint!=='function'||typeof policy.verifyGateway!=='function')throw err('FLOWER_JOIN_FIXED_TRANSPORT_PENDING',503);
  // Envoy HTTP ext_authz sends a bodyless check to path_prefix + Join path.
  // Its trusted authority header is inserted by the configured authorizer,
  // separately from Host, which identifies the existing API TLS ingress.
  const path='/fedops/api/task-releases/flower-gateway/authorize-fixed'+JOIN_PATH;
  if(ctx.method!=='POST'||ctx.path!==path||ctx.querystring)throw err('FLOWER_JOIN_GATEWAY_INPUT_INVALID',400);
  const lease=await service(policy,undefined,undefined,renewEnabled()).authorizeStream({
   host:ctx.get('X-FedOps-Flower-Authority'),path:JOIN_PATH,method:ctx.method,
   authorization:ctx.get('Authorization'),
  });
  if(!lease.runtime)throw err('FLOWER_JOIN_RUNTIME_BINDING_UNAVAILABLE',503);
  ctx.set('X-FedOps-Authorized-Route-Revision',lease.scope.routeRevision);
  ctx.set('X-FedOps-Flower-Lease',lease.leaseId);
  ctx.set('X-FedOps-Flower-Lease-Expiry',String(lease.expiresAt));
  // Raw HTTP ext_authz treats only 200 as an allowed response.
  ctx.body='';
  ctx.status=200;
 }catch(e){response(ctx,e);}
}

export async function revalidateFixedFlowerHttp(ctx){
 headers(ctx);
 let checkId;
 const started=performance.now();
 const trace=(event,detail)=>{if(checkId)console.info('FLOWER_REVALIDATION_BACKEND',JSON.stringify({
  checkId,event,...(typeof detail==='number'?{status:detail}:{timing:detail}),elapsedMs:Math.round(performance.now()-started)
 }));};
 try{
  const key=secret();
  if(typeof key!=='string'||!/^[a-f0-9]{64}$/.test(key)||!safeEqual(ctx.get('X-FedOps-Gateway-Secret'),key))throw err('FLOWER_JOIN_GATEWAY_AUTH_REQUIRED',403);
  const supplied=ctx.get('X-FedOps-Flower-Check-ID');
  if(/^\d{1,10}-\d{1,20}$/.test(supplied))checkId=supplied;
  trace('handler_entry');
  await gate(true);
  const policy=ctx.app.context.fixedFlowerHttpPolicy;
  if(!standard()||!policy?.fixedHostname||typeof policy.readEndpoint!=='function'||typeof policy.verifyGateway!=='function')throw err('FLOWER_JOIN_FIXED_TRANSPORT_PENDING',503);
  if(ctx.method!=='POST'||ctx.path!=='/fedops/api/task-releases/flower-gateway/authorize-fixed/revalidate'||ctx.querystring||
     ctx.get('X-FedOps-Flower-Authority')!==policy.fixedHostname)throw err('FLOWER_JOIN_GATEWAY_INPUT_INVALID',400);
  const expiresAt=await service(policy,trace,renewEnabled()?{singleInstallationProof:true}:undefined,renewEnabled()).revalidateConsumed(ctx.get('X-FedOps-Flower-Lease'));
  if(expiresAt!==undefined)ctx.set('X-FedOps-Flower-Lease-Expiry',String(expiresAt));
  ctx.status=204;
 }catch(e){response(ctx,e);}
 finally{trace('handler_exit',ctx.status);}
}

// Register only on an approved internal HTTP/2 listener. Both fixed transport
// proofs must be supplied by the deployment; legacy discovery is inapplicable.
export async function serveFixedFlowerJoin(stream, request, {fixedHostname,readEndpoint,verifyGateway}={}){
 try{
  const key=secret();
  if(typeof key!=='string'||!/^[a-f0-9]{64}$/.test(key)||!safeEqual(request['x-fedops-gateway-secret'],key))throw err('FLOWER_JOIN_GATEWAY_AUTH_REQUIRED',403);
  await gate();
  if(!standard()||!fixedHostname||typeof readEndpoint!=='function'||typeof verifyGateway!=='function')throw err('FLOWER_JOIN_FIXED_TRANSPORT_PENDING',503);
  if(request[':method']!=='POST'||request[':path']!==JOIN_PATH||typeof request['content-type']!=='string'||!/^application\/grpc(?:\+proto)?(?:;|$)/i.test(request['content-type']))throw err('FLOWER_JOIN_ROUTE_DENIED');
  const authority=request[':authority'];
  const host=authority===fixedHostname+':443'?fixedHostname:authority;
  const lease=await service({fixedHostname,readEndpoint,verifyGateway}).authorizeStream({
   host,method:request[':method'],path:request[':path'],authorization:request.authorization
  });
  relayAuthorizedFlowerStream(stream,request,{lease,runtime:lease.runtime});
 }catch(e){
  if(!stream.closed&&!stream.destroyed){
   stream.respond({':status':Number.isInteger(e?.status)&&e.status>=400&&e.status<600?e.status:503,'cache-control':'no-store'});
   stream.end();
  }
 }
}


// The staged cleartext listener is loopback-only. A Gateway on another
// network namespace needs a separately verified protected transport.
export function listenFixedFlowerLoopback(port,{fixedHostname,readEndpoint,verifyGateway}={}){
 if(!Number.isInteger(port)||port<0||port>65535)throw Error('FLOWER_JOIN_INTERNAL_PORT_INVALID');
 const listener=createHttp2Server({settings:{maxConcurrentStreams:32,maxHeaderListSize:8192}});
 listener.on('sessionError',()=>{});
 listener.on('stream',(stream,request)=>{
  stream.on('error',()=>{});
  void serveFixedFlowerJoin(stream,request,{fixedHostname,readEndpoint,verifyGateway}).catch(()=>{
   if(!stream.destroyed)stream.destroy();
  });
 });
 return listener.listen(port,'127.0.0.1');
}
