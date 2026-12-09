import { artifactReferenceAuthority } from './androidArtifactReferenceAuthority.js';
import CampaignRun from '../models/campaign_run.js';
import {campaignReleaseAllowed} from '../lib/campaignReleaseBinding.js';
import {resolveDeliverySnapshot,deliveryIdentityMatches} from '../lib/deliverySnapshot.js';
import crypto from 'node:crypto';
import {sourceServerMatches} from '../integrations/sourceIdentity.js';
import {currentPublishedSourceAuthority,publishedDeliverySourceAuthority} from '../integrations/sourceAuthority.js';
import {assertDeliverySourceAuthority,attachDeliverySourceProof} from '../lib/deliverySourceAuthority.js';
import Task from '../models/task.js';
import DeviceRegistration from '../models/device_registration.js';
import DownloadRequests from '../models/device_download_request.js';
import TaskRelease from '../models/task_release.js';
import PlatformArtifactSet from '../models/platform_artifact_set.js';
import DeviceDeliveryRelease from '../models/device_delivery_release.js';
import { taskPermissions } from '../lib/taskAccess.js';
import { verifySourceApproval, publishedApprovalOptions } from '../integrations/sourceApproval.js';
import { platformArtifactSets, manifestDigest } from './platformArtifactSets.js';
import { immutableArtifactFileName } from '../lib/platformArtifactRegistry.js';
import { validatePlatformArtifactContract } from '../lib/platformArtifactContracts.js';

