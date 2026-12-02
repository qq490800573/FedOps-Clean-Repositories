import test from 'node:test';import assert from 'node:assert/strict';
import Task from '../src/models/task.js';import Member from '../src/models/task_participant.js';import Release from '../src/models/task_release.js';import Model from '../src/models/model_version.js';
import {publishRelease} from '../src/api/taskReleases/taskReleases.ctrl.js';
const taskId='a'.repeat(24),owner='b'.repeat(24),actor='c'.repeat(24);
test('Approved Participant publishes original Main Ready candidate via same CAS and actual actor audit',async()=>{
 const originals=[Task.findById,Task.updateOne,Task.exists,Member.exists,Release.findOne,Release.updateOne,Model.findById];let checks=0;const changes=[];
 const t={_id:taskId,ownerId:owner,visibility:'public',registryStatus:'published',currentPublishedReleaseId:'r1'};const r={_id:'d'.repeat(24),taskId,releaseId:'r2',revision:2,status:'ready',files:[],modelVersionId:'e'.repeat(24)};
 try{Task.findById=async()=>t;Task.exists=async()=>true;Task.updateOne=async(q,u)=>{changes.push([q,u]);return{modifiedCount:1};};Member.exists=async q=>{checks++;assert.equal(String(q.userId),actor);return true;};Release.findOne=async()=>r;Release.updateOne=async(q,u)=>{changes.push([q,u]);return{modifiedCount:1};};Model.findById=()=>({lean:async()=>null});
 const ctx={state:{user:{_id:actor}},params:{taskId,releaseId:'r2'},request:{body:{expectedCurrentPublishedReleaseId:'r1'}},throw(status,message){throw Object.assign(Error(message),{status});}};
 await publishRelease(ctx);assert.equal(ctx.body.releaseId,'r2');assert.equal(ctx.body.status,'published');assert.ok(checks>=3);assert.ok(changes.some(([,u])=>u.$set?.publishedBy===actor));assert.ok(changes.some(([q])=>q.currentPublishedReleaseId==='r1'));
 }finally{[Task.findById,Task.updateOne,Task.exists,Member.exists,Release.findOne,Release.updateOne,Model.findById]=originals;}
});
test('Approved Participant can safely recover existing Candidate upload without Owner impersonation',async()=>{
 const {Readable}=await import('node:stream');const crypto=await import('node:crypto');const {uploadRelease}=await import('../src/api/taskReleases/taskReleases.ctrl.js');
 const originals=[Task.findById,Member.exists,Release.findOne,Model.findById];const payload=Buffer.from('isolated-candidate-existing');const checksum=crypto.createHash('sha256').update(payload).digest('hex');let checked=0;
 const r={_id:'d'.repeat(24),taskId,releaseId:'existing-r2',revision:2,status:'ready',files:[],modelVersionId:'e'.repeat(24),bundleSha256:checksum};
 try{Task.findById=async()=>({_id:taskId,ownerId:owner});Member.exists=async()=>{checked++;return true;};Release.findOne=async()=>r;Model.findById=()=>({lean:async()=>null});
 const ctx={state:{user:{_id:actor}},params:{taskId},request:{type:'application/octet-stream'},req:Readable.from([payload]),get:()=>checksum,throw(status,message){throw Object.assign(Error(message),{status});}};
 await uploadRelease(ctx);assert.equal(ctx.body.releaseId,'existing-r2');assert.ok(checked>=2);
 }finally{[Task.findById,Member.exists,Release.findOne,Model.findById]=originals;}
});
test('revocation before Main CAS performs no publication write',async()=>{
 const old=[Task.findById,Task.updateOne,Member.exists,Release.findOne];let checks=0,writes=0;
 try{Task.findById=async()=>({_id:taskId,ownerId:owner,visibility:'public',currentPublishedReleaseId:'r1'});Member.exists=async()=>++checks===1;Release.findOne=async()=>({_id:'d'.repeat(24),releaseId:'r2',status:'ready'});Task.updateOne=async()=>{writes++;return{modifiedCount:1};};
 const ctx={state:{user:{_id:actor}},params:{taskId,releaseId:'r2'},request:{body:{}},throw(status,message){throw Object.assign(Error(message),{status});}};
 await assert.rejects(publishRelease(ctx),e=>e.status===403);assert.equal(writes,0);
 }finally{[Task.findById,Task.updateOne,Member.exists,Release.findOne]=old;}
});
