import test from 'node:test';import assert from 'node:assert/strict';
import {currentPublishedSourceAuthority,publishedDeliverySourceAuthority}from '../src/integrations/sourceAuthority.js';
import {sourceArtifactSet,owner}from './fixtures/source-artifact-sample.mjs';
import {manifestDigest}from '../src/services/platformArtifactSets.js';
const clone=x=>structuredClone(x);
function fixture(){const m=sourceArtifactSet(),s=m.provenance.source;const task={_id:m.taskId,ownerId:owner,registryStatus:'published',currentPublishedReleaseId:s.releaseId};const release={taskId:m.taskId,releaseId:s.releaseId,status:'published',revision:s.revision,modelVersionId:m.modelVersionId,bundleSha256:s.sourceReleaseBundleSha256,manifestSha256:s.sourceReleaseManifestSha256};const model={_id:m.modelVersionId,taskId:m.taskId,status:'ready',checksum:m.modelSha256,parameterSignatureFingerprint:m.modelContract.parameterSignatureFingerprint};const deps={tasks:{findById:async id=>id===task._id?task:null},releases:{findOne:async()=>release},models:{findById:async()=>model}};return{m,task,release,model,deps};}
function reseal(m){const s=m.provenance.source;const{sourceIdentityDigest,verifiedAt,releaseStatusAtVerification,...identity}=s;s.sourceIdentityDigest=manifestDigest(identity);m.sourceFingerprint=s.sourceIdentityDigest;}
test('authority requires actual current Published bytes/model/Owner and configured realm, never label alone',async()=>{const h=fixture(),s=h.m.provenance.source,before=process.env.FEDOPS_SOURCE_AUTHORITIES;try{process.env.FEDOPS_SOURCE_AUTHORITIES=JSON.stringify([{schemaVersion:'1.0.0',authorityId:'test',canonicalServerId:'canonical',historicalServerIds:[s.serverId],backendBaseUrl:'http://backend/fedops'}]);let p=await currentPublishedSourceAuthority(h.m,'canonical',h.deps);assert.equal(p.ownerId,owner);assert.equal(p.sourceIdentityDigest,s.sourceIdentityDigest);
for(const field of ['taskId','releaseId','modelVersionId','sourceReleaseBundleSha256','sourceReleaseManifestSha256','checkpointSha256','parameterSignatureFingerprint']){const m=clone(h.m);m.provenance.source[field]=field.endsWith('Id')?'f'.repeat(24):'f'.repeat(64);reseal(m);assert.equal(await currentPublishedSourceAuthority(m,'canonical',h.deps),null,field);}
h.task.registryStatus='withdrawn';assert.equal(await currentPublishedSourceAuthority(h.m,'canonical',h.deps),null);h.task.registryStatus='published';h.model.status='failed';assert.equal(await currentPublishedSourceAuthority(h.m,'canonical',h.deps),null);h.model.status='ready';assert.equal(await currentPublishedSourceAuthority(h.m,'foreign',h.deps),null);delete process.env.FEDOPS_SOURCE_AUTHORITIES;assert.equal(await currentPublishedSourceAuthority(h.m,'canonical',h.deps),null);
}finally{if(before===undefined)delete process.env.FEDOPS_SOURCE_AUTHORITIES;else process.env.FEDOPS_SOURCE_AUTHORITIES=before;}});

test('historical delivery authority requires an existing exact PUBLISHED set and never permits publication',async()=>{
 const h=fixture(),before=process.env.FEDOPS_SOURCE_AUTHORITIES;
 try{process.env.FEDOPS_SOURCE_AUTHORITIES=JSON.stringify([{schemaVersion:'1.0.0',authorityId:'test',canonicalServerId:'canonical',historicalServerIds:[h.m.provenance.source.serverId],backendBaseUrl:'http://backend/fedops'}]);
 h.task.currentPublishedReleaseId='release-new';h.release.status='deprecated';h.release.publishedAt=new Date('2025-01-01');
 const stored={status:'published',manifest:h.m,manifestSha256:manifestDigest(h.m)};
 h.deps.sets={findOne:async()=>stored};
 assert.equal(await currentPublishedSourceAuthority(h.m,'canonical',h.deps),null);
 assert.ok(await publishedDeliverySourceAuthority(h.m,'canonical',h.deps));
 for(const status of ['ready','draft']){stored.status=status;assert.equal(await publishedDeliverySourceAuthority(h.m,'canonical',h.deps),null);}
 stored.status='published';stored.manifestSha256='f'.repeat(64);assert.equal(await publishedDeliverySourceAuthority(h.m,'canonical',h.deps),null);
 stored.manifestSha256=manifestDigest(h.m);h.release.withdrawnAt=new Date();assert.equal(await publishedDeliverySourceAuthority(h.m,'canonical',h.deps),null);
 }finally{if(before===undefined)delete process.env.FEDOPS_SOURCE_AUTHORITIES;else process.env.FEDOPS_SOURCE_AUTHORITIES=before;}
});
