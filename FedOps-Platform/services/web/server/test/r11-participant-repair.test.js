import test from 'node:test';
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {makeParticipantModelAccess} from '../src/services/participantModelAccessCore.js';
const digest=x=>createHash('sha256').update(JSON.stringify(x)??'undefined').digest('hex');
function fixture({deny=false,conflict=false,multiple=false,preferred=null}={}){
 const t='a'.repeat(24),u='b'.repeat(24),d='device-'+'c'.repeat(64),h='d'.repeat(64),r='release-x',now=new Date('2026-01-01T00:00:00Z');
 const task={_id:t,registryStatus:'published',currentPublishedReleaseId:r};
 const release={taskId:t,releaseId:r,revision:1,status:'published',modelVersionId:'m',bundleSha256:h,manifestSha256:h};
 const manifest={schemaVersion:'1.2.0',status:'ready',targetPlatform:'android',taskId:t,modelVersionId:'m',artifactSetId:'a',provenance:{source:{taskId:t,modelVersionId:'m',releaseId:r,revision:1,sourceReleaseBundleSha256:h,sourceReleaseManifestSha256:h,sourceIdentityDigest:h},snapshotDigest:h},publicationPolicy:{deviceCertification:'not-certified'},runtime:{id:'ort',version:'1'}};
 const set={targetPlatform:'android',taskId:t,modelVersionId:'m',schemaVersion:'1.2.0',status:'published',artifactSetId:'a',manifest,manifestSha256:digest(manifest)};
 const secondManifest={...manifest,artifactSetId:'second'};
 const second={...set,artifactSetId:'second',manifest:secondManifest,manifestSha256:digest(secondManifest)};
 const reference={taskId:t,releaseId:r,revision:release.revision,modelVersionId:'m',artifactSetId:'second',manifestSha256:second.manifestSha256};
 const dev={_id:d,androidApi:35,abis:['arm64-v8a'],runtimeCapabilities:['ort-library-loaded']};
 let row, writes=0, issues=0;
 const requests={findOne:async()=>structuredClone(row),findOneAndUpdate:async(q,op)=>{if(conflict||Object.entries(q).some(([k,v])=>row[k]!==v))return null;writes++;Object.assign(row,op.$set);for(const [k,v] of Object.entries(op.$inc??{}))row[k]+=v;return structuredClone(row);}};
 const delivery={installedManifest:async()=>({installationVerified:true,manifest:{requestId:row._id,requestAttempt:row.attempt,manifestSha256:h}}),manifest:async()=>({}),issueForParticipant:async()=>{issues++;const binding={...row.binding,requestId:row._id,requestAttempt:row.attempt,recipientAccountId:u,deviceId:d,grantExpiresAt:row.grantExpiresAt.toISOString(),runtimeCompatibility:row.compatibility};return {status:'download-authorized',executionAuthorized:false,deviceCertification:'not-certified',binding,bindingSha256:digest(binding),deliveryReleaseId:'device-'+digest(binding)}}};
 const core=makeParticipantModelAccess({tasks:{findById:async()=>task},releases:{findOne:async()=>release},sets:{find:async q=>(multiple?[set,second]:[set]).filter(s=>!q.artifactSetId||s.artifactSetId===q.artifactSetId)},devices:{findOne:async()=>dev},requests,permissions:async()=>({canDownloadModels:!deny,isParticipant:true}),delivery,requirements:async()=>({androidApplicationAbi:{minimumVersion:'1.0.0'},serverVerification:{ortVersion:'1'}}),manifestDigest:digest,serverId:()=> 'srv',now:()=>now,resolveArtifactReference:async()=>preferred?preferred(reference):null});
 const binding=core.bindingFor(task,release,set),compatibility={status:'DOWNLOAD_COMPATIBLE',evidence:'device-reported',applicationAbi:'1.0.0',minimumApplicationAbi:'1.0.0',trainingApiAvailable:true,ortVersion:'1',androidApi:35,abis:['arm64-v8a'],deviceCertified:false};
 row={_id:'download-'+digest({binding,deviceId:d,accountId:u}),taskId:t,accountId:u,deviceId:d,binding,status:'INSTALLED',revision:5,attempt:1,grantId:'device-'+h,grantExpiresAt:new Date('2025-12-31'),installedVerification:{deviceId:d,manifestSha256:h,fileCount:29,at:new Date('2025-12-30')},compatibility};
 const body={deviceId:d,releaseId:r,runtime:{applicationAbi:'1.0.0',ortVersion:'1',trainingApiAvailable:true}};
 return {source:()=>core.source(task,r),old:set,next:second,run:(extra={})=>core.request(t,{_id:u},{...body,...extra}),row,counts:()=>[writes,issues]};
}
test('normal receipt stays installed even with retry',async()=>{const f=fixture();assert.equal((await f.run({retry:true})).status,'INSTALLED');assert.deepEqual(f.counts(),[0,0]);});
test('explicit repair issues new attempt, never execution grant',async()=>{const f=fixture();const x=await f.run({repairInstallation:true});assert.equal(x.status,'AUTHORIZED');assert.equal(x.executionAuthorized,false);assert.equal(f.row.attempt,2);assert.equal(f.row.installedVerification,null);assert.deepEqual(f.counts(),[3,1]);});
test('denied participant cannot repair',async()=>{const f=fixture({deny:true});await assert.rejects(f.run({repairInstallation:true}),/DOWNLOAD_ACCESS_DENIED/);assert.deepEqual(f.counts(),[0,0]);});
test('revoked row cannot repair',async()=>{const f=fixture();f.row.status='REVOKED';await assert.rejects(f.run({repairInstallation:true}),/DOWNLOAD_ACCESS_REVOKED_OR_REJECTED/);assert.deepEqual(f.counts(),[0,0]);});
test('CAS conflict does not issue grant',async()=>{const f=fixture({conflict:true});await assert.rejects(f.run({repairInstallation:true}),/DOWNLOAD_REQUEST_CONFLICT/);assert.deepEqual(f.counts(),[0,0]);});
test('invalid repair type rejected',async()=>{const f=fixture();await assert.rejects(f.run({repairInstallation:'true'}),/DOWNLOAD_REQUEST_INVALID/);});
test('duplicate repair while authorized reuses grant',async()=>{const f=fixture();await f.run({repairInstallation:true});assert.equal((await f.run({repairInstallation:true})).status,'AUTHORIZED');assert.deepEqual(f.counts(),[3,1]);});

