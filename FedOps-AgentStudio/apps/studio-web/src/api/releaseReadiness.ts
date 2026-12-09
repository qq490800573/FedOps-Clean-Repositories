import { getJson, postJson } from './androidHttp'
import type { DeviceConversionRun, SourceArtifactSet } from './deviceArtifacts'
export interface ReleaseReadiness {
  schemaVersion: '1.0.0'; checkedAt: string; status: 'PASS' | 'BLOCKED'; reasonCodes: string[]
  serverId: string; accountKey: string; localProjectId: string; taskId: string
  sourceAuthority: string; sourceIdentityDigest: string | null; currentPublishedReleaseId: string | null
  currentPublished: null | {releaseId: string; revision: number; status: string}
  target: {releaseId: string; revision: number; status: string; modelVersionId: string}
  modelExport?: {classification: string; errorCode: string; message: string; requiredAction: string; missingFiles: string[]}
  authorizationSource?: 'TASK_OWNER' | 'APPROVED_PARTICIPANT' | 'NOT_AUTHORIZED'
  reviewPolicy?: 'OWNER_MANAGED' | 'TASK_AUTHORIZED'
  artifactStage?: 'VERIFIED_LOCAL' | 'REVIEW_PENDING' | 'APPROVED' | 'REGISTRY_READY' | 'PUBLISHED' | 'OWNER_REVIEW_APPROVED'
  conversionStatus?: 'NOT_GENERATED' | 'IN_PROGRESS' | 'FAILED' | 'VERIFIED_LOCAL'
  conversionArtifact?: null | {verificationBundleId: string; status: 'verified-local'; conversionRunId: string; sourceIdentityDigest: string; files: {path: string; size: number; sha256: string; status: string}[]; approved: false; published: false; deliveryAuthorized: false; executionAuthorized: false}
  artifact: SourceArtifactSet | null; approval: null | {status: string; approvalRecordDigest: string; reviewType?: string}
  files: {path: string; size: number; sha256: string; status: string}[]
  conversionRunId: string | null; snapshotDigest?: string; publishedConversionConfirmation?: string
  readinessVerified: boolean; alreadyOwnerPublished: boolean; deliveryAuthorized: boolean
  delivery?: {status?: string; reasonCode?: string; httpStatus?: number}
  deviceInstalled: boolean | null; deviceCertification: 'not-certified'; executionAuthorized: false
  canPrepare: boolean; canCreateDraft: boolean; registryReleaseUrl: string
}
export interface DeliveryDraft {deliveryReleaseId: string; bindingSha256: string; binding: Record<string, unknown>; status: string; deviceCertification: 'not-certified'; executionAuthorized: false}
const path = (id: string) => `/api/v1/federated-learning/device-conversions/${encodeURIComponent(id)}`
export const verifyReleaseAndConvert = (id: string, idempotencyKey: string, builderProfile: 'inference' | 'ort-training-v1', signal?: AbortSignal, publishedConversionConfirmation?: string) => postJson<DeviceConversionRun>(`${path(id)}/verify-release`, {idempotencyKey, builderProfile, ...(publishedConversionConfirmation ? {publishedConversionConfirmation} : {})}, signal, 180000)
export const readReleaseReadiness = (id: string, signal?: AbortSignal, runId?: string, conversionProfile?: 'inference' | 'ort-training-v1') => getJson<ReleaseReadiness>(`${path(id)}/release-readiness${runId ? `?runId=${encodeURIComponent(runId)}` : ''}`, signal, 180000, conversionProfile ? {'X-FedOps-Conversion-Profile': conversionProfile} : undefined)
export const createDeliveryDraft = (id: string, body: object) => postJson<DeliveryDraft>(`${path(id)}/delivery-draft`, body, undefined, 180000)
export const authorizeDeliveryDownload = (id: string, body: object) => postJson<DeliveryDraft>(`${path(id)}/delivery-authorize`, body, undefined, 180000)
export function readinessScopeMatches(value: ReleaseReadiness, scope: {serverId: string; accountKey: string; localProjectId: string; taskId?: string}) {
  const published = value.target?.status === 'published' && value.currentPublishedReleaseId === value.target?.releaseId
    && value.currentPublished?.releaseId === value.target?.releaseId && value.currentPublished?.status === 'published'
  const inventoryMatches = Boolean(value.artifact && value.files?.length > 0 && value.files.length === value.artifact.files.length
    && new Set(value.files.map(file => file.path)).size === value.files.length
    && value.files.every(file => file.status === 'verified' && value.artifact!.files.some(declared => declared.path === file.path && declared.size === file.size && declared.sha256 === file.sha256)))
  return value.alreadyOwnerPublished === published
    && (!value.readinessVerified || (value.status === 'PASS' && inventoryMatches && (value.approval?.status === 'approved' ||
      (value.reviewPolicy === 'TASK_AUTHORIZED' && value.approval?.reviewType === 'TASK_AUTHORIZED' &&
       value.approval.status === 'technically-verified'))))
    && (!value.canCreateDraft || (published && value.readinessVerified && value.artifact?.status === 'published'))
    && (!value.canPrepare || (published && !value.artifact))
    && (!value.deliveryAuthorized || published)
    && value.schemaVersion === '1.0.0' && Object.entries(scope).every(([key, expected]) => value[key as keyof ReleaseReadiness] === expected)
    && value.deviceCertification === 'not-certified' && value.executionAuthorized === false
    && (!value.artifact || (value.artifact.provenance.source.releaseId === value.target.releaseId
      && value.artifact.provenance.source.sourceIdentityDigest === value.sourceIdentityDigest
      && value.artifact.provenance.snapshotDigest === value.snapshotDigest
      && (value.artifact.provenance.conversionRunId === value.conversionRunId
        || (value.conversionRunId === null
          && value.conversionStatus === 'NOT_GENERATED'
          && value.conversionArtifact == null
          && value.status === 'PASS' && value.readinessVerified === true
          && published && value.alreadyOwnerPublished === true
          && value.artifact.status === 'published'
          && value.reviewPolicy === 'TASK_AUTHORIZED'
          && value.approval?.reviewType === 'TASK_AUTHORIZED'
          && value.approval.status === 'technically-verified'
          && value.canPrepare === false && value.canCreateDraft === false
          && value.deliveryAuthorized === false && value.executionAuthorized === false
          && value.deviceCertification === 'not-certified'
          && value.delivery?.status === 'NOT_EVALUATED'
          && value.delivery?.reasonCode === 'DELIVERY_NOT_EVALUATED_BY_PUBLISHED_CHECK'
          && typeof value.artifact.provenance.conversionRunId === 'string'
          && /^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/.test(value.artifact.provenance.conversionRunId)))))
}
