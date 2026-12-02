import { artifactSet } from './platform-artifact-samples.mjs';
import { manifestDigest } from '../../src/services/platformArtifactSets.js';
import crypto from 'node:crypto';
export const bytes = Buffer.from('source-bound artifact test');
export const sha = crypto.createHash('sha256').update(bytes).digest('hex');
export const owner = 'c'.repeat(24);
export function sourceArtifactSet() {
  const m=structuredClone(artifactSet);
  Object.assign(m,{schemaVersion:'1.2.0',taskId:'a'.repeat(24),modelVersionId:'b'.repeat(24),artifactSetId:'source-unit',modelSha256:'d'.repeat(64),capabilityProfile:'inference-only'});
  m.modelContract.parameterSignatureFingerprint='e'.repeat(64);
  m.runtime={id:'android-unit',version:'1.0+src.exact',versionRange:'=1.0+src.exact',requiredCapabilities:['local-inference','explicit-parameter-inputs']};
  const source={schemaVersion:'1.0.0',serverId:'local',accountKey:'account-unit',localProjectId:'local:p',taskId:m.taskId,modelVersionId:m.modelVersionId,
    releaseId:'release-550e8400-e29b-41d4-a716-446655440000',revision:6,checkpointSha256:m.modelSha256,parameterSignatureFingerprint:m.modelContract.parameterSignatureFingerprint,
    sourceInventoryDigest:'1'.repeat(64),configurationDigest:'2'.repeat(64),sourceReleaseBundleSha256:'3'.repeat(64),sourceReleaseManifestSha256:'4'.repeat(64),runtimeProtocolDigest:'5'.repeat(64),sourceCatalogDigest:'6'.repeat(64)};
  source.sourceIdentityDigest=manifestDigest(source);source.verifiedAt='2026-10-21T00:00:00Z';source.releaseStatusAtVerification='ready';
  m.sourceFingerprint=source.sourceIdentityDigest;
  m.provenance={identityKind:'release-snapshot-v2',source,snapshotDigest:'7'.repeat(64),approvalRecordDigest:'8'.repeat(64),runtimeEvidenceDigest:'9'.repeat(64),executionEvidenceDigest:'a'.repeat(64),bundleSha256:'b'.repeat(64),conversionRunId:'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa'};
  const roles=['inference-model','initial-parameters','parameter-mapping','preprocessing-contract','data-contract','training-contract','runtime-target','runtime-capability-evidence','source-provenance','snapshot','approval-evidence','conversion-report'];
  m.files=roles.map(role=>({path:role==='snapshot'?'contracts/snapshot.json':role==='approval-evidence'?'contracts/approval-record.json':`files/${role}.bin`,role,sha256:sha,size:bytes.length,format:'binary',version:'1.0.0',required:true,runtimeCompatibility:{id:m.runtime.id,version:m.runtime.version}}));
  m.fileStorage=m.files.map(f=>({path:f.path,storageKind:'registry-blob',storageReference:m.artifactSetId}));return m;
}