test('multiple current sets fail closed without an explicit reference',async()=>{
 const f=fixture({multiple:true});
 await assert.rejects(f.source(),/DOWNLOAD_ARTIFACT_AMBIGUOUS/);
});
test('trusted reference selects exact new identity without inheriting the old receipt',async()=>{
 const f=fixture({multiple:true,preferred:ref=>ref});
 assert.equal((await f.source()).set.artifactSetId,f.next.artifactSetId);
 assert.notEqual((await f.source()).set.manifestSha256,f.row.binding.artifactSetManifestSha256);
 assert.equal(f.row.status,'INSTALLED');
 assert.deepEqual(f.counts(),[0,0]);
 const rollback=fixture({multiple:true,preferred:ref=>({...ref,artifactSetId:f.old.artifactSetId,manifestSha256:f.old.manifestSha256})});
 assert.equal((await rollback.run()).status,'INSTALLED');
 assert.deepEqual(rollback.counts(),[0,0]);
});
test('trusted reference rejects wrong scope or manifest digest',async()=>{
 for(const edit of [ref=>({...ref,revision:2}),ref=>({...ref,manifestSha256:'f'.repeat(64)})]){
  await assert.rejects(fixture({multiple:true,preferred:edit}).source(),/DOWNLOAD_ARTIFACT_IDENTITY_MISMATCH/);
 }
});
