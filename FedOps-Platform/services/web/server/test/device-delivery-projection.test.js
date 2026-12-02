import test from 'node:test';import assert from 'node:assert/strict';
import {fixture,user,owner,participant,other,deviceId} from './fixtures/device-access-fixture.mjs';
import {deviceDeliveryProjection} from '../src/services/deviceDeliveryProjection.js';
async function listing(h){return h.api.list(h.task._id,user(participant),deviceId,h.task.currentPublishedReleaseId);}
test('Published release summary is read-only and exact; no Android artifact remains a separate state',async()=>{
 const h=fixture();let p=await listing(h);assert.equal(p.artifact.status,'PUBLISHED');assert.equal(p.artifactSetDigest,h.set.manifestSha256);assert.equal(h.requests.rows.size,0);assert.equal(h.deliveries.rows.size,0);
 h.set.status='ready';p=await listing(h);assert.equal(p.artifact.status,'NOT_PUBLISHED');assert.equal(h.task.registryStatus,'published');
});
test('identity-corrupt artifact cannot be requested or shown as published',async()=>{
 const h=fixture();h.set.manifestSha256='0'.repeat(64);await assert.rejects(h.create(),/IDENTITY_MISMATCH/);assert.equal((await listing(h)).artifact.status,'IDENTITY_MISMATCH');assert.equal(h.requests.rows.size,0);
});
test('release-scoped list never leaks a different release or participant request',async()=>{
 const h=fixture(),r=await h.create();assert.equal((await h.api.list(h.task._id,user(owner),null,'different-release')).items.length,0);assert.equal((await h.api.list(h.task._id,user(other))).items.length,0);await assert.rejects(h.api.list(h.task._id,user(other),deviceId),e=>e.status===403);assert.equal((await listing(h)).items[0].deliveryStatus.releaseId,r.binding.releaseId);
});
test('pending request reuse and repeated authenticated credential refresh create no new approval or grant',async()=>{
 const h=fixture(),r=await h.create();assert.equal((await h.create()).requestId,r.requestId);await h.api.approve(h.task._id,user(owner),r.requestId,{revision:r.revision});const revision=h.requests.rows.get(r.requestId).revision;
 const first=await h.api.manifest(h.task._id,user(participant),r.requestId,deviceId);h.tick(60000);const refreshed=await h.api.manifest(h.task._id,user(participant),r.requestId,deviceId);
 assert.equal(refreshed.manifestSha256,first.manifestSha256);assert.equal(h.requests.rows.get(r.requestId).revision,revision);assert.equal(h.deliveries.rows.size,1);const status=(await listing(h)).items[0].deliveryStatus;assert.equal(status.download.credentialType,'authenticated-manifest');assert.equal(status.download.status,'AVAILABLE');assert.equal(status.preFl.executionReady,false);
 h.tick(3600000);await assert.rejects(h.api.manifest(h.task._id,user(participant),r.requestId,deviceId),e=>e.status===403);assert.equal((await listing(h)).items[0].deliveryStatus.download.status,'NOT_AUTHORIZED');
});
test('changed Artifact digest cannot inherit an Access identity',async()=>{const h=fixture(),r=await h.create();h.set.manifest.artifactSetId+='-changed';await assert.rejects(h.api.approve(h.task._id,user(owner),r.requestId,{revision:r.revision}));assert.equal(h.deliveries.rows.size,0);});
test('self-report does not confer Artifact or Execution readiness; Owner certification is separate',()=>{
 const now=new Date('2030-01-01'),binding={serverId:'s',releaseId:'R',artifactSetId:'A',artifactSetManifestSha256:'digest'};
 const publication={status:'PUBLISHED',sourceReleaseId:'R',artifactSetId:'A',artifactSetDigest:'digest'};
 const row={status:'INSTALLED',expiresAt:'2031-01-01',binding,compatibility:{trainingApiAvailable:true},modelAccess:{approvalStatus:'APPROVED',installedVerification:{status:'INSTALLED_VERIFIED'},executionReadiness:{status:'EXECUTION_READY'}},executionReviews:[]};
 let p=deviceDeliveryProjection(row,publication,{now,manifestAvailable:true});assert.equal(p.preFl.artifactReady,false);assert.equal(p.preFl.executionReady,false);
 row.executionReviews=[{scopeValid:true,status:'reported',deviceCertification:'not-certified',evidence:{checks:{parameterRoundtrip:true,forwardBackward:true,optimizerStep:true,nonzeroUpdate:true,optimizerParity:true}}}];
 p=deviceDeliveryProjection(row,publication,{now,manifestAvailable:true});assert.equal(p.preFl.artifactReady,true);assert.equal(p.preFl.executionReady,false);
 row.executionReviews[0].status='authorized';row.executionReviews[0].deviceCertification='owner-certified';p=deviceDeliveryProjection(row,publication,{now,manifestAvailable:true});assert.equal(p.preFl.executionReady,true);
 row.status='EXPIRED';p=deviceDeliveryProjection(row,publication,{now,manifestAvailable:false});assert.equal(p.installation.status,'VERIFIED');assert.equal(p.preFl.executionReady,false);assert.equal(p.download.status,'NOT_AUTHORIZED');
});
test('device API failure is not converted into missing or published artifact',async()=>{const h=fixture();h.devices.findOne=async()=>{throw Object.assign(Error('DEVICE_REGISTRY_UNAVAILABLE'),{status:503})};await assert.rejects(listing(h),e=>e.status===503);assert.equal(h.task.registryStatus,'published');});
test('readiness endpoint and list share the same exact read-only delivery projection',async()=>{const h=fixture(),r=await h.create();const before=h.requests.rows.get(r.requestId).revision;const a=await h.api.readiness(h.task._id,user(participant),r.requestId,deviceId),b=(await listing(h)).items[0];assert.deepEqual(a.deliveryStatus,b.deliveryStatus);assert.equal(h.requests.rows.get(r.requestId).revision,before);assert.equal(a.deliveryStatus.preFl.executionReady,false);});
test('Pending request TTL is never reported as an Owner Grant expiration',()=>{const p=deviceDeliveryProjection({status:'PENDING',expiresAt:'2031-01-01',binding:{},modelAccess:{approvalStatus:'PENDING'}},{status:'NOT_PUBLISHED'},{now:new Date('2030-01-01')});assert.equal(p.modelAccess.grantExpiresAt,null);assert.equal(p.modelAccess.active,false);assert.equal(p.preFl.executionReady,false);});
test('read-only owner capability is derived from authenticated Task permissions',async()=>{const h=fixture();assert.equal((await h.api.list(h.task._id,user(owner))).canManage,true);assert.equal((await listing(h)).canManage,false);assert.equal(h.requests.rows.size,0);assert.equal(h.deliveries.rows.size,0);});
