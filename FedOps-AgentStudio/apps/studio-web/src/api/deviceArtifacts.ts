import { getVerifiedBinary, getVerifiedLocalBundle, getJson, postJson, HttpError } from './androidHttp'
import type { WorkspaceRun } from './workspace'

export type DeviceConversionRun = Omit<WorkspaceRun, 'kind'> & {
  kind: 'generic-device-artifact-verify' | 'generic-device-artifact-publish'
}

export interface DeviceArtifactPreflight {
  model: { taskId: string; modelVersionId: string; checkpointSha256: string; parameterSignatureFingerprint: string }
  provider: { id: string; version: string }
  snapshot: { schemaVersion: string; snapshotDigest: string; status: string; reviewerEligible: boolean }
  runtime: { targetId: string; targetVersion: string; artifactCapabilities: string[]; missingCapabilities: string[]; evidenceKind: string; evidenceDigest: string; approvedTargetSelected: boolean }
  verification: { ready: boolean; mode: string }
  publication: { ready: boolean; reasonCodes: string[]; status: string }
  deviceInferenceVerified: false
  deviceTrainingVerified: false
}
const readJson = <T,>(url: string, signal?: AbortSignal) => getJson<T>(url, signal, 30000)
const writeJson = <T,>(url: string, body?: object) => postJson<T>(url, body, undefined, 120000)
const base = '/api/v1/federated-learning/device-conversions'
const path = (id: string) => `${base}/${encodeURIComponent(id)}`
export const getDeviceArtifactPreflight = (id: string, signal?: AbortSignal) => readJson<DeviceArtifactPreflight>(`${path(id)}/contract-preflight`, signal)
export const verifyDeviceArtifactLocally = (id: string, idempotencyKey: string, releaseId?: string, builderProfile: 'inference' | 'ort-training-v1' = 'inference') => writeJson<DeviceConversionRun>(`${path(id)}/verify-local`, { idempotencyKey, ...(builderProfile === 'inference' ? {} : { builderProfile }), ...(releaseId === undefined ? {} : { releaseId }) })
export const getConversionRun = (id: string, runId: string, signal?: AbortSignal) => readJson<DeviceConversionRun>(`${path(id)}/runs/${encodeURIComponent(runId)}`, signal)
export const localVerifiedBundleUrl = (id: string, runId: string) => `${path(id)}/runs/${encodeURIComponent(runId)}/bundle`
export const downloadVerifiedLocalBundle = (id: string, runId: string, sha256: string) => getVerifiedLocalBundle(localVerifiedBundleUrl(id, runId), sha256)
export const publishVerifiedBundle = (id: string, runId: string, snapshotDigest: string) => writeJson<DeviceConversionRun>(`${path(id)}/runs/${encodeURIComponent(runId)}/publish`, { snapshotDigest })
export const submitContractReview = (id: string, source?: { runId: string; snapshotDigest: string }) => writeJson<DeviceArtifactPreflight>(`${path(id)}/approval/submit`, source)
export const generateContractDraft = (id: string, runId?: string) => readJson<{ snapshot: Record<string, unknown> }>(`${path(id)}/review-draft${runId ? `?runId=${encodeURIComponent(runId)}` : ''}`)
export const approveContractReview = (id: string, reviewedDigest: string, runId?: string) => writeJson<DeviceArtifactPreflight>(`${path(id)}/approval/approve`, { reviewedDigest, acknowledgeDeviceNotTested: true, ...(runId ? { runId } : {}) })

