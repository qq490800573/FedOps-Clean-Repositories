import test from 'node:test';
import {createHmac} from 'node:crypto';
import assert from 'node:assert/strict';
import {createRuntimeArtifactToken,verifyRuntimeArtifactToken,assertRuntimeRecovery} from '../src/lib/runtimeArtifactToken.js';
import {renewRuntimeCredentials,runtimeArtifactSelection,refreshRuntimeCredentials} from '../src/api/taskReleases/taskReleases.ctrl.js';
import Task from '../src/models/task.js';
import TaskRelease from '../src/models/task_release.js';
import ModelVersion from '../src/models/model_version.js';
import RuntimeAllocation from '../src/models/runtime_allocation.js';
import {resolveTaskRuntimeContract} from '../src/lib/taskRuntimeContract.js';

const task={_id:'a'.repeat(24),runtimeKey:'generic-task',registryStatus:'published',currentPublishedReleaseId:'release-a'};
const release={releaseId:'release-a',modelVersionId:'b'.repeat(24),bundleSha256:'1'.repeat(64),status:'published'};
const model={_id:'b'.repeat(24),checksum:'2'.repeat(64),parameterSignatureFingerprint:'params',status:'ready'};
const allocation={allocationId:'allocation-a',taskId:task._id,runtimeKey:'generic-task',runtimeKind:'python',
 contractVersion:'maincompat-python/1',releaseId:'release-a',modelVersionId:model._id,bundleSha256:release.bundleSha256,
 checkpointSha256:model.checksum,parameterSignatureFingerprint:'params',deploymentUid:'uid-a',state:'stopped',updatedAt:new Date(0)};
const profile=resolveTaskRuntimeContract(task);
const identity={taskId:'generic-task',deploymentUid:'uid-a',releaseId:'release-a',allocationId:'allocation-a',
 bundleSha256:release.bundleSha256,checkpointSha256:model.checksum,runtimeProfile:profile.name,sourceRevision:profile.sourceRevision,replicas:0};
const valid=()=>structuredClone({task,release,model,allocation,identity});

process.env.RUNTIME_ARTIFACT_SECRET='mock-runtime-key';
process.env.RUNTIME_ARTIFACT_BASE_URL='http://artifacts.invalid/fedops/api/task-releases/runtime-artifacts';

test('expired token stays rejected; fresh allocation token remains bounded',()=>{
 const old=Date.now;Date.now=()=>1000000;
 const token=createRuntimeArtifactToken({taskId:task._id,releaseId:'release-a',modelVersionId:model._id,allocationId:'allocation-a'},60);
 assert.equal(verifyRuntimeArtifactToken(token).version,3);
 Date.now=()=>1061000;assert.throws(()=>verifyRuntimeArtifactToken(token),/Expired/);Date.now=old;
});

test('recovery rejects foreign Release Allocation UID checksum ABI and revoked state',()=>{
 for(const [part,key,value] of [['identity','allocationId','foreign'],['identity','deploymentUid','foreign'],
 ['identity','releaseId','foreign'],['allocation','state','revoked'],['model','checksum','bad'],
 ['allocation','parameterSignatureFingerprint','other']]){
  const input=valid();input[part][key]=value;assert.throws(()=>assertRuntimeRecovery(input),/MISMATCH/);
 }
 assert.equal(assertRuntimeRecovery(valid()),true);
});

test('legitimate historical Runtime remains recoverable after publishing a newer Release',()=>{
  const input=valid();
  input.task.currentPublishedReleaseId='release-b';
  input.release.status='deprecated';
  input.release.publishedAt=new Date('2026-11-01T00:00:00Z');

  assert.equal(assertRuntimeRecovery(input),true);

  delete input.release.publishedAt;
  assert.throws(()=>assertRuntimeRecovery(input),/MISMATCH/);

  input.release.publishedAt=new Date('2026-11-01T00:00:00Z');
  input.release.withdrawnAt=new Date();
  assert.throws(()=>assertRuntimeRecovery(input),/MISMATCH/);
});

