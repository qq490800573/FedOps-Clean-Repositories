import {inspectLegacyBinding} from './legacyRuntimeBinding.mjs';
import {readRegistryBase} from './registryEvidence.mjs';
import {isDeepStrictEqual} from 'node:util';
const hex=x=>typeof x==='string'&&/^[a-f0-9]{64}$/.test(x);
const need=(v,c)=>{if(!v)throw Error(c)};
// Candidate composition only; no route or production authorization. Providers injected by server composition root.
export async function inspectEvidenceChain(scope,providers,now=Date.now){
 const before=await providers.readSnapshot(scope);
 const binding=inspectLegacyBinding(before);
 const p=before.processObservation,e=before.loadedEvidence;
 need(e&&e.schemaVersion===1&&e.scope==='loaded-model-diagnostic'&&e.executionAuthorized===false&&e.productionJoinAllowed===false,'EVIDENCE_SCOPE');
 need(e.task===p.runtimeKey&&e.campaignRunId===p.campaignRunId&&e.deployedReleaseId===p.deployedReleaseId&&e.baseVersion===p.baseGlobalModelVersion&&e.pid===p.pid&&e.processStartTicks===p.startTicks,'EVIDENCE_PROCESS_SCOPE');
 need(Number.isSafeInteger(p.observedAtMs)&&p.observedAtMs<=now()&&now()-p.observedAtMs<=30000,'PROCESS_OBSERVATION_STALE');
 const start=Date.parse(before.run.startedAt);const observed=e.observedAtUnixNs/1e6;
 need(Number.isFinite(start)&&Number.isFinite(observed)&&observed>=start&&observed<=now()+1000,'EVIDENCE_TIME_SCOPE');
 need(e.parameterSignatureFingerprint===binding.parameterSignatureFingerprint&&[e.checkpointSha256,e.parameterContentSha256,e.initialWireSha256].every(hex)&&Number.isSafeInteger(e.tensorCount)&&e.tensorCount>0,'EVIDENCE_PARAMETER_SCOPE');
 const base=await readRegistryBase({taskId:binding.taskId,runtimeKey:p.runtimeKey,baseVersion:binding.baseGlobalModelVersion,bucket:providers.bucket},providers);
 need(base.bucket===e.bucket&&base.objectKey===e.objectKey&&base.checkpointSha256===e.checkpointSha256,'LOADED_CHECKPOINT_MISMATCH');
 if(base.parameterSignatureFingerprint!=null)need(base.parameterSignatureFingerprint===e.parameterSignatureFingerprint,'REGISTRY_ABI_MISMATCH');
 const after=await providers.readSnapshot(scope);const afterBinding=inspectLegacyBinding(after);
 // observedAtMs is a fresh read timestamp, not part of stable identity.
 const stable=x=>{const y=structuredClone(x);delete y.processObservation.observedAtMs;return y};
 need(isDeepStrictEqual(stable(before),stable(after))&&isDeepStrictEqual(binding,afterBinding),'RUNTIME_SNAPSHOT_CHANGED');
 need(Number.isSafeInteger(after.processObservation.observedAtMs)&&after.processObservation.observedAtMs<=now()&&now()-after.processObservation.observedAtMs<=30000,'PROCESS_OBSERVATION_STALE');
 return {...binding,registryObjectContentMatched:true,loadedEvidenceScopeMatched:true,registryBase:base,actualLoadedCheckpointVerified:false,runtimeIdentityVerified:false,executionAuthorized:false,productionJoinAllowed:false,blockers:['LIVE_PROVIDER_WIRING_REQUIRED','HISTORICAL_OBJECT_PROVENANCE_REQUIRED','TRUSTED_NATIVE_EVIDENCE_REQUIRED','LIVE_ROUTE_PROOF_REQUIRED']};
}
