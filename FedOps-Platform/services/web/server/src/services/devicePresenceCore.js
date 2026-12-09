import crypto from 'node:crypto';
const fail=(code,status=409)=>{throw Object.assign(new Error(code),{status});};
const equal=(a,b)=>String(a)===String(b);
export function makeDevicePresence({tasks,devices,permissions,delivery,
  serverId=()=>process.env.FEDOPS_SOURCE_SERVER_ID,now=()=>new Date()}) {
  async function access(taskId,user) {
    if(!user?._id)fail('DEVICE_LOGIN_REQUIRED',401);
    if(!/^[a-f0-9]{24}$/i.test(String(taskId)))fail('DEVICE_TASK_NOT_FOUND',404);
    const task=await tasks.findById(taskId);if(!task)fail('DEVICE_TASK_NOT_FOUND',404);
    const grant=await permissions(user,task);
    if(!grant.isOwner&&!grant.isParticipant)fail('DEVICE_PARTICIPATION_REQUIRED',403);
    if(typeof serverId()!=='string'||!serverId().trim())fail('DEVICE_SERVER_UNCONFIGURED',503);
    return {task,grant};
  }
  function validate(body) {
    const keys=['installationId','androidApi','abis','runtimeCapabilities','installedArtifact'];
    if(!body||typeof body!=='object'||Array.isArray(body)||Object.keys(body).some(k=>!keys.includes(k))||
      !/^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/.test(body.installationId||'')||
      !Number.isInteger(body.androidApi)||body.androidApi<30||body.androidApi>100||
      !Array.isArray(body.abis)||!body.abis.length||body.abis.length>8||body.abis.some(v=>!['arm64-v8a','armeabi-v7a','x86','x86_64'].includes(v))||
      !Array.isArray(body.runtimeCapabilities)||body.runtimeCapabilities.length>32||body.runtimeCapabilities.some(v=>typeof v!=='string'||!/^[a-z0-9][a-z0-9.+_-]{0,79}$/.test(v)))fail('DEVICE_REPORT_INVALID',400);
    if(body.installedArtifact!=null && (typeof body.installedArtifact!=='object'||Array.isArray(body.installedArtifact)||Object.keys(body.installedArtifact).sort().join(',')!=='deliveryReleaseId,manifestSha256'||
      !/^device-[a-f0-9]{64}$/.test(body.installedArtifact.deliveryReleaseId)||!/^[a-f0-9]{64}$/.test(body.installedArtifact.manifestSha256)))fail('DEVICE_INSTALLATION_INVALID',400);
  }
  async function installed(taskId,user,report,deviceId=null) {
    if(!report)return null;
    if(!delivery)fail('DEVICE_DELIVERY_NOT_ENABLED',503);
    let manifest,downloadLive=true;
    try {manifest=await delivery.manifest(taskId,user,report.deliveryReleaseId,deviceId);}
    catch(error) {
      if(!delivery.installedManifest||error.status!==403||error.message!=='DELIVERY_DEVICE_GRANT_REQUIRED')throw error;
      const proof=await delivery.installedManifest(taskId,user,report.deliveryReleaseId,deviceId,report.manifestSha256);
      if(proof.installationVerified!==true)throw error;
      manifest=proof.manifest;downloadLive=false;
    }
    if(manifest.manifestSha256!==report.manifestSha256||manifest.executionAuthorized!==false||manifest.deviceCertification!=='not-certified')fail('DEVICE_INSTALLATION_SOURCE_MISMATCH');
    return {deliveryReleaseId:report.deliveryReleaseId,manifestSha256:report.manifestSha256,releaseId:manifest.releaseId,
      artifactSetId:manifest.artifactSetId,sourceIdentityDigest:manifest.sourceIdentityDigest,snapshotDigest:manifest.snapshotDigest,
      verification:'device-reported',downloadLive};
  }
  async function expose(row) {
    let authorization='not-requested';
    const task=await tasks.findById(row.taskId),grant=task?await permissions({_id:row.accountId},task):null;
    if(!grant||(!grant.isOwner&&!grant.isParticipant))authorization='denied';
    else if(row.installedArtifact) {
      try {const proof=await installed(String(row.taskId),{_id:row.accountId},{deliveryReleaseId:row.installedArtifact.deliveryReleaseId,manifestSha256:row.installedArtifact.manifestSha256},row._id);authorization=proof.downloadLive?'download-authorized':'installed-access-verified';}
      catch {authorization='unavailable-or-revoked';}
    }
    return {deviceId:row._id,serverId:row.serverId,taskId:String(row.taskId),accountId:String(row.accountId),registrationStatus:row.status,lastSeenAt:row.lastSeenAt,
      presence:now().getTime()-new Date(row.lastSeenAt).getTime()<=180000?'recently-seen':'stale',
      androidApi:row.androidApi,abis:row.abis,runtimeCapabilities:row.runtimeCapabilities,capabilityEvidence:'device-reported',
      installedArtifact:row.installedArtifact,deliveryAuthorization:authorization,deviceCertification:'not-certified',executionAuthorized:false};
  }
  async function list(taskId,user) {
    const {task,grant}=await access(taskId,user);
    const rows=await devices.find({serverId:serverId(),taskId:task._id,status:'registered',...(!grant.isOwner?{accountId:user._id}:{})});
    const items=await Promise.all(rows.map(expose));await access(taskId,user);
    return {schemaVersion:'1.0.0',serverId:serverId(),taskId:String(task._id),items};
  }
  async function report(taskId,user,body,deviceId=null) {
    const {task}=await access(taskId,user);validate(body);
    const key=crypto.createHash('sha256').update(JSON.stringify([serverId(),String(task._id),String(user._id),body.installationId])).digest('hex');
    const identity='device-'+key;
    if(deviceId&&deviceId!==identity)fail('DEVICE_ACCOUNT_SCOPE_MISMATCH',403);
    const proof=await installed(taskId,user,body.installedArtifact,identity);const artifact=proof?Object.fromEntries(Object.entries(proof).filter(([k])=>k!=='downloadLive')):null;await access(taskId,user);
    let row=await devices.findOne({_id:identity});
    if(row?.status==='revoked')fail('DEVICE_REGISTRATION_REVOKED',403);
    const fields={androidApi:body.androidApi,abis:[...new Set(body.abis)],runtimeCapabilities:[...new Set(body.runtimeCapabilities)],installedArtifact:artifact,lastSeenAt:now()};
    if(!row) {
      if(deviceId)fail('DEVICE_NOT_REGISTERED',404);
      try {row=await devices.create({_id:identity,serverId:serverId(),taskId:task._id,accountId:user._id,installationId:body.installationId,
        status:'registered',registeredAt:now(),...fields});}
      catch(error){if(error?.code!==11000)throw error;row=await devices.findOne({_id:identity});}
    } else row=await devices.findOneAndUpdate({_id:identity,status:'registered',accountId:user._id,taskId:task._id,serverId:serverId()},{$set:fields},{new:true});
    if(!row||row.status!=='registered')fail('DEVICE_REGISTRATION_CONFLICT');
    await access(taskId,user);return expose(row);
  }
  async function revoke(taskId,user,deviceId) {
    const {task,grant}=await access(taskId,user);
    const row=await devices.findOne({_id:deviceId,serverId:serverId(),taskId:task._id});
    if(!row)fail('DEVICE_NOT_REGISTERED',404);
    if(!grant.isOwner&&!equal(row.accountId,user._id))fail('DEVICE_ACCOUNT_SCOPE_MISMATCH',403);
    await devices.findOneAndUpdate({_id:deviceId,serverId:serverId(),taskId:task._id},{$set:{status:'revoked'}},{new:true});
    return {deviceId,status:'revoked',executionAuthorized:false};
  }
  return {list,register:(taskId,user,body)=>report(taskId,user,body),presence:report,revoke};
}
