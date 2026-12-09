// Only automatic participant grants; no execution certification or FL authorization.
const fail=(code,status=409)=>{throw Object.assign(new Error(code),{status});};
const keys=(body,allowed)=>body&&typeof body==='object'&&!Array.isArray(body)&&Object.keys(body).sort().join(',')===[...allowed].sort().join(',');
const validId=id=>typeof id==='string'&&/^download-[a-f0-9]{64}$/.test(id);
const hex=v=>typeof v==='string'&&/^[a-f0-9]{64}$/.test(v);
export function makeParticipantInstallation({core,requests,delivery,serverId=()=>process.env.FEDOPS_SOURCE_SERVER_ID,now=()=>new Date()}){
 const same=(a,b)=>String(a)===String(b);
 const sameGrant=(a,b)=>a.status===b.status&&a.revision===b.revision&&a.attempt===b.attempt&&a.grantId===b.grantId;
 const manifestMatches=(m,r,task,user,id,deviceId)=>Boolean(m&&m.requestId===id&&m.requestAttempt===r.attempt&&m.deliveryReleaseId===r.grantId&&m.recipientAccountId===String(user._id)&&m.deviceId===deviceId&&m.taskId===String(task._id)&&m.serverId===r.binding.serverId&&m.releaseId===r.binding.releaseId&&m.revision===r.binding.revision&&m.sourceReleaseId===r.binding.sourceReleaseId&&m.sourceRevision===r.binding.sourceRevision&&m.artifactSetId===r.binding.artifactSetId&&m.artifactSetManifestSha256===r.binding.artifactSetManifestSha256&&m.sourceIdentityDigest===r.binding.sourceIdentityDigest&&m.snapshotDigest===r.binding.snapshotDigest&&m.runtimeProfile?.id===r.binding.runtimeProfile?.id&&m.runtimeProfile?.version===r.binding.runtimeProfile?.version&&hex(m.manifestSha256)&&m.executionAuthorized===false&&m.deviceCertification==='not-certified'&&Array.isArray(m.downloads)&&m.downloads.length>0);
 const scope=(task,user,deviceId,id)=>({taskId:task._id,accountId:user._id,deviceId,...(id?{_id:id}:{})});
 async function selected(taskId,user,id,deviceId){
  if(!validId(id))fail('DOWNLOAD_REQUEST_INVALID',400);
  const task=await core.access(taskId,user),device=await core.registered(task,user,deviceId);
  const row=await requests.findOne(scope(task,user,deviceId,id));
  if(!row||!same(row._id,id)||!same(row.taskId,task._id)||!same(row.accountId,user._id)||row.deviceId!==deviceId||row.binding?.serverId!==serverId()||row.binding?.taskId!==String(task._id))fail('DOWNLOAD_REQUEST_NOT_FOUND',404);
  return {task,device,row};
 }
 function projection(row,{download=false,installed=false,reasons=[]}={}){
  const raw=core.expose(row),state=installed?'INSTALLED_VERIFIED':download?'DOWNLOAD_AUTHORIZED':['PENDING','APPROVING'].includes(raw.status)?'REQUESTED':['REVOKED','REJECTED','EXPIRED'].includes(raw.status)?raw.status:'PENDING_PRECONDITION';
  return {...raw,localExecutionAllowed:installed,modelAccess:{schemaVersion:'1.0.0',requestId:row._id,state,
   approvalStatus:['REVOKED','REJECTED'].includes(raw.status)?raw.status:row.grantId?'APPROVED':'PENDING',downloadStatus:installed?'INSTALLED_VERIFIED':download?'DOWNLOAD_AUTHORIZED':raw.status==='EXPIRED'?'EXPIRED':'BLOCKED',
   installedVerification:{status:installed?'INSTALLED_VERIFIED':'NOT_VERIFIED',manifestSha256:installed?row.installedVerification.manifestSha256:null,evidence:installed?'device-reported-and-source-bound':null},runtimeCompatibility:{...row.compatibility,executionCertified:false},
   executionReadiness:{status:'EXECUTION_BLOCKED',reasonCodes:['FL_STAGE_NOT_ENABLED'],requiredActor:null},reasonCodes:reasons},reasonCodes:reasons,transfer:row.transfer||null,installedVerification:row.installedVerification||null,executionReviews:[]};
 }
 async function liveManifest(taskId,user,id,deviceId){
  const s=await selected(taskId,user,id,deviceId),r=s.row;
  if(!['AUTHORIZED','INSTALLED'].includes(core.effective(r))||!r.grantId)fail('DOWNLOAD_NOT_AUTHORIZED',403);
  const m=await delivery.manifest(taskId,user,r.grantId,deviceId);
  if(!manifestMatches(m,r,s.task,user,id,deviceId))fail('DOWNLOAD_MANIFEST_SCOPE_MISMATCH');
  const fresh=await selected(taskId,user,id,deviceId);
  if(!sameGrant(fresh.row,r)||!['AUTHORIZED','INSTALLED'].includes(core.effective(fresh.row))||!manifestMatches(m,fresh.row,fresh.task,user,id,deviceId)||!(core.releaseAllowed?await core.releaseAllowed(fresh.task,m.releaseId):fresh.task.currentPublishedReleaseId===m.releaseId))fail('DOWNLOAD_SCOPE_CHANGED');
  return {...fresh,m};
 }
 async function installationProof(taskId,user,id,deviceId,trace){
  const s=await selected(taskId,user,id,deviceId),r=s.row,receipt=r.installedVerification;
  trace?.('installation_record_loaded');
  if(core.effective(r)!=='INSTALLED'||!receipt||!hex(receipt.manifestSha256))fail('DOWNLOAD_INSTALLATION_REQUIRED',403);
  const proof=await delivery.installedManifest(taskId,user,r.grantId,deviceId,receipt.manifestSha256,trace);
  if(proof?.installationVerified!==true||!manifestMatches(proof.manifest,r,s.task,user,id,deviceId)||proof.manifest.manifestSha256!==receipt.manifestSha256||proof.manifest.downloads.length!==receipt.fileCount)fail('DOWNLOAD_INSTALLATION_REQUIRED',403);
  const current=await selected(taskId,user,id,deviceId);
  trace?.('installation_record_rechecked');
  if(core.effective(current.row)!=='INSTALLED'||!sameGrant(current.row,r)||!manifestMatches(proof.manifest,current.row,current.task,user,id,deviceId)||current.row.installedVerification?.manifestSha256!==receipt.manifestSha256||current.row.installedVerification?.fileCount!==receipt.fileCount)fail('DOWNLOAD_SCOPE_CHANGED');
  return current;
 }
 async function readiness(taskId,user,id,deviceId,trace){
  const {row,task}=await installationProof(taskId,user,id,deviceId,trace);
  // This endpoint is local-use evidence only; never issues an expired file credential.
  return projection(row,{installed:true,reasons:[...(task.currentPublishedReleaseId!==row.binding.releaseId?['DOWNLOAD_RELEASE_NOT_CURRENT']:[])]});
 }
 async function prepareReadiness(taskId,user,id,deviceId,trace){
  const initial=await selected(taskId,user,id,deviceId);
  const {row,task}=initial;
  trace?.('installation_record_loaded');
  if(core.effective(row)!=='INSTALLED'||!hex(row.installedVerification?.manifestSha256))
   fail('DOWNLOAD_INSTALLATION_REQUIRED',403);
  return {
   // An internal baseline for read-only checks. No authorization is derived
   // from it until the complete, live proof succeeds after Manager I/O.
   baseline:projection(row,{installed:true}),
   confirm:async(confirmTrace)=>{
    const current=await installationProof(String(task._id),user,id,deviceId,confirmTrace);
    if(!sameGrant(current.row,row)||
      current.row.installedVerification.manifestSha256!==row.installedVerification.manifestSha256||
      current.row.installedVerification.fileCount!==row.installedVerification.fileCount)
     fail('DOWNLOAD_SCOPE_CHANGED');
    return projection(current.row,{installed:true});
   },
  };
 }
 async function list(taskId,user,deviceId,releaseId){
  const task=await core.access(taskId,user);await core.registered(task,user,deviceId);
  if(releaseId!==undefined&&(typeof releaseId!=='string'||!/^[A-Za-z0-9_-]{1,128}$/.test(releaseId)))fail('DOWNLOAD_RELEASE_INVALID',400);
  const requested=releaseId??task.currentPublishedReleaseId;let source;
  try{source=await core.source(task,requested);}catch(e){
   if(!/^DOWNLOAD_(ARTIFACT_NOT_PUBLISHED|PUBLISHED_SOURCE_REQUIRED|RELEASE_NOT_CURRENT)$/.test(e.message))throw e;
   return {serverId:serverId(),taskId:String(task._id),recipientAccountId:String(user._id),deviceId,releaseId:requested??null,artifactSetId:null,artifactSetDigest:null,artifactStatus:'BLOCKED',reasonCodes:[e.message],modelAccess:{schemaVersion:'1.0.0',state:'PENDING_PRECONDITION',reasonCodes:[e.message]},items:[]};
  }
  const {release,set}=source;
  const rows=await requests.find({...scope(task,user,deviceId),'binding.releaseId':release.releaseId,'binding.artifactSetId':set.artifactSetId,'binding.artifactSetManifestSha256':set.manifestSha256});
  const items=[];
  for(const row of rows){
   if(row.status==='INSTALLED'){try{items.push(await readiness(taskId,user,row._id,deviceId));}catch(e){if(!e.status||e.status>=500)throw e;items.push(projection(row,{reasons:['DOWNLOAD_INSTALLATION_UNVERIFIED']}));}}
   else if(core.effective(row)==='AUTHORIZED'){try{const live=await liveManifest(taskId,user,row._id,deviceId);items.push(projection(live.row,{download:true}));}catch(e){if(!e.status||e.status>=500)throw e;items.push(projection(row,{reasons:['DOWNLOAD_ACCESS_UNAVAILABLE']}));}}
   else items.push(projection(row));
  }
  const fresh=await core.access(taskId,user);await core.registered(fresh,user,deviceId);const check=await core.source(fresh,release.releaseId);
  if(check.set.manifestSha256!==set.manifestSha256)fail('DOWNLOAD_SCOPE_CHANGED');
  return {serverId:serverId(),taskId:String(task._id),recipientAccountId:String(user._id),deviceId,releaseId:release.releaseId,artifactSetId:set.artifactSetId,artifactSetDigest:set.manifestSha256,artifactStatus:'published',reasonCodes:[],modelAccess:{schemaVersion:'1.0.0',state:'NOT_REQUESTED',reasonCodes:[]},items};
 }
 async function progress(taskId,user,id,body,deviceId){
  if(!keys(body,['stage','manifestSha256','completedFiles','totalFiles'])||!['DOWNLOADING','VERIFYING'].includes(body.stage)||!Number.isSafeInteger(body.completedFiles)||body.completedFiles<0)fail('DOWNLOAD_PROGRESS_INVALID',400);
  const {task,row,m}=await liveManifest(taskId,user,id,deviceId);
  if(body.manifestSha256!==m.manifestSha256||body.totalFiles!==m.downloads.length||body.completedFiles>body.totalFiles||(body.stage==='VERIFYING'&&body.completedFiles!==body.totalFiles))fail('DOWNLOAD_PROGRESS_INVALID',400);
  if(row.status==='INSTALLED')return readiness(taskId,user,id,deviceId);
  if(row.transfer?.manifestSha256===m.manifestSha256&&(row.transfer.stage==='VERIFYING'||row.transfer.completedFiles>body.completedFiles))return projection(row,{download:true});
  const updated=await requests.findOneAndUpdate({...scope(task,user,deviceId,id),status:'AUTHORIZED',revision:row.revision,grantId:row.grantId},{$set:{transfer:{...body,deviceId,at:now(),evidence:'device-reported'}},$inc:{revision:1}},{new:true});
  if(!updated)fail('DOWNLOAD_REQUEST_CONFLICT');const live=await liveManifest(taskId,user,id,deviceId);if(!sameGrant(live.row,updated))fail('DOWNLOAD_SCOPE_CHANGED');return projection(live.row,{download:true});
 }
 async function installed(taskId,user,id,body,deviceId){
  if(!keys(body,['manifestSha256','fileCount'])||!hex(body.manifestSha256)||!Number.isSafeInteger(body.fileCount))fail('DOWNLOAD_INSTALL_REPORT_INVALID',400);
  const before=await selected(taskId,user,id,deviceId);
  if(before.row.status==='INSTALLED'){
   if(before.row.installedVerification?.manifestSha256!==body.manifestSha256||before.row.installedVerification.fileCount!==body.fileCount)fail('DOWNLOAD_INSTALL_REPORT_MISMATCH');
   return readiness(taskId,user,id,deviceId);
  }
  const {task,row,m}=await liveManifest(taskId,user,id,deviceId);
  if(body.manifestSha256!==m.manifestSha256||body.fileCount!==m.downloads.length)fail('DOWNLOAD_INSTALL_REPORT_MISMATCH');
  const fresh=await selected(taskId,user,id,deviceId),t=row.transfer,a=fresh.device.installedArtifact;
  if(fresh.row.status!=='AUTHORIZED'||fresh.row.revision!==row.revision||fresh.row.grantId!==row.grantId||core.effective(fresh.row)!=='AUTHORIZED')fail('DOWNLOAD_REQUEST_CONFLICT');
  if(t?.stage!=='VERIFYING'||t.manifestSha256!==m.manifestSha256||t.completedFiles!==m.downloads.length||t.totalFiles!==m.downloads.length||a?.deliveryReleaseId!==row.grantId||a.manifestSha256!==m.manifestSha256)fail('DOWNLOAD_INSTALLATION_EVIDENCE_REQUIRED',403);
  const at=now();if(new Date(row.grantExpiresAt).getTime()<=at.getTime())fail('DOWNLOAD_NOT_AUTHORIZED',403);
  const result=await requests.findOneAndUpdate({...scope(task,user,deviceId,id),status:'AUTHORIZED',revision:row.revision,grantId:row.grantId},{$set:{status:'INSTALLED',installedVerification:{manifestSha256:m.manifestSha256,fileCount:body.fileCount,deviceId,at,evidence:'device-reported'}},$inc:{revision:1},$push:{audit:{action:'installed-device-reported',actorId:String(user._id),at,manifestSha256:m.manifestSha256}}},{new:true});
  if(!result)fail('DOWNLOAD_REQUEST_CONFLICT');return readiness(taskId,user,id,deviceId);
 }
 return {list,manifest:async(...a)=>(await liveManifest(...a)).m,progress,installed,readiness,prepareReadiness};
}