const fail = (code, status=409) => { throw Object.assign(new Error(code), {status}); };
const exact = (a,b) => manifestDigest(a) === manifestDigest(b);
const hex = /^[a-f0-9]{64}$/;
const id = /^[a-fA-F0-9]{24}$/;
const safePath = p => typeof p === 'string' && /^[A-Za-z0-9._/-]+$/.test(p) && !p.startsWith('/') && p.split('/').every(s=>s && s!=='.' && s!=='..') && p!=='installed-manifest.json';
export function makeSourceDeviceDelivery({
  tasks=Task, releases=TaskRelease, sets=PlatformArtifactSet, deliveries=DeviceDeliveryRelease,
  permissions=taskPermissions, approval=verifySourceApproval, registry=platformArtifactSets, devices=DeviceRegistration, requests=DownloadRequests, now=()=>new Date(),
  resolveArtifactReference=artifactReferenceAuthority(process.env.FEDOPS_ANDROID_ARTIFACT_REFERENCES_FILE),
  campaigns=CampaignRun, serverId=()=>process.env.FEDOPS_SOURCE_SERVER_ID, sourceMatches=sourceServerMatches, resolveAuthority=currentPublishedSourceAuthority, resolveHistoricalAuthority=publishedDeliverySourceAuthority,
}={}) {
  async function access(taskId,user,owner=false) {
    if (!user?._id) fail('DELIVERY_LOGIN_REQUIRED',401);
    if (!id.test(String(taskId))) fail('DELIVERY_TASK_NOT_FOUND',404);
    const task=await tasks.findById(taskId);
    if (!task) fail('DELIVERY_TASK_NOT_FOUND',404);
    const allowed=await permissions(user,task);
    if (owner ? allowed?.isOwner!==true : !(allowed?.canDownloadModels===true && (allowed.isOwner===true || allowed.isParticipant===true))) fail('DELIVERY_PARTICIPATION_REQUIRED',403);
    return task;
  }
  async function checkedSet(task, binding, installedEvidence=false, trace) {
    if (!serverId() || binding.serverId!==serverId() || binding.taskId!==String(task._id)) fail('DELIVERY_SERVER_TASK_MISMATCH');
    const set=await sets.findOne({taskId:task._id,artifactSetId:binding.artifactSetId});
    trace?.('artifact_record_loaded');
    if (!set || set.status!=='published' || set.withdrawnAt || set.schemaVersion!=='1.2.0') fail('DELIVERY_REGISTRY_NOT_PUBLISHED');
    const m=set.manifest,p=m?.provenance,s=p?.source;
    if (!validatePlatformArtifactContract('artifact-set',m).valid) fail('DELIVERY_MANIFEST_INVALID');
    if (!m || !s || String(set.taskId)!==binding.taskId || set.manifestSha256!==manifestDigest(m) || set.manifestSha256!==binding.artifactSetManifestSha256 ||
        m.artifactSetId!==binding.artifactSetId || m.taskId!==binding.taskId || String(set.modelVersionId)!==m.modelVersionId ||
        m.status!=='ready' || m.schemaVersion!=='1.2.0' || set.targetPlatform!=='android' || m.targetPlatform!=='android' || p.identityKind!=='release-snapshot-v2' || p.snapshotDigest!==binding.snapshotDigest ||
        s.sourceIdentityDigest!==binding.sourceIdentityDigest || s.releaseId!==(binding.sourceReleaseId??binding.releaseId) ||
        s.accountKey!==binding.sourceAccountKey || s.taskId!==binding.taskId || s.modelVersionId!==m.modelVersionId ||
        s.checkpointSha256!==m.modelSha256 || s.parameterSignatureFingerprint!==m.modelContract.parameterSignatureFingerprint ||
        s.revision!==(binding.sourceRevision??binding.revision) || !exact(binding.runtimeProfile,{id:m.runtime.id,version:m.runtime.version}) ||
        m.runtime.versionRange!=='='+m.runtime.version || m.runtime.id!=='onnxruntime-training-cpu' ||
        m.runtime.version!=='1.19.2+fedops.1' || m.publicationPolicy?.deviceCertification!=='not-certified') fail('DELIVERY_SOURCE_BINDING_MISMATCH');
    const {sourceIdentityDigest,verifiedAt,releaseStatusAtVerification,...identity}=s;
    if (manifestDigest(identity)!==sourceIdentityDigest || m.sourceFingerprint!==sourceIdentityDigest) fail('DELIVERY_SOURCE_DIGEST_MISMATCH');
    trace?.('artifact_digests_verified');
    async function publishedSource() {
      // Read Main's current pointer as well as the frozen Release. Revision is never a lookup key.
      const currentTask=await tasks.findById(task._id);
      const included=await releases.findOne({taskId:task._id,releaseId:binding.releaseId});
      const origin=included?.releaseId===s.releaseId?included:await releases.findOne({taskId:task._id,releaseId:s.releaseId});
      const allowedHistorical=installedEvidence || (Boolean(binding.requestId) && await campaignReleaseAllowed(currentTask,binding.releaseId,campaigns));
      const identity=resolveDeliverySnapshot({task:currentTask,included,origin,set,allowHistorical:allowedHistorical});
      if(!deliveryIdentityMatches(binding,identity))fail('DELIVERY_SOURCE_BINDING_MISMATCH');
      if (!installedEvidence && !included?.extensionKey) {
        const active = await resolveArtifactReference({taskId:String(task._id), releaseId:s.releaseId,
          revision:s.revision, modelVersionId:s.modelVersionId});
        if (active && (active.artifactSetId !== set.artifactSetId || active.manifestSha256 !== set.manifestSha256))
          fail('DELIVERY_ARTIFACT_NOT_CURRENT');
      }
      return currentTask;
    }
    await publishedSource();
    trace?.('release_identity_verified');
    await assertDeliverySourceAuthority({manifest:m,binding,manifestSha256:set.manifestSha256,sourceMatches,resolveAuthority:(installedEvidence||binding.sourceReleaseId||task.currentPublishedReleaseId!==binding.releaseId)?resolveHistoricalAuthority:resolveAuthority});
    trace?.('delivery_source_authority_verified');
    const evidence=await approval(m,'verify',set.manifestSha256,{...publishedApprovalOptions(set),...(trace && {trace})});
    trace?.('studio_approval_verified');
    const currentTask=await publishedSource();
    const accountMatches=evidence?.reviewPolicy==='TASK_AUTHORIZED'
      ? evidence.sourceAccountKey===s.accountKey && evidence.taskId===String(currentTask._id)
      : Boolean(evidence?.sourceOwnerId && String(evidence.sourceOwnerId)===String(currentTask.ownerId || currentTask.user?._id));
    if (evidence?.approved!==true || evidence.registryEligible!==true || !accountMatches ||
        evidence.manifestSha256!==set.manifestSha256 || evidence.sourceIdentityDigest!==s.sourceIdentityDigest ||
        evidence.snapshotDigest!==p.snapshotDigest || evidence.approvalRecordDigest!==p.approvalRecordDigest ||
        evidence.runtimeEvidenceDigest!==p.runtimeEvidenceDigest || evidence.stage!=='verify') fail('DELIVERY_APPROVAL_REJECTED');
    if (!Array.isArray(m.files) || !m.files.length || set.files.length!==m.files.length || new Set(m.files.map(f=>f.path)).size!==m.files.length) fail('DELIVERY_INVENTORY_MISMATCH');
    for (const file of m.files) {
      const stored=set.files.find(f=>f.path===file.path);
      if (!safePath(file.path) || !Number.isSafeInteger(file.size) || file.size<0 || !hex.test(file.sha256) || !stored ||
          stored.size!==file.size || stored.sha256!==file.sha256 || stored.registryFileName!==immutableArtifactFileName(m.artifactSetId,file)) fail('DELIVERY_INVENTORY_MISMATCH');
    }
    return set;
  }
  function expose(row) {
    return {deliveryReleaseId:row.deliveryReleaseId,binding:row.binding,bindingSha256:row.bindingSha256,status:row.status,
      deviceCertification:'not-certified',executionAuthorized:false};
  }
  async function list(taskId,user,deviceId=null) {
    const task=await access(taskId,user);
    const rows=deviceId?await deliveries.find({taskId:task._id,status:'download-authorized','binding.recipientAccountId':String(user._id),'binding.deviceId':deviceId,'binding.releaseId':task.currentPublishedReleaseId}):[];
    const items=[];
    for(const row of rows) {
      if(!row.binding.requestId)continue;
      if(row.binding.requestId) {
        if(row.binding.recipientAccountId!==String(user._id)||row.binding.deviceId!==deviceId||new Date(row.binding.grantExpiresAt).getTime()<=now().getTime())continue;
        try{await checkedRecipient(row,user,deviceId);}catch(e){if(e.status===403)continue;throw e;}
      }
      if(row.bindingSha256!==manifestDigest(row.binding) || row.deliveryReleaseId!=='device-'+row.bindingSha256)fail('DELIVERY_IDENTITY_CONFLICT');
      const selected=await chosen(taskId,user,row.deliveryReleaseId,false,deviceId);items.push(expose(selected.row));
    }
    return {serverId:serverId(),recipientAccountId:String(user._id),taskId:String(task._id),items};
  }
  async function create(taskId,user,body,requestScope=null) {
    const task=await access(taskId,user,true);
    const keys=['artifactSetId','artifactSetManifestSha256','releaseId','snapshotDigest','sourceIdentityDigest','runtimeProfile'];
    if (!body || !exact(Object.keys(body).sort(),keys.sort()) || ![body.artifactSetManifestSha256,body.snapshotDigest,body.sourceIdentityDigest].every(v=>hex.test(v))) fail('DELIVERY_REQUEST_INVALID',400);
    const set=await sets.findOne({taskId:task._id,artifactSetId:body.artifactSetId});
    const source=set?.manifest?.provenance?.source;
    if (!source) fail('DELIVERY_SOURCE_BINDING_MISMATCH');
    if(requestScope && (!/^download-[a-f0-9]{64}$/.test(requestScope.requestId)||!/^device-[a-f0-9]{64}$/.test(requestScope.deviceId)||!id.test(requestScope.recipientAccountId)||!Number.isSafeInteger(requestScope.requestAttempt)||!Number.isFinite(new Date(requestScope.grantExpiresAt).getTime())))fail('DELIVERY_REQUEST_SCOPE_INVALID');
    const included=await releases.findOne({taskId:task._id,releaseId:body.releaseId});
    const origin=included?.releaseId===source.releaseId?included:await releases.findOne({taskId:task._id,releaseId:source.releaseId});
    const identity=resolveDeliverySnapshot({task,included,origin,set});
    const binding={...body,...identity,serverId:serverId(),taskId:String(task._id),sourceAccountKey:source.accountKey,...(requestScope||{})};
    await checkedSet(task,binding);
    const bindingSha256=manifestDigest(binding),deliveryReleaseId='device-'+bindingSha256;
    let row=await deliveries.findOne({deliveryReleaseId});
    if (!row) {
      try { row=await deliveries.create({_id:deliveryReleaseId,deliveryReleaseId,taskId:task._id,createdBy:user._id,binding,bindingSha256,status:'draft'}); }
      catch(error) {if(error?.code!==11000)throw error;row=await deliveries.findOne({deliveryReleaseId});}
    }
    if (!row || row.bindingSha256!==bindingSha256 || !exact(row.binding,binding) || String(row.createdBy)!==String(user._id)) fail('DELIVERY_IDENTITY_CONFLICT');
    // A publication change during persistence leaves only a harmless draft, never a grant.
    await chosen(taskId,user,deliveryReleaseId,true);
    return expose(row);
  }
  // Internal automatic participant grant. The caller supplies only the persisted
  // request ID + CAS revision, not a fabricated owner or arbitrary binding.
  async function issueForParticipant(taskId,user,requestId,revision) {
    async function loadClaim() {
      const task=await access(taskId,user);
      const claim=await requests.findOne({_id:requestId,taskId:task._id,accountId:user._id,status:'APPROVING',revision});
      if(!claim || !/^download-[a-f0-9]{64}$/.test(requestId) || !Number.isSafeInteger(claim.attempt) || claim.attempt<1 ||
        !Number.isFinite(new Date(claim.approvalLeaseUntil).getTime()) || new Date(claim.approvalLeaseUntil)<=now() ||
        !Number.isFinite(new Date(claim.grantExpiresAt).getTime()) || new Date(claim.grantExpiresAt)<=now()) fail('DELIVERY_AUTO_CLAIM_INVALID',409);
      if(!await devices.findOne({_id:claim.deviceId,taskId:task._id,accountId:user._id,serverId:serverId(),status:'registered'})) fail('DELIVERY_DEVICE_GRANT_REQUIRED',403);
      const b=claim.binding;
      if(!b || requestId!=='download-'+manifestDigest({binding:b,deviceId:claim.deviceId,accountId:String(user._id)}) || b.serverId!==serverId() || b.taskId!==String(task._id) || !(await campaignReleaseAllowed(task,b.releaseId,campaigns)) ||
        claim.compatibility?.status!=='DOWNLOAD_COMPATIBLE' || claim.compatibility?.deviceCertified!==false || claim.compatibility?.trainingApiAvailable!==true)
        fail('DELIVERY_AUTO_CLAIM_INVALID');
      const set=await sets.findOne({taskId:task._id,artifactSetId:b.artifactSetId});
      const source=set?.manifest?.provenance?.source;
      if(!source || source.revision!==(b.sourceRevision??b.revision))fail('DELIVERY_SOURCE_BINDING_MISMATCH');
      const binding={artifactSetId:b.artifactSetId,artifactSetManifestSha256:b.artifactSetManifestSha256,releaseId:b.releaseId,
        snapshotDigest:b.snapshotDigest,sourceIdentityDigest:b.sourceIdentityDigest,runtimeProfile:b.runtimeProfile,
        serverId:serverId(),taskId:String(task._id),sourceAccountKey:source.accountKey,revision:b.revision,...(b.sourceReleaseId!==undefined?{sourceReleaseId:b.sourceReleaseId,sourceRevision:b.sourceRevision}:{}),
        requestId,requestAttempt:claim.attempt,recipientAccountId:String(user._id),deviceId:claim.deviceId,
        grantExpiresAt:new Date(claim.grantExpiresAt).toISOString(),runtimeCompatibility:claim.compatibility};
      return {task,claim,binding};
    }
    const initial=await loadClaim();await checkedSet(initial.task,initial.binding);
    const binding=initial.binding,bindingSha256=manifestDigest(binding),deliveryReleaseId='device-'+bindingSha256;
    async function stillClaimed() {const current=await loadClaim();if(!exact(current.binding,binding))fail('DELIVERY_AUTO_CLAIM_CHANGED');}
    await stillClaimed();
    let row=await deliveries.findOne({taskId:initial.task._id,deliveryReleaseId});
    if(!row){try{row=await deliveries.create({_id:deliveryReleaseId,deliveryReleaseId,taskId:initial.task._id,createdBy:user._id,binding,bindingSha256,status:'draft'});}
      catch(e){if(e?.code!==11000)throw e;row=await deliveries.findOne({taskId:initial.task._id,deliveryReleaseId});}}
    if(!row || row.bindingSha256!==bindingSha256 || !exact(row.binding,binding) || String(row.createdBy)!==String(user._id))fail('DELIVERY_IDENTITY_CONFLICT');
    if(row.status==='revoked')fail('DELIVERY_REVOKED',403);
    await stillClaimed();
    if(row.status==='draft'){
      const updated=await deliveries.findOneAndUpdate({taskId:initial.task._id,deliveryReleaseId,status:'draft',bindingSha256},{$set:{status:'download-authorized',authorizedBy:user._id}},{new:true});
      if(!updated)fail('DELIVERY_STATE_CONFLICT');row=updated;
    }
    await stillClaimed();
    if(row.status!=='download-authorized')fail('DELIVERY_NOT_AUTHORIZED');
    // Even a persisted grant is inaccessible until the exact request is finalized.
    return expose(row);
  }
  async function revoke(taskId,user,deliveryReleaseId,body) {
    const task=await access(taskId,user,true);
    const row=await deliveries.findOne({taskId:task._id,deliveryReleaseId});
    if(!row || row.bindingSha256!==manifestDigest(row.binding))fail('DELIVERY_RELEASE_NOT_FOUND',404);
    if(!body || !exact(Object.keys(body),['bindingSha256']) || body.bindingSha256!==row.bindingSha256)fail('DELIVERY_REVIEW_REQUIRED');
    if(row.status==='revoked')return expose(row);
    const updated=await deliveries.findOneAndUpdate({deliveryReleaseId,status:row.status,bindingSha256:row.bindingSha256},{$set:{status:'revoked'}},{new:true});
    if(!updated)fail('DELIVERY_STATE_CONFLICT');return expose(updated);
  }
  async function checkedRecipient(row,user,deviceId,installedEvidence=false) {
    const b=row.binding;
    if(row.status!=='download-authorized'||b.recipientAccountId!==String(user._id)||b.deviceId!==deviceId||!Number.isFinite(new Date(b.grantExpiresAt).getTime())||(!installedEvidence && new Date(b.grantExpiresAt).getTime()<=now().getTime()))fail('DELIVERY_DEVICE_GRANT_REQUIRED',403);
    const request=await requests.findOne({_id:b.requestId,taskId:row.taskId,accountId:user._id,deviceId});
    if(!request||!['AUTHORIZED','INSTALLED'].includes(request.status)||request.attempt!==b.requestAttempt||request.grantId!==row.deliveryReleaseId||!request.binding||
      Object.keys(request.binding).some(k=>!Object.hasOwn(b,k)||!exact(request.binding[k],b[k]))||
      !exact(request.compatibility,b.runtimeCompatibility)||!Number.isFinite(new Date(request.grantExpiresAt).getTime())||
      new Date(request.grantExpiresAt).toISOString()!==b.grantExpiresAt)fail('DELIVERY_DEVICE_GRANT_REQUIRED',403);
    if(installedEvidence && (request.status!=='INSTALLED' || !request.installedVerification))fail('DELIVERY_INSTALLATION_RECEIPT_REQUIRED',403);
    if(!await devices.findOne({_id:deviceId,taskId:row.taskId,accountId:user._id,serverId:serverId(),status:'registered'}))fail('DELIVERY_DEVICE_GRANT_REQUIRED',403);
  }
  async function chosen(taskId,user,deliveryReleaseId,owner=false,deviceId=null,installedEvidence=false,trace) {
    const task=await access(taskId,user,owner);
    const row=await deliveries.findOne({taskId:task._id,deliveryReleaseId});
    if (!row || row.bindingSha256!==manifestDigest(row.binding) || deliveryReleaseId!=='device-'+row.bindingSha256) fail('DELIVERY_RELEASE_NOT_FOUND',404);
    if(!owner){if(!row.binding.requestId)fail('DELIVERY_DEVICE_GRANT_REQUIRED',403);await checkedRecipient(row,user,deviceId,installedEvidence);}
    trace?.('delivery_recipient_verified');
    const set=await checkedSet(task,row.binding,installedEvidence,trace);
    // Approval and Registry I/O can outlive a participation or grant revocation.
    const currentTask=await access(taskId,user,owner);
    const current=await deliveries.findOne({taskId:task._id,deliveryReleaseId});
    if (!current || current.bindingSha256!==row.bindingSha256 || !exact(current.binding,row.binding))
      fail('DELIVERY_IDENTITY_CONFLICT');
    if (currentTask.registryStatus!=='published' || !currentTask.currentPublishedReleaseId) fail('DELIVERY_SOURCE_RELEASE_NOT_CURRENT_PUBLISHED');
    if(currentTask.currentPublishedReleaseId!==row.binding.releaseId){
      const permitted=installedEvidence || (Boolean(row.binding.requestId) && await campaignReleaseAllowed(currentTask,row.binding.releaseId,campaigns));
      const historical=permitted?await releases.findOne({taskId:currentTask._id,releaseId:row.binding.releaseId}):null;
      if(!historical||historical.status!=='deprecated'||historical.withdrawnAt||!historical.publishedAt||!Number.isFinite(new Date(historical.publishedAt).getTime()))fail('DELIVERY_SOURCE_RELEASE_NOT_CURRENT_PUBLISHED');
    }
    if(!owner){if(!current.binding.requestId)fail('DELIVERY_DEVICE_GRANT_REQUIRED',403);await checkedRecipient(current,user,deviceId,installedEvidence);}
    return {task:currentTask,row:current,set};
  }
  async function authorize(taskId,user,deliveryReleaseId,body) {
    const {row}=await chosen(taskId,user,deliveryReleaseId,true);
    if (!body || !exact(Object.keys(body).sort(),['acknowledgeDeviceNotCertified','bindingSha256']) || body.acknowledgeDeviceNotCertified!==true || body.bindingSha256!==row.bindingSha256) fail('DELIVERY_REVIEW_REQUIRED');
    if(row.status==='revoked')fail('DELIVERY_REVOKED');
    if(row.status==='download-authorized')return expose(row);
    const updated=await deliveries.findOneAndUpdate({deliveryReleaseId,status:'draft',bindingSha256:row.bindingSha256},{$set:{status:'download-authorized',authorizedBy:user._id}},{new:true});
    if(!updated)fail('DELIVERY_STATE_CONFLICT');
    const current=await chosen(taskId,user,deliveryReleaseId,true);
    if(current.row.status!=='download-authorized')fail('DELIVERY_NOT_AUTHORIZED');
    return expose(current.row);
  }
  function project({task,row,set},user) {
    if(row.status!=='download-authorized')fail('DELIVERY_NOT_AUTHORIZED');
    const m=set.manifest,b=row.binding;
    const prefix=`/fedops/api/task-releases/tasks/${b.taskId}/device-delivery/v2/releases/${row.deliveryReleaseId}`;
    const result={schemaVersion:'2.0.0',available:true,deliveryReleaseId:row.deliveryReleaseId,bindingSha256:row.bindingSha256,
      ...b,recipientAccountId:String(user._id),runtimeKey:task.runtimeKey || task.title,modelVersionId:m.modelVersionId,
      targetPlatform:'android',runtimeProviderId:m.runtime.id,deviceCertification:'not-certified',executionAuthorized:false,
      deviceBundle:structuredClone(m),downloads:m.files.map(f=>({path:f.path,role:f.role,size:f.size,sha256:f.sha256,
        fileId:Buffer.from(f.path).toString('base64url'),url:`${prefix}/files/${Buffer.from(f.path).toString('base64url')}`}))};
    if(!result.runtimeKey)fail('DELIVERY_RUNTIME_KEY_REQUIRED');
    // Recipient account is part of the digest; replay by another participant is rejected.
    const projected=attachDeliverySourceProof(result,m.provenance.source,m.provenance);
    projected.manifestSha256=manifestDigest(projected);
    return projected;
  }
  async function manifest(taskId,user,deliveryReleaseId,deviceId=null) {return project(await chosen(taskId,user,deliveryReleaseId,false,deviceId),user);}
  // Internal evidence-only read. It cannot fetch files or renew a download grant.
  async function installedManifest(taskId,user,deliveryReleaseId,deviceId,expectedManifest,trace) {
    const selected=await chosen(taskId,user,deliveryReleaseId,false,deviceId,true,trace);
    const m=project(selected,user);
    if(m.manifestSha256!==expectedManifest)fail('DELIVERY_ACCOUNT_MANIFEST_MISMATCH',403);
    if(selected.row.binding.requestId) {
      const b=selected.row.binding;
      const request=await requests.findOne({_id:b.requestId,taskId:selected.task._id,accountId:user._id,deviceId});
      const receipt=request?.installedVerification;
      const at=new Date(receipt?.at).getTime(),expiry=new Date(b.grantExpiresAt).getTime();
      if(!request || request.status!=='INSTALLED' || request.attempt!==b.requestAttempt || request.grantId!==deliveryReleaseId ||
        receipt?.manifestSha256!==expectedManifest || receipt.deviceId!==deviceId || receipt.fileCount!==m.downloads.length ||
        !Number.isFinite(at)||!Number.isFinite(expiry)||at>expiry||at>now().getTime())fail('DELIVERY_INSTALLATION_RECEIPT_INVALID',403);
      return {manifest:m,installationVerified:true,installationEvidence:'persisted-device-reported-before-download-expiry'};
    }
    return {manifest:m,installationVerified:false}; // Legacy execution still requires its registered presence.
  }
  async function download(taskId,user,deliveryReleaseId,fileId,expectedManifest,destination,deviceId=null) {
    const selected=await chosen(taskId,user,deliveryReleaseId,false,deviceId),response=project(selected,user);
    if(!hex.test(expectedManifest) || !crypto.timingSafeEqual(Buffer.from(expectedManifest),Buffer.from(response.manifestSha256)))fail('DELIVERY_ACCOUNT_MANIFEST_MISMATCH',403);
    const file=response.downloads.find(f=>f.fileId===fileId);
    if(!file)fail('DELIVERY_FILE_UNDECLARED',404);
    await registry.downloadArtifactFile(selected.set.artifactSetId,file.path,destination);
    // Do not serve bytes if source publication, approval, participation or this explicit grant
    // changed while the Registry was being read. Never switch to the new current release.
    const current=project(await chosen(taskId,user,deliveryReleaseId,false,deviceId),user);
    if(current.manifestSha256!==response.manifestSha256)fail('DELIVERY_SOURCE_CHANGED_DURING_DOWNLOAD');
    // The Registry adapter verifies stored bytes before returning. Controller also hashes before serving.
    return file;
  }
  return {list,create,authorize,revoke,manifest,installedManifest,download,issueForParticipant};
}
export const sourceDeviceDelivery=makeSourceDeviceDelivery();
