import test from 'node:test';
import assert from 'node:assert/strict';
import Koa from 'koa';
import router from '../src/api/serverControl/index.js';
import {managerHttp} from '../src/integrations/managerControl.js';
import Task from '../src/models/task.js';
import Release from '../src/models/task_release.js';
import Model from '../src/models/model_version.js';
import Allocation from '../src/models/runtime_allocation.js';
import {buildDefaultTaskRuntimeContract,resolveTaskRuntimeContract} from '../src/lib/taskRuntimeContract.js';

process.env.RUNTIME_ARTIFACT_SECRET='isolated-reconcile-test-only';
process.env.RUNTIME_ARTIFACT_BASE_URL='http://artifacts.invalid/runtime-artifacts';

test('actual Reconcile HTTP route authenticates Owner, preserves old Allocation, and readbacks or blocks repeat',async()=>{
 const task={_id:'a'.repeat(24),ownerId:'b'.repeat(24),runtimeKey:'independent-runtime',title:'independent-runtime',
  registryStatus:'published',currentPublishedReleaseId:'release-new',runtimeContract:buildDefaultTaskRuntimeContract({version:'0.20.0'})};
 const profile=resolveTaskRuntimeContract(task);
 const release={releaseId:'release-new',status:'published',modelVersionId:'c'.repeat(24),bundleSha256:'1'.repeat(64)};
 const model={_id:release.modelVersionId,status:'ready',checksum:'2'.repeat(64),parameterSignatureFingerprint:'params'};
 let identity={taskId:task.runtimeKey,releaseId:'release-old',allocationId:'allocation-old',deploymentUid:'uid',
  runtimeProfile:profile.name,sourceRevision:profile.sourceRevision,replicas:0,readyReplicas:0};
 const old={allocationId:'allocation-old',releaseId:'release-old',state:'stopped'};
 const allocations=[old];
 let locked=false,postCount=0,loseResponse=false;
 const changes=[];
 const mock=(object,key,fn)=>{changes.push([object,key,object[key]]);object[key]=fn;};
 const lean=value=>({lean:async()=>value});
 mock(Task,'findBytitle',async()=>task);
 mock(Task,'updateOne',async(q,u)=>{
  if(u.$unset){locked=false;return {modifiedCount:1};}
  if(locked)return {modifiedCount:0};
  locked=true;return {modifiedCount:1};
 });
 mock(Release,'findOne',()=>lean(release));
 mock(Model,'findOne',()=>lean(model));
 mock(Allocation,'findOne',q=>lean(allocations.find(a=>q.allocationId?a.allocationId===q.allocationId:
  a.releaseId===q.releaseId&&a.state===q.state)));
 mock(Allocation,'create',async a=>{a.state='preparing';allocations.push(a);return a;});
 mock(Allocation,'updateMany',async()=>({modifiedCount:0}));
 mock(Allocation,'updateOne',async(q,u)=>{
  const a=allocations.find(x=>x.allocationId===q.allocationId);assert.ok(a);
  Object.assign(a,u.$set);return {modifiedCount:1};
 });
 mock(managerHttp,'get',async()=>({data:{...identity}}));
 mock(managerHttp,'post',async(url,body)=>{
  assert.equal(body.deploymentUid,'uid');assert.equal(body.releaseId,'release-old');
  if(url.endsWith('/stop'))return {data:{stopped:true}};
  assert.match(url,/\/reconcile$/);postCount++;
  assert.equal(body.runtimeRelease.release_id,release.releaseId);
  assert.equal(body.runtimeRelease.archive_sha256,release.bundleSha256);
  if(loseResponse)throw Object.assign(Error('response unknown'),{status:503});
  identity={...identity,releaseId:release.releaseId,allocationId:body.runtimeRelease.allocation_id,
   credentialAllocationId:body.runtimeRelease.allocation_id,bundleSha256:release.bundleSha256,checkpointSha256:model.checksum,replicas:1,readyReplicas:0};
  return {data:{state:'preparing',deploymentUid:'uid'}};
 });
 const app=new Koa();
 app.use(async(ctx,next)=>{if(ctx.get('x-fixture-role'))ctx.state.user={_id:ctx.get('x-fixture-role')==='owner'?task.ownerId:'f'.repeat(24)};await next();});
 app.use(router.routes());
 const server=app.listen(0,'127.0.0.1');await new Promise(resolve=>server.once('listening',resolve));
 const call=role=>fetch('http://127.0.0.1:'+server.address().port+'/reconcile-runtime/'+task.runtimeKey,
  {method:'POST',headers:role?{'x-fixture-role':role}:{}});
 try {
  assert.equal((await call()).status,401);
  assert.equal((await call('participant')).status,403);
  assert.equal(allocations.length,1);
  assert.equal((await call('owner')).status,200);
  const retry=await call('owner');assert.equal(retry.status,200);assert.equal((await retry.json()).idempotent,true);
  assert.equal(allocations.length,2);assert.equal(postCount,1);
  assert.deepEqual(old,{allocationId:'allocation-old',releaseId:'release-old',state:'stopped'});
  // A later independent revision encounters an unknown Controller response.
  task.currentPublishedReleaseId=release.releaseId='release-third';
  identity={...identity,releaseId:'release-old'};
  loseResponse=true;
  assert.equal((await call('owner')).status,503);
  const uncertain=await call('owner');assert.equal(uncertain.status,409);
  assert.match((await uncertain.json()).error,/RUNTIME_RECONCILE_OUTCOME_UNKNOWN/);
  assert.equal(allocations.length,3);assert.equal(postCount,2);
 } finally {
  await new Promise(resolve=>server.close(resolve));
  for(const [object,key,fn] of changes.reverse())object[key]=fn;
 }
});