test('historical Runtime still rejects revoked allocation and mismatched identity',()=>{
  const input=valid();
  input.task.currentPublishedReleaseId='release-b';
  input.release.status='deprecated';
  input.release.publishedAt=new Date('2026-11-01T00:00:00Z');

  for(const [section,key,value] of [
    ['allocation','state','revoked'],
    ['allocation','releaseId','release-b'],
    ['identity','releaseId','release-b'],
    ['identity','deploymentUid','other-uid'],
    ['allocation','bundleSha256','0'.repeat(64)],
    ['model','checksum','0'.repeat(64)]
  ]){
    const candidate=structuredClone(input);
    candidate[section][key]=value;
    assert.throws(()=>assertRuntimeRecovery(candidate),/MISMATCH/);
  }
});

test('owner Resume renews the same stopped allocation before Bootstrap with CAS',async()=>{
 const original={release:TaskRelease.findOne,model:ModelVersion.findOne,update:RuntimeAllocation.updateOne};
 try{
  TaskRelease.findOne=()=>({lean:async()=>release});ModelVersion.findOne=()=>({lean:async()=>model});
  let writes=0;RuntimeAllocation.updateOne=async(q,u)=>{assert.equal(q.state,'stopped');assert.equal(q.allocationId,'allocation-a');assert.equal(u.$set.deploymentUid,'uid-a');writes++;return {modifiedCount:1};};
  const renewed=await renewRuntimeCredentials(task,allocation,identity,{ownerResume:true});
  const token=renewed.archive_url.split('/').at(-2);const claims=verifyRuntimeArtifactToken(token);
  assert.equal(claims.allocationId,'allocation-a');assert.equal(claims.releaseId,'release-a');
  assert.equal(renewed.archive_sha256,release.bundleSha256);assert.ok(claims.expiresAt);assert.equal(writes,1);
  await assert.rejects(()=>renewRuntimeCredentials(task,allocation,identity),/NOT_AUTHORIZED/);
  RuntimeAllocation.updateOne=async()=>({modifiedCount:0});
  await assert.rejects(()=>renewRuntimeCredentials(task,allocation,identity,{ownerResume:true}),/CAS_CONFLICT/);
 }finally{TaskRelease.findOne=original.release;ModelVersion.findOne=original.model;RuntimeAllocation.updateOne=original.update;}
});

test('a signed valid token cannot download a stopped allocation',async()=>{
 const original={find:Task.findById,allocation:RuntimeAllocation.findOne};
 try{
  Task.findById=()=>({lean:async()=>task});RuntimeAllocation.findOne=q=>{assert.deepEqual(q.state.$in,['preparing','ready']);return {lean:async()=>null};};
  const token=createRuntimeArtifactToken({taskId:task._id,releaseId:'release-a',modelVersionId:model._id,allocationId:'allocation-a'});
  await assert.rejects(()=>runtimeArtifactSelection({params:{token},throw:(code,message)=>{const e=new Error(message);e.status=code;throw e;}}),/RUNTIME_ALLOCATION_EXPIRED_OR_REVOKED/);
 }finally{Task.findById=original.find;RuntimeAllocation.findOne=original.allocation;}
});

test('refresh never accepts a caller without controller authentication',async()=>{
 process.env.FEDOPS_CONTROL_SECRET='control-test';
 await assert.rejects(()=>refreshRuntimeCredentials({get:()=>'',throw:(status,code)=>{assert.equal(status,403);throw new Error(code);}}),/CONTROL_AUTH_REQUIRED/);
});


test('legacy v2 compatibility is bounded and cannot remain valid forever',()=>{
 const body=Buffer.from(JSON.stringify({version:2,purpose:'published-release-runtime',
 taskId:task._id,releaseId:'release-a',modelVersionId:model._id,issuedAt:Math.floor(Date.now()/1000)-86401})).toString('base64url');
 const signature=createHmac('sha256',process.env.RUNTIME_ARTIFACT_SECRET).update(body).digest('base64url');
 assert.throws(()=>verifyRuntimeArtifactToken(body+'.'+signature),/Expired/);
});


