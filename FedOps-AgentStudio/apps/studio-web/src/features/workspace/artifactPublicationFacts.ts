/** Display only: publication and Owner Review are separate server facts. */
export interface ReviewBinding {runId:string;snapshotDigest:string;sourceIdentityDigest:string}
export interface ReviewEvidence {runId:string;sourceIdentityDigest:string;snapshot:{snapshotDigest?:string;status?:string};ownerReview?:null|{status:string;reviewType:string;approvalRecordDigest:string}}
export function ownerReviewStatus(value:ReviewEvidence|null,binding:ReviewBinding,fresh:boolean):string {
  if(!fresh || !value)return 'UNAVAILABLE'
  if(value.runId!==binding.runId || value.sourceIdentityDigest!==binding.sourceIdentityDigest || value.snapshot.snapshotDigest!==binding.snapshotDigest)return 'IDENTITY_MISMATCH'
  const record=value.ownerReview
  if(record?.status==='OWNER_REVIEW_APPROVED' && record.reviewType==='OWNER_MANAGED' && /^[a-f0-9]{64}$/.test(record.approvalRecordDigest))return 'OWNER_REVIEW_APPROVED'
  return value.snapshot.status==='pending-review'?'REVIEW_PENDING':'NOT_REVIEWED'
}
export function artifactPublicationStatus(receipt:{artifact?:null|{status:string}}|null,fresh:boolean):string {
  if(!fresh)return 'UNAVAILABLE'
  return receipt?.artifact?.status==='published'?'PUBLISHED':'NOT_PUBLISHED'
}

/** Explain only the service that rejected the operation; never infer approval. */
export function artifactConflictAdvice(code:string):string {
  if(code.includes('READINESS_SOURCE_EVIDENCE_NOT_RELEASE_BOUND'))return 'The trusted converter requested evidence absent from the Published Release. An administrator must reconcile the Provider with the immutable Source; do not edit published files or approve unavailable evidence.'
  if(code.includes('READINESS_LOCAL_EVIDENCE_REJECTED') || /(?:^|[\s"':])(?:SOURCE_|SNAPSHOT_|VERIFIED_)/.test(code))return 'Local Published Release, Source or Snapshot evidence could not be verified. Inspect the exact error and Source identity before retrying; publication and review remain blocked.'
  return 'Registry state conflicts with this operation. Check ArtifactSet and inspect the exact Source identity before retrying.'
}
