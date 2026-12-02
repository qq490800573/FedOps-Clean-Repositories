import {test} from 'node:test';
import assert from 'node:assert/strict';
import {generateKeyPairSync,sign} from 'node:crypto';
import {evidenceSigningBytes} from '../src/services/nativeTrainingEvidence.mjs';
import {makeMongoNativeTrainingEvidence,CHALLENGE_COLLECTION,WITNESS_COLLECTION} from '../src/services/nativeTrainingEvidenceMongo.mjs';
import {makeVerifiedEvidenceReceipts,EVIDENCE_RECEIPT_COLLECTION} from '../src/services/nativeEvidenceReceipts.mjs';
import {makeNativeEvidenceHandlers} from '../src/services/nativeEvidenceHttp.mjs';
const h=x=>x.repeat(64);
class Collection{
 rows=new Map(); beforeInsert=null;
 async insertOne(r){if(this.beforeInsert)await this.beforeInsert(r);if(this.rows.has(r._id))throw Error('duplicate');this.rows.set(r._id,structuredClone(r));return {acknowledged:true,insertedId:r._id};}
 async findOne(f){if(f._id)return structuredClone(this.rows.get(f._id)??null);const matching=[...this.rows.values()].filter(r=>r.scopeDigest===f.scopeDigest&&r.expiresAt>f.expiresAt.$gt).sort((a,b)=>b.receipt.verifiedAt-a.receipt.verifiedAt);return structuredClone(matching[0]??null);}
 async updateOne(f,u){const r=this.rows.get(f._id);const ok=!!r&&Object.entries(f).every(([k,v])=>typeof v!=='object'?r[k]===v:('$type'in v?r[k]===null:r[k]===v.$eq&&r[k]>v.$gt));if(ok)Object.assign(r,u.$set);return {acknowledged:true,matchedCount:+ok,modifiedCount:+ok};}
}
function fixture(){
 const s={serverId:'server',accountId:'a'.repeat(24),taskId:'b'.repeat(24),deviceId:'device-'+h('1'),requestId:'download-'+h('2'),releaseId:'r1',modelVersionId:'c'.repeat(24),artifactSetId:'set1',manifestSha256:h('3'),artifactSetManifestSha256:h('4'),sourceIdentityDigest:h('5'),snapshotDigest:h('6'),parameterSignatureFingerprint:h('7'),mappingSha256:h('8'),trainingContractSha256:h('9'),runtimeId:'ort',runtimeVersion:'1.19.2',optimizerStatePolicy:'reset-each-fit',parameterCount:8};
 const c=new Collection(),w=new Collection(),r=new Collection(),map=new Map([[CHALLENGE_COLLECTION,c],[WITNESS_COLLECTION,w],[EVIDENCE_RECEIPT_COLLECTION,r]]),db={collection:n=>{assert.ok(map.has(n));return map.get(n);}};
 let current=structuredClone(s),now=Date.now();const clock=()=>now;
 const resolveCurrentScope=async()=>{if(!current)throw Error('NATIVE_SCOPE_CHANGED');return current;};
 const service=makeMongoNativeTrainingEvidence({db,resolveCurrentScope,clock}),receipts=makeVerifiedEvidenceReceipts({db,resolveCurrentScope,clock});
 const selection=Object.fromEntries(['deviceId','requestId','releaseId','artifactSetId','manifestSha256'].map(k=>[k,s[k]]));
 const {publicKey,privateKey}=generateKeyPairSync('ed25519');
 const signed=ch=>{w.rows.set('w1',{_id:'w1',witnessId:'w1',active:true,purpose:'independent-native-execution-witness',publicKeyPem:publicKey.export({type:'spki',format:'pem'}),scopeDigests:[ch.scopeDigest],validFrom:ch.createdAt-1,validUntil:ch.expiresAt});const proof={schemaVersion:'1.0.0',challengeId:ch.challengeId,nonce:ch.nonce,scope:ch.scope,witnessId:'w1',issuedAt:ch.createdAt,sampleCount:2,parameterCount:ch.scope.parameterCount,initialParametersSha256:h('a'),updatedParametersSha256:h('b'),loss:0.2,allParametersFinite:true,fullParameterLayoutVerified:true,optimizerStatePolicyVerified:true,nativeTrainingExecuted:true};return {proof,signature:sign(null,evidenceSigningBytes(proof),privateKey).toString('base64url')};};
 async function prepared(){const ch=await service.issue(s),{proof,signature}=signed(ch),receipt=await service.verifyEvidence(s,proof,signature);return {receipt,proof,signature};}
 async function recorded(){const p=await prepared();await receipts.record(p.receipt,p.proof,p.signature);return p;}
 return {s,c,w,r,db,receipts,selection,signed,prepared,recorded,change:v=>current=v,advance:v=>now+=v,syncClock:()=>now=Date.now(),resolveCurrentScope};
}
test('verified receipt is persisted and reread without conferring execution',async()=>{const f=fixture(),p=await f.recorded();const got=await f.receipts.requireCurrent(f.s);assert.deepEqual(got,p.receipt);assert.equal(got.deviceFlCertified,false);assert.equal(got.productionJoinAllowed,false);assert.equal(f.r.rows.size,1);});
test('no persisted receipt means refusal',async()=>{const f=fixture();await f.prepared();await assert.rejects(f.receipts.requireCurrent(f.s));});
test('duplicate record cannot overwrite original',async()=>{const f=fixture(),p=await f.recorded();await assert.rejects(f.receipts.record(p.receipt,p.proof,p.signature));assert.equal(f.r.rows.size,1);});
test('expired evidence rejected',async()=>{const f=fixture();await f.recorded();f.advance(300001);await assert.rejects(f.receipts.requireCurrent(f.s));});
test('witness revoked after record',async()=>{const f=fixture();await f.recorded();f.w.rows.get('w1').active=false;await assert.rejects(f.receipts.requireCurrent(f.s),/NATIVE_WITNESS_UNTRUSTED/);});
test('witness key replaced after record',async()=>{const f=fixture();await f.recorded();f.w.rows.get('w1').publicKeyPem=generateKeyPairSync('ed25519').publicKey.export({type:'spki',format:'pem'});await assert.rejects(f.receipts.requireCurrent(f.s),/NATIVE_WITNESS_CHANGED/);});
test('permission revoked after record',async()=>{const f=fixture();await f.recorded();f.change(null);await assert.rejects(f.receipts.requireCurrent(f.s),/NATIVE_SCOPE_CHANGED/);});
test('scope changed after record',async()=>{const f=fixture();await f.recorded();f.change({...f.s,releaseId:'r2'});await assert.rejects(f.receipts.requireCurrent(f.s),/NATIVE_SCOPE_CHANGED/);});
test('different requested installation cannot reuse receipt',async()=>{const f=fixture();await f.recorded();await assert.rejects(f.receipts.requireCurrent({...f.s,deviceId:'device-'+h('e')}));});
test('tampered proof or grant flag rejected',async()=>{const f=fixture(),p=await f.recorded(),r=f.r.rows.get(p.receipt.challengeId);r.proof.loss=9;await assert.rejects(f.receipts.requireCurrent(f.s));r.proof.loss=p.proof.loss;r.receipt.executionAuthorized=true;await assert.rejects(f.receipts.requireCurrent(f.s));});
test('challenge consumption link required',async()=>{const f=fixture(),p=await f.recorded();f.c.rows.get(p.receipt.challengeId).consumedAt=null;await assert.rejects(f.receipts.requireCurrent(f.s));});
test('revocation during persistence produces no successful result',async()=>{const f=fixture(),p=await f.prepared();f.r.beforeInsert=()=>{f.change(null);};await assert.rejects(f.receipts.record(p.receipt,p.proof,p.signature));await assert.rejects(f.receipts.requireCurrent(f.s));});
async function httpFlow(persistFails=false){const f=fixture();const handlers=makeNativeEvidenceHandlers({enabled:()=>true,resolveScope:async()=>f.s,db:()=>f.db,persistVerified:async({receipt,proof,signature})=>{if(persistFails)throw Error('database write failed');f.syncClock();return f.receipts.record(receipt,proof,signature);}});const ctx={state:{user:{_id:f.s.accountId}},params:{taskId:f.s.taskId},request:{body:{selection:f.selection}},get:()=>f.selection.deviceId,set:()=>{}};await handlers.issue(ctx);assert.equal(ctx.status,201);ctx.request.body={selection:f.selection,...f.signed(ctx.body)};await handlers.verify(ctx);return {f,ctx};}
test('HTTP verify invokes real persistence adapter before success',async()=>{const {f,ctx}=await httpFlow();assert.equal(ctx.status,200);assert.equal(ctx.body.nativeEvidenceVerified,true);assert.equal(f.r.rows.size,1);});
test('HTTP persistence failure cannot return verified receipt',async()=>{const {f,ctx}=await httpFlow(true);assert.equal(ctx.status,503);assert.equal(ctx.body.nativeEvidenceVerified,undefined);assert.equal(f.r.rows.size,0);});
