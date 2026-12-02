import {snapshotArtifactEntries} from './releaseSnapshot.js';
const fail=()=>{throw Object.assign(new Error('DELIVERY_SNAPSHOT_IDENTITY_MISMATCH'),{status:409});};
const same=(a,b)=>a!=null&&b!=null&&String(a)===String(b);
const dated=v=>Boolean(v)&&Number.isFinite(new Date(v).getTime());
// Only server-read task/release/artifact records may be passed here.
export function resolveDeliverySnapshot({task,included,origin,set,allowHistorical=false}) {
 if(!task||task.registryStatus!=='published'||!task.currentPublishedReleaseId||!included||!origin||!set||!same(included.taskId,task._id)||!same(origin.taskId,task._id)||included.withdrawnAt||origin.withdrawnAt||included.publicationPreparedBy||origin.publicationPreparedBy)fail();
 const current=included.releaseId===task.currentPublishedReleaseId;
 if(current ? included.status!=='published' : !(allowHistorical&&included.status==='deprecated'&&dated(included.publishedAt)))fail();
 const s=set.manifest?.provenance?.source;
 if(!s||set.status!=='published'||!same(set.taskId,task._id)||!same(set.modelVersionId,included.modelVersionId)||!same(origin.modelVersionId,included.modelVersionId)||s.taskId!==String(task._id)||s.modelVersionId!==String(included.modelVersionId)||s.releaseId!==origin.releaseId||s.revision!==origin.revision||s.sourceReleaseBundleSha256!==origin.bundleSha256||s.sourceReleaseManifestSha256!==origin.manifestSha256||origin.bundleSha256!==included.bundleSha256||origin.manifestSha256!==included.manifestSha256)fail();
 if(included.extensionKey){
  if(!dated(included.publishedAt)||!dated(origin.publishedAt)||origin.status!=='deprecated'||origin.releaseId===included.releaseId||origin.releaseId===task.currentPublishedReleaseId)fail();
  const entries=snapshotArtifactEntries(included,[set],[origin]);if(entries.length!==1)fail();
  return {releaseId:included.releaseId,revision:included.revision,sourceReleaseId:origin.releaseId,sourceRevision:origin.revision};
 }
 if(included.parentReleaseId||included.androidArtifactRefs?.length||origin.releaseId!==included.releaseId||origin.revision!==included.revision||origin.status!==included.status)fail();
 return {releaseId:included.releaseId,revision:included.revision};
}
export function deliveryIdentityMatches(binding,identity){
 return ['releaseId','revision','sourceReleaseId','sourceRevision'].every(k=>binding?.[k]===identity?.[k]);
}
