// Controller/authorization unit tests, not real HTTP acceptance or Registry writes.
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import { EventEmitter } from 'node:events';
import Task from '../src/models/task.js';
import ArtifactSet from '../src/models/platform_artifact_set.js';
import { platformArtifactSets } from '../src/services/platformArtifactSets.js';
import * as controller from '../src/api/taskReleases/platformArtifactIngest.ctrl.js';
import checkLoggedIn from '../src/lib/checkLoggedIn.js';
import { sourceArtifactSet,bytes,sha,owner } from './fixtures/source-artifact-sample.mjs';
const manifest=sourceArtifactSet();
function context(user=owner){return{state:{user:user?{_id:user}:null},params:{taskId:manifest.taskId,artifactSetId:manifest.artifactSetId,fileId:Buffer.from(manifest.files[0].path).toString('base64url')},headers:{},res:new EventEmitter(),set(k,v){this.headers[k]=v;},attachment(value){this.filename=value;}};}
async function withModels(action,{foreign=false}={}){
 const originalTask=Task.findById,originalSet=ArtifactSet.findOne;
 const set={...structuredClone(manifest),status:'ready',manifest:structuredClone(manifest),manifestSha256:'a'.repeat(64),files:manifest.files.map(f=>({...f,registryFileName:'private-storage-name'}))};
 let calls=0;
 Task.findById=async()=>({_id:manifest.taskId,ownerId:owner});
 ArtifactSet.findOne=async query=>{calls++;assert.equal(query.taskId,manifest.taskId);assert.equal(query.artifactSetId,manifest.artifactSetId);return foreign?null:set;};
 try{await action(set,()=>calls);}finally{Task.findById=originalTask;ArtifactSet.findOne=originalSet;}
}
test('normal login middleware denies unauthenticated Registry access',async()=>{const ctx=context(null);let called=false;await checkLoggedIn(ctx,()=>called=true);assert.equal(ctx.status,401);assert.equal(called,false);});
for(const action of ['read','publish','verify','downloadFile','uploadFile'])test(`${action} forbids foreign account before ArtifactSet lookup`,async()=>{await withModels(async(_set,calls)=>{const ctx=context('f'.repeat(24));await controller[action](ctx);assert.equal(ctx.status,403);assert.equal(ctx.body.code,'TASK_OWNER_REQUIRED');assert.equal(calls(),0);});});
test('foreign Task ArtifactSet cannot be read by guessing its ID',async()=>{await withModels(async()=>{const ctx=context();await controller.read(ctx);assert.equal(ctx.status,404);assert.equal(ctx.body.code,'ARTIFACT_SET_NOT_FOUND');},{foreign:true});});
test('Owner read-back preserves complete source manifest without exposing storage key',async()=>{await withModels(async()=>{const ctx=context();await controller.read(ctx);assert.deepEqual(ctx.body.manifest,manifest);assert.deepEqual(ctx.body.provenance,manifest.provenance);assert.equal(ctx.body.schemaVersion,'1.2.0');assert.ok(ctx.body.files.every(f=>f.fileId&&!Object.hasOwn(f,'registryFileName')));});});
test('download denies undeclared and noncanonical file IDs',async()=>{await withModels(async()=>{const ctx=context();ctx.params.fileId=Buffer.from('another-release/model.onnx').toString('base64url');await controller.downloadFile(ctx);assert.equal(ctx.status,404);ctx.params.fileId='***';await controller.downloadFile(ctx);assert.equal(ctx.status,400);});});
test('Owner download streams exact bytes with both SHA headers and no-store',async()=>{await withModels(async()=>{const original=platformArtifactSets.downloadArtifactFile;platformArtifactSets.downloadArtifactFile=async(id,name,destination)=>{assert.equal(id,manifest.artifactSetId);assert.equal(name,manifest.files[0].path);fs.writeFileSync(destination,bytes);return{sha256:sha,size:bytes.length};};try{const ctx=context();await controller.downloadFile(ctx);const chunks=[];for await(const chunk of ctx.body)chunks.push(chunk);assert.deepEqual(Buffer.concat(chunks),bytes);assert.equal(ctx.headers['X-Content-SHA256'],sha);assert.equal(ctx.headers['X-FedOps-SHA256'],sha);assert.equal(ctx.headers['Cache-Control'],'no-store');assert.equal(ctx.headers['Content-Length'],String(bytes.length));}finally{platformArtifactSets.downloadArtifactFile=original;}});});
test('trusted approval rejection is a visible conflict and trust outage is unavailable',async()=>{await withModels(async()=>{const original=platformArtifactSets.publishArtifactSet;try{for(const[code,status]of[['ARTIFACT_TRUSTED_APPROVAL_REJECTED',409],['ARTIFACT_APPROVAL_TRUST_UNCONFIGURED',503]]){platformArtifactSets.publishArtifactSet=async()=>{throw Error(code);};const ctx=context();await controller.publish(ctx);assert.equal(ctx.status,status);assert.equal(ctx.body.code,code);}}finally{platformArtifactSets.publishArtifactSet=original;}});});
