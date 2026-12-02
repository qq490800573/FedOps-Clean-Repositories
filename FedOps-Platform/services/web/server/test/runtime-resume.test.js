import test from 'node:test';
import assert from 'node:assert/strict';
import {resumeBoundRuntime} from '../src/api/serverControl/index.js';
import {managerHttp} from '../src/integrations/managerControl.js';
import TaskRelease from '../src/models/task_release.js';
import ModelVersion from '../src/models/model_version.js';
import RuntimeAllocation from '../src/models/runtime_allocation.js';
import CampaignRun from '../src/models/campaign_run.js';
import {buildDefaultTaskRuntimeContract,resolveTaskRuntimeContract} from '../src/lib/taskRuntimeContract.js';

process.env.RUNTIME_ARTIFACT_SECRET='test-only';process.env.RUNTIME_ARTIFACT_BASE_URL='http://artifacts.invalid/runtime-artifacts';
test('owner Resume is idempotent when Ready, refreshes paused identity, and rejects active Campaign or stale allocation',async()=>{
 const task={_id:'a'.repeat(24),runtimeKey:'generic-task',registryStatus:'published',currentPublishedReleaseId:'release-a',runtimeContract:buildDefaultTaskRuntimeContract({version:'0.20.0'})};
 const profile=resolveTaskRuntimeContract(task);
 const release={releaseId:'release-a',modelVersionId:'b'.repeat(24),bundleSha256:'1'.repeat(64),status:'published'};
 const model={_id:'b'.repeat(24),checksum:'2'.repeat(64),parameterSignatureFingerprint:'params',status:'ready'};
 const allocation={allocationId:'allocation-a',taskId:task._id,runtimeKey:'generic-task',runtimeKind:'python',contractVersion:'maincompat-python/1',releaseId:'release-a',modelVersionId:model._id,bundleSha256:release.bundleSha256,checkpointSha256:model.checksum,parameterSignatureFingerprint:'params',deploymentUid:'uid',state:'stopped',updatedAt:new Date(0)};
 const identity={taskId:'generic-task',releaseId:'release-a',bundleSha256:release.bundleSha256,checkpointSha256:model.checksum,deploymentUid:'uid',credentialAllocationId:'allocation-a',runtimeProfile:profile.name,sourceRevision:profile.sourceRevision,replicas:0,readyReplicas:0};
 const before={get:managerHttp.get,post:managerHttp.post,release:TaskRelease.findOne,model:ModelVersion.findOne,allocation:RuntimeAllocation.findOne,update:RuntimeAllocation.updateOne,run:CampaignRun.findOne};
 let writes=0;
 try {
  managerHttp.get=async()=>({data:identity});TaskRelease.findOne=()=>({lean:async()=>release});ModelVersion.findOne=()=>({lean:async()=>model});
  RuntimeAllocation.findOne=q=>{assert.equal(q.allocationId,'allocation-a');return {lean:async()=>allocation};};
  RuntimeAllocation.updateOne=async()=>({modifiedCount:1});
  managerHttp.post=async(url,body)=>{assert.match(url,/generic-task\/resume$/);assert.equal(body.deploymentUid,'uid');assert.equal(body.runtimeRelease.allocation_id,'allocation-a');assert.ok(body.runtimeRelease.archive_url.includes('/archive'));writes++;return {data:{state:'preparing'}};};
  for (const runtimeKey of ['generic-task', 'independent-task']) {
    await assert.rejects(
      resumeBoundRuntime({...task,runtimeKey,currentPublishedReleaseId:'new-release'}, {...identity,taskId:runtimeKey}),
      error=>error.status===409 && /RUNTIME_RELEASE_RECONCILE_REQUIRED/.test(error.message));
    assert.equal(writes,0);
  }
  assert.equal((await resumeBoundRuntime(task)).state,'preparing');assert.equal(writes,1);
  allocation.state='ready';identity.replicas=1;identity.readyReplicas=1;identity.allocationId='allocation-a';assert.equal((await resumeBoundRuntime(task)).idempotent,true);assert.equal(writes,1);
  allocation.releaseId='foreign-release';await assert.rejects(()=>resumeBoundRuntime(task));assert.equal(writes,1);allocation.releaseId='release-a';
  allocation.state='stopped';await assert.rejects(()=>resumeBoundRuntime(task));assert.equal(writes,1);allocation.state='ready';
  identity.replicas=0;identity.readyReplicas=0;task.currentCampaignRunId='old-run';CampaignRun.findOne=()=>({lean:async()=>({status:'stopping'})});
  await assert.rejects(()=>resumeBoundRuntime(task),/ACTIVE_CAMPAIGN_REQUIRES_STOP/);assert.equal(writes,1);
  task.currentCampaignRunId=null;identity.allocationId=null;identity.credentialAllocationId='other';
  await assert.rejects(()=>resumeBoundRuntime(task));assert.equal(writes,1);
 }finally{managerHttp.get=before.get;managerHttp.post=before.post;TaskRelease.findOne=before.release;ModelVersion.findOne=before.model;RuntimeAllocation.findOne=before.allocation;RuntimeAllocation.updateOne=before.update;CampaignRun.findOne=before.run;}
});