export interface SourceReviewState extends DeviceArtifactPreflight {
  reviewPolicy?: 'OWNER_MANAGED' | 'TASK_AUTHORIZED'
  ownerReview?: null | {status:string;reviewerIdentity:string;timestamp:string;reviewType:'OWNER_MANAGED';approvalRecordDigest:string}
  snapshot: DeviceArtifactPreflight['snapshot'] & { sourceBound: true }
  runId: string
  sourceIdentityDigest: string
  bundleSha256: string
  serverVerification?: null | { scope: string; verificationDigest: string; checks: Record<string, string>; parameterCount: number; changedParameterTensorCount: number }
  deviceCertification?: { status: string; reasonCodes: string[]; activationAllowed: false }
  registry: { status: string; reasonCodes: string[]; artifactSetId: string | null }
}
export const getSourceReview = (id: string, runId: string, signal?: AbortSignal) =>
  readJson<SourceReviewState>(`${path(id)}/approval?runId=${encodeURIComponent(runId)}`, signal)

export const listConversionRuns = (id: string, signal?: AbortSignal) => readJson<{ items: DeviceConversionRun[] }>(`${path(id)}/runs`, signal)

export interface AndroidReleaseContext {
  status: 'resolved' | 'ambiguous' | 'unverified' | 'unavailable' | 'not-submitted'
  serverId: string
  accountKey: string
  localProjectId: string
  taskId: string
  release: null | {
    releaseId: string; revision: number; status: string
    modelIdentity: DeviceArtifactPreflight['model']
  }
  candidates?: { releaseId: string; revision: number; status: string }[]
  snapshots: { snapshotDigest: string; status: 'pending-review' | 'approved' }[]
  evidence: { runId: string; status: 'matched' | 'historical' | 'invalid' }[]
  reasonCodes: string[]
  writesSupported: false
  conversionSupported?: boolean
  currentPublishedReleaseId?: string | null
  publishedStatus?: string
  sourceAuthority?: string
  registryReleaseUrl?: string | null
  sourceIdentityDigest?: string
}

/** The Backend remains authoritative; this also fails closed for stale UI DTOs. */
export function androidReleaseEligible(context: AndroidReleaseContext | null): boolean {
  return Boolean(context?.status === 'resolved' && context.release?.status === 'published'
    && context.publishedStatus === 'published'
    && context.currentPublishedReleaseId === context.release.releaseId
    && context.conversionSupported && context.sourceIdentityDigest)
}

export function runMatchesAndroidSource(run: DeviceConversionRun, context: AndroidReleaseContext | null): boolean {
  const source = run.result?.sourceProvenance as Record<string, unknown> | undefined
  const release = context?.release
  return Boolean(context?.status === 'resolved' && release && source &&
    Object.entries({ serverId: context.serverId, accountKey: context.accountKey,
      localProjectId: context.localProjectId,
      releaseId: release.releaseId, revision: release.revision, ...release.modelIdentity })
      .every(([key, value]) => source[key] === value) &&
    typeof context.sourceIdentityDigest === 'string' && context.sourceIdentityDigest === source.sourceIdentityDigest && run.result?.sourceIdentityDigest === source.sourceIdentityDigest)
}
export const getAndroidReleaseContext = (id: string, releaseId?: string, signal?: AbortSignal, publicationOnly = false) => {
  const query=new URLSearchParams({...(releaseId?{releaseId}:{}),...(publicationOnly?{publicationOnly:'true'}:{})}).toString()
  return readJson<AndroidReleaseContext>(`${path(id)}/release-context${query?'?'+query:''}`,signal)
}

/** A navigation/lookup hint, never proof of remote Release or Android readiness. */
export interface AndroidReleaseTarget {
  serverId: string
  accountKey: string
  localProjectId: string
  taskId: string
  releaseId?: string
  revision?: number
}
export type SubmittedReleaseHint = Pick<AndroidReleaseTarget, 'releaseId' | 'revision'> & { releaseId: string }

/** Presence check only: Main supplies an opaque string; the server validates transport and identity. */
export const isReleaseId = (value: unknown): value is string => typeof value === 'string' && value.trim().length > 0

