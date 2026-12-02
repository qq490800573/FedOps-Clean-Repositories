import test from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import crypto from 'node:crypto';
import {approvalTrustConfigured,verifySourceApproval} from '../src/integrations/sourceApproval.js';
test('live approval channel authenticates and binds nonce/source; rejects replay and missing trust',{timeout:10000},async()=>{
 const saved={...process.env},key=crypto.randomBytes(32).toString('hex');let mode='valid',last;
 const manifest={provenance:{snapshotDigest:'snapshot',source:{serverId:'test-server',sourceIdentityDigest:'source'},approvalRecordDigest:'approval',runtimeEvidenceDigest:'runtime'}};
 const server=http.createServer(async(req,res)=>{let raw='';for await(const c of req)raw+=c;const b=JSON.parse(raw);if(req.headers.authorization!==`Bearer ${key}`){res.writeHead(401);res.end('{}');return;}
 let result={approved:true,registryEligible:true,nonce:b.nonce,stage:b.stage,manifestSha256:b.manifestSha256,snapshotDigest:'snapshot',sourceIdentityDigest:'source',approvalRecordDigest:'approval',runtimeEvidenceDigest:'runtime',reviewPolicy:'OWNER_MANAGED',reviewType:'OWNER_MANAGED'};
 if(mode==='replay')result=last;else last=result;
 if(mode==='wrong-source')result={...result,sourceIdentityDigest:'wrong'};
 res.setHeader('Content-Type','application/json');res.end(JSON.stringify(result));});
 await new Promise(r=>server.listen(0,'127.0.0.1',r));
 try{Object.assign(process.env,{FEDOPS_SOURCE_APPROVAL_URL:`http://127.0.0.1:${server.address().port}/verify`,FEDOPS_SOURCE_APPROVAL_ALLOW_HTTP:'true',FEDOPS_SOURCE_APPROVAL_KEY_ID:'test',FEDOPS_SOURCE_APPROVAL_KEYS:JSON.stringify({test:key}),FEDOPS_SOURCE_SERVER_ID:'test-server'});
 assert.equal(approvalTrustConfigured(),true);await verifySourceApproval(manifest,'publish','hash');
 mode='replay';await assert.rejects(verifySourceApproval(manifest,'publish','hash'),/MISMATCH/);
 mode='wrong-source';await assert.rejects(verifySourceApproval(manifest,'publish','hash'),/MISMATCH/);
 process.env.FEDOPS_SOURCE_APPROVAL_KEYS=JSON.stringify({test:crypto.randomBytes(32).toString('hex')});await assert.rejects(verifySourceApproval(manifest,'publish','hash'), {status:401,message:'ARTIFACT_SOURCE_CALLBACK_AUTH_REJECTED'});
 delete process.env.FEDOPS_SOURCE_APPROVAL_KEYS;assert.equal(approvalTrustConfigured(),false);await assert.rejects(verifySourceApproval(manifest,'publish','hash'),/UNCONFIGURED/);
 }finally{server.closeAllConnections();await new Promise(r=>server.close(r));for(const k of Object.keys(process.env))if(!(k in saved))delete process.env[k];Object.assign(process.env,saved);}
});
