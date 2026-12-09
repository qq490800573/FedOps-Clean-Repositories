// Server-owned Campaign identity only. Never grants certification or execution.
const same=(a,b)=>a!=null&&b!=null&&String(a)===String(b);
export function activeCampaignMatches(task,run,releaseId){
 return Boolean(task && run && task.registryStatus==='published' && task.currentPublishedReleaseId &&
  task.currentCampaignRunId && same(task._id,run.taskId) &&
  task.currentCampaignRunId===run.runId && run.status==='running' && !run.endedAt &&
  (task.runtimeKey||task.title) && (task.runtimeKey||task.title)===run.runtimeKey &&
  typeof releaseId==='string' && releaseId.length>0 && run.releaseId===releaseId);
}
export async function campaignReleaseAllowed(task,releaseId,campaigns){
 if(!task || task.registryStatus!=='published' || !task.currentPublishedReleaseId || !releaseId)return false;
 if(task.currentPublishedReleaseId===releaseId)return true;
 if(!campaigns || !task.currentCampaignRunId)return false;
 const run=await campaigns.findOne({taskId:task._id,runId:task.currentCampaignRunId});
 return activeCampaignMatches(task,run,releaseId);
}
