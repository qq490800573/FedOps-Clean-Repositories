import {observePythonRuntime} from './pythonRuntimeObservation.mjs';
import {verifyReleaseCompatibility} from './releaseCompatibility.mjs';
const hex=x=>typeof x==='string'&&/^[a-f0-9]{64}$/.test(x);
const need=(ok,code)=>{if(!ok)throw new Error(code)};
const id=x=>typeof x==='string'&&x.length>0;
function index(files){
 need(Array.isArray(files)&&files.length>0,'RELEASE_FILES_REQUIRED');
 const result=new Map();
 for(const f of files){
  need(typeof f.path==='string'&&f.path.length>0&&!f.path.startsWith('/')&&!f.path.includes('\\')&&f.path.split('/').every(p=>p&&p!=='.'&&p!=='..')&&!result.has(f.path),'RELEASE_PATH_INVALID');
  need(hex(f.sha256)&&Number.isSafeInteger(f.size)&&f.size>=0&&id(f.role),'RELEASE_FILE_METADATA_INVALID');
  result.set(f.path,f);
 }
 return result;
}
// Pure diagnostic composition: caller MUST supply server-owned reads. No authority.
export function inspectLegacyBinding({task,run,connection,ready,summary,deployed,published,initialModel,processObservation}){
 const observation=observePythonRuntime({task,run,connection,ready,summary});
 need(observation.observationReady,'MANAGER_OBSERVATION_INVALID');
 need(run.allocationId==null,'NOT_LEGACY_PATH');
 const tid=String(task._id);
 need([deployed,published,initialModel].every(x=>x&&String(x.taskId)===tid),'RELEASE_TASK_MISMATCH');
 need(task.currentPublishedReleaseId===published.releaseId&&run.releaseId===published.releaseId,'PUBLISHED_RELEASE_MISMATCH');
 need(String(deployed.modelVersionId)===String(initialModel._id)&&String(published.modelVersionId)===String(initialModel._id)&&initialModel.status==='ready','INITIAL_MODEL_MISMATCH');
 const a=index(deployed.files), b=index(published.files);
 const fileComparison=[];
 for(const [path,f] of a){const g=b.get(path);fileComparison.push({path,role:f.role,status:!g?'REMOVED':f.sha256===g.sha256&&f.size===g.size&&f.role===g.role?'MATCH':'CHANGED'});}
 for(const [path,f] of b)if(!a.has(path))fileComparison.push({path,role:f.role,status:'ADDED',sha256:f.sha256,size:f.size});
 const adapt=(r,m)=>({...r,modelVersionId:String(r.modelVersionId),model:{...initialModel,_id:String(initialModel._id)},fileCount:m.size});
 // A newly deployed current Release is valid without a historical delta.
 // Check exact immutable identity and every file; do not relax the older cross-Release policy.
 let compatibility;
 if(deployed.releaseId===published.releaseId){
  const same=deployed.status==='published'&&published.status==='published'&&
    Number.isSafeInteger(deployed.revision)&&deployed.revision>=1&&deployed.revision===published.revision&&
    hex(deployed.bundleSha256)&&deployed.bundleSha256===published.bundleSha256&&
    hex(deployed.manifestSha256)&&deployed.manifestSha256===published.manifestSha256&&
    id(deployed.baseline?.name)&&id(deployed.baseline?.version)&&Number.isSafeInteger(deployed.baseline?.revision)&&
    deployed.baseline.name===published.baseline?.name&&deployed.baseline.version===published.baseline?.version&&deployed.baseline.revision===published.baseline?.revision&&
    initialModel.role==='initial'&&id(initialModel.format)&&hex(initialModel.checksum)&&hex(initialModel.parameterSignatureFingerprint)&&
    a.size===b.size&&fileComparison.length===a.size&&fileComparison.every(f=>f.status==='MATCH');
  compatibility={registryCompatibilityCandidate:same,matchedFiles:same?a.size:0,addedLocalModels:[]};
 }else{
  compatibility=verifyReleaseCompatibility({deployed:adapt(deployed,a),published:adapt(published,b),fileComparison,runtimeKey:observation.runtimeKey});
 }
 need(compatibility.registryCompatibilityCandidate,'REGISTRY_COMPATIBILITY_REJECTED');
 // Additive runtime files remain diagnostic candidates only. Loader and native evidence
 // must be established independently before any execution authorization.
 const p=processObservation;
 need(p&&p.taskId===tid&&p.runtimeKey===observation.runtimeKey&&p.campaignRunId===run.runId&&p.deployedReleaseId===deployed.releaseId&&p.deployedBundleSha256===deployed.bundleSha256&&p.baseGlobalModelVersion===run.baseGlobalModelVersion&&id(p.deploymentUid)&&id(p.podUid)&&id(p.containerId)&&Number.isSafeInteger(p.pid)&&p.pid>0&&id(p.startTicks)&&p.ownsFlowerSocket===true,'PROCESS_SCOPE_MISMATCH');
 return Object.freeze({purpose:'legacy-runtime-binding-diagnostic',observationReady:true,registryCompatibilityCandidate:true,processObservationMatched:true,taskId:tid,campaignRunId:run.runId,deployedReleaseId:deployed.releaseId,publishedReleaseId:published.releaseId,baseGlobalModelVersion:run.baseGlobalModelVersion,parameterSignatureFingerprint:initialModel.parameterSignatureFingerprint,matchedFiles:compatibility.matchedFiles,addedLocalModels:compatibility.addedLocalModels,addedRuntimeFilesRequireLoaderEvidence:compatibility.addedRuntimeFilesRequireLoaderEvidence===true,allocationId:null,actualLoadedCheckpointVerified:false,runtimeIdentityVerified:false,executionAuthorized:false,productionJoinAllowed:false,blockers:['TRUSTED_LOADED_MODEL_PROVIDER_REQUIRED','TRUSTED_NATIVE_EVIDENCE_REQUIRED','LIVE_ROUTE_PROOF_REQUIRED']});
}
