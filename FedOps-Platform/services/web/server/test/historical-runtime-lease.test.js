import test from 'node:test';import assert from 'node:assert/strict';
import {historicalCampaignRuntimeLease,assertRuntimeRecovery,verifyRuntimeArtifactToken} from '../src/lib/runtimeArtifactToken.js';
import {renewRuntimeCredentials} from '../src/api/taskReleases/taskReleases.ctrl.js';
import TaskRelease from '../src/models/task_release.js';import Model from '../src/models/model_version.js';
import CampaignRun from '../src/models/campaign_run.js';import Allocation from '../src/models/runtime_allocation.js';
import {buildDefaultTaskRuntimeContract,resolveTaskRuntimeContract} from '../src/lib/taskRuntimeContract.js';
function fixture(id='a') {
 const task={_id:id.repeat(24),runtimeKey:'runtime-'+id,registryStatus:'published',currentPublishedReleaseId:'release-new',currentCampaignRunId:'run-'+id,runtimeContract:buildDefaultTaskRuntimeContract({version:'0.19.1'})};
 const model={_id:'b'.repeat(24),taskId:task._id,status:'ready',checksum:'1'.repeat(64),parameterSignatureFingerprint:'2'.repeat(64)};
 const release={taskId:task._id,releaseId:'release-old',modelVersionId:model._id,status:'deprecated',publishedAt:new Date('2026-01-01'),bundleSha256:'3'.repeat(64)};
 const allocation={allocationId:'allocation-'+id,taskId:task._id,runtimeKey:task.runtimeKey,releaseId:release.releaseId,modelVersionId:model._id,runtimeKind:'python',contractVersion:'maincompat-python/1',state:'ready',bundleSha256:release.bundleSha256,checkpointSha256:model.checksum,parameterSignatureFingerprint:model.parameterSignatureFingerprint,deploymentUid:'uid-'+id,updatedAt:new Date('2026-01-01')};
 const profile=resolveTaskRuntimeContract(task);
 const identity={taskId:task.runtimeKey,releaseId:release.releaseId,allocationId:allocation.allocationId,deploymentUid:allocation.deploymentUid,bundleSha256:release.bundleSha256,checkpointSha256:model.checksum,replicas:1,runtimeProfile:profile.name,sourceRevision:profile.sourceRevision};
 const campaign={...allocation,runId:task.currentCampaignRunId,status:'running',deploymentUid:identity.deploymentUid};
 return {task,model,release,allocation,identity,campaign};
}
test('only an exact active historical Campaign can continue its existing lease',()=>{
 for(const id of ['a','c']) {
  const h=fixture(id);assert.equal(historicalCampaignRuntimeLease(h),true);assertRuntimeRecovery(h);
  const noCampaign={...h,campaign:null};assert.throws(()=>assertRuntimeRecovery(noCampaign),/IDENTITY_MISMATCH/);
  for(const field of ['runId','taskId','releaseId','allocationId','deploymentUid','modelVersionId','bundleSha256','checkpointSha256','parameterSignatureFingerprint','contractVersion']){
   const changed={...h,campaign:{...h.campaign,[field]:'different'}};assert.equal(historicalCampaignRuntimeLease(changed),false,field);assert.throws(()=>assertRuntimeRecovery(changed),/IDENTITY_MISMATCH/);
  }
  for(const status of ['completed','stopped','failed'])assert.equal(historicalCampaignRuntimeLease({...h,campaign:{...h.campaign,status}}),false);
  for(const state of ['stopped','preparing','revoked'])assert.equal(historicalCampaignRuntimeLease({...h,allocation:{...h.allocation,state}}),false);
 }
});
test('worker renewal pins R1 and never mutates it into Current Published R3 or starts a stopped runtime',async t=>{
 const h=fixture();let writes=0;const old={...process.env};Object.assign(process.env,{RUNTIME_ARTIFACT_SECRET:'isolated-runtime-renewal-key',RUNTIME_ARTIFACT_BASE_URL:'http://backend.invalid/fedops/api/task-releases/runtime-artifacts'});
 t.after(()=>{for(const k of Object.keys(process.env))if(!(k in old))delete process.env[k];Object.assign(process.env,old);});
 t.mock.method(TaskRelease,'findOne',q=>({lean:async()=>q.releaseId===h.release.releaseId?h.release:null}));
 t.mock.method(Model,'findOne',()=>({lean:async()=>h.model}));t.mock.method(CampaignRun,'findOne',()=>({lean:async()=>h.campaign}));
 t.mock.method(Allocation,'updateOne',async(q,u)=>{writes++;assert.equal(q.allocationId,h.allocation.allocationId);assert.equal(u.$set.state,'ready');return{modifiedCount:1};});
 const receipt=await renewRuntimeCredentials(h.task,h.allocation,h.identity);const token=new URL(receipt.archive_url).pathname.split('/').at(-2);
 assert.equal(verifyRuntimeArtifactToken(token).releaseId,'release-old');assert.equal(receipt.allocation_id,h.allocation.allocationId);assert.equal(writes,1);
 await assert.rejects(renewRuntimeCredentials(h.task,{...h.allocation,state:'stopped'},h.identity),/HISTORICAL_CAMPAIGN_REQUIRED/);assert.equal(writes,1);
 await assert.rejects(renewRuntimeCredentials(h.task,h.allocation,h.identity,{ownerResume:true}),/IDENTITY_MISMATCH/);assert.equal(writes,1);
});
