// Internal server-side diagnostic adapter; never accepts client-selected URL or credentials.
export function makeManagerEvidenceClient({baseUrl,secret,fetchImpl=fetch,timeoutMs=20000}) {
 const base=new URL(baseUrl);
 if(!['http:','https:'].includes(base.protocol)||base.username||base.password||base.search||base.hash||base.pathname!=='/')throw Error('MANAGER_CONFIG_INVALID');
 if(typeof secret!=='string'||!secret||/[\r\n]/.test(secret))throw Error('MANAGER_CONFIG_INVALID');
 return async function read({taskId,runtimeKey,runId,deployedReleaseId}) {
  if(typeof taskId!=='string'||typeof runtimeKey!=='string'||typeof runId!=='string'||!/^[a-f0-9]{24}$/.test(taskId)||!/^[a-z0-9][a-z0-9-]{0,47}$/.test(runtimeKey)||!(/^[A-Za-z0-9_-]{1,128}$/.test(runId||'') && (deployedReleaseId===undefined || (typeof deployedReleaseId==='string'&&/^[A-Za-z0-9_-]{1,128}$/.test(deployedReleaseId)))))throw Error('MANAGER_SCOPE_INVALID');
  const url=new URL('/internal/runtime-evidence/'+runtimeKey,base);
  url.searchParams.set('runId',runId);if(deployedReleaseId!==undefined)url.searchParams.set('releaseId',deployedReleaseId);
  const response=await fetchImpl(url,{method:'GET',headers:{'x-fedops-control':secret,accept:'application/json'},redirect:'error',signal:AbortSignal.timeout(timeoutMs)});
  if(response.status!==200)throw Error('MANAGER_EVIDENCE_UNAVAILABLE');
  if(!response.body)throw Error('MANAGER_EVIDENCE_UNAVAILABLE');
  const reader=response.body.getReader();let size=0;const chunks=[];
  try {while(true){const {done,value}=await reader.read();if(done)break;size+=value.byteLength;if(size>65536)throw Error('MANAGER_RESPONSE_LIMIT');chunks.push(Buffer.from(value));}}finally{await reader.cancel().catch(()=>{});reader.releaseLock();}
  const data=JSON.parse(Buffer.concat(chunks).toString('utf8'));
  const p=data.processObservation,e=data.loadedEvidence;
  const actual=deployedReleaseId??p?.deployedReleaseId;
  if(typeof actual!=='string'||! /^[A-Za-z0-9_-]{1,128}$/.test(actual))throw Error('MANAGER_RELEASE_SCOPE');
  if(data.runtimeIdentityVerified!==false||data.executionAuthorized!==false||data.productionJoinAllowed!==false||!p||!e||p.runtimeKey!==runtimeKey||p.campaignRunId!==runId||p.deployedReleaseId!==actual||e.task!==runtimeKey||e.campaignRunId!==runId||e.deployedReleaseId!==actual||e.executionAuthorized!==false||e.productionJoinAllowed!==false)throw Error('MANAGER_EVIDENCE_SCOPE');
  if(p.taskId!==undefined&&p.taskId!==taskId)throw Error('MANAGER_TASK_SCOPE');
  return {processObservation:{...p,taskId},loadedEvidence:e};
 };
}
