import {execFile} from 'node:child_process';
import {promisify} from 'node:util';
import {fileURLToPath} from 'node:url';
import {setTimeout as delay} from 'node:timers/promises';
import {observeCurrentFixedFlowerRoute} from './fixedFlowerPinAuthority.mjs';

const execute = promisify(execFile);
const operator = fileURLToPath(new URL('../../../../../deploy/r11-permanent/unified-gateway/publish-campaign.py', import.meta.url));

// Called only by the serialized Owner lifecycle, after Worker start. The
// operator maintains its own deployment enrollment, budget and rollback state.
async function publishVerifiedRoute(task, run) {
  const enrollment = process.env.FEDOPS_FLOWER_CAMPAIGN_ENROLLMENT;
  if (!enrollment || !run) return undefined;
  const scope = {runtimeKey:task.runtimeKey || task.title, campaignRunId:run.runId, releaseId:run.releaseId};
  try {
    const end = Date.now() + 20_000;
    let observation;
    while (!observation) {
      try { observation = await observeCurrentFixedFlowerRoute(scope); }
      catch (error) {
        if (Date.now() >= end) throw error;
        await delay(1000);
      }
    }
    const {stdout} = await execute('/usr/bin/python3', [operator,enrollment,String(task._id),JSON.stringify(observation.runtime)],
      {timeout:180_000,maxBuffer:16_384});
    return JSON.parse(stdout);
  } catch (error) {
    const code = /^FLOWER_ROUTE_[A-Z_]+$/.test(error.stderr?.trim()) ? error.stderr.trim() : 'FLOWER_ROUTE_PUBLICATION_UNAVAILABLE';
    console.warn('FLOWER_ROUTE_PUBLICATION_FAILED',JSON.stringify({runId:run.runId,code}));
    return {status:'BLOCKED',code};
  }
}

// A new Gateway revision may take longer to load than the Web request budget.
// Keep one protected publication per Run; refreshes only observe the live route.
const pending = new Map();
let publicationQueue = Promise.resolve();
export async function publishCampaignFlowerRoute(task, run) {
  if (!run || process.env.FEDOPS_FLOWER_CAMPAIGN_MODE !== 'product') return publishVerifiedRoute(task,run);
  const key = String(task._id) + '/' + run.runId;
  let work = pending.get(key);
  if (!work) {
    work = publicationQueue.then(() => publishVerifiedRoute(task,run)).finally(() => pending.delete(key));
    pending.set(key,work);
    publicationQueue = work.catch(() => undefined);
  }
  let timer;
  try {
    return await Promise.race([work,new Promise(resolve => {
      timer = setTimeout(() => resolve({status:'PUBLISHING',campaignRunId:run.runId}),3000);
    })]);
  } finally { clearTimeout(timer); }
}
