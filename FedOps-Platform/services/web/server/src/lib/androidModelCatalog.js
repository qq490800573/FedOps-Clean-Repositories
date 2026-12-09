// Metadata discovery only. No grants, downloads, model writes or Campaign access.
import {androidReadableRelease} from './androidLocalReadAccess.js';
import {snapshotArtifactEntries} from './releaseSnapshot.js';
const id=v=>v==null?'':String(v);
const hex=v=>typeof v==='string' && /^[a-f0-9]{64}$/.test(v);
const oid=v=>/^[a-f0-9]{24}$/.test(id(v));
const fail=()=>{throw Object.assign(new Error('MODEL_CATALOG_IDENTITY_INVALID'),{status:409});};
const requireThat=v=>{if(!v)fail();};
export function buildAndroidModelCatalog(task,releases,sets,{validateManifest,manifestDigest,references}) {
  const taskId=id(task._id), current=task.currentPublishedReleaseId||null;
  requireThat(oid(taskId) && task.registryStatus==='published' && typeof current==='string' && current.length>0);
  const eligible=releases.filter(androidReadableRelease);
  const seen=new Set();
  const items=eligible.map(r=>{
    requireThat(id(r.taskId)===taskId && /^[A-Za-z0-9_-]{1,128}$/.test(r.releaseId) && !seen.has(r.releaseId) && Number.isSafeInteger(r.revision) && r.revision>0 && oid(r.modelVersionId));
    seen.add(r.releaseId);
    requireThat(r.status==='published' ? r.releaseId===current && task.registryStatus==='published' : r.releaseId!==current);
    let entries = snapshotArtifactEntries(r,sets,eligible);
    if (references?.has(r.releaseId)) {
      const active = references.get(r.releaseId);
      if (active) {
        entries = entries.filter(({set}) => set.artifactSetId === active.artifactSetId &&
          set.manifestSha256 === active.manifestSha256);
        requireThat(entries.length === 1);
      } else {
        requireThat(entries.length <= 1);
      }
    }
    const artifacts=entries.map(({set:s,sourceRelease:origin})=>{
      const m=s.manifest,p=m?.provenance,source=p?.source;
      requireThat(s.status==='published' && s.schemaVersion==='1.2.0' && s.targetPlatform==='android' && id(s.taskId)===taskId && id(s.modelVersionId)===id(r.modelVersionId) && m?.schemaVersion==='1.2.0' && m.status==='ready' && m.targetPlatform==='android' && m.taskId===taskId && m.modelVersionId===id(r.modelVersionId) && m.artifactSetId===s.artifactSetId && source?.taskId===taskId && source.modelVersionId===id(r.modelVersionId) && source.releaseId===origin.releaseId && source.revision===origin.revision && hex(origin.bundleSha256) && hex(origin.manifestSha256) && source.sourceReleaseBundleSha256===origin.bundleSha256 && source.sourceReleaseManifestSha256===origin.manifestSha256);
      requireThat(hex(s.manifestSha256) && manifestDigest(m)===s.manifestSha256 && validateManifest(m).valid===true && hex(s.modelSha256) && m.modelSha256===s.modelSha256 && source.checkpointSha256===s.modelSha256 && hex(source.sourceIdentityDigest) && s.sourceFingerprint===source.sourceIdentityDigest && m.sourceFingerprint===source.sourceIdentityDigest);
      requireThat(s.publishedAt && Number.isFinite(new Date(s.publishedAt).getTime()) && Array.isArray(m.files) && Array.isArray(s.files) && m.files.length>0 && s.files.length===m.files.length && new Set(s.files.map(f=>f.path)).size===s.files.length && m.files.every(f=>s.files.some(x=>x.path===f.path && x.size===f.size && x.sha256===f.sha256)));
      const roles=new Set(m.files.filter(f=>f.required===true && f.size>0).map(f=>f.role));
      return {artifactSetId:s.artifactSetId,status:'PUBLISHED',manifestSha256:s.manifestSha256,inferenceFilesPresent:roles.has('inference-model'),trainingFilesPresent:['training-runtime','evaluation-model','optimizer-model','training-checkpoint'].every(role=>roles.has(role))};
    });
    requireThat(new Set(artifacts.map(a=>a.artifactSetId)).size===artifacts.length);
    return {releaseId:r.releaseId,revision:r.revision,modelVersionId:id(r.modelVersionId),status:r.status,publishedAt:new Date(r.publishedAt).toISOString(),artifacts,availability:artifacts.length?'PUBLISHED':'WAITING_OWNER_ARTIFACT_PUBLICATION'};
  });
  requireThat(current===null || items.some(r=>r.releaseId===current && r.status==='published'));
  return {schemaVersion:'1.0.0',taskId,currentPublishedReleaseId:current,items};
}
