import {campaignReleaseAllowed} from '../lib/campaignReleaseBinding.js';
import {resolveDeliverySnapshot} from '../lib/deliverySnapshot.js';
// Task participation is the sole human approval. This module does not grant FL execution.
const fail=(code,status=409)=>{throw Object.assign(new Error(code),{status});};
const objectId=/^[a-f0-9]{24}$/;
const deviceId=/^device-[a-f0-9]{64}$/;
const releaseId=/^[A-Za-z0-9_-]{1,128}$/;
const sha=/^[a-f0-9]{64}$/;
const keys=(body,allowed)=>body && typeof body==='object' && !Array.isArray(body) && Object.keys(body).every(k=>allowed.includes(k));
const version=v=>typeof v==='string'&&/^\d+\.\d+\.\d+$/.test(v)?v.split('.').map(Number):null;
function minimum(actual,required){const a=version(actual),b=version(required);if(!a||!b||![...a,...b].every(Number.isSafeInteger))return false;for(let i=0;i<3;i++){if(a[i]!==b[i])return a[i]>b[i];}return true;}
const finiteDate=v=>v!=null && Number.isFinite(new Date(v).getTime());
const equal=(a,b)=>String(a)===String(b);
export function makeParticipantModelAccess({tasks,releases,sets,devices,requests,permissions,delivery,requirements,manifestDigest,campaigns,
  serverId=()=>process.env.FEDOPS_SOURCE_SERVER_ID,now=()=>new Date(),resolveArtifactReference=async()=>null}) {
  async function access(taskId,user){
    if(!user?._id)fail('DOWNLOAD_LOGIN_REQUIRED',401);
    if(!objectId.test(String(taskId)))fail('DOWNLOAD_TASK_NOT_FOUND',404);
    if(!objectId.test(String(user._id)))fail('DOWNLOAD_LOGIN_REQUIRED',401);
    const task=await tasks.findById(taskId);if(!task)fail('DOWNLOAD_TASK_NOT_FOUND',404);
    const p=await permissions(user,task);
    if(p?.canDownloadModels!==true || !(p.isOwner===true||p.isParticipant===true))fail('DOWNLOAD_ACCESS_DENIED',403);
    if(typeof serverId()!=='string'||!serverId().trim())fail('DOWNLOAD_SERVER_UNCONFIGURED',503);
    return task;
  }
  async function registered(task,user,id){
    if(typeof id!=='string'||!deviceId.test(id))fail('DOWNLOAD_DEVICE_INVALID',400);
    const d=await devices.findOne({_id:id,taskId:task._id,accountId:user._id,serverId:serverId(),status:'registered'});
    if(!d)fail('DOWNLOAD_REGISTERED_DEVICE_REQUIRED',403);return d;
  }
  async function source(task,expected){
    if(expected!=null && (typeof expected!=='string'||!releaseId.test(expected)))fail('DOWNLOAD_RELEASE_INVALID',400);
    if(task.registryStatus!=='published'||!task.currentPublishedReleaseId)fail('DOWNLOAD_PUBLISHED_SOURCE_REQUIRED');
    const selected=expected??task.currentPublishedReleaseId;
    if(!await campaignReleaseAllowed(task,selected,campaigns))fail('DOWNLOAD_RELEASE_NOT_CURRENT');
    const historical=selected!==task.currentPublishedReleaseId;
    const release=await releases.findOne({taskId:task._id,releaseId:selected,status:historical?'deprecated':'published'});
    if(!release||release.withdrawnAt||!equal(release.taskId,task._id)||release.releaseId!==selected)fail('DOWNLOAD_PUBLISHED_SOURCE_REQUIRED');
    const ref=release.extensionKey?release.androidArtifactRefs?.[0]:null;
    if(release.extensionKey&&!ref)fail('DOWNLOAD_ARTIFACT_IDENTITY_MISMATCH');
    // Resolve only server-authorized references. The request cannot select an ArtifactSet.
    const preferred=ref?null:await resolveArtifactReference({taskId:String(task._id),releaseId:release.releaseId,revision:release.revision,modelVersionId:String(release.modelVersionId)});
    if(preferred && (preferred.releaseId!==release.releaseId || preferred.taskId!==String(task._id) ||
      preferred.modelVersionId!==String(release.modelVersionId) || preferred.revision!==release.revision ||
      typeof preferred.artifactSetId!=='string' || !preferred.artifactSetId || !sha.test(preferred.manifestSha256||'')))
      fail('DOWNLOAD_ARTIFACT_IDENTITY_MISMATCH');
    const rows=await sets.find({taskId:task._id,targetPlatform:'android',status:'published',
      ...(ref?{artifactSetId:ref.artifactSetId}:{'manifest.provenance.source.releaseId':release.releaseId,...(preferred?{artifactSetId:preferred.artifactSetId}:{})})});
    if(rows.length!==1)fail(rows.length?'DOWNLOAD_ARTIFACT_AMBIGUOUS':'DOWNLOAD_ARTIFACT_NOT_PUBLISHED');
    const set=rows[0],m=set.manifest,s=m?.provenance?.source;
    if(preferred && (set.artifactSetId!==preferred.artifactSetId||set.manifestSha256!==preferred.manifestSha256))fail('DOWNLOAD_ARTIFACT_IDENTITY_MISMATCH');
    const origin=ref?await releases.findOne({taskId:task._id,releaseId:ref.sourceReleaseId}):release;
    resolveDeliverySnapshot({task,included:release,origin,set,allowHistorical:historical});
    if(!m||!s||set.status!=='published'||set.schemaVersion!=='1.2.0'||m.schemaVersion!=='1.2.0'||m.status!=='ready'||m.targetPlatform!=='android'||
       !equal(set.taskId,task._id)||m.taskId!==String(task._id)||!equal(set.modelVersionId,release.modelVersionId)||m.modelVersionId!==String(release.modelVersionId)||
       s.taskId!==String(task._id)||s.modelVersionId!==String(release.modelVersionId)||s.releaseId!==origin.releaseId||s.revision!==origin.revision||
       m.artifactSetId!==set.artifactSetId||!sha.test(set.manifestSha256)||manifestDigest(m)!==set.manifestSha256||
       s.sourceReleaseBundleSha256!==origin.bundleSha256||s.sourceReleaseManifestSha256!==origin.manifestSha256||
       !sha.test(s.sourceIdentityDigest)||!sha.test(m.provenance.snapshotDigest)||m.publicationPolicy?.deviceCertification!=='not-certified'||!m.runtime?.id||!m.runtime?.version)
      fail('DOWNLOAD_ARTIFACT_IDENTITY_MISMATCH');
    return {release,set};
  }
  async function compatible(set,d,runtime){
    if(!keys(runtime,['applicationAbi','ortVersion','trainingApiAvailable'])||runtime.trainingApiAvailable!==true||
       !Array.isArray(d.abis)||!d.abis.some(a=>['arm64-v8a','x86_64'].includes(a))||!Number.isInteger(d.androidApi)||d.androidApi<30||
       !Array.isArray(d.runtimeCapabilities)||!d.runtimeCapabilities.includes('ort-library-loaded'))fail('DOWNLOAD_RUNTIME_CAPABILITY_MISMATCH');
    const req=await requirements(set);
    if(!minimum(runtime.applicationAbi,req?.androidApplicationAbi?.minimumVersion)||typeof runtime.ortVersion!=='string'||runtime.ortVersion!==req?.serverVerification?.ortVersion)
      fail('DOWNLOAD_RUNTIME_CAPABILITY_MISMATCH');
    return {status:'DOWNLOAD_COMPATIBLE',evidence:'device-reported',applicationAbi:runtime.applicationAbi,minimumApplicationAbi:req.androidApplicationAbi.minimumVersion,
      trainingApiAvailable:true,ortVersion:runtime.ortVersion,androidApi:d.androidApi,abis:[...d.abis],deviceCertified:false};
  }
  function expires(v){return !finiteDate(v)||new Date(v).getTime()<=now().getTime();}
  // File-transfer grant TTL is not the lifetime of a persisted, verified installation.
  // This structural receipt check is NOT execution authorization; callers must still
  // recheck current Task/Release/Device permissions and delivery.installedManifest().
  function installedReceipt(row){const r=row?.installedVerification;
    return row?.status==='INSTALLED' && /^device-[a-f0-9]{64}$/.test(row.grantId||'') &&
      r?.deviceId===row.deviceId && sha.test(r.manifestSha256||'') && Number.isSafeInteger(r.fileCount) && r.fileCount>0 &&
      finiteDate(r.at) && finiteDate(row.grantExpiresAt) &&
      new Date(r.at).getTime()<=new Date(row.grantExpiresAt).getTime() && new Date(r.at).getTime()<=now().getTime();}
  function effective(row){if(['REVOKED','REJECTED'].includes(row.status))return row.status;
    if(row.status==='INSTALLED')return installedReceipt(row)?'INSTALLED':'INSTALLATION_UNVERIFIED';
    return expires(row.status==='AUTHORIZED'?row.grantExpiresAt:row.expiresAt)?'EXPIRED':row.status;}
  function expose(row){const status=effective(row);return {requestId:row._id,accountId:String(row.accountId),deviceId:row.deviceId,taskId:String(row.taskId),binding:row.binding,status,
    revision:row.revision,compatibility:row.compatibility,createdAt:row.createdAt||row.audit?.[0]?.at,expiresAt:status==='INSTALLED'?null:(row.grantExpiresAt||row.expiresAt),reason:row.reason||null,
    authorizationPolicy:'participants-once-v1',deviceCertification:'not-certified',executionAuthorized:false};}
  function bindingFor(task,release,set){return {serverId:serverId(),taskId:String(task._id),releaseId:release.releaseId,revision:release.revision,...(release.extensionKey?{sourceReleaseId:set.manifest.provenance.source.releaseId,sourceRevision:set.manifest.provenance.source.revision}:{}),artifactSetId:set.artifactSetId,
    artifactSetManifestSha256:set.manifestSha256,sourceIdentityDigest:set.manifest.provenance.source.sourceIdentityDigest,snapshotDigest:set.manifest.provenance.snapshotDigest,
    runtimeProfile:{id:set.manifest.runtime.id,version:set.manifest.runtime.version}};}
  async function request(taskId,user,body){
    if(!keys(body,['deviceId','runtime','retry','releaseId','repairInstallation'])||typeof body.deviceId!=='string'||(body.retry!==undefined&&typeof body.retry!=='boolean')||(body.repairInstallation!==undefined&&typeof body.repairInstallation!=='boolean'))fail('DOWNLOAD_REQUEST_INVALID',400);
    const task=await access(taskId,user),d=await registered(task,user,body.deviceId),{release,set}=await source(task,body.releaseId);
    const compatibility=await compatible(set,d,body.runtime),binding=bindingFor(task,release,set);
    const id='download-'+manifestDigest({binding,deviceId:d._id,accountId:String(user._id)});
    const scope={_id:id,taskId:task._id,accountId:user._id,deviceId:d._id};
    async function recheck(){const t=await access(taskId,user),dev=await registered(t,user,d._id),s=await source(t,binding.releaseId);
      if(manifestDigest(bindingFor(t,s.release,s.set))!==manifestDigest(binding)||dev.androidApi!==d.androidApi||manifestDigest(dev.abis)!==manifestDigest(d.abis)||manifestDigest(dev.runtimeCapabilities)!==manifestDigest(d.runtimeCapabilities))fail('DOWNLOAD_SCOPE_CHANGED');}
    function validateRow(r){if(!r||!equal(r.taskId,task._id)||!equal(r.accountId,user._id)||r.deviceId!==d._id||manifestDigest(r.binding)!==manifestDigest(binding))fail('DOWNLOAD_REQUEST_IDENTITY_CONFLICT');}
    // A grant can be revoked or replaced while delivery I/O or permission checks are pending.
    async function confirmedAuthorization(expected){
      await recheck();const current=await requests.findOne(scope);validateRow(current);
      if(effective(current)!=='AUTHORIZED'||current.revision!==expected.revision||current.attempt!==expected.attempt||current.grantId!==expected.grantId||manifestDigest(current.compatibility)!==manifestDigest(expected.compatibility))fail('DOWNLOAD_SCOPE_CHANGED');
      return expose(current);
    }
    await recheck();let row=await requests.findOne(scope);
    if(!row){try{row=await requests.create({...scope,binding,status:'PENDING',attempt:1,revision:0,compatibility,expiresAt:new Date(now().getTime()+86400000),
      audit:[{action:'auto-requested',actorId:String(user._id),at:now()}]});}catch(e){if(e?.code!==11000)throw e;row=await requests.findOne(scope);}}
    validateRow(row);
    if(['REVOKED','REJECTED'].includes(row.status))fail('DOWNLOAD_ACCESS_REVOKED_OR_REJECTED',403);
    // Explicit repair replaces an installation receipt with a new transfer attempt.
    // Recheck authorization, then use CAS so a revoked or concurrently changed row cannot be revived.
    if(row.status==='INSTALLED' && body.repairInstallation===true){
      await recheck();
      const previous=row;
      row=await requests.findOneAndUpdate({...scope,status:'INSTALLED',revision:previous.revision,attempt:previous.attempt,grantId:previous.grantId},
        {$set:{status:'PENDING',compatibility,expiresAt:new Date(now().getTime()+86400000),grantId:null,grantExpiresAt:null,reason:null,transfer:null,installedVerification:null,approvalLeaseUntil:null},
         $inc:{attempt:1,revision:1},$push:{audit:{action:'explicit-installation-repair',actorId:String(user._id),at:now()}}},{new:true});
      if(!row)fail('DOWNLOAD_REQUEST_CONFLICT');validateRow(row);
    }
    // Reuse an installed receipt without replaying the expired file-download credential.
    // The persisted receipt must be independently verified against the exact delivery
    // manifest; never issue bytes or a new grant in this branch.
    if(row.status==='INSTALLED'){
      if(!installedReceipt(row))fail('DOWNLOAD_INSTALLATION_REQUIRED',403);
      if(manifestDigest(row.compatibility)!==manifestDigest(compatibility))fail('DOWNLOAD_RUNTIME_REPORT_CHANGED');
      const proof=await delivery.installedManifest(taskId,user,row.grantId,d._id,row.installedVerification.manifestSha256);
      if(proof?.installationVerified!==true||proof.manifest?.requestId!==id||proof.manifest?.requestAttempt!==row.attempt||
         proof.manifest?.manifestSha256!==row.installedVerification.manifestSha256)fail('DOWNLOAD_INSTALLATION_REQUIRED',403);
      await recheck();const current=await requests.findOne(scope);validateRow(current);
      if(current.status!=='INSTALLED'||current.revision!==row.revision||current.grantId!==row.grantId||
         manifestDigest(current.installedVerification)!==manifestDigest(row.installedVerification))fail('DOWNLOAD_SCOPE_CHANGED');
      return expose(current);
    }
    if(effective(row)==='AUTHORIZED'){
      if(manifestDigest(row.compatibility)!==manifestDigest(compatibility))fail('DOWNLOAD_RUNTIME_REPORT_CHANGED');
      await delivery.manifest(taskId,user,row.grantId,d._id);return confirmedAuthorization(row);
    }
    if(row.status==='APPROVING'&&!expires(row.approvalLeaseUntil))fail('DOWNLOAD_REQUEST_IN_PROGRESS');
    if(row.status==='APPROVING'||effective(row)==='EXPIRED'){
      row=await requests.findOneAndUpdate({...scope,status:row.status,revision:row.revision},{$set:{status:'PENDING',compatibility,
        expiresAt:new Date(now().getTime()+86400000),grantId:null,grantExpiresAt:null,reason:null,transfer:null,installedVerification:null},
        $inc:{attempt:1,revision:1},$push:{audit:{action:'auto-retry',actorId:String(user._id),at:now()}}},{new:true});
      if(!row)fail('DOWNLOAD_REQUEST_CONFLICT');validateRow(row);
    }
    if(row.status!=='PENDING')fail('DOWNLOAD_REQUEST_NOT_PENDING');
    await recheck();
    const claim=await requests.findOneAndUpdate({...scope,status:'PENDING',revision:row.revision},{$set:{status:'APPROVING',compatibility,
      approvalLeaseUntil:new Date(now().getTime()+120000),grantExpiresAt:new Date(now().getTime()+3600000)},$inc:{revision:1},
      $push:{audit:{action:'auto-authorization-started',actorId:String(user._id),at:now()}}},{new:true});
    if(!claim)fail('DOWNLOAD_REQUEST_IN_PROGRESS');
    try{
      const grant=await delivery.issueForParticipant(taskId,user,id,claim.revision);
      const gb=grant?.binding;
      if(grant?.status!=='download-authorized'||grant.executionAuthorized!==false||grant.deviceCertification!=='not-certified'||!gb||
        gb.requestId!==id||gb.requestAttempt!==claim.attempt||gb.recipientAccountId!==String(user._id)||gb.deviceId!==d._id||
        gb.grantExpiresAt!==new Date(claim.grantExpiresAt).toISOString()||manifestDigest(gb.runtimeCompatibility)!==manifestDigest(claim.compatibility)||
        Object.keys(binding).some(k=>manifestDigest(gb[k])!==manifestDigest(binding[k]))||
        grant.bindingSha256!==manifestDigest(gb)||grant.deliveryReleaseId!=='device-'+grant.bindingSha256)fail('DOWNLOAD_AUTO_GRANT_MISMATCH');
      await recheck();if(expires(claim.approvalLeaseUntil)||expires(claim.grantExpiresAt))fail('DOWNLOAD_AUTO_CLAIM_EXPIRED');
      const result=await requests.findOneAndUpdate({...scope,status:'APPROVING',revision:claim.revision},{$set:{status:'AUTHORIZED',grantId:grant.deliveryReleaseId,
        grantExpiresAt:claim.grantExpiresAt},$inc:{revision:1},$push:{audit:{action:'auto-authorized-download',policy:'participants-once-v1',actorId:String(user._id),at:now(),grantId:grant.deliveryReleaseId}}},{new:true});
      if(!result)fail('DOWNLOAD_REQUEST_CONFLICT');
      return await confirmedAuthorization(result);
    }catch(e){await requests.findOneAndUpdate({...scope,status:'APPROVING',revision:claim.revision},{$set:{status:'PENDING',grantId:null,grantExpiresAt:null},
      $inc:{attempt:1,revision:1},$push:{audit:{action:'auto-authorization-failed',actorId:String(user._id),at:now()}}},{new:true});throw e;}
  }
  return {request,access,registered,source,compatible,effective,expose,bindingFor,releaseAllowed:(task,id)=>campaignReleaseAllowed(task,id,campaigns)};
}
