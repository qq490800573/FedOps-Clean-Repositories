import test from 'node:test';import assert from 'node:assert/strict';
import {fixture,user,participant,other,deviceId} from './fixtures/device-access-h10-fixture.mjs';
test('Approved Participant gets exact self-device download without human approval; repeat is idempotent',async()=>{
 const h=fixture();const r=await h.create();assert.equal(r.status,'AUTHORIZED');assert.equal(h.deliveries.rows.size,1);
 assert.equal((await h.create()).requestId,r.requestId);
 const row=h.requests.rows.get(r.requestId);assert.ok(row.audit.some(x=>x.action==='task-authorized-download'));assert.ok(!row.audit.some(x=>x.action==='approved-download'));
 const m=await h.api.manifest(h.task._id,user(participant),r.requestId,deviceId);assert.equal(m.recipientAccountId,participant);assert.equal(m.executionAuthorized,false);
});
test('wrong account/device, revoked membership and unsupported/not-published artifacts fail',async()=>{
 for(const mode of ['account','device','revoked','artifact','abi']){
  const h=fixture();if(mode==='device')h.devices.rows.get(deviceId).status='revoked';if(mode==='revoked')h.deny();if(mode==='artifact')h.set.status='ready';if(mode==='abi')h.body.runtime.applicationAbi='0.0.1';
  await assert.rejects(h.api.request(h.task._id,user(mode==='account'?other:participant),h.body));assert.equal(h.deliveries.rows.size,0);
 }
});
test('issued grant cannot outlive current task/account/device/source checks',async()=>{
 const h=fixture();const r=await h.create();h.deny();await assert.rejects(h.api.manifest(h.task._id,user(participant),r.requestId,deviceId));
});

test('ordinary Approved Participant needs no Developer/Publisher role or second approval',async()=>{
 const h=fixture({developer:false});const r=await h.create();assert.equal(r.status,'AUTHORIZED');
 const m=await h.api.manifest(h.task._id,user(participant),r.requestId,deviceId);assert.equal(m.executionAuthorized,false);
 const state=await h.api.readiness(h.task._id,user(participant),r.requestId,deviceId);
 assert.equal(state.modelAccess.approvalStatus,'APPROVED');h.deny();await assert.rejects(h.api.manifest(h.task._id,user(participant),r.requestId,deviceId));
});

test('explicit historical release is delivered without substituting Current Published',async()=>{
 const h=fixture({developer:false});h.release.publishedAt=new Date('2029-01-01');h.release.status='deprecated';
 h.task.currentPublishedReleaseId='release-new';h.body.releaseId=h.release.releaseId;
 const r=await h.create();assert.equal(r.binding.releaseId,h.release.releaseId);
 const m=await h.api.manifest(h.task._id,user(participant),r.requestId,deviceId);
 assert.equal(m.releaseId,h.release.releaseId);assert.notEqual(m.releaseId,h.task.currentPublishedReleaseId);
});
test('retry cannot revive an explicitly revoked or rejected request',async()=>{
 for(const status of ['REVOKED','REJECTED']){const h=fixture();const r=await h.create();
 h.requests.rows.get(r.requestId).status=status;const before=h.requests.rows.get(r.requestId).revision;
 const result=await h.api.request(h.task._id,user(participant),{...h.body,retry:true});
 assert.equal(result.status,status);assert.equal(h.requests.rows.get(r.requestId).revision,before);}
});