test('owner explicitly resumes original R1 allocation after R2 is published',async()=>{
  const task={
    _id:'a'.repeat(24),
    runtimeKey:'generic-task',
    registryStatus:'published',
    currentPublishedReleaseId:'release-b',
    runtimeContract:buildDefaultTaskRuntimeContract({version:'0.20.0'})
  };
  const profile=resolveTaskRuntimeContract(task);
  const release={
    releaseId:'release-a',
    modelVersionId:'b'.repeat(24),
    bundleSha256:'1'.repeat(64),
    status:'deprecated',
    publishedAt:new Date('2026-11-01T00:00:00Z')
  };
  const model={
    _id:'b'.repeat(24),
    checksum:'2'.repeat(64),
    parameterSignatureFingerprint:'params',
    status:'ready'
  };
  const allocation={
    allocationId:'allocation-a',
    taskId:task._id,
    runtimeKey:'generic-task',
    runtimeKind:'python',
    contractVersion:'maincompat-python/1',
    releaseId:'release-a',
    modelVersionId:model._id,
    bundleSha256:release.bundleSha256,
    checkpointSha256:model.checksum,
    parameterSignatureFingerprint:'params',
    deploymentUid:'uid',
    state:'stopped',
    updatedAt:new Date(0)
  };
  const identity={
    taskId:'generic-task',
    releaseId:'release-a',
    bundleSha256:release.bundleSha256,
    checkpointSha256:model.checksum,
    deploymentUid:'uid',
    credentialAllocationId:'allocation-a',
    runtimeProfile:profile.name,
    sourceRevision:profile.sourceRevision,
    replicas:0,
    readyReplicas:0
  };

  const before={
    get:managerHttp.get,
    post:managerHttp.post,
    release:TaskRelease.findOne,
    model:ModelVersion.findOne,
    allocation:RuntimeAllocation.findOne,
    update:RuntimeAllocation.updateOne,
    run:CampaignRun.findOne
  };

  try{
    managerHttp.get=async()=>({data:identity});
    TaskRelease.findOne=()=>({lean:async()=>release});
    ModelVersion.findOne=()=>({lean:async()=>model});
    RuntimeAllocation.findOne=()=>({lean:async()=>allocation});
    RuntimeAllocation.updateOne=async()=>({modifiedCount:1});
    CampaignRun.findOne=()=>({lean:async()=>null});

    let calls=0;

    managerHttp.post=async(url,body)=>{
      calls++;
      assert.match(url,/generic-task\/resume$/);
      assert.equal(body.releaseId,'release-a');
      assert.equal(body.allocationId,'allocation-a');
      assert.equal(body.deploymentUid,'uid');
      assert.equal(body.runtimeRelease.release_id,'release-a');
      assert.equal(body.runtimeRelease.allocation_id,'allocation-a');
      return {data:{state:'preparing'}};
    };

    const result=await resumeBoundRuntime(
      task,
      identity,
      {allowHistoricalRelease:true}
    );

    assert.equal(result.state,'preparing');
    assert.equal(calls,1);

    // Resume must not rewrite the task's Published pointer.
    assert.equal(task.currentPublishedReleaseId,'release-b');

  }finally{
    managerHttp.get=before.get;
    managerHttp.post=before.post;
    TaskRelease.findOne=before.release;
    ModelVersion.findOne=before.model;
    RuntimeAllocation.findOne=before.allocation;
    RuntimeAllocation.updateOne=before.update;
    CampaignRun.findOne=before.run;
  }
});
