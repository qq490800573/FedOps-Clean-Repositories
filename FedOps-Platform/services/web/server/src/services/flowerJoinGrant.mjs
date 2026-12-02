import { randomBytes, createHash, timingSafeEqual } from 'node:crypto';
export const JOIN_PATH='/flwr.proto.FlowerService/Join';
export const TTL_MS=60_000;
const hex=/^[a-f0-9]{64}$/;
const id=/^[a-f0-9]{24}$/i;
const opaque=/^[A-Za-z0-9_-]{1,128}$/;
const hostRE=/^rt-[a-f0-9]{12}-[a-f0-9]{12}\.(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$/;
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
export function checkedScope(s){
 need(s&&typeof s==='object'&&typeof s.accountId==='string'&&id.test(s.accountId)&&typeof s.taskId==='string'&&id.test(s.taskId)&&typeof s.runtimeKey==='string'&&s.runtimeKey.length>0&&s.runtimeKey.length<=128&&typeof s.campaignRunId==='string'&&opaque.test(s.campaignRunId)&&typeof s.host==='string'&&hostRE.test(s.host)&&s.host.length<=253&&typeof s.routeRevision==='string'&&hex.test(s.routeRevision),'FLOWER_JOIN_SCOPE_INVALID');
 need(s.host.startsWith(`rt-${digest(s.runtimeKey).slice(0,12)}-${digest(s.campaignRunId).slice(0,12)}.`),'FLOWER_JOIN_HOST_MISMATCH');
 const p=installScope(Object.fromEntries(['deviceId','requestId','releaseId','artifactSetId','manifestSha256'].map(k=>[k,s[k]])));
 return {accountId:s.accountId,taskId:s.taskId,runtimeKey:s.runtimeKey,campaignRunId:s.campaignRunId,host:s.host,routeRevision:s.routeRevision,...p};
}
export function parseJoinRequest(r){
 need(r&&r.method==='POST'&&r.path===JOIN_PATH&&typeof r.host==='string'&&hostRE.test(r.host)&&r.host.length<=253,'FLOWER_JOIN_ROUTE_DENIED');
 const match=typeof r.authorization==='string'&&/^Bearer (fj1_[A-Za-z0-9_-]{43})$/.exec(r.authorization);
 need(match,'FLOWER_JOIN_TOKEN_INVALID',401);return {host:r.host,token:match[1]};
}
// Store contract: insert; get; atomic consume(id, scope, now). No raw bearer is stored.
// checkLive must return EXACT current scope, with actual certificate and live route proof.
export function makeFlowerJoinGrants({store,checkLive,clock=()=>Date.now(),authorizationMode="trusted"}){
 need(["trusted","standard-account"].includes(authorizationMode),"FLOWER_JOIN_POLICY_INVALID");
 const standard=authorizationMode==="standard-account";
 const evidenceExpiry=r=>standard?r.authorizationExpiresAt:r.certificationExpiresAt;
 const live=async (s)=>{const r=await checkLive(s);need(r&&(standard?(r.authorizationMode===authorizationMode&&r.accountAuthorized===true&&r.participationApproved===true&&r.deviceScopeValid===true&&r.installationVerified===true&&r.certified===false):(r.certified===true&&r.authorizationMode!=="standard-account"))&&r.executionContractVerified===true&&r.routeVerified===true,'FLOWER_JOIN_EXECUTION_PROOF_REQUIRED',409); const current=checkedScope(r.scope);need(JSON.stringify(current)===JSON.stringify(checkedScope(s)),'FLOWER_JOIN_SCOPE_CHANGED',409); return r;};
 return {
  async issue(s){s=checkedScope(s);const r=await live(s);const now=clock();const until=Math.min(now+TTL_MS,r.routeExpiresAt,evidenceExpiry(r));need(Number.isSafeInteger(until)&&until>now+5000,'FLOWER_JOIN_EVIDENCE_EXPIRED',409);const token='fj1_'+randomBytes(32).toString('base64url');await store.insert({_id:digest(token),scope:s,...(standard?{authorizationMode}:{}),expiresAt:new Date(until),consumedAt:null});return {token,expiresAt:new Date(until).toISOString(),host:s.host,port:443,purpose:'flower-join-once',...(standard?{authorizationMode}:{})};},
  async authorize(req){const {host,token}=parseJoinRequest(req);const key=digest(token);const row=await store.get(key);let now=clock();need(row&&row.consumedAt===null&&new Date(row.expiresAt).getTime()>now,'FLOWER_JOIN_TOKEN_EXPIRED_OR_USED',401);need(standard?row.authorizationMode===authorizationMode:row.authorizationMode==null||row.authorizationMode==="trusted","FLOWER_JOIN_POLICY_CHANGED");const s=checkedScope(row.scope);need(host===s.host,'FLOWER_JOIN_HOST_MISMATCH');const r=await live(s);now=clock();need(new Date(row.expiresAt).getTime()>now&&r.routeExpiresAt>now&&evidenceExpiry(r)>now,'FLOWER_JOIN_EVIDENCE_EXPIRED',401);need(await store.consume(key,s,new Date(now)),'FLOWER_JOIN_TOKEN_EXPIRED_OR_USED',401);return true;}
 };
}
