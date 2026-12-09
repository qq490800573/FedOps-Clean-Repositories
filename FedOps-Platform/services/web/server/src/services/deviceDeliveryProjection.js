import {snapshotArtifactEntries} from '../lib/releaseSnapshot.js';
/** Read-only Android projection. No tokens, approvals or durable state are created here. */
export function artifactPublication(release,set,verifiedManifestDigest,{origin=null}={}) {
 const s=set?.manifest?.provenance?.source;
 if(!set)return {status:'NOT_PUBLISHED',sourceReleaseId:release?.releaseId??null,revision:release?.revision??null};
 const extended=Boolean(release?.extensionKey);
 let source=release, referenceValid=!extended;
 if(extended && origin && ['published','deprecated'].includes(release.status) && !release.withdrawnAt && !release.publicationPreparedBy && release.publishedAt && origin.status==='deprecated' && !origin.withdrawnAt && !origin.publicationPreparedBy && origin.publishedAt){
  try{referenceValid=snapshotArtifactEntries(release,[set],[origin]).length===1;source=origin;}catch{referenceValid=false;}
 }
 const matches=!!(referenceValid&&release&&source&&s&&set.status==='published'&&s.releaseId===source.releaseId&&s.revision===source.revision&&String(set.modelVersionId)===String(release.modelVersionId)&&set.manifestSha256===verifiedManifestDigest&&s.sourceReleaseBundleSha256===source.bundleSha256&&s.sourceReleaseManifestSha256===source.manifestSha256);

 return {status:matches?'PUBLISHED':'IDENTITY_MISMATCH',sourceReleaseId:s?.releaseId??null,revision:s?.revision??null,...(extended?{includedReleaseId:release.releaseId,includedRevision:release.revision}:{}),artifactSetId:set.artifactSetId,artifactSetDigest:set.manifestSha256,
  snapshotReview:{status:'APPROVAL_RECORDED_AT_PUBLICATION',evidenceSource:'server-publication-record',snapshotDigest:set.manifest?.provenance?.snapshotDigest,approvalRecordDigest:set.manifest?.provenance?.approvalRecordDigest},
  integrity:{status:set.readyAt?'REGISTRY_VERIFIED_AT_PUBLICATION':'NOT_REPORTED',evidenceSource:'server-registry-record'},runtime:set.manifest?.runtime,updatedAt:set.updatedAt??set.publishedAt??null};
}
export function deviceDeliveryProjection(row,publication,{now=new Date(),manifestAvailable=false}={}) {
 const a=row.modelAccess||{},binding=row.binding||{},installed=a.installedVerification?.status==='INSTALLED_VERIFIED';
 const exactVersion=publication?.includedReleaseId!==undefined
  ? publication.includedReleaseId===binding.releaseId&&publication.includedRevision===binding.revision&&publication.sourceReleaseId===binding.sourceReleaseId&&publication.revision===binding.sourceRevision
  : binding.sourceReleaseId===undefined&&binding.sourceRevision===undefined&&publication?.sourceReleaseId===binding.releaseId;
 const exact=publication?.status==='PUBLISHED'&&exactVersion&&publication.artifactSetId===binding.artifactSetId&&publication.artifactSetDigest===binding.artifactSetManifestSha256;
 const accessActive=['AUTHORIZED','INSTALLED'].includes(row.status)&&new Date(row.expiresAt).getTime()>now.getTime();
 const live=exact&&accessActive&&manifestAvailable;
 const reviews=(row.executionReviews||[]).filter(e=>e.scopeValid===true);
 const verified=reviews.some(e=>e.evidence?.checks&&['parameterRoundtrip','forwardBackward','optimizerStep','nonzeroUpdate','optimizerParity'].every(k=>e.evidence.checks[k]===true));
 const certified=reviews.some(e=>['certified','authorized'].includes(e.status)&&e.deviceCertification==='owner-certified');
 const technical = reviews.some(e => e.status === 'authorized' && e.executionAuthorized === true &&
  new Date(e.expiresAt).getTime() > now.getTime() &&
  e.deviceCertification === 'server-validated-device-evidence' &&
  e.evidenceTrust === 'device-reported-technical-validation');
 const certification = certified ? 'OWNER_CERTIFIED' : technical ? 'SERVER_VALIDATED_DEVICE_EVIDENCE' : 'NOT_CERTIFIED';
 const artifactReady=live&&installed&&verified&&row.compatibility?.trainingApiAvailable===true;
 const executionReady=artifactReady&&(certified||technical)&&a.executionReadiness?.status==='EXECUTION_READY';
 return {schemaVersion:'1.0.0',serverId:binding.serverId,accountId:row.accountId,deviceId:row.deviceId,taskId:row.taskId,releaseId:binding.releaseId,artifactSetId:binding.artifactSetId,artifactSetDigest:binding.artifactSetManifestSha256,
  publication:{status:exact?'PUBLISHED':'IDENTITY_MISMATCH'},modelAccess:{status:a.approvalStatus??row.status,grantStatus:row.status,grantExpiresAt:['APPROVED','REVOKED'].includes(a.approvalStatus)?row.expiresAt:null,active:accessActive},
  // Downloads already use the authenticated Manifest/file API, not an independently renewable bearer token.
  download:{status:live?'AVAILABLE':'NOT_AUTHORIZED',credentialType:'authenticated-manifest',credentialExpiresAt:accessActive?row.expiresAt:null,credentialStatus:live?'AVAILABLE':accessActive?'UNAVAILABLE':'EXPIRED_OR_NOT_GRANTED',transfer:row.transfer?.stage??'NOT_REPORTED'},
  installation:{status:installed?'VERIFIED':'NOT_VERIFIED',evidenceSource:installed?'device-reported-source-bound':'none',manifestDigest:a.installedVerification?.manifestSha256??null},
  integrity:{status:installed?'DEVICE_REPORTED_VERIFIED':'NOT_VERIFIED',evidenceSource:'device'},runtime:{status:verified?'DEVICE_VERIFICATION_REPORTED':row.compatibility?.status??'NOT_REPORTED',evidenceSource:certified?'device-owner-reviewed':'device-reported',certification},
  execution:{status:executionReady?'AUTHORIZED':'NOT_AUTHORIZED',evidenceSource:certified?'server-owner-reviewed':technical?'server-validated-device-evidence':'none'},
  preFl:{artifactReady,executionReady,fitStatus:'FIT_NOT_STARTED_BY_DELIVERY'},
  nextAction:!exact?'WAIT_FOR_ARTIFACT_PUBLICATION':!accessActive?row.status==='PENDING'?'WAIT_FOR_OWNER_APPROVAL':'REQUEST_MODEL_ACCESS':!manifestAvailable?'REFRESH_DOWNLOAD_CREDENTIAL':!installed?'DOWNLOAD_AND_INSTALL':!verified?'VERIFY_MODEL':!executionReady?'REQUEST_EXECUTION_AUTHORIZATION':'READY_FOR_FL',checkedAt:now.toISOString()};
}
