import {artifactReferenceAuthority} from './androidArtifactReferenceAuthority.js';
import {resolveDeliverySnapshot,deliveryIdentityMatches} from '../lib/deliverySnapshot.js';
import {campaignReleaseAllowed} from '../lib/campaignReleaseBinding.js';
import {createHash} from 'node:crypto';
import {evidenceScope} from './nativeTrainingEvidence.mjs';
const need=(ok,code='NATIVE_SCOPE_CHANGED')=>{if(!ok)throw Object.assign(new Error(code),{status:409});};
const sha=b=>createHash('sha256').update(b).digest('hex');
const same=(a,b)=>String(a)===String(b);
const hex=x=>typeof x==='string'&&/^[a-f0-9]{64}$/.test(x);
const names=['deviceId','requestId','releaseId','artifactSetId','manifestSha256'];
const exact=(v,ks)=>v&&typeof v==='object'&&!Array.isArray(v)&&Object.keys(v).length===ks.length&&ks.every(k=>Object.hasOwn(v,k));
export function installationSelection(v){
 need(exact(v,names)&&typeof v.deviceId==='string'&&/^device-[a-f0-9]{64}$/.test(v.deviceId)&&typeof v.requestId==='string'&&/^download-[a-f0-9]{64}$/.test(v.requestId)&&[v.releaseId,v.artifactSetId].every(x=>typeof x==='string'&&/^[A-Za-z0-9_-]{1,128}$/.test(x))&&hex(v.manifestSha256),'NATIVE_SELECTION_INVALID');
 return Object.fromEntries(names.map(k=>[k,v[k]]));
}
// Extended releases already pin an immutable reference. Base releases use
// the same scoped active-reference reader as model delivery.
export async function resolveAuthoritativeInstallationArtifact({
 task, release, binding, artifactSetId, allowHistorical, readRelease, readSets, manifestDigest,
 readActiveReference = artifactReferenceAuthority(process.env.FEDOPS_ANDROID_ARTIFACT_REFERENCES_FILE),
}) {
 const taskId = String(task._id);
 const modelVersionId = String(release.modelVersionId);
 const scope = {taskId, releaseId:release.releaseId, revision:release.revision, modelVersionId};
 const ref = release.extensionKey ? release.androidArtifactRefs?.find(entry => entry.artifactSetId === artifactSetId)
  : await readActiveReference(scope);
 need(ref && ref.artifactSetId === artifactSetId && hex(ref.manifestSha256) &&
  ref.manifestSha256 === binding.artifactSetManifestSha256, 'NATIVE_ARTIFACT_SCOPE_MISMATCH');
 if (!release.extensionKey) {
  need(Object.entries(scope).every(([key,value]) => ref[key] === value), 'NATIVE_ARTIFACT_SCOPE_MISMATCH');
 }

 const sourceReleaseId = release.extensionKey ? ref.sourceReleaseId : release.releaseId;
 const sets = await readSets(taskId,sourceReleaseId,ref.artifactSetId);
 const matches = sets.filter(set => set.artifactSetId === ref.artifactSetId);
 need(matches.length === 1, 'NATIVE_ARTIFACT_SCOPE_MISMATCH');
 const [set] = matches;
 need(set.manifestSha256 === ref.manifestSha256 && set.manifest?.artifactSetId === ref.artifactSetId &&
  manifestDigest(set.manifest) === ref.manifestSha256, 'NATIVE_ARTIFACT_SCOPE_MISMATCH');
 const origin = release.extensionKey ? await readRelease(taskId,sourceReleaseId) : release;
 const identity = resolveDeliverySnapshot({task,included:release,origin,set,allowHistorical});
 need(deliveryIdentityMatches(binding,identity), 'NATIVE_ARTIFACT_SCOPE_MISMATCH');
 return {set,origin};
}

