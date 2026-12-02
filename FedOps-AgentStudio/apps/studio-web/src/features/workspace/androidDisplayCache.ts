import type { ReleaseReadiness } from '../../api/releaseReadiness'
import type { DeviceDiscovery } from '../../api/deviceDiscovery'
import { redactDetails, type OperationLog } from './TechnicalDetailsLogs'
export type DisplayStatus = 'IDLE' | 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'BLOCKED' | 'UNAVAILABLE'
export type Operation = 'Verify Release' | 'Check ArtifactSet' | 'Check Device' | 'Publish ArtifactSet'
export interface SessionRun { id: number; operation: Operation; status: DisplayStatus; started: string; finished?: string; duration?: number; summary: string; http?: number; code?: string; stage?: string; exitCode?: number | null; progress?: {percent:number;message:string}; output?: string; details?: unknown; events: OperationLog[] }
export interface DisplaySnapshot { receipt: ReleaseReadiness | null; devices: DeviceDiscovery | null; runs: SessionRun[]; selected: number | null }
const prefix = 'fedops.android.display.v1:'
const maxEntries = 8
const maxAge = 24 * 60 * 60 * 1000
export const displayScopeKey = (scope: {serverId:string;accountKey:string;localProjectId:string;taskId?:string}, releaseId?:string, builder='ort-training-v1') => JSON.stringify([scope.serverId,scope.accountKey,scope.localProjectId,scope.taskId ?? '',releaseId ?? '',builder])
// Explicit display-only projection. Never persist complete manifests, diagnostics,
// request headers, credentials, session tokens or operation response bodies.
function receiptSummary(r: ReleaseReadiness): ReleaseReadiness {
 const file = (f: ReleaseReadiness['files'][number]) => ({path:f.path,size:f.size,sha256:f.sha256,status:f.status})
 return {schemaVersion:r.schemaVersion,checkedAt:r.checkedAt,status:r.status,reasonCodes:r.reasonCodes,serverId:r.serverId,accountKey:r.accountKey,localProjectId:r.localProjectId,taskId:r.taskId,sourceAuthority:r.sourceAuthority,sourceIdentityDigest:r.sourceIdentityDigest,currentPublishedReleaseId:r.currentPublishedReleaseId,currentPublished:r.currentPublished && {releaseId:r.currentPublished.releaseId,revision:r.currentPublished.revision,status:r.currentPublished.status},target:{releaseId:r.target.releaseId,revision:r.target.revision,status:r.target.status,modelVersionId:r.target.modelVersionId},reviewPolicy:r.reviewPolicy,modelExport:r.modelExport && {classification:r.modelExport.classification,errorCode:r.modelExport.errorCode,message:String(redactDetails(r.modelExport.message)).slice(0,1024),requiredAction:String(redactDetails(r.modelExport.requiredAction)).slice(0,1024),missingFiles:r.modelExport.missingFiles.slice(0,10)},artifactStage:r.artifactStage,conversionStatus:r.conversionStatus,conversionArtifact:r.conversionArtifact && {verificationBundleId:r.conversionArtifact.verificationBundleId,status:r.conversionArtifact.status,conversionRunId:r.conversionArtifact.conversionRunId,sourceIdentityDigest:r.conversionArtifact.sourceIdentityDigest,files:r.conversionArtifact.files.map(file),approved:false,published:false,deliveryAuthorized:false,executionAuthorized:false},artifact:r.artifact && {artifactSetId:r.artifact.artifactSetId,status:r.artifact.status,manifestSha256:r.artifact.manifestSha256,manifest:{},provenance:{source:{releaseId:r.artifact.provenance.source.releaseId,revision:r.artifact.provenance.source.revision,sourceIdentityDigest:r.artifact.provenance.source.sourceIdentityDigest},snapshotDigest:r.artifact.provenance.snapshotDigest,conversionRunId:r.artifact.provenance.conversionRunId},files:r.artifact.files.map(f=>({path:f.path,size:f.size,sha256:f.sha256,fileId:f.fileId}))},approval:r.approval && {status:r.approval.status,approvalRecordDigest:r.approval.approvalRecordDigest},files:r.files.map(file),conversionRunId:r.conversionRunId,snapshotDigest:r.snapshotDigest,readinessVerified:r.readinessVerified,alreadyOwnerPublished:r.alreadyOwnerPublished,deliveryAuthorized:r.deliveryAuthorized,deviceInstalled:r.deviceInstalled,deviceCertification:r.deviceCertification,executionAuthorized:r.executionAuthorized,canPrepare:r.canPrepare,canCreateDraft:r.canCreateDraft,registryReleaseUrl:r.registryReleaseUrl}
}
export function saveDisplay(key:string, value:DisplaySnapshot) {
 try {
  const runs=value.runs.slice(0,30).map(r=>({id:r.id,operation:r.operation,status:r.status,started:r.started,finished:r.finished,duration:r.duration,summary:String(redactDetails(r.summary)).slice(0,2000),http:r.http,code:String(redactDetails(r.code ?? '')).slice(0,300),stage:String(redactDetails(r.stage ?? '')).slice(0,300),exitCode:r.exitCode,progress:r.progress,output:String(redactDetails(r.output ?? '')).slice(-16000),events:r.events.slice(-30).map(e=>redactDetails(e))}))
  const devices=value.devices && {...value.devices,items:value.devices.items.map(d=>({deviceId:d.deviceId,accountId:d.accountId,registrationStatus:d.registrationStatus,lastSeenAt:d.lastSeenAt,androidApi:d.androidApi,abis:d.abis,runtimeCapabilities:d.runtimeCapabilities,capabilityEvidence:d.capabilityEvidence,installedArtifact:d.installedArtifact,deliveryAuthorization:d.deliveryAuthorization,deviceCertification:d.deviceCertification,executionAuthorized:d.executionAuthorized}))}
  sessionStorage.setItem(prefix+key,JSON.stringify({savedAt:Date.now(),receipt:value.receipt && receiptSummary(value.receipt),devices,runs,selected:value.selected}))
  const keys=Object.keys(sessionStorage).filter(k=>k.startsWith(prefix)).sort((a,b)=>JSON.parse(sessionStorage.getItem(b)!).savedAt-JSON.parse(sessionStorage.getItem(a)!).savedAt)
  keys.slice(maxEntries).forEach(k=>sessionStorage.removeItem(k))
 } catch { /* Storage can be disabled or full; authoritative GET still works. */ }
}
export function loadDisplay(key:string): DisplaySnapshot | null {
 try {
  const raw=sessionStorage.getItem(prefix+key);if(!raw)return null
  const v=JSON.parse(raw)
  if(!Array.isArray(v.runs) || (v.receipt && (!v.receipt.target || !Array.isArray(v.receipt.files))) || !v.savedAt || Date.now()-v.savedAt>maxAge || raw.length>500000){sessionStorage.removeItem(prefix+key);return null}
  return {receipt:v.receipt,devices:v.devices,runs:(v.runs??[]).slice(0,30).map((r:SessionRun)=>({...r,status:({PASS:'SUCCEEDED',ERROR:'FAILED',IN_PROGRESS:'UNAVAILABLE',RESUMABLE:'BLOCKED',RUNNING:'UNAVAILABLE'} as Record<string,DisplayStatus>)[r.status] ?? r.status,details:undefined})),selected:v.selected}
 } catch {return null}
}
