import test from 'node:test';
import assert from 'node:assert/strict';
import {beginCampaignRun,stopBoundRuntime} from '../src/api/serverControl/index.js';
import {reportRuntimeCampaign} from '../src/api/taskReleases/taskReleases.ctrl.js';
import {managerHttp} from '../src/integrations/managerControl.js';
import Task from '../src/models/task.js';
import TaskRelease from '../src/models/task_release.js';
import ModelVersion from '../src/models/model_version.js';
import CampaignRun from '../src/models/campaign_run.js';
import RuntimeAllocation from '../src/models/runtime_allocation.js';
import {buildDefaultTaskRuntimeContract,resolveTaskRuntimeContract} from '../src/lib/taskRuntimeContract.js';
import {createRuntimeArtifactToken} from '../src/lib/runtimeArtifactToken.js';

const fixture = (suffix='a') => {
 const task={_id:suffix.repeat(24),runtimeKey:'python-'+suffix,currentPublishedReleaseId:'release-'+suffix,
  currentCampaignRunId:'old-run-'+suffix,runtimeContract:buildDefaultTaskRuntimeContract({version:'0.19.1'})};
 const profile=resolveTaskRuntimeContract(task);
 const source={releaseId:task.currentPublishedReleaseId,modelVersionId:'c'.repeat(24),bundleSha256:'1'.repeat(64)};
 const model={_id:source.modelVersionId,checksum:'2'.repeat(64),parameterSignatureFingerprint:'abi-'+suffix};
 const allocation={taskId:task._id,releaseId:source.releaseId,runtimeKey:task.runtimeKey,runtimeKind:'python',
  allocationId:'allocation-'+suffix,contractVersion:'main-python-legacy',deploymentUid:'uid-'+suffix,
  modelVersionId:model._id,bundleSha256:source.bundleSha256,checkpointSha256:model.checksum,
  parameterSignatureFingerprint:model.parameterSignatureFingerprint,state:'ready',expiresAt:new Date(Date.now()+60000),save:async()=>{}};
 const identity={taskId:task.runtimeKey,releaseId:source.releaseId,deploymentUid:allocation.deploymentUid,
  allocationId:allocation.allocationId,contractVersion:allocation.contractVersion,bundleSha256:source.bundleSha256,
  checkpointSha256:model.checksum,runtimeProfile:profile.name,sourceRevision:profile.sourceRevision,
  replicas:1,readyReplicas:1,campaignRunId:task.currentCampaignRunId,campaignState:'completed',campaignEndedAt:new Date().toISOString()};
 const run={_id:'d'.repeat(24),taskId:task._id,runId:task.currentCampaignRunId,releaseId:source.releaseId,
  deploymentUid:identity.deploymentUid,allocationId:allocation.allocationId,contractVersion:allocation.contractVersion,status:'running'};
 return {task,source,model,allocation,identity,run};
};