export function submittedReleaseHint(runs: WorkspaceRun[], projectId: string): SubmittedReleaseHint | undefined {
  // Same flat result fields as Main's existing success message. Runs arrive newest first.
  const run = runs.find(item => item.localProjectId === projectId && item.kind === 'release-candidate'
    && item.status === 'succeeded')
  if (!isReleaseId(run?.result?.releaseId)) return undefined
  return { releaseId: run.result.releaseId as string,
    revision: typeof run.result.revision === 'number' && Number.isInteger(run.result.revision) && run.result.revision > 0
      ? run.result.revision : undefined }
}

export async function getAndroidTargetContext(target: AndroidReleaseTarget, signal?: AbortSignal, publicationOnly = false): Promise<AndroidReleaseContext> {
  const next = await getAndroidReleaseContext(target.localProjectId, target.releaseId, signal, publicationOnly)
  if (next.serverId !== target.serverId || next.accountKey !== target.accountKey
    || next.localProjectId !== target.localProjectId || next.taskId !== target.taskId
    || (next.release && ((target.releaseId && next.release.releaseId !== target.releaseId)
      || (target.revision !== undefined && next.release.revision !== target.revision)))) {
    return { status: 'unverified', serverId: target.serverId, accountKey: target.accountKey,
      localProjectId: target.localProjectId, taskId: target.taskId, release: null, snapshots: [], evidence: [],
      reasonCodes: ['CONTEXT_IDENTITY_MISMATCH'], writesSupported: false }
  }
  return next
}

/** Publication authority only; no Android readiness/approval inference. */
export const publishedReleaseEligible = (context: AndroidReleaseContext | null): boolean => Boolean(context?.status === 'resolved' && context.release?.status === 'published' && context.publishedStatus === 'published' && context.currentPublishedReleaseId === context.release.releaseId)
export const getPublishedReleaseContext = (target: AndroidReleaseTarget, signal?: AbortSignal) => getAndroidTargetContext(target, signal, true)

export function androidReleaseMessage(context: AndroidReleaseContext | null, error?: unknown): string {
  if (error !== undefined) {
    const message = error instanceof Error ? error.message : typeof error === 'string' ? error : ''
    if (/CONTEXT_IDENTITY_MISMATCH/i.test(message)) return 'The selected release belongs to a different session, workspace or task. Return to Task Test and verify again.'
    if (/403|ACCESS_DENIED|permission/i.test(message)) return 'You do not have permission to verify this release on the selected server.'
    if (/401|authentication/i.test(message)) return 'Sign in again to verify this release.'
    if (/404|NOT_FOUND/i.test(message)) return 'This release could not be found on the selected server.'
    return 'Android verification is unavailable. Check your connection and try again.'
  }
  if (!context) return 'Pending Verification'
  if (context.reasonCodes.includes('CONTEXT_IDENTITY_MISMATCH')) return 'The returned identity does not match the selected session, workspace or release. Refresh and verify again.'
  if (context.reasonCodes.includes('OWNER_PUBLISH_REQUIRED') || (context.release && (context.release.status !== 'published' || context.publishedStatus !== 'published' || context.currentPublishedReleaseId !== context.release.releaseId))) return 'Complete Owner Publish first.'
  if (context.reasonCodes.includes('REMOTE_RELEASE_NOT_FOUND')) return 'This release could not be found on the selected server.'
  if (context.reasonCodes.includes('CONVERSION_PROVIDER_MISSING')) return 'Unsupported model: no trusted Android conversion adapter matches this Published Release. Conversion cannot start; a versioned adapter and compatibility evidence are required.'
  if (context.reasonCodes.includes('SOURCE_MODEL_MANIFEST_MISSING')) return 'Source Identity unverified: local source/model evidence is missing. Restore the exact Published Release workspace files and verify again.'
  if (context.reasonCodes.includes('SOURCE_EXECUTION_EVIDENCE_UNAVAILABLE')) return 'Source Identity unverified: exact source/protocol evidence could not be verified. Conversion is blocked; no prior conversion is required to start a supported source.'
  if (context.reasonCodes.includes('CONVERSION_OUTPUT_STORE_REQUIRED')) return 'Conversion blocked: the persistent conversion output store is not configured.'
  const conversionErrors = ['UNSUPPORTED_OPERATOR','UNSUPPORTED_OPTIMIZER','MISSING_DATA_CONTRACT','MISSING_MODEL_EXPORT','SOURCE_IDENTITY_MISMATCH','PARAMETER_CONTRACT_MISMATCH','RUNTIME_CAPABILITY_MISMATCH']
  const blocked = context.reasonCodes.find(code => conversionErrors.includes(code))
  if (blocked) return blocked === 'MISSING_MODEL_EXPORT' ? 'MISSING_MODEL_EXPORT: this Published Release has no trusted versioned model graph. Use Local Train & Export Model, then Check Release Readiness and Submit Release Candidate. Owner must Publish the new Revision in Main and Check Release again; an edited Workspace never updates the current Published identity.' : `Android conversion blocked: ${blocked}. Provide the required source-bound declaration or a supported runtime; verification and approval remain required.`
  switch (context.status) {
    case 'resolved': return 'Published Release identity verified. Android deployment has not been verified.'
    case 'ambiguous': return 'Complete Owner Publish first.'
    case 'not-submitted': return 'Complete Owner Publish first.'
    case 'unverified': return 'Release association is unconfirmed. The server has not provided enough matching identity information.'
    default: return 'Android verification is unavailable. Check your connection and try again.'
  }
}

