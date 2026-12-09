import {inspectEvidenceChain} from './integrateEvidence.mjs';
import {registryProviders} from './platformRegistryAdapter.mjs';
import {makeManagerEvidenceClient} from './managerEvidenceClient.mjs';
const require=(ok,code)=>{if(!ok)throw Error(code)};
const same=(a,b)=>String(a)===String(b);
const pick=(obj,keys)=>Object.fromEntries(keys.map(k=>[k,obj[k]]));
const taskFields=['runtimeKey','title','currentCampaignRunId','currentPublishedReleaseId','registryStatus','status'];
const runFields=['runtimeKey','runId','releaseId','status','allocationId','baseGlobalModelVersion','targetGlobalModelVersion','startedAt','endedAt'];
const releaseFields=['releaseId','revision','baseline','status','bundleSha256','manifestSha256','files'];
const modelFields=['status','role','format','checksum','parameterSignatureFingerprint'];
export function makeLegacyRuntimeProvider({Task,CampaignRun,TaskRelease,ModelVersion,permissions,s3,bucket,baseUrl,secret,fetchImpl=fetch,managerGet,now=Date.now}) {
 const registry=registryProviders({ModelVersion,s3,bucket});
 const manager=makeManagerEvidenceClient({baseUrl,secret,fetchImpl});
 async function readSnapshot({taskId,user,runId,releaseId}) {
  require(/^[a-f0-9]{24}$/.test(taskId)&&user?._id,'RUNTIME_SCOPE_INVALID');
  const task=await Task.findById(taskId).lean();
  require(task&&same(task._id,taskId)&&task.registryStatus==='published'&&task.currentCampaignRunId===runId&&task.currentPublishedReleaseId===releaseId,'RUNTIME_TASK_CHANGED');
  const perm=await permissions(user,task);require((perm.isOwner||perm.isParticipant)&&perm.canDevelop===true,'RUNTIME_PERMISSION_REVOKED');
  const key=task.runtimeKey||task.title;require(typeof key==='string'&&/^[a-z0-9][a-z0-9-]{0,47}$/.test(key),'RUNTIME_KEY_INVALID');
  const matches=await Task.find({$or:[{runtimeKey:key},{title:key,runtimeKey:{$in:[null,'']}}]}).limit(2).lean().exec();
  require(matches.length===1&&same(matches[0]._id,taskId),'RUNTIME_KEY_NOT_UNIQUE');
  const run=await CampaignRun.findOne({taskId:task._id,runId}).lean();
  require(run&&same(run.taskId,taskId)&&run.runId===runId&&run.releaseId===releaseId&&run.runtimeKey===key&&run.status==='running'&&run.endedAt==null&&run.allocationId==null,'RUNTIME_CAMPAIGN_CHANGED');
  const published=await TaskRelease.findOne({taskId:task._id,releaseId,status:'published'}).lean();
  require(published&&same(published.taskId,taskId)&&published.releaseId===releaseId&&!published.withdrawnAt&&!published.publicationPreparedBy,'RUNTIME_RELEASE_CHANGED');
  const initial=await ModelVersion.findOne({_id:published.modelVersionId,taskId:task._id,role:'initial',status:'ready'}).lean();
  require(initial&&same(initial.taskId,taskId)&&same(initial._id,published.modelVersionId),'RUNTIME_INITIAL_MODEL_CHANGED');
  const {processObservation,loadedEvidence}=await manager({taskId,runtimeKey:key,runId});
  const deployedStatus=processObservation.deployedReleaseId===releaseId?'published':'deprecated';
  const deployed=await TaskRelease.findOne({taskId:task._id,releaseId:processObservation.deployedReleaseId,status:deployedStatus}).lean();
  require(deployed&&same(deployed.taskId,taskId)&&deployed.releaseId===processObservation.deployedReleaseId&&deployed.status===deployedStatus&&!deployed.withdrawnAt&&!deployed.publicationPreparedBy,'RUNTIME_DEPLOYED_RELEASE_UNKNOWN');
  const [connection,ready,summary]=await Promise.all(['getConnectionInfo','CheckServerReady','GetTaskSummary'].map(op=>managerGet(op,key)));
  const release=r=>({...pick(r,releaseFields),taskId:String(r.taskId),modelVersionId:String(r.modelVersionId)});
  return {task:{...pick(task,taskFields),_id:taskId},run:{...pick(run,runFields),taskId:String(run.taskId)},published:release(published),deployed:release(deployed),initialModel:{...pick(initial,modelFields),_id:String(initial._id),taskId:String(initial.taskId)},connection:pick(connection,['status','port']),ready:pick(ready,['ready']),summary:{fl_server_info:pick(summary.fl_server_info,['campaign_run_id','campaign_status','ready','base_global_model_version','target_global_model_version','model_version'])},processObservation,loadedEvidence};
 }
 return scope=>inspectEvidenceChain(scope,{...registry,readSnapshot},now);
}
