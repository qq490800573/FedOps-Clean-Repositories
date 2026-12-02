import test from 'node:test';
import assert from 'node:assert/strict';
import {fixture,user,participant,deviceId,clone} from './fixtures/device-access-h10-fixture.mjs';
import {makeDevicePresence} from '../src/services/devicePresence.js';
import {legacyDeviceId} from '../src/services/deviceIdentity.js';
import {makeDevicePresenceController} from '../src/api/taskReleases/devicePresence.ctrl.js';

test('saved installation proof survives expired/superseded download grant without granting file access',async()=>{
 const h=fixture({crossAuthority:true}),first=await h.create();
 const m=await h.api.manifest(h.task._id,user(participant),first.requestId,deviceId);
 const receipt=await h.api.installed(h.task._id,user(participant),first.requestId,{manifestSha256:m.manifestSha256,fileCount:m.downloads.length},deviceId);
 h.devices.rows.get(deviceId).installedArtifact={deliveryReleaseId:m.deliveryReleaseId,manifestSha256:m.manifestSha256,reportedDeviceId:deviceId};
 h.tick(3600001);
 const renewed=await h.api.request(h.task._id,user(participant),{...h.body,retry:true});
 assert.equal(renewed.requestId,first.requestId);
 assert.notEqual(renewed.grantId,m.deliveryReleaseId);
 const proof=await h.delivery.installedManifest(h.task._id,user(participant),m.deliveryReleaseId,deviceId,m.manifestSha256);
 assert.equal(proof.installationVerified,true);
 await assert.rejects(h.delivery.manifest(h.task._id,user(participant),m.deliveryReleaseId,deviceId),e=>e.status===403);
 const v=await h.api.readiness(h.task._id,user(participant),first.requestId,deviceId);
 assert.equal(v.modelAccess.installedVerification.status,'INSTALLED_VERIFIED');
 assert.equal(v.modelAccess.executionReadiness.status,'EXECUTION_BLOCKED');
 assert.equal(v.executionAuthorized,false);
 for(const mode of ['receipt','source','device','revoked','authority','account']){
  const row=h.requests.rows.get(first.requestId),saved=clone(row),current=h.task.currentPublishedReleaseId;
  if(mode==='receipt')row.installedVerification.manifestSha256='0'.repeat(64);
  if(mode==='source')h.task.currentPublishedReleaseId='foreign-release';
  if(mode==='revoked')row.status='REVOKED';
  if(mode==='authority')h.denyAuthority();
  await assert.rejects(h.delivery.installedManifest(h.task._id,user(mode==='account'?'0'.repeat(24):participant),m.deliveryReleaseId,mode==='device'?'device-'+'b'.repeat(64):deviceId,m.manifestSha256));
  h.requests.rows.set(first.requestId,saved);h.task.currentPublishedReleaseId=current;
  if(mode==='authority')break;
 }
});

test('Presence fallback only accepts verified persisted installation, preserving upstream errors',async()=>{
 const dbRow={_id:deviceId,serverId:'local',taskId:'a'.repeat(24),accountId:participant,
   installationId:'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa',status:'registered'};
 let fallback=0,updated=0;
 const denied=Object.assign(Error('DELIVERY_DEVICE_GRANT_REQUIRED'),{status:403});
 const presence=makeDevicePresence({tasks:{findById:async()=>({_id:dbRow.taskId})},
  devices:{findOne:async()=>dbRow,findOneAndUpdate:async(_q,u)=>{updated++;return {...dbRow,...u.$set}}},
  permissions:async()=>({isParticipant:true}),serverId:()=>dbRow.serverId,
  delivery:{manifest:async()=>{throw denied},installedManifest:async()=>{fallback++;throw Object.assign(Error('DELIVERY_INSTALLATION_RECEIPT_INVALID'),{status:403})}}});
 const handlers=makeDevicePresenceController(presence);
 const ctx={set(){},params:{taskId:dbRow.taskId,deviceId},state:{user:user(participant)},request:{body:{installationId:dbRow.installationId,androidApi:37,abis:['arm64-v8a'],runtimeCapabilities:['ort-library-loaded'],installedArtifact:{deliveryReleaseId:'device-'+'a'.repeat(64),manifestSha256:'b'.repeat(64)}}}};
 // Identity mismatch must be rejected even before trying installation proof.
 await handlers.presence(ctx);
 assert.equal(ctx.status,403);assert.match(ctx.body.code,/^DEVICE_/);assert.equal(updated,0);
 const direct=makeDevicePresenceController({presence:async()=>{throw denied}});
 await direct.presence(ctx);assert.equal(ctx.status,403);assert.equal(ctx.body.code,'DELIVERY_DEVICE_GRANT_REQUIRED');
});