export interface SourceArtifactSet {
  artifactSetId: string
  status: 'not-registered' | 'uploading' | 'verifying' | 'ready' | 'failed' | 'published'
  manifestSha256: string
  manifest: Record<string, unknown>
  provenance: { source: { sourceIdentityDigest: string; releaseId: string; revision: number }; snapshotDigest: string; conversionRunId: string }
  files: { path: string; fileId: string; sha256: string; size: number }[]
  failureCode?: string | null
}
const sourceRegistryPath = (id: string, runId: string) => `${path(id)}/runs/${encodeURIComponent(runId)}/registry`
export const readSourceArtifactSet = (id: string, runId: string, signal?: AbortSignal) => readJson<SourceArtifactSet>(sourceRegistryPath(id, runId), signal)
export interface RecoveryExpected {
  snapshotDigest: string; builderProfile: 'inference' | 'ort-training-v1'; releaseId: string; revision: number
  artifactSetId: string; manifestSha256: string
}
export interface SourceRecoveryReadiness {
  status: 'PASS' | 'BLOCKED'; allowedRecovery: boolean; stage: string; registryStatus: SourceArtifactSet['status'] | null
  binding: { serverId: string; accountKey: string; localProjectId: string; taskId: string; releaseId: string; revision: number; runId: string; builderProfile: string; snapshotDigest: string; snapshotStatus: string; sourceIdentityDigest: string; artifactSetId: string; manifestSha256: string }
  files: (SourceArtifactSet['files'][number] & { inspection: 'present' | 'missing' | 'inconsistent' | 'unconfirmed'; actualSize?: number; actualSha256?: string })[]
  error: null | { code: string; stage: string; httpStatus: number; retryable: boolean }
}
export const checkSourceRecoveryReadiness = (id: string, runId: string, expected: RecoveryExpected, signal?: AbortSignal) => readJson<SourceRecoveryReadiness>(`${sourceRegistryPath(id, runId)}/recovery-readiness?${new URLSearchParams(Object.entries(expected).map(([k,v]) => [k,String(v)]))}`, signal)
export const registerSourceArtifactSet = (id: string, runId: string, snapshotDigest: string) => writeJson<SourceArtifactSet>(sourceRegistryPath(id, runId), { snapshotDigest })
export const publishSourceArtifactSet = (id: string, runId: string, snapshotDigest: string) => writeJson<SourceArtifactSet>(`${sourceRegistryPath(id, runId)}/publish`, { snapshotDigest })
export const downloadSourceArtifact = (id: string, runId: string, file: SourceArtifactSet['files'][number]) => getVerifiedBinary(`${sourceRegistryPath(id, runId)}/files/${encodeURIComponent(file.fileId)}`, file.sha256, file.size, undefined, 120000)

