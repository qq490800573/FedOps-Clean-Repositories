import test from 'node:test';
import assert from 'node:assert/strict';
import {verifyReleaseCompatibility} from '../src/services/runtimeEvidence/releaseCompatibility.mjs';
const hash='a'.repeat(64);
function input(task){
 const common={baseline:{name:'generic',version:'1',revision:1},modelVersionId:task+'-model',model:{_id:task+'-model',role:'initial',checksum:hash,parameterSignatureFingerprint:hash,format:'safetensors'},bundleSha256:hash,manifestSha256:hash,fileCount:1};
 return {runtimeKey:task,deployed:{...common,model:{...common.model},status:'deprecated',revision:1,releaseId:task+'-old'},published:{...common,model:{...common.model},status:'published',revision:2,releaseId:task+'-new'},fileComparison:[{path:'model.py',role:'runtime',status:'MATCH'}]};
}
function plus(task){const x=input(task);x.published.fileCount=2;x.fileComparison.push({path:`local_model/${task}/local-v1.pth`,role:'runtime',status:'ADDED',sha256:hash,size:10});return x;}
for(const id of ['independent-a','independent-b']){
 test('identical files remain compatible '+id,()=>assert.equal(verifyReleaseCompatibility(input(id)).registryCompatibilityCandidate,true));
 test('scoped additive manifest remains diagnostic candidate '+id,()=>{const r=verifyReleaseCompatibility(plus(id));assert.equal(r.registryCompatibilityCandidate,true);assert.equal(r.addedRuntimeFilesRequireLoaderEvidence,true);assert.equal(r.executionAuthorized,false);assert.equal(r.productionJoinAllowed,false);assert.equal(r.runtimeIdentityVerified,false);assert.equal(r.liveRuntimeVerified,false);});
 test('different scope rejected '+id,()=>{const x=plus(id);x.fileComparison[1].path='local_model/other/file.pth';assert.equal(verifyReleaseCompatibility(x).registryCompatibilityCandidate,false);});
 test('missing evidence metadata rejected '+id,()=>{const x=plus(id);delete x.fileComparison[1].sha256;assert.equal(verifyReleaseCompatibility(x).registryCompatibilityCandidate,false);});
 test('missing scope rejected '+id,()=>{const x=plus(id);delete x.runtimeKey;assert.equal(verifyReleaseCompatibility(x).registryCompatibilityCandidate,false);});
 test('changed file rejected '+id,()=>{const x=input(id);x.fileComparison[0].status='CHANGED';assert.equal(verifyReleaseCompatibility(x).registryCompatibilityCandidate,false);});
 test('wrong checkpoint or ABI rejected '+id,()=>{for(const k of ['checksum','parameterSignatureFingerprint']){const x=plus(id);x.published.model[k]='b'.repeat(64);assert.equal(verifyReleaseCompatibility(x).registryCompatibilityCandidate,false);}});
 test('added executable code is not a model candidate '+id,()=>{const x=plus(id);x.fileComparison[1].path=`local_model/${id}/extra.py`;assert.equal(verifyReleaseCompatibility(x).registryCompatibilityCandidate,false);});
 test('unsafe path rejected '+id,()=>{const x=plus(id);x.fileComparison[1].path=`local_model/${id}/../file.pth`;assert.equal(verifyReleaseCompatibility(x).registryCompatibilityCandidate,false);});
}