test('valid unexpired allocation credential selects only its exact Release and model',async()=>{
 const before={task:Task.findById,release:TaskRelease.findOne,model:ModelVersion.findOne,allocation:RuntimeAllocation.findOne};
 try {
  Task.findById=()=>({lean:async()=>task});TaskRelease.findOne=q=>{assert.equal(q.releaseId,'release-a');return {lean:async()=>release};};
  ModelVersion.findOne=q=>{assert.equal(q._id,model._id);return {lean:async()=>model};};
  RuntimeAllocation.findOne=q=>{assert.equal(q.allocationId,'allocation-a');return {lean:async()=>({...allocation,state:'ready'})};};
  const token=createRuntimeArtifactToken({taskId:task._id,releaseId:'release-a',modelVersionId:model._id,allocationId:'allocation-a'},60);
  const result=await runtimeArtifactSelection({params:{token},throw:(code,message)=>{throw new Error(message);}});
  assert.equal(result.release.releaseId,'release-a');assert.equal(result.model.checksum,model.checksum);
 }finally{Task.findById=before.task;TaskRelease.findOne=before.release;ModelVersion.findOne=before.model;RuntimeAllocation.findOne=before.allocation;}
});


test('convergence: two Task identities keep distinct Release Model Allocation and expiring credentials',()=>{
 const first=valid(),second=valid();
 second.task._id='c'.repeat(24);second.task.runtimeKey='independent-runtime';second.task.currentPublishedReleaseId='release-b';
 second.release={...second.release,releaseId:'release-b',modelVersionId:'d'.repeat(24),bundleSha256:'3'.repeat(64)};
 second.model={...second.model,_id:'d'.repeat(24),checksum:'4'.repeat(64),parameterSignatureFingerprint:'different-contract'};
 second.allocation={...second.allocation,taskId:second.task._id,runtimeKey:second.task.runtimeKey,
 allocationId:'allocation-b',releaseId:'release-b',modelVersionId:second.model._id,bundleSha256:second.release.bundleSha256,
 checkpointSha256:second.model.checksum,parameterSignatureFingerprint:second.model.parameterSignatureFingerprint,deploymentUid:'uid-b'};
 second.identity={...second.identity,taskId:second.task.runtimeKey,releaseId:'release-b',allocationId:'allocation-b',
 bundleSha256:second.release.bundleSha256,checkpointSha256:second.model.checksum,deploymentUid:'uid-b'};
 for(const row of [first,second]){
  assert.equal(assertRuntimeRecovery(row),true);
  const token=createRuntimeArtifactToken({taskId:row.task._id,releaseId:row.release.releaseId,modelVersionId:row.model._id,allocationId:row.allocation.allocationId},60);
  const claims=verifyRuntimeArtifactToken(token);assert.equal(claims.taskId,row.task._id);assert.equal(claims.modelVersionId,row.model._id);
  assert.equal(claims.allocationId,row.allocation.allocationId);assert.ok(claims.expiresAt>claims.issuedAt);
 }
 assert.throws(()=>assertRuntimeRecovery({...first,allocation:second.allocation}),/MISMATCH/);
 assert.throws(()=>assertRuntimeRecovery({...second,model:first.model}),/MISMATCH/);
 assert.throws(()=>assertRuntimeRecovery({...second,identity:first.identity}),/MISMATCH/);
});