test('Main next Campaign works for two Tasks after completed/stopped/failed without visiting Participation',async t=>{
 let row,projections=[],starts=[];
 t.mock.method(managerHttp,'get',async()=>({data:row.identity}));
 t.mock.method(managerHttp,'post',async(url,body)=>{assert.match(url,/\/FLSe\/BeginCampaign\/python-[ab]$/);starts.push(body);return {data:{}};});
 t.mock.method(TaskRelease,'findOne',()=>({lean:async()=>row.source}));
 t.mock.method(ModelVersion,'findOne',q=>q.role?{sort(){return this;},select(){return this;},lean:async()=>null}:{lean:async()=>row.model});
 t.mock.method(RuntimeAllocation,'findOne',()=>({sort:async()=>row.allocation}));
 t.mock.method(Task.db,'collection',()=>({findOne:async()=>({gl_model_v:3})}));
 t.mock.method(CampaignRun,'findOne',()=>({lean:async()=>row.run}));
 t.mock.method(CampaignRun,'updateOne',async(q,u)=>{if(q.status){assert.equal(q.allocationId,row.allocation.allocationId);projections.push(u.$set.status);}return {modifiedCount:1};});
 t.mock.method(CampaignRun,'create',async values=>({_id:'e'.repeat(24),...values}));
 t.mock.method(Task,'updateOne',async()=>({modifiedCount:1}));
 for(const suffix of ['a','b'])for(const state of ['completed','stopped','failed']){
  row=fixture(suffix);row.identity.campaignState=state;
  const result=await beginCampaignRun(row.task,row.source.releaseId,{rounds:2,clientsPerRound:2,strategy:{name:'FedAvg',parameters:{}}});
  assert.notEqual(result.runId,row.run.runId);assert.equal(result.targetGlobalModelVersion,4);
  assert.equal(result.alreadyStarted,undefined);assert.equal(projections.at(-1),state);
  assert.equal(starts.at(-1).allocationId,row.allocation.allocationId);
 }
 assert.equal(starts.length,6);
 for(const change of [{deploymentUid:'foreign'},{allocationId:'foreign'},{campaignRunId:'foreign'},{campaignEndedAt:null}]){
  row=fixture();Object.assign(row.identity,change);
  await assert.rejects(()=>beginCampaignRun(row.task,row.source.releaseId,{}),/ACTIVE_CAMPAIGN_REQUIRES_STOP/);
 }
 row=fixture();row.run.status='stopping';await assert.rejects(()=>beginCampaignRun(row.task,row.source.releaseId,{}),/ACTIVE_CAMPAIGN_REQUIRES_STOP/);
 row=fixture();row.run.contractVersion='maincompat-python/1';row.identity.contractVersion='maincompat-python/1';
 await assert.rejects(()=>beginCampaignRun(row.task,row.source.releaseId,{}),/ACTIVE_CAMPAIGN_REQUIRES_STOP/);
 assert.equal(starts.length,6);assert.equal(projections.length,6);
 // Modern failed/stopped observations are safe to project, but never completed.
 for(const state of ['failed','stopped']){
  row=fixture();row.run.contractVersion='maincompat-python/1';row.identity.contractVersion='maincompat-python/1';
  row.allocation.contractVersion='maincompat-python/1';row.identity.campaignState=state;
  const next=await beginCampaignRun(row.task,row.source.releaseId,{});
  assert.notEqual(next.runId,row.run.runId);assert.equal(projections.at(-1),state);
 }
 row=fixture();row.identity.campaignState='running';assert.equal((await beginCampaignRun(row.task,row.source.releaseId,{})).alreadyStarted,true);
 row.identity.campaignState='starting';await assert.rejects(()=>beginCampaignRun(row.task,row.source.releaseId,{}),/ACTIVE_CAMPAIGN_REQUIRES_STOP/);
});

test('Python training failure terminates only its Run and never revokes an authenticated Runtime lease',async t=>{
 const row=fixture();process.env.RUNTIME_ARTIFACT_SECRET='p1-test-only';
 t.mock.method(Task,'findById',()=>({lean:async()=>row.task}));
 t.mock.method(TaskRelease,'findOne',()=>({lean:async()=>row.source}));
 t.mock.method(ModelVersion,'findOne',()=>({lean:async()=>row.model}));
 t.mock.method(RuntimeAllocation,'findOne',()=>({lean:async()=>row.allocation}));
 const revoked=t.mock.method(RuntimeAllocation,'updateOne',async()=>assert.fail('training failure must not revoke allocation'));
 t.mock.method(CampaignRun,'findOne',async()=>row.run);
 const updates=[];t.mock.method(CampaignRun,'updateOne',async(q,u)=>{assert.equal(q._id,row.run._id);updates.push(u.$set);return {modifiedCount:1};});
 const token=createRuntimeArtifactToken({taskId:row.task._id,releaseId:row.source.releaseId,modelVersionId:row.model._id,allocationId:row.allocation.allocationId},60);
 const ctx={params:{token},request:{body:{runId:row.run.runId,status:'failed',error:'TrainingError'}},throw:(status,message)=>{throw Object.assign(Error(message),{status});}};
 await reportRuntimeCampaign(ctx);assert.equal(ctx.body.status,'failed');assert.equal(updates[0].status,'failed');assert.equal(revoked.mock.callCount(),0);
 RuntimeAllocation.findOne=()=>({lean:async()=>null});
 await assert.rejects(()=>reportRuntimeCampaign(ctx),/RUNTIME_ALLOCATION_EXPIRED_OR_REVOKED/);
});

test('Stop after observed Main completion preserves completed history without pausing Runtime',async t=>{
 const row=fixture();
 t.mock.method(managerHttp,'get',async()=>({data:row.identity}));
 t.mock.method(CampaignRun,'findOne',async()=>new CampaignRun(row.run));
 t.mock.method(CampaignRun,'updateOne',async(q,u)=>{
  if(typeof q.status==='string'){assert.equal(q.status,'running');row.run.status=u.$set.status;return {modifiedCount:1};}
  assert.ok(!q.status.$in.includes('completed'));return {modifiedCount:0};
 });
 t.mock.method(managerHttp,'post',async(url,body)=>{assert.match(url,/\/stop$/);assert.equal(body.pause,false);assert.equal(body.runId,row.run.runId);return {data:{stopped:true}};});
 t.mock.method(RuntimeAllocation,'updateMany',async()=>assert.fail('Campaign Stop must not revoke the lease'));
 assert.equal((await stopBoundRuntime(row.task)).stopped,true);assert.equal(row.run.status,'completed');
});