export function sourceReviewMatchesRun(review: SourceReviewState, run: DeviceConversionRun, context: AndroidReleaseContext | null): boolean {
  return run.status === 'succeeded' && runMatchesAndroidSource(run, context) && review.runId === run.runId &&
    review.sourceIdentityDigest === context?.sourceIdentityDigest && review.bundleSha256 === run.result?.archiveSha256 &&
    review.snapshot?.sourceBound === true && ['not-submitted', 'pending-review', 'OWNER_REVIEW_APPROVED', 'approved', 'rejected'].includes(review.snapshot.status)
}

export interface LocalSourceExportStatus {androidExport?:{status:string;code?:string;detail?:string;sourceFingerprint:string};status:string;ready:boolean;taskId?:string;sourceFingerprint?:string;checkpointSha256?:string;tensorCount?:number;optimizer?:string;reasonCodes:string[];nextAction?:string;publishedAuthorityChecked:false;ownerPublishRequired:true}
export const getLocalSourceExportStatus=(id:string,signal?:AbortSignal)=>readJson<LocalSourceExportStatus>(`${path(id)}/source-export`,signal)

export const confirmOwnerArtifactReview = (id:string, runId:string, snapshotDigest:string) => writeJson<{status:string;reviewType:string;snapshotDigest:string;runId:string;releaseId:string;sourceIdentityDigest:string;accountKey:string;taskId:string}>(`${path(id)}/runs/${encodeURIComponent(runId)}/owner-review`, {snapshotDigest,confirmReview:true})

// Owner-local authoring is independent of Conversion, Publish and authorization.
export interface OwnerExportBinding {
  authorityFingerprint: string
  serverId: string; accountKey: string; taskId: string; releaseId: string; revision: number
  modelVersionId: string; checkpointSha256: string; parameterSignatureFingerprint: string
  sourceFingerprint: string; bundleSha256: string; manifestSha256: string
}
export interface OwnerExportTarget {
  binding: OwnerExportBinding; localMatch: boolean; prepared: boolean; publishedExport: boolean; reasonCodes: string[]
}
export const getOwnerExportTarget = (id: string, releaseId?: string, signal?: AbortSignal) =>
  readJson<OwnerExportTarget>(`${path(id)}/source-export/target${releaseId ? `?releaseId=${encodeURIComponent(releaseId)}` : ''}`, signal)
export const startOwnerSourceExport = (id: string, binding: OwnerExportBinding) =>
  writeJson<WorkspaceRun>(`${path(id)}/source-export`, { binding, confirmExport: true })
export const listOwnerSourceExports = (id: string, signal?: AbortSignal) => readJson<{items: WorkspaceRun[]}>(`${path(id)}/source-export/runs`, signal)
export const getOwnerSourceExport = (id: string, runId: string, signal?: AbortSignal) => readJson<WorkspaceRun>(`${path(id)}/source-export/runs/${encodeURIComponent(runId)}`, signal)

