import {activeCampaignMatches} from '../../lib/campaignReleaseBinding.js';
/** P-FIT-34: read-only, authenticated endpoint lookup. No Gateway mutation. */
import { androidFlAdmission } from '../../services/androidFlAdmission.js';
import { readVerifiedFlowerEndpoint } from '../../services/flowerEndpointCatalog.mjs';
import Task from '../../models/task.js';
import CampaignRun from '../../models/campaign_run.js';

const names = new Set(['deviceId','requestId','releaseId','artifactSetId','manifestSha256']);
export async function readFlowerEndpoint(ctx) {
  ctx.set('Cache-Control','private, no-store');
  ctx.set('X-Content-Type-Options','nosniff');
  try {
    const q = ctx.query;
    if (Object.keys(q).length !== names.size || Object.keys(q).some(k => !names.has(k)) ||
      q.deviceId !== ctx.get('X-FedOps-Device-ID')) {
      ctx.status=400; ctx.body={code:'FLOWER_ENDPOINT_INPUT_INVALID'}; return;
    }
    // Reuse the current backend's actual device, receipt, Release, Campaign and Manager checks.
    const admission = await androidFlAdmission({taskId:ctx.params.taskId,user:ctx.state.user,...q});
    if (admission.admissionReady !== true) {
      ctx.status=409; ctx.body={code:'FLOWER_ENDPOINT_ADMISSION_BLOCKED',reasonCodes:admission.reasonCodes}; return;
    }
    const task=await Task.findById(ctx.params.taskId).lean();
    if (!task || !task.currentCampaignRunId) {
      ctx.status=409; ctx.body={code:'FLOWER_ENDPOINT_SCOPE_CHANGED'}; return;
    }
    const run=await CampaignRun.findOne({taskId:task._id,runId:task.currentCampaignRunId}).lean();
    const runtimeKey=task.runtimeKey || task.title;
    if (!activeCampaignMatches(task,run,q.releaseId) || run.runId !== admission.campaignRunId) {
      ctx.status=409; ctx.body={code:'FLOWER_ENDPOINT_RUN_CHANGED'}; return;
    }
    const transport=readVerifiedFlowerEndpoint({runtimeKey,campaignRunId:run.runId,releaseId:q.releaseId});
    if (!transport) {ctx.status=503;ctx.body={code:'FLOWER_ENDPOINT_GATEWAY_NOT_VERIFIED'};return;}
    ctx.body={schemaVersion:'1.0.0',status:'READY',purpose:'endpoint-location-only',
      taskId:String(task._id), runtimeKey, campaignRunId:run.runId,releaseId:q.releaseId,
      artifactSetId:q.artifactSetId, transport, authorization:'REQUIRES_SEPARATE_GATEWAY_JOIN_TOKEN'};
  } catch(e) {
    ctx.status=Number.isInteger(e.status)&&e.status>=400&&e.status<500?e.status:503;
    ctx.body={code:/^[A-Z][A-Z0-9_]*$/.test(e.message)?e.message:'FLOWER_ENDPOINT_UNAVAILABLE'};
  }
}
