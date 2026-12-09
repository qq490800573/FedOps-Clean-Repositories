import {manifestDigest} from './platformArtifactSets.js';
import {artifactPublication} from './deviceDeliveryProjection.js';
/** Discovery metadata is never a download grant, installation or execution receipt. */
export function publishedModelMetadata(release,sets,{origins=[]}={}){
 const valid=['published','deprecated'].includes(release.status)&&!release.withdrawnAt&&release.publishedAt&&Number.isFinite(new Date(release.publishedAt).getTime());
 if(!valid)throw Error('MODEL_VERSION_NOT_PUBLISHED');
 const artifacts=sets.filter(s=>artifactPublication(release,s,manifestDigest(s.manifest),{origin:origins.find(o=>o.releaseId===s.manifest?.provenance?.source?.releaseId)}).status==='PUBLISHED').map(s=>{
  const roles=new Set(s.manifest.files.map(f=>f.role));
  return {artifactSetId:s.artifactSetId,manifestSha256:s.manifestSha256,status:'PUBLISHED',
   inferenceFilesPresent:roles.has('inference-model'),trainingFilesPresent:['training-runtime','optimizer-model','training-checkpoint'].every(r=>roles.has(r))};
 });
 return {releaseId:release.releaseId,revision:release.revision,modelVersionId:String(release.modelVersionId),status:release.status,publishedAt:release.publishedAt,artifacts,
  availability:artifacts.length?'ARTIFACT_PUBLISHED':'WAITING_OWNER_ARTIFACT_PUBLICATION'};
}
