import assert from 'node:assert/strict'
import {test} from 'node:test'
import fs from 'node:fs'
import vm from 'node:vm'
import ts from 'typescript'
const source=fs.readFileSync(new URL('../src/features/workspace/artifactPublicationFacts.ts',import.meta.url),'utf8')
const compiled=ts.transpileModule(source,{compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2020}}).outputText
const exports={};vm.runInNewContext(compiled,{exports})
const {ownerReviewStatus,artifactPublicationStatus}=exports
const binding={runId:'run',snapshotDigest:'snapshot',sourceIdentityDigest:'source'}
const valid={...binding,snapshot:{snapshotDigest:'snapshot',status:'approved'},ownerReview:{status:'OWNER_REVIEW_APPROVED',reviewType:'OWNER_MANAGED',approvalRecordDigest:'a'.repeat(64)}}
test('exact stored Owner Review is displayed approved',()=>assert.equal(ownerReviewStatus(valid,binding,true),'OWNER_REVIEW_APPROVED'))
for(const field of Object.keys(binding))test('mismatched '+field+' never shows approved',()=>assert.equal(ownerReviewStatus(valid,{...binding,[field]:'other'},true),'IDENTITY_MISMATCH'))
test('Snapshot approval without Owner record is not Owner approval',()=>assert.equal(ownerReviewStatus({...valid,ownerReview:null},binding,true),'NOT_REVIEWED'))
test('stale Owner Review is unavailable',()=>assert.equal(ownerReviewStatus(valid,binding,false),'UNAVAILABLE'))
test('malformed record cannot show approved',()=>assert.equal(ownerReviewStatus({...valid,ownerReview:{...valid.ownerReview,approvalRecordDigest:'bad'}},binding,true),'NOT_REVIEWED'))
test('Python published and conversion verified never imply ArtifactSet published',()=>assert.equal(artifactPublicationStatus({artifact:null},true),'NOT_PUBLISHED'))
test('ready upload is not publication',()=>assert.equal(artifactPublicationStatus({artifact:{status:'ready'}},true),'NOT_PUBLISHED'))
test('only current Registry published readback shows publication',()=>{assert.equal(artifactPublicationStatus({artifact:{status:'published'}},true),'PUBLISHED');assert.equal(artifactPublicationStatus({artifact:{status:'published'}},false),'UNAVAILABLE')})

test('missing release evidence is not described as Registry conflict',()=>{
 const message=exports.artifactConflictAdvice('READINESS_SOURCE_EVIDENCE_NOT_RELEASE_BOUND')
 assert.match(message,/Published Release/);assert.doesNotMatch(message,/Registry state conflicts/)
})
test('generic local rejection does not claim Registry or approval state',()=>{
 const message=exports.artifactConflictAdvice('READINESS_LOCAL_EVIDENCE_REJECTED')
 assert.match(message,/evidence could not be verified/);assert.match(message,/remain blocked/)
})
test('Registry source conflict remains a Registry diagnostic',()=>assert.match(exports.artifactConflictAdvice('REGISTRY_SOURCE_MANIFEST_CONFLICT'),/Registry state conflicts/))
