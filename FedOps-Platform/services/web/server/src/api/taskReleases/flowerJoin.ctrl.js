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
import { makeFlowerJoinGrants, installScope, err, safeEqual, checkedScope } from '../../services/flowerJoinGrant.mjs';

import {inspectStandardCommunication} from "../../services/standardCommunication.mjs";
import {standardAccountEnabled as standard} from "../../services/standardCommunicationPolicy.mjs";
const enabled=()=>process.env.FEDOPS_FLOWER_JOIN_ENABLED==='true';
const secret=()=>process.env.FEDOPS_FLOWER_JOIN_INTERNAL_SECRET;
function gate(){if(!enabled())throw err('FLOWER_JOIN_DISABLED',503);}
function response(ctx,e){ctx.status=Number.isInteger(e?.status)&&e.status>=400&&e.status<=599?e.status:503;ctx.body={code:typeof e?.message==='string'&&/^FLOWER_JOIN_[A-Z0-9_]+$/.test(e.message)?e.message:'FLOWER_JOIN_UNAVAILABLE'};}
function headers(ctx){ctx.set('Cache-Control','no-store');ctx.set('X-Content-Type-Options','nosniff');}
async function observe(taskId,user,p){
 const a=await androidFlAdmission({taskId,user,...p});
 if(a.admissionReady!==true)throw err('FLOWER_JOIN_ADMISSION_BLOCKED',409);
 const task=await Task.findById(taskId).lean();
 const run=task?.currentCampaignRunId?await CampaignRun.findOne({taskId:task._id,runId:task.currentCampaignRunId}).lean():null;
 if(!activeCampaignMatches(task,run,p.releaseId)||run.runId!==a.campaignRunId)throw err('FLOWER_JOIN_SCOPE_CHANGED',409);
 const endpoint=readVerifiedFlowerEndpoint({runtimeKey:run.runtimeKey,campaignRunId:run.runId,releaseId:p.releaseId});
 if(!endpoint)throw err('FLOWER_JOIN_ROUTE_NOT_VERIFIED',503);
 return {task,run,endpoint,admission:a};
}
// Evidence verification is not a device certification, paired execution contract, or live route proof.
// Recheck persisted signed evidence against current Registry/installation and witness on every attempt.
async function executionEvidence(observation,installation,accountId,user){
 if(standard()) return inspectStandardCommunication({observation,installation,accountId,user});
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
function service(){
 const collection=Task.db.collection('fl.flower_join_grant_v1');
 const store={insert:row=>collection.insertOne(row),get:key=>collection.findOne({_id:key}),consume:async(key,scope,now)=>{
  const filter={_id:key,consumedAt:null,expiresAt:{$gt:now}};
  for(const [k,v] of Object.entries(scope))filter['scope.'+k]=v;
  return (await collection.updateOne(filter,{$set:{consumedAt:now}})).modifiedCount===1;
 }};
 return makeFlowerJoinGrants({store,authorizationMode:standard()?"standard-account":"trusted",checkLive:async s=>{
  // Do not synthesize a user or an admin role from a bearer claim. The registered
  // User model must be available and the account must still exist.
  const User=Task.db.models.User;
  if(!User)throw err('FLOWER_JOIN_ACCOUNT_PROVIDER_PENDING',503);
  const user=await User.findById(s.accountId).lean();if(!user)throw err('FLOWER_JOIN_ACCOUNT_REVOKED',403);
  const p=installScope(Object.fromEntries(['deviceId','requestId','releaseId','artifactSetId','manifestSha256'].map(k=>[k,s[k]])));
  const o=await observe(s.taskId,user,p);const e=await executionEvidence(o,p,s.accountId,user);
  return {...e,scope:checkedScope({accountId:s.accountId,taskId:s.taskId,runtimeKey:o.run.runtimeKey,campaignRunId:o.run.runId,host:o.endpoint.host,routeRevision:e.routeRevision,...p})};
 }});
}
export async function issueFlowerJoin(ctx){headers(ctx);try{
 gate();const user=ctx.state.user;if(!user?._id)throw err('FLOWER_JOIN_LOGIN_REQUIRED',401);
 const p=installScope(ctx.request.body);if(p.deviceId!==ctx.get('X-FedOps-Device-ID'))throw err('FLOWER_JOIN_DEVICE_MISMATCH',403);
 const o=await observe(ctx.params.taskId,user,p);const e=await executionEvidence(o,p,String(user._id),user);
 const grant=await service().issue({accountId:String(user._id),taskId:String(o.task._id),runtimeKey:o.run.runtimeKey,campaignRunId:o.run.runId,host:o.endpoint.host,routeRevision:e.routeRevision,...p});
 ctx.status=201;ctx.body={schemaVersion:'1.0.0',...grant};
 }catch(e){response(ctx,e);}}
export async function authorizeFlowerJoin(ctx){headers(ctx);try{
 gate();const key=secret();if(typeof key!=='string'||!/^[a-f0-9]{64}$/.test(key)||!safeEqual(ctx.get('X-FedOps-Gateway-Secret'),key))throw err('FLOWER_JOIN_GATEWAY_AUTH_REQUIRED',403);
 const b=ctx.request.body;if(!b||Object.keys(b).length!==3||!['host','path','method'].every(k=>typeof b[k]==='string'))throw err('FLOWER_JOIN_GATEWAY_INPUT_INVALID',400);
 await service().authorize({...b,authorization:ctx.get('Authorization')});ctx.status=204;
 }catch(e){response(ctx,e);}}
