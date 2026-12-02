import test from 'node:test'
import assert from 'node:assert/strict'
import {startArtifactPublicationJob} from './deviceArtifacts'
test('lost acceptance response recovers by GET, never a second POST',async()=>{
 const original=globalThis.fetch;const calls:string[]=[]
 globalThis.fetch=async(_url,options)=>{calls.push(options?.method??'GET');if(options?.method==='POST')throw new TypeError('response lost');return new Response(JSON.stringify({job:{runId:'existing-run',status:'running'}}),{status:200})}
 try{assert.equal((await startArtifactPublicationJob('project','conversion','e'.repeat(64))).job.runId,'existing-run');assert.deepEqual(calls,['POST','GET'])}finally{globalThis.fetch=original}
})
test('authorization rejection is not retried or converted into a new job',async()=>{
 const original=globalThis.fetch;let calls=0
 globalThis.fetch=async()=>{calls++;return new Response(JSON.stringify({detail:'TASK_DEVELOPER_REQUIRED'}),{status:403})}
 try{await assert.rejects(startArtifactPublicationJob('project','conversion','e'.repeat(64)));assert.equal(calls,1)}finally{globalThis.fetch=original}
})
