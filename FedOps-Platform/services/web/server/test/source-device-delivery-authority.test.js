import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import {fixture,user,participant,deviceId} from './fixtures/device-access-h10-fixture.mjs';
import {manifestDigest} from '../src/services/platformArtifactSets.js';
import Koa from 'koa';
import Router from 'koa-router';
import {makeDeviceDownloadRequestsController} from '../src/api/taskReleases/deviceDownloadRequests.ctrl.js';

test('cross Authority scoped Manifest HTTP readback binds the grant and rejects authorization changes', async () => {
  const h=fixture({crossAuthority:true});
  const grant=await h.create();
  const {requestId}=grant;
  const read=(actor=participant,device=deviceId)=>h.api.manifest(h.task._id,user(actor),requestId,device);
  const app=new Koa();
  app.use(async (ctx,next)=>{
    if(ctx.get('Authorization')!=='Bearer fixture-session'){ctx.status=401;return;}
    ctx.state.user=user(participant);
    await next();
  });
  const route='/fedops/api/task-releases/tasks/:taskId/model-access/:requestId/manifest';
  const router=new Router();
  router.get(route,makeDeviceDownloadRequestsController(h.api).manifest);
  app.use(router.routes());
  const server=app.listen(0,'127.0.0.1');
  await new Promise(resolve=>server.once('listening',resolve));
  try {
    const url='http://127.0.0.1:'+server.address().port+'/fedops/api/task-releases/tasks/'+h.task._id+'/model-access/'+requestId+'/manifest';
    assert.equal((await fetch(url)).status,401);
    const response=await fetch(url,{headers:{Authorization:'Bearer fixture-session','X-FedOps-Device-ID':deviceId}});
    assert.equal(response.status,200);
    const m=await response.json(),proof=m.sourceAuthorityBinding;
    assert.equal(proof.schemaVersion,'1.0.0');
    assert.equal(proof.sourceServerId,m.deviceBundle.provenance.source.serverId);
    assert.equal(proof.deliveryServerId,m.serverId);
    assert.notEqual(proof.sourceServerId,proof.deliveryServerId);
    assert.equal(proof.conversionRunId,m.deviceBundle.provenance.conversionRunId);
    for(const key of ['deliveryReleaseId','recipientAccountId','deviceId','taskId','releaseId','revision',
      'sourceIdentityDigest','snapshotDigest','artifactSetId','artifactSetManifestSha256','requestId','requestAttempt','grantExpiresAt'])
      assert.deepEqual(proof[key],m[key],key);
    const {manifestSha256,...unsigned}=m;
    assert.equal(manifestDigest(unsigned),manifestSha256);
    assert.deepEqual(await read(),m);
    assert.equal(m.executionAuthorized,false);
    await assert.rejects(read('e'.repeat(24)),error=>error.status===403);
    await assert.rejects(read(participant,'device-'+'b'.repeat(64)),error=>error.status===403);
    
    h.denyAuthority();
    await assert.rejects(read(),/DELIVERY_SOURCE_AUTHORITY_MISMATCH/);
  } finally {await new Promise(resolve=>server.close(resolve));}
});

test('expired or revoked cross Authority grant cannot return a proof', async()=>{
  for(const mode of ['expiry','revoke']){
    const h=fixture({crossAuthority:true}),r=await h.create();
    if(mode==='expiry')h.tick(3600001);
    else h.requests.rows.get(r.requestId).status='REVOKED';
    await assert.rejects(h.api.manifest(h.task._id,user(participant),r.requestId,deviceId),error=>error.status===403);
  }
});

test('same delivery contract across three structurally distinct model fixtures',async()=>{
 const manifests=[];
 for (const variant of [0,1,2]) {
  const h=fixture({crossAuthority:true,variant}),r=await h.create();
  const m=await h.api.manifest(h.task._id,user(participant),r.requestId,deviceId);
  assert.equal(m.sourceAuthorityBinding.taskId,h.task._id);
  manifests.push(m);
 }
 assert.equal(new Set(manifests.map(m=>m.taskId)).size,3);
 assert.equal(new Set(manifests.map(m=>JSON.stringify(m.deviceBundle.modelContract.parameters))).size,3);
 if(process.env.H11_AUTHORITY_FIXTURE_OUTPUT)fs.writeFileSync(process.env.H11_AUTHORITY_FIXTURE_OUTPUT,JSON.stringify(manifests));
});
