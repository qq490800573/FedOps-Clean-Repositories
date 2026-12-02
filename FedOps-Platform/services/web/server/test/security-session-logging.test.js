import test from 'node:test';
import assert from 'node:assert/strict';
import jwt from 'jsonwebtoken';
import User from '../src/models/user.js';
import middleware from '../src/lib/jwtMiddleware.js';
import apiLogger from '../src/lib/apiLogger.js';
import {authenticateSocket} from '../src/lib/socketAuth.js';

test('Main user JWT remains valid; failed renewal and scoped capabilities fail closed without identity logs',async t=>{
 const old=process.env.JWT_SECRET;process.env.JWT_SECRET='isolated-user-session-test-key';t.after(()=>old===undefined?delete process.env.JWT_SECRET:process.env.JWT_SECRET=old);
 const logs=[];t.mock.method(console,'log',(...x)=>logs.push(x.join(' ')));
 let lookup=null; t.mock.method(User,'findById',async()=>lookup);
 const user={_id:'1'.repeat(24),username:'private-account-fixture@example.test'};
 async function run(payload=user,expiresIn='7d') {
  const token=jwt.sign(payload,process.env.JWT_SECRET,{expiresIn});let next=0;
  const ctx={state:{},cookies:{get:()=>token,set:()=>{}}};await middleware(ctx,async()=>{next++;});assert.equal(next,1);return ctx;
 }
 assert.equal((await run()).state.user._id,user._id);
 assert.equal((await run({...user,purpose:'runtime-artifact'})).state.user,undefined);
 assert.equal((await run(user,-1)).state.user,undefined);
 assert.equal((await run(user,'1h')).state.user,undefined); // Account vanished during required renewal.
 lookup={generateToken:()=> 'isolated-renewed-token'};assert.equal((await run(user,'1h')).state.user._id,user._id);
 assert.equal(logs.length,0);
 const socket={handshake:{headers:{cookie:'access_token='+jwt.sign(user,process.env.JWT_SECRET,{expiresIn:'7d'})}}};let error;
 authenticateSocket(socket,e=>error=e);assert.equal(error,undefined);assert.equal(socket.user._id,user._id);
 socket.handshake.headers.cookie='access_token='+jwt.sign({...user,purpose:'runtime-artifact'},process.env.JWT_SECRET,{expiresIn:'7d'});
 authenticateSocket(socket,e=>error=e);assert.ok(error);assert.equal(socket.user,undefined);
});

test('API diagnostics log route and stable code, never tokens, query, credentials or health payload',async t=>{
 const lines=[];t.mock.method(console,'info',s=>lines.push(s));
 const sensitive='private-health-and-credential-fixture';
 const ctx={state:{},method:'POST',url:'/runtime-artifacts/'+sensitive+'?token='+sensitive,path:'/runtime-artifacts/'+sensitive,
  _matchedRoute:'/runtime-artifacts/:token',params:{token:sensitive},query:{token:sensitive},request:{body:{password:sensitive,health:sensitive}},status:200,body:{capability:sensitive}};
 await apiLogger(ctx,async()=>{});assert.equal(lines.length,1);assert.ok(!lines[0].includes(sensitive));assert.ok(ctx.state.requestId);
 const logged=JSON.parse(lines[0]);assert.equal(logged.route,'/runtime-artifacts/:token');assert.equal(logged.status,200);
 ctx.body={code:'PARTICIPANT_DEVICE_SCOPE_MISMATCH'};ctx.status=403;await apiLogger(ctx,async()=>{});
 assert.equal(JSON.parse(lines[1]).errorCode,'PARTICIPANT_DEVICE_SCOPE_MISMATCH');
 const failure=Object.assign(new Error(sensitive),{status:503});await assert.rejects(apiLogger(ctx,async()=>{throw failure;}));
 assert.ok(lines.every(s=>!s.includes(sensitive)));assert.equal(JSON.parse(lines[2]).status,503);
});
