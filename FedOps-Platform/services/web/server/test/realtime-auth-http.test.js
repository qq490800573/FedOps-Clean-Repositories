import test from 'node:test';
import assert from 'node:assert/strict';
import Koa from 'koa';
import Router from 'koa-router';
import bodyParser from 'koa-bodyparser';
import realtime from '../src/api/realtime/index.js';
import Task from '../src/models/task.js';
import TaskParticipant from '../src/models/task_participant.js';
import DeviceRegistration from '../src/models/device_registration.js';
import {eventEmitter} from '../src/lib/eventEmitter.js';

test('Realtime HTTP authenticates producer and subscriber, scopes Tasks and withdraws revoked streams',async t=>{
 const oldAuthority=process.env.FEDOPS_SOURCE_SERVER_ID;process.env.FEDOPS_SOURCE_SERVER_ID='isolated-authority';t.after(()=>oldAuthority===undefined?delete process.env.FEDOPS_SOURCE_SERVER_ID:process.env.FEDOPS_SOURCE_SERVER_ID=oldAuthority);
 const owner='1'.repeat(24),participant='2'.repeat(24),other='3'.repeat(24),taskId='a'.repeat(24),taskB='b'.repeat(24);
 let currentOwner=owner;let approved=true;
 const row=id=>({_id:id,ownerId:id===taskId?currentOwner:other,visibility:'private',runtimeKey:id===taskId?'runtime-alpha':'runtime-beta'});
 t.mock.method(Task,'findById',async id=>[taskId,taskB].includes(String(id))?row(String(id)):null);
 t.mock.method(Task,'find',q=>({limit:async()=>q.$or?.some(x=>x.runtimeKey==='runtime-alpha')?[row(taskId)]:[]}));
 t.mock.method(TaskParticipant,'findOne',q=>({select:()=>({lean:async()=>approved&&String(q.taskId)===taskId&&String(q.userId)===participant?{status:'approved'}:null})}));
 t.mock.method(DeviceRegistration,'findOne',async q=>q._id==='device-'+'d'.repeat(64)&&String(q.accountId)===participant?{_id:q._id,taskId,status:'registered'}:null);
 t.mock.method(DeviceRegistration,'find',async()=>[]);
 const app=new Koa();app.silent=true;app.use(bodyParser());app.use(async(ctx,next)=>{const actor=ctx.get('X-Isolated-Test-Actor');if(actor)ctx.state.user={_id:actor};await next();});
 const router=new Router();router.use('/fedops/api/realtime',realtime.routes(),realtime.allowedMethods());app.use(router.routes()).use(router.allowedMethods());
 const server=app.listen(0,'127.0.0.1');await new Promise(r=>server.once('listening',r));t.after(()=>new Promise(r=>server.close(r)));
 const base=`http://127.0.0.1:${server.address().port}/fedops/api/realtime`;
 async function call(path,actor,method='GET',deviceId){return fetch(base+path,{method,headers:{...(actor?{'X-Isolated-Test-Actor':actor}:{}),...(deviceId?{'X-FedOps-Device-ID':deviceId}:{}),'Content-Type':'application/json'},...(method==='POST'?{body:JSON.stringify({status:'running'})}:{})});}
 assert.equal((await call('/status/'+taskId,null)).status,401);
 assert.equal((await call('/update/'+taskId,null,'POST')).status,401);
 assert.equal((await call('/status/'+taskB,owner)).status,403);
 assert.equal((await call('/update/'+taskId,participant,'POST')).status,403);
 assert.equal((await call('/update/'+taskId,participant,'POST','device-'+'d'.repeat(64))).status,200);
 delete process.env.FEDOPS_SOURCE_SERVER_ID;assert.equal((await call('/update/'+taskId,participant,'POST','device-'+'d'.repeat(64))).status,503);process.env.FEDOPS_SOURCE_SERVER_ID='isolated-authority';
 approved=false;assert.equal((await call('/update/'+taskId,participant,'POST','device-'+'d'.repeat(64))).status,403);approved=true;
 const baseline=eventEmitter.listenerCount('taskStatusUpdate');
 const response=await call('/status/runtime-alpha',owner);assert.equal(response.status,200);assert.equal(response.headers.get('access-control-allow-origin'),null);
 const reader=response.body.getReader();let buffer='';
 async function until(text){for(let i=0;i<8;i++){const part=await reader.read();buffer+=new TextDecoder().decode(part.value);if(buffer.includes(text))return;assert.equal(part.done,false);}throw Error('Expected SSE event');}
 await until('connected');assert.ok(buffer.includes(taskId));
 await call('/update/'+taskB,other,'POST');await call('/update/'+taskId,owner,'POST');await until('statusUpdate');assert.ok(!buffer.includes(taskB));
 currentOwner=other;await call('/update/'+taskId,other,'POST');await until('REALTIME_ACCESS_REVOKED');await reader.cancel();
 await new Promise(r=>setImmediate(r));assert.equal(eventEmitter.listenerCount('taskStatusUpdate'),baseline);
});
