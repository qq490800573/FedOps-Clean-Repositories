// Live current-Published authority, not a global alias and not approval evidence.
import crypto from 'node:crypto';
import Task from '../models/task.js';
import Release from '../models/task_release.js';
import Model from '../models/model_version.js';
import ArtifactSet from '../models/platform_artifact_set.js';
export function authorityBinding(source,canonical) {
 try {const rows=JSON.parse(process.env.FEDOPS_SOURCE_AUTHORITIES||'[]');return Array.isArray(rows)&&rows.length<=16?rows.find(r=>r.schemaVersion==='1.0.0'&&r.canonicalServerId===canonical&&Array.isArray(r.historicalServerIds)&&r.historicalServerIds.includes(source?.serverId)&&typeof r.authorityId==='string'&&typeof r.backendBaseUrl==='string'):null;}catch{return null;}
}
const canonical=v=>JSON.stringify(v,(_k,x)=>x&&!Array.isArray(x)&&typeof x==='object'?Object.fromEntries(Object.keys(x).sort().map(k=>[k,x[k]])):x);
async function resolveSourceAuthority(manifest,canonicalServerId,{tasks=Task,releases=Release,models=Model,sets=ArtifactSet}={},historicalDelivery=false) {
 const s=manifest?.provenance?.source,binding=authorityBinding(s,canonicalServerId);if(!binding)return null;
 const {sourceIdentityDigest,verifiedAt,releaseStatusAtVerification,...identity}=s;
 if(crypto.createHash('sha256').update(canonical(identity)).digest('hex')!==sourceIdentityDigest)return null;
 if(!/^[a-f0-9]{24}$/.test(String(s.taskId))||!/^[a-f0-9]{24}$/.test(String(s.modelVersionId)))return null;
 try {
 const task=await tasks.findById(s.taskId);if(!task||task.registryStatus!=='published'||!task.currentPublishedReleaseId||(!historicalDelivery&&task.currentPublishedReleaseId!==s.releaseId))return null;
 const release=await releases.findOne({taskId:task._id,releaseId:s.releaseId,status:historicalDelivery?{$in:['published','deprecated']}:'published'});if(!release||release.withdrawnAt)return null;
 if(historicalDelivery){
  if(!release.publishedAt||!Number.isFinite(new Date(release.publishedAt).getTime()))return null;
  const stored=await sets.findOne({taskId:task._id,artifactSetId:manifest.artifactSetId,status:'published'});
  const sha=v=>crypto.createHash('sha256').update(canonical(v)).digest('hex');
  if(!stored||stored.status!=='published'||stored.manifestSha256!==sha(manifest)||sha(stored.manifest)!==sha(manifest))return null;
 }
 const model=await models.findById(release.modelVersionId);
 if(!model||model.status!=='ready'||String(model.taskId)!==s.taskId||String(release.taskId)!==s.taskId||release.revision!==s.revision||String(release.modelVersionId)!==s.modelVersionId||manifest.taskId!==s.taskId||manifest.modelVersionId!==s.modelVersionId||release.bundleSha256!==s.sourceReleaseBundleSha256||release.manifestSha256!==s.sourceReleaseManifestSha256||model.checksum!==s.checkpointSha256||manifest.modelSha256!==s.checkpointSha256||model.parameterSignatureFingerprint!==s.parameterSignatureFingerprint||manifest.modelContract?.parameterSignatureFingerprint!==s.parameterSignatureFingerprint)return null;
 const ownerId=String(task.ownerId||task.user?._id||'');if(!/^[a-f0-9]{24}$/.test(ownerId))return null;
 return {schemaVersion:'1.0.0',authorityId:binding.authorityId,canonicalServerId,historicalServerId:s.serverId,backendBaseUrl:binding.backendBaseUrl,ownerId,...Object.fromEntries(['taskId','accountKey','releaseId','revision','modelVersionId','sourceIdentityDigest','sourceReleaseBundleSha256','sourceReleaseManifestSha256','checkpointSha256','parameterSignatureFingerprint'].map(k=>[k,s[k]]))};
 } catch {throw new Error('ARTIFACT_SOURCE_AUTHORITY_UNAVAILABLE');}
}

// Publication remains current-pointer strict. Historical trust is only for already-PUBLISHED delivery.
export const currentPublishedSourceAuthority=(manifest,canonicalServerId=process.env.FEDOPS_SOURCE_SERVER_ID,deps={})=>resolveSourceAuthority(manifest,canonicalServerId,deps,false);
export const publishedDeliverySourceAuthority=(manifest,canonicalServerId=process.env.FEDOPS_SOURCE_SERVER_ID,deps={})=>resolveSourceAuthority(manifest,canonicalServerId,deps,true);