test('convergence: real Participation handler publishes two distinct client manifests without global-host mixing',async()=>{
 const {readParticipationManifest}=await import('../src/api/taskReleases/taskReleases.ctrl.js');
 const {default:axios}=await import('axios');
 const {default:CampaignRun}=await import('../src/models/campaign_run.js');
 const {writeFileSync}=await import('node:fs');
 const rows=['a','c'].map((id,index)=>({
  task:{_id:id.repeat(24),ownerId:'fixture-owner',runtimeKey:'runtime-'+id,registryStatus:'published',currentPublishedReleaseId:'release-'+id,strategy:'FedAvg'},
  release:{taskId:id.repeat(24),releaseId:'release-'+id,revision:1,status:'published',modelVersionId:(index?'d':'b').repeat(24),bundleSha256:(index?'3':'1').repeat(64)},
  model:{_id:(index?'d':'b').repeat(24),checksum:(index?'4':'2').repeat(64),parameterSignatureFingerprint:'contract-'+id,status:'ready',format:'safetensors',version:1},port:30111+index}));
 const before={find:Task.findById,release:TaskRelease.findOne,model:ModelVersion.findOne,get:axios.get,run:CampaignRun.findOne};
 const saved={...process.env};const manifests=[];
 try{
  process.env.FEDOPS_FL_NETWORK_MODE='native-k8s';process.env.FEDOPS_FL_CLIENT_SCOPE='h4-internal';
  process.env.FL_SERVER_MANAGER_PUBLIC_URL='http://manager.fixture.example';process.env.FL_AGGREGATION_PUBLIC_HOST='obsolete-global-host';
   process.env.FL_CLIENT_PERFORMANCE_PUBLIC_URL='http://performance.fixture.example:8001';
  Task.findById=async id=>rows.find(r=>r.task._id===String(id))?.task;
  TaskRelease.findOne=q=>({lean:async()=>rows.find(r=>r.task._id===String(q.taskId))?.release});
  ModelVersion.findOne=q=>({lean:async()=>rows.find(r=>r.model._id===String(q._id))?.model});
  CampaignRun.findOne=()=>{assert.fail('No real or synthetic Campaign should be created/read for these inactive Tasks');};
  axios.get=async url=>{
   const row=rows.find(r=>url.endsWith('/'+r.task.runtimeKey));assert.ok(row);
   return {data:url.includes('getConnectionInfo')?{external_ip:'verified-relay.example',port:row.port,network_scope:'h4-internal'}:
    url.includes('CheckServerReady')?{ready:false}:{fl_server_info:null}};
  };
  for(const row of rows){
   const ctx={params:{taskId:row.task._id},state:{user:{_id:'fixture-owner'}},throw:(code,message)=>{throw new Error(code+':'+message);}};
   await readParticipationManifest(ctx);
   assert.equal(ctx.body.task.taskId,row.task._id);assert.equal(ctx.body.release.releaseId,row.release.releaseId);
   assert.equal(ctx.body.globalModel.sha256,row.model.checksum);assert.equal(ctx.body.globalModel.parameterSignatureFingerprint,row.model.parameterSignatureFingerprint);
   assert.equal(ctx.body.server.aggregationServer,'verified-relay.example:'+row.port);
   assert.equal(ctx.body.server.managerUrl,'http://manager.fixture.example');assert.equal(ctx.body.server.ready,false);
    assert.equal(ctx.body.server.performanceUrl,'http://performance.fixture.example:8001');
   manifests.push(ctx.body);
  }
  if(process.env.CONVERGENCE_CLIENT_FIXTURE)writeFileSync(process.env.CONVERGENCE_CLIENT_FIXTURE,JSON.stringify(manifests));
 }finally{Task.findById=before.find;TaskRelease.findOne=before.release;ModelVersion.findOne=before.model;axios.get=before.get;CampaignRun.findOne=before.run;
  for(const key of Object.keys(process.env))if(!(key in saved))delete process.env[key];Object.assign(process.env,saved);}
});

test('convergence: shared Python Android routes and authorization source remain byte-identical',async t=>{
 if(!process.env.CONVERGENCE_SHARED_BASELINE){t.skip('shared source snapshot required');return;}
 const {readFileSync}=await import('node:fs');const {createHash}=await import('node:crypto');
 const {fileURLToPath}=await import('node:url');const {join}=await import('node:path');
 const root=fileURLToPath(new URL('../../../../',import.meta.url));
 const expected=JSON.parse(readFileSync(process.env.CONVERGENCE_SHARED_BASELINE));
 for(const [path,sha] of Object.entries(expected))assert.equal(createHash('sha256').update(readFileSync(join(root,path))).digest('hex'),sha,path);
});
