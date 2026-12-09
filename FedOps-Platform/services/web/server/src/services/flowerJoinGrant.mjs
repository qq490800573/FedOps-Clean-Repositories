import { randomBytes, createHash, timingSafeEqual } from 'node:crypto';
export const JOIN_PATH='/flwr.proto.FlowerService/Join';
export const TTL_MS=60_000;
const LEASE_MS=10_000;
const SESSION_MS=15*60_000;
const hex=/^[a-f0-9]{64}$/;
const id=/^[a-f0-9]{24}$/i;
const opaque=/^[A-Za-z0-9_-]{1,128}$/;
const hostRE=/^rt-[a-f0-9]{12}-[a-f0-9]{12}\.(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$/;
const dnsHostRE=/^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$/;
export const UNIFIED_FLOWER_AUDIENCE='fedops-unified-flower';
function fixedHostValid(host){
 return typeof host==='string'&&host.length<=253&&dnsHostRE.test(host)&&!hostRE.test(host);
}
export const err=(code,status=403)=>Object.assign(new Error(code),{status});
const need=(ok,code,status)=>{if(!ok)throw err(code,status);};
export const digest=s=>createHash('sha256').update(s).digest('hex');
export function safeEqual(a,b){return typeof a==='string'&&typeof b==='string'&&a.length>0&&b.length>0&&timingSafeEqual(Buffer.from(digest(a),'hex'),Buffer.from(digest(b),'hex'));}
export function installScope(input){
 const keys=['deviceId','requestId','releaseId','artifactSetId','manifestSha256'];
 need(input&&typeof input==='object'&&!Array.isArray(input)&&Object.keys(input).length===keys.length&&keys.every(k=>Object.hasOwn(input,k)&&typeof input[k]==='string'),'FLOWER_JOIN_INPUT_INVALID',400);
 need(/^device-[a-f0-9]{64}$/.test(input.deviceId)&&/^download-[a-f0-9]{64}$/.test(input.requestId)&&opaque.test(input.releaseId)&&opaque.test(input.artifactSetId)&&hex.test(input.manifestSha256),'FLOWER_JOIN_INPUT_INVALID',400);
 return Object.fromEntries(keys.map(k=>[k,input[k]]));
}
export function checkedScope(s,{fixedHostname}={}){
 need(s&&typeof s==='object'&&typeof s.accountId==='string'&&id.test(s.accountId)&&typeof s.taskId==='string'&&id.test(s.taskId)&&typeof s.runtimeKey==='string'&&s.runtimeKey.length>0&&s.runtimeKey.length<=128&&typeof s.campaignRunId==='string'&&opaque.test(s.campaignRunId)&&typeof s.host==='string'&&s.host.length<=253&&typeof s.routeRevision==='string'&&hex.test(s.routeRevision),'FLOWER_JOIN_SCOPE_INVALID');
 if(fixedHostname!==undefined){
  need(fixedHostValid(fixedHostname)&&s.audience===UNIFIED_FLOWER_AUDIENCE,'FLOWER_JOIN_AUDIENCE_MISMATCH');
  need(s.host===fixedHostname,'FLOWER_JOIN_HOST_MISMATCH');
 }else{
  need(!Object.hasOwn(s,'audience'),'FLOWER_JOIN_AUDIENCE_MISMATCH');
  need(s.host.startsWith(`rt-${digest(s.runtimeKey).slice(0,12)}-${digest(s.campaignRunId).slice(0,12)}.`),'FLOWER_JOIN_HOST_MISMATCH');
 }
 const p=installScope(Object.fromEntries(['deviceId','requestId','releaseId','artifactSetId','manifestSha256'].map(k=>[k,s[k]])));
 return {accountId:s.accountId,taskId:s.taskId,runtimeKey:s.runtimeKey,campaignRunId:s.campaignRunId,host:s.host,routeRevision:s.routeRevision,...(fixedHostname===undefined?{}:{audience:UNIFIED_FLOWER_AUDIENCE}),...p};
}
export function parseJoinRequest(r,{fixedHostname}={}){
 const host=r?.host;
 const validHost=fixedHostname===undefined
  ? typeof host==='string'&&host.length<=253&&hostRE.test(host)
  : fixedHostValid(fixedHostname)&&host===fixedHostname;
 need(validHost&&r.method==='POST'&&r.path===JOIN_PATH,'FLOWER_JOIN_ROUTE_DENIED');
 const match=typeof r.authorization==='string'&&/^Bearer (fj1_[A-Za-z0-9_-]{43})$/.exec(r.authorization);
 need(match,'FLOWER_JOIN_TOKEN_INVALID',401);return {host:r.host,token:match[1]};
}
// Store contract: insert; get; atomic consume(id, scope, now). No raw bearer is stored.
// checkLive must return EXACT current scope, with actual certificate and live route proof.
export function makeFlowerJoinGrants({store,checkLive,clock=()=>Date.now(),authorizationMode="trusted",fixedHostname,renewable=false}){
 need(["trusted","standard-account"].includes(authorizationMode),"FLOWER_JOIN_POLICY_INVALID");
 need(fixedHostname===undefined||fixedHostValid(fixedHostname),'FLOWER_JOIN_FIXED_HOST_INVALID');
 const endpoint={fixedHostname};
 const validateScope=s=>checkedScope(s,endpoint);
 const standard=authorizationMode==="standard-account";
 const evidenceExpiry=r=>standard?r.authorizationExpiresAt:r.certificationExpiresAt;
 const live=async (s)=>{const r=await checkLive(s);need(r&&(standard?(r.authorizationMode===authorizationMode&&r.accountAuthorized===true&&r.participationApproved===true&&r.deviceScopeValid===true&&r.installationVerified===true&&r.certified===false):(r.certified===true&&r.authorizationMode!=="standard-account"))&&r.executionContractVerified===true&&r.routeVerified===true,'FLOWER_JOIN_EXECUTION_PROOF_REQUIRED',409); const current=validateScope(r.scope);need(JSON.stringify(current)===JSON.stringify(validateScope(s)),'FLOWER_JOIN_SCOPE_CHANGED',409); return r;};
 async function consume(req,startRenewable=false){
  const {host,token}=parseJoinRequest(req,endpoint);
  const key=digest(token);
  const row=await store.get(key);
  const grantExpiresAt=new Date(row?.expiresAt).getTime();
  let now=clock();
  need(row?.consumedAt===null&&grantExpiresAt>now,'FLOWER_JOIN_TOKEN_EXPIRED_OR_USED',401);
  need(standard?row.authorizationMode===authorizationMode:row.authorizationMode==null||row.authorizationMode==="trusted","FLOWER_JOIN_POLICY_CHANGED");
  const scope=validateScope(row.scope);
  need(host===scope.host,'FLOWER_JOIN_HOST_MISMATCH');
  const evidence=await live(scope);
  now=clock();
  const campaignLease=startRenewable && evidence.campaignLifecycle===true;
  const sessionDeadline=startRenewable && !campaignLease?now+SESSION_MS:null;
  const expiresAt=Math.min(startRenewable?now+LEASE_MS:grantExpiresAt,evidence.routeExpiresAt,evidenceExpiry(evidence));
  need(!row.revokedAt,'FLOWER_JOIN_LEASE_INVALID',401);
  need(expiresAt>now,'FLOWER_JOIN_EVIDENCE_EXPIRED',401);
  need(await store.consume(key,scope,new Date(now),new Date(expiresAt),sessionDeadline===null?null:new Date(sessionDeadline),campaignLease),'FLOWER_JOIN_TOKEN_EXPIRED_OR_USED',401);
  return {key,scope,expiresAt,runtime:evidence.runtime};
 }
 async function revalidate(scope,expiresAt){
  need(expiresAt>clock(),'FLOWER_JOIN_EVIDENCE_EXPIRED',401);
  const proof=await live(scope);
  need(Math.min(expiresAt,proof.routeExpiresAt,evidenceExpiry(proof))>clock(),'FLOWER_JOIN_EVIDENCE_EXPIRED',401);
 }
 return {
  async issue(s){s=validateScope(s);const r=await live(s);const now=clock();const until=Math.min(now+TTL_MS,r.routeExpiresAt,evidenceExpiry(r));need(Number.isSafeInteger(until)&&until>now+5000,'FLOWER_JOIN_EVIDENCE_EXPIRED',409);const token='fj1_'+randomBytes(32).toString('base64url');await store.insert({_id:digest(token),scope:s,...(standard?{authorizationMode}:{}),expiresAt:new Date(until),consumedAt:null});return {token,expiresAt:new Date(until).toISOString(),host:s.host,port:443,purpose:'flower-join-once',...(fixedHostname===undefined?{}:{audience:UNIFIED_FLOWER_AUDIENCE}),...(standard?{authorizationMode}:{})};},
  async authorize(req){await consume(req);return true;},
  // Recheck an admitted stream without replaying its consumed bearer.
  async authorizeStream(req){
   need(fixedHostname!==undefined,'FLOWER_JOIN_AUDIENCE_MISMATCH');
   const {key,scope,expiresAt,runtime}=await consume(req,renewable&&standard);
   return Object.freeze({
    leaseId:key,scope:Object.freeze(scope),expiresAt,runtime,
    async revalidate(){await revalidate(scope,expiresAt);},
   });
  },
  async revalidateConsumed(leaseId){
   need(fixedHostname!==undefined&&typeof leaseId==='string'&&hex.test(leaseId),'FLOWER_JOIN_LEASE_INVALID',401);
   const row=await store.get(leaseId);
   need(row?.consumedAt instanceof Date&&row.authorizedUntil instanceof Date&&!row.revokedAt&&
    (standard?row.authorizationMode===authorizationMode:row.authorizationMode==null||row.authorizationMode==="trusted"),'FLOWER_JOIN_LEASE_INVALID',401);
   if(row.sessionDeadline instanceof Date || row.campaignLease===true){
    need(renewable&&standard,'FLOWER_JOIN_LEASE_INVALID',401);
    const scope=validateScope(row.scope);
    const previous=row.authorizedUntil.getTime();
    const absolute=row.sessionDeadline instanceof Date ? row.sessionDeadline.getTime() : Infinity;
    need(Math.min(previous,absolute)>clock(),'FLOWER_JOIN_EVIDENCE_EXPIRED',401);
    const proof=await live(scope);
    need(row.campaignLease!==true || proof.campaignLifecycle===true,'FLOWER_JOIN_POLICY_CHANGED',401);
    const now=clock();
    const expiresAt=Math.min(now+LEASE_MS,absolute,proof.routeExpiresAt,evidenceExpiry(proof));
    need(Math.min(previous,expiresAt)>now,'FLOWER_JOIN_EVIDENCE_EXPIRED',401);
    need(await store.renew(leaseId,row,new Date(now),new Date(expiresAt)),'FLOWER_JOIN_LEASE_INVALID',401);
    return expiresAt;
   }
   const expiresAt=Math.min(row.authorizedUntil.getTime(),new Date(row.expiresAt).getTime());
   await revalidate(validateScope(row.scope),expiresAt);
  }
 };
}
