import test from 'node:test';import assert from 'node:assert/strict';import fs from 'node:fs';
import {makePlatformArtifactSetsService,manifestDigest} from '../src/services/platformArtifactSets.js';
import {sourceArtifactSet,bytes,owner} from './fixtures/source-artifact-sample.mjs';
import {immutableArtifactFileName} from '../src/lib/platformArtifactRegistry.js';
function fixture(){const m=sourceArtifactSet(),s=m.provenance.source;let authorized=true,changed=false,revokeRead=false;const member='f'.repeat(24);
 const task={_id:m.taskId,ownerId:owner,registryStatus:'published',currentPublishedReleaseId:s.releaseId};
 const release={taskId:m.taskId,releaseId:s.releaseId,revision:s.revision,status:'published',modelVersionId:m.modelVersionId,bundleSha256:s.sourceReleaseBundleSha256,manifestSha256:s.sourceReleaseManifestSha256};
 const set={...m,manifest:m,manifestSha256:manifestDigest(m),status:'ready',files:m.files.map(f=>({...f,registryFileName:immutableArtifactFileName(m.artifactSetId,f)}))};let authChecks=0;
 const service=makePlatformArtifactSetsService({serverId:()=> 'local',TaskModel:{findById:async()=>task},ReleaseModel:{findOne:async()=>release},ModelVersionModel:{findById:async()=>({taskId:m.taskId,status:'ready',checksum:m.modelSha256,parameterSignatureFingerprint:m.modelContract.parameterSignatureFingerprint})},ArtifactSetModel:{findOne:async()=>set,findOneAndUpdate:async(q,u)=>{assert.equal(q.status,'ready');changed=true;Object.assign(set,u.$set);return set;}},approval:async()=>({reviewPolicy:'TASK_AUTHORIZED',taskId:m.taskId,sourceAccountKey:s.accountKey}),authorize:async(actor,taskId)=>{authChecks++;assert.equal(taskId,m.taskId);if(!actor?._id||!authorized)throw Object.assign(Error('TASK_DEVELOPER_REQUIRED'),{status:403});},download:async({destination})=>{if(revokeRead)authorized=false;fs.writeFileSync(destination,bytes);},fileHash:async()=>({sha256:m.files[0].sha256,size:bytes.length})});
 return{service,set,m,member,deny:()=>authorized=false,revokeDuringRead:()=>revokeRead=true,changed:()=>changed,checks:()=>authChecks};}
test('Participant publishes only verified immutable set; actual publisher is stored; duplicate is idempotent',async()=>{const h=fixture();const r=await h.service.publishArtifactSet(h.m.artifactSetId,{_id:h.member});assert.equal(r.status,'published');assert.equal(r.publishedBy,h.member);assert.ok(h.checks()>=3);assert.equal(await h.service.publishArtifactSet(h.m.artifactSetId,{_id:h.member}),r);});
test('revocation or unauthenticated actor prevents publication without changing state',async()=>{for(const actor of [null,{_id:'f'.repeat(24)}]){const h=fixture();if(actor)h.deny();await assert.rejects(h.service.publishArtifactSet(h.m.artifactSetId,actor));assert.equal(h.changed(),false);}});
test('wrong Source/hash rejects even a permitted publisher',async()=>{const h=fixture();h.m.provenance.source.checkpointSha256='0'.repeat(64);await assert.rejects(h.service.publishArtifactSet(h.m.artifactSetId,{_id:h.member}),/MANIFEST_CHANGED|DIGEST_MISMATCH|MISMATCH/);assert.equal(h.changed(),false);});

test('revocation during Registry byte verification fences the publication commit',async()=>{const h=fixture();h.revokeDuringRead();await assert.rejects(h.service.publishArtifactSet(h.m.artifactSetId,{_id:h.member}),/TASK_DEVELOPER_REQUIRED/);assert.equal(h.changed(),false);});
test('corrupt stored Artifact bytes/hash cannot be published',async()=>{const h=fixture();h.set.files[0].sha256='0'.repeat(64);await assert.rejects(h.service.publishArtifactSet(h.m.artifactSetId,{_id:h.member}),/MISMATCH/);assert.equal(h.changed(),false);});

test('Published readiness retries are read-only and bound to the original manifest', async () => {
  const h = fixture();
  await h.service.publishArtifactSet(h.m.artifactSetId, { _id: h.member });
  const publishedAt = h.set.publishedAt;
  const sha = h.set.manifestSha256;
  h.set.manifestSha256 = '0'.repeat(64);
  await assert.rejects(h.service.readArtifactReadiness(h.m.taskId, h.m.artifactSetId), /READINESS_ARTIFACT_IDENTITY_MISMATCH/);
  h.set.manifestSha256 = sha;
  for (let attempt = 0; attempt < 2; attempt++) {
    const receipt = await h.service.readArtifactReadiness(h.m.taskId, h.m.artifactSetId);
    assert.equal(receipt.status, 'PASS');
    assert.equal(receipt.manifestSha256, sha);
    assert.equal(receipt.files[0].status, 'verified');
    assert.equal(h.set.publishedAt, publishedAt);
  }
});

test('Ready state cannot produce a Published receipt', async () => {
  const h = fixture();
  await assert.rejects(h.service.readArtifactReadiness(h.m.taskId, h.m.artifactSetId), /READINESS_PUBLISHED_ARTIFACT_REQUIRED/);
  assert.equal(h.changed(), false);
});