export interface AndroidWorkflow {
 workflowId:string;version:number;phase:string;status:string;message?:string
 base?:{releaseId:string};publishedReleaseId?:string
 review?:{sourceFingerprint:string;taskVisibility?:string;reconfirmPublication?:boolean;files:unknown[];baseReleaseId:string;checkpointSha256:string;target:string}
 conversion?:DeviceConversionRun
}
export const readAndroidWorkflow=(id:string,signal?:AbortSignal)=>readJson<AndroidWorkflow|null>(`${path(id)}/workflow`,signal)
export async function runAndroidWorkflow(id:string,signal:AbortSignal,onProgress:(state:AndroidWorkflow)=>void):Promise<DeviceConversionRun>{
 const post=(body:object)=>postJson<AndroidWorkflow>(`${path(id)}/workflow`,body,signal,30000)
 let state=await post({action:'start',confirmOperation:true})
 for(let attempts=0;attempts<400&&!signal.aborted;attempts++){
  onProgress(state)
  if(state.conversion)return state.conversion
  if(state.status==='failed'||state.status==='waiting')throw Error(state.message??'WORKFLOW_BLOCKED')
  if(state.status==='awaiting-owner'){
   if(!state.review)throw Error('WORKFLOW_REVIEW_MISSING')
   const makePublic=state.review.taskVisibility!=='public'
   const text=(state.review.reconfirmPublication?'Previous Publish outcome is uncertain. Reconfirm the SAME existing Candidate with Main CAS/idempotence; NO new Candidate or Model upload. ':'Task publisher Release confirmation. Create and publish a NEW Main Revision; original Published Release is immutable. ')+(makePublic?'This makes the Task PUBLIC under the existing Main policy. ':'Task remains public. ')+ 'This does not publish ArtifactSet or authorize devices.\n\n'+JSON.stringify(state.review,null,2)
   if(!window.confirm(text))throw Error('WORKFLOW_OWNER_CONFIRMATION_CANCELLED')
   state=await post({action:'confirm-release',confirmOperation:true,expectedVersion:state.version,sourceFingerprint:state.review.sourceFingerprint,makePublic})
  }else{
   await new Promise<void>(resolve=>{const finish=()=>{clearTimeout(timer);signal.removeEventListener('abort',finish);resolve()};const timer=setTimeout(finish,1000);signal.addEventListener('abort',finish,{once:true})})
   if(signal.aborted)throw Error('WORKFLOW_VIEW_CANCELLED_RESUME_AFTER_LOGIN')
   state=await post({action:'advance',confirmOperation:true,expectedVersion:state.version})
  }
 }
 throw Error('WORKFLOW_WAIT_LIMIT_REACHED: resume Verify Release to reconcile existing references; no automatic Publish retry')
}

export interface ArtifactPublicationJob {
  runId: string; kind: string; status: 'queued'|'running'|'succeeded'|'failed'|'cancelled'; output?: string
  result?: {binding: {jobId:string; artifactSetId:string; manifestSha256:string; snapshotDigest:string; releaseId:string; conversionRunId:string; accountKey:string; serverId:string; taskId:string}
    publicationProgress?: {stage:string;total:number;completed:number;remaining:number;verifiedExisting:number;uploadedVerified:number;currentFile:string|null;files:{path:string;state:string}[]}
    artifactSet?:SourceArtifactSet;error?:{code:string;stage:string;outcomeUnknown:boolean}}
}
export const readArtifactPublicationJob=(id:string,run:string,signal?:AbortSignal)=>getJson<{job:ArtifactPublicationJob|null}>(`${sourceRegistryPath(id,run)}/publication-job`,signal,35000)
export async function startArtifactPublicationJob(id:string,run:string,snapshotDigest:string,resume=false):Promise<{job:ArtifactPublicationJob}> {
  try{return await postJson<{job:ArtifactPublicationJob}>(`${sourceRegistryPath(id,run)}/publication-job`,{snapshotDigest,confirmPublication:true,resume},undefined,20000)}
  catch(error){
    if(error instanceof HttpError && error.status===0){
      // An interrupted acceptance response is uncertain, not permission to POST again.
      const recovered=await readArtifactPublicationJob(id,run)
      if(recovered.job)return {job:recovered.job}
    }
    throw error
  }
}


// Explicit submission only; Owner Publish remains in Platform.
export const submitExtendedReleaseCandidate = (id: string, runId: string) =>
  writeJson<{releaseId:string; revision:number; status:'ready'; parentReleaseId:string; extensionKey:string}>(`${sourceRegistryPath(id, runId)}/extended-candidate`, { confirmCandidate: true })