test('Presence records exact historical installation evidence without enabling execution',async()=>{
 const installationId='aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa',taskId='a'.repeat(24),server='fixture-server';
 const id=legacyDeviceId(server,taskId,participant,installationId);
 let row={_id:id,taskId,accountId:participant,serverId:server,installationId,status:'registered'};
 const manifest={manifestSha256:'c'.repeat(64),executionAuthorized:false,deviceCertification:'not-certified',
  releaseId:'release-unit',artifactSetId:'set-unit',sourceIdentityDigest:'d'.repeat(64),snapshotDigest:'e'.repeat(64)};
 const service=makeDevicePresence({tasks:{findById:async()=>({_id:taskId})},
  permissions:async()=>({isParticipant:true}),serverId:()=>server,
  devices:{findOne:async()=>row,findOneAndUpdate:async(_q,u)=>{row={...row,...u.$set};return row;}},
  delivery:{manifest:async()=>{throw Object.assign(Error('DELIVERY_DEVICE_GRANT_REQUIRED'),{status:403});},
   installedManifest:async(_t,u,_grant,device,digest)=>{
    assert.equal(u._id,participant);assert.equal(device,id);assert.equal(digest,manifest.manifestSha256);
    return {installationVerified:true,manifest};
   }}});
 const payload={installationId,androidApi:37,abis:['arm64-v8a'],runtimeCapabilities:['ort-library-loaded'],
  installedArtifact:{deliveryReleaseId:'device-'+'f'.repeat(64),manifestSha256:manifest.manifestSha256}};
 const response=await service.presence(taskId,user(participant),payload,id);
 assert.equal(response.installedArtifact.manifestSha256,manifest.manifestSha256);
 assert.equal(response.deliveryAuthorization,'installation-verified-download-unavailable');
 assert.equal(response.executionAuthorized,false);
 assert.equal(response.deviceCertification,'not-certified');
 assert.equal(response.presence,'recently-seen');
});

test('actual Presence HTTP controller retains stable 401/403/409/503 errors',async()=>{
 const {default:Koa}=await import('koa');
 const {default:Router}=await import('koa-router');
 const app=new Koa(),router=new Router();
 const service={presence:async(_task,_account,body)=>{
  throw Object.assign(Error(body.code),{status:body.status});
 }};
 const controller=makeDevicePresenceController(service);
 app.use(async(ctx,next)=>{ctx.state.user=user(participant);ctx.request.body={code:ctx.get('x-fixture-code'),status:Number(ctx.get('x-fixture-status'))};await next();});
 router.post('/fedops/api/task-releases/tasks/:taskId/devices/:deviceId/presence',controller.presence);
 app.use(router.routes());
 const server=app.listen(0,'127.0.0.1');await new Promise(resolve=>server.once('listening',resolve));
 try{
  for(const [status,code] of [[401,'DEVICE_LOGIN_REQUIRED'],[403,'DELIVERY_DEVICE_GRANT_REQUIRED'],
   [409,'DEVICE_INSTALLATION_SOURCE_MISMATCH'],[503,'ARTIFACT_SOURCE_AUTHORITY_UNAVAILABLE']]){
   const r=await fetch('http://127.0.0.1:'+server.address().port+'/fedops/api/task-releases/tasks/'+ 'a'.repeat(24)+'/devices/'+deviceId+'/presence',
    {method:'POST',headers:{'x-fixture-status':String(status),'x-fixture-code':code}});
   assert.equal(r.status,status);assert.equal((await r.json()).code,code);
  }
 }finally{await new Promise(resolve=>server.close(resolve));}
});