// Campaign selection is diagnostic scope only, not FL execution authority.
export function makeNativeEvidenceScope({readiness,readAccount,readTask,readRelease,readSets,campaigns,manifestDigest,readFile,serverId,readActiveReference}){
 return async ({accountId,taskId,selection})=>{
  const p=installationSelection(selection);
  need([accountId,taskId].every(x=>typeof x==='string'&&/^[a-f0-9]{24}$/.test(x)),'NATIVE_SELECTION_INVALID');
  async function state(){
   const user=await readAccount(accountId);need(user&&same(user._id,accountId),'NATIVE_ACCOUNT_REVOKED');
   // Existing R4 service checks live participant, registered device and installed manifest.
   const r=await readiness(taskId,user,p.requestId,p.deviceId), b=r.binding||{};
   need(r.status==='INSTALLED'&&r.localExecutionAllowed===true&&r.modelAccess?.state==='INSTALLED_VERIFIED'&&r.compatibility?.status==='DOWNLOAD_COMPATIBLE'&&r.compatibility?.trainingApiAvailable===true&&r.installedVerification?.manifestSha256===p.manifestSha256&&same(r.accountId,accountId)&&same(r.taskId,taskId)&&r.deviceId===p.deviceId&&r.requestId===p.requestId&&b.serverId===serverId()&&b.taskId===taskId&&b.releaseId===p.releaseId&&b.artifactSetId===p.artifactSetId&&Number.isSafeInteger(r.revision),'NATIVE_INSTALLATION_SCOPE_MISMATCH');
   const t=await readTask(taskId);need(t&&same(t._id,taskId)&&await campaignReleaseAllowed(t,p.releaseId,campaigns));
   const rel=await readRelease(taskId,p.releaseId);need(rel&&same(rel.taskId,taskId)&&rel.releaseId===p.releaseId&&['published','deprecated'].includes(rel.status)&&!rel.withdrawnAt&&rel.revision===b.revision);
   const {set,origin}=await resolveAuthoritativeInstallationArtifact({
    task:t,release:rel,binding:b,artifactSetId:p.artifactSetId,allowHistorical:t.currentPublishedReleaseId!==p.releaseId,
    readRelease,readSets,manifestDigest,readActiveReference,
   });
   const m=set.manifest,s=m?.provenance?.source;
   need(m&&s&&set.status==='published'&&set.schemaVersion==='1.2.0'&&m.schemaVersion==='1.2.0'&&m.status==='ready'&&m.targetPlatform==='android'&&set.targetPlatform==='android'&&same(set.taskId,taskId)&&m.taskId===taskId&&same(set.modelVersionId,rel.modelVersionId)&&m.modelVersionId===String(rel.modelVersionId)&&set.artifactSetId===p.artifactSetId&&m.artifactSetId===p.artifactSetId&&hex(set.manifestSha256)&&set.manifestSha256===b.artifactSetManifestSha256&&s.taskId===taskId&&s.modelVersionId===String(rel.modelVersionId)&&s.releaseId===origin.releaseId&&s.revision===origin.revision&&s.sourceReleaseBundleSha256===origin.bundleSha256&&s.sourceReleaseManifestSha256===origin.manifestSha256&&s.sourceIdentityDigest===b.sourceIdentityDigest&&m.provenance.snapshotDigest===b.snapshotDigest&&m.runtime?.id===b.runtimeProfile?.id&&m.runtime?.version===b.runtimeProfile?.version&&m.publicationPolicy?.deviceCertification==='not-certified'&&m.modelContract?.parameterSignatureFingerprint===s.parameterSignatureFingerprint,'NATIVE_ARTIFACT_SCOPE_MISMATCH');
   return {r,b,set,m,s,rel};
  }
  const a=await state(), {m,s,b,rel}=a;
  const baseline={revision:a.r.revision,manifest:a.set.manifestSha256,source:b.sourceIdentityDigest,snapshot:b.snapshotDigest,release:rel.revision};
  async function verified(path){
   const f=m.files?.filter(x=>x.path===path);need(f?.length===1&&Number.isSafeInteger(f[0].size)&&f[0].size>0&&f[0].size<=4*1024*1024&&hex(f[0].sha256),'NATIVE_CONTRACT_MISSING');
   const data=await readFile(a.set.artifactSetId,path);need(Buffer.isBuffer(data)&&data.length===f[0].size&&sha(data)===f[0].sha256,'NATIVE_CONTRACT_CHECKSUM_MISMATCH');
   let value;try{value=JSON.parse(data.toString('utf8'));}catch{need(false,'NATIVE_CONTRACT_INVALID');}return {value,hash:f[0].sha256};
  }
  const mapping=await verified('contracts/training_parameter_mapping.json');
  const model=await verified('contracts/model_contract.json');
  const optimizer=await verified('contracts/optimizer_contract.json');
  const mp=mapping.value,mc=model.value,op=optimizer.value,params=m.modelContract.parameters;
  need(mp?.schemaVersion==='1.0.0'&&mp.tensorType==='numpy.ndarray'&&mp.order==='source-parameter-signature'&&mp.optimizerStatePolicy==='reset-per-fit-ins'&&op?.optimizerStatePolicy==='reset-per-fit-ins'&&op.parameterScope==='all-trainable'&&op.optimizer===m.trainingContract?.optimizer&&op.loss===m.trainingContract?.loss&&mc?.signatureFingerprint===s.parameterSignatureFingerprint&&Array.isArray(params)&&params.length>0&&Array.isArray(mp.parameters)&&Array.isArray(mc.tensors)&&params.length===mp.parameters.length&&params.length===mc.tensors.length,'NATIVE_TRAINING_CONTRACT_MISMATCH');
  const names=new Set();
  for(let i=0;i<params.length;i++){
   const t=params[i],x=mp.parameters[i],y=mc.tensors[i];
   need(t&&x&&y&&typeof t.name==='string'&&t.name.length>0&&!names.has(t.name)&&t.dtype==='float32'&&Array.isArray(t.shape)&&t.shape.every(n=>Number.isSafeInteger(n)&&n>0)&&x.index===i&&x.sourceName===t.name&&x.ortCheckpointName===t.name&&y.name===t.name&&x.dtype===t.dtype&&y.dtype===t.dtype&&JSON.stringify(x.shape)===JSON.stringify(t.shape)&&JSON.stringify(y.shape)===JSON.stringify(t.shape),'NATIVE_PARAMETER_LAYOUT_MISMATCH');names.add(t.name);
  }
  const fresh=await state();need(fresh.r.revision===baseline.revision&&fresh.set.manifestSha256===baseline.manifest&&fresh.b.sourceIdentityDigest===baseline.source&&fresh.b.snapshotDigest===baseline.snapshot&&fresh.rel.revision===baseline.release);
  return evidenceScope({serverId:b.serverId,accountId,taskId,deviceId:p.deviceId,requestId:p.requestId,releaseId:p.releaseId,modelVersionId:String(rel.modelVersionId),artifactSetId:p.artifactSetId,manifestSha256:p.manifestSha256,artifactSetManifestSha256:b.artifactSetManifestSha256,sourceIdentityDigest:b.sourceIdentityDigest,snapshotDigest:b.snapshotDigest,parameterSignatureFingerprint:s.parameterSignatureFingerprint,mappingSha256:mapping.hash,trainingContractSha256:m.trainingContract.fingerprint,runtimeId:m.runtime.id,runtimeVersion:m.runtime.version,optimizerStatePolicy:'reset-each-fit',parameterCount:params.length});
 };
}
