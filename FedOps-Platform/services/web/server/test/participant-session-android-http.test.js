import test from 'node:test';
import assert from 'node:assert/strict';
import Koa from 'koa';
import Router from 'koa-router';
import bodyParser from 'koa-bodyparser';
import releases from '../src/api/taskReleases/index.js';
import Task from '../src/models/task.js';
import TaskParticipant from '../src/models/task_participant.js';
import CampaignRun from '../src/models/campaign_run.js';
import ParticipantSession from '../src/models/participant_session.js';
import DeviceRegistration from '../src/models/device_registration.js';
import {verifyParticipantCapability} from '../src/lib/participantCapability.js';

// Real registered Router + auth guard + Controller + HMAC. Persistence is isolated in-memory.
test('Android participant sessions use the existing route, pinned Run and telemetry-only scope',async t=>{
 const before={...process.env};Object.assign(process.env,{FEDOPS_SOURCE_SERVER_ID:'fixture-authority',FEDOPS_TELEMETRY_SECRET:'isolated-session-contract-key-not-a-business-secret'});
 t.after(()=>{for(const k of Object.keys(process.env))if(!(k in before))delete process.env[k];Object.assign(process.env,before);});
 const owner='1'.repeat(24),participant='2'.repeat(24),taskId='a'.repeat(24);
 const run={runId:'run-isolated',releaseId:'historical-release',allocationId:'allocation-isolated',modelVersionId:'b'.repeat(24),checkpointSha256:'c'.repeat(64),bundleSha256:'d'.repeat(64),parameterSignatureFingerprint:'e'.repeat(64),status:'running',targetGlobalModelVersion:2};
 const task={_id:taskId,ownerId:owner,visibility:'private',registryStatus:'published',currentPublishedReleaseId:'new-published-release',currentCampaignRunId:run.runId,runtimeKey:'independent-runtime'};
 let approved=true,deviceEnabled=true;const records=new Map();
 t.mock.method(Task,'findById',async()=>task);
 t.mock.method(TaskParticipant,'exists',async()=>approved?{_id:'membership'}:null);
 t.mock.method(TaskParticipant,'findOne',()=>({select:()=>({lean:async()=>approved?{status:'approved'}:null})}));
 t.mock.method(CampaignRun,'findOne',()=>({lean:async()=>['starting','running'].includes(run.status)?run:null}));
 t.mock.method(DeviceRegistration,'findOne',async q=>deviceEnabled&&q.serverId==='fixture-authority'&&[owner,participant].includes(String(q.accountId))&&q._id==='device-'+'f'.repeat(64)?{_id:q._id,taskId,accountId:q.accountId,serverId:q.serverId,status:'registered'}:null);
 t.mock.method(DeviceRegistration,'find',async()=>[]);
 const key=q=>JSON.stringify([String(q.actorId),String(q.taskId),q.runId,q.runtimeInstanceId]);
 t.mock.method(ParticipantSession,'findOneAndUpdate',async(q,u)=>{if(!records.has(key(q)))records.set(key(q),structuredClone(u.$setOnInsert));return records.get(key(q));});
 t.mock.method(ParticipantSession,'findOne',async q=>records.get(key(q)));
 const app=new Koa();app.silent=true;app.use(bodyParser());app.use(async(ctx,next)=>{const actor=ctx.get('X-Isolated-Test-Actor');if(actor)ctx.state.user={_id:actor};await next();});
 const router=new Router();router.use('/fedops/api/task-releases',releases.routes(),releases.allowedMethods());app.use(router.routes()).use(router.allowedMethods());
 const server=app.listen(0,'127.0.0.1');await new Promise(r=>server.once('listening',r));t.after(()=>new Promise(r=>server.close(r)));
 const url=`http://127.0.0.1:${server.address().port}/fedops/api/task-releases/tasks/${taskId}/participant-sessions`;
 const body={...run,taskId,accountId:owner,serverId:'fixture-authority',deviceId:'device-'+'f'.repeat(64),clientRuntime:'android',runtimeInstanceId:'android-isolated-instance'};
 async function post(value=body,actor=owner){const response=await fetch(url,{method:'POST',headers:{'Content-Type':'application/json',...(actor?{'X-Isolated-Test-Actor':actor}:{})},body:JSON.stringify(value)});return{status:response.status,text:await response.text()};}
 assert.equal((await post(body,null)).status,401);
 const first=await post();assert.equal(first.status,200,first.text);const receipt=JSON.parse(first.text);
 assert.equal(receipt.purpose,'python-participant-telemetry');assert.equal(receipt.executionAuthorized,false);assert.equal(receipt.scope.releaseId,'historical-release');
 const claims=verifyParticipantCapability(receipt.capability);assert.equal(claims.deviceId,body.deviceId);assert.equal(claims.allocationId,run.allocationId);assert.equal(claims.modelVersionId,run.modelVersionId);
 const repeated=await Promise.all([post(),post()]);for(const r of repeated)assert.equal(JSON.parse(r.text).sessionId,receipt.sessionId);assert.equal(records.size,1);
 for(const [field,value]of [['releaseId','other-release'],['allocationId','other-allocation'],['checkpointSha256','0'.repeat(64)],['modelVersionId','0'.repeat(24)],['runId','other-run']])assert.equal((await post({...body,[field]:value})).status,409,field);
 for(const [field,value]of [['serverId','foreign-authority'],['accountId',participant],['deviceId','device-'+'0'.repeat(64)]])assert.equal((await post({...body,[field]:value})).status,403,field);
 const participantBody={...body,accountId:participant,runtimeInstanceId:'android-participant-instance'};assert.equal((await post(participantBody,participant)).status,200);
 approved=false;assert.equal((await post(participantBody,participant)).status,403);approved=true;
 deviceEnabled=false;assert.equal((await post()).status,403);deviceEnabled=true;
 records.values().next().value.revokedAt=new Date();assert.equal((await post()).status,403);
 run.status='stopped';assert.equal((await post()).status,409);
 // Original Python client body remains valid without Android-only identity fields.
 run.status='running';const python={releaseId:run.releaseId,checkpointSha256:run.checkpointSha256,bundleSha256:run.bundleSha256,parameterSignatureFingerprint:run.parameterSignatureFingerprint,runtimeInstanceId:'python-isolated-instance'};
 assert.equal((await post(python)).status,200);
});
