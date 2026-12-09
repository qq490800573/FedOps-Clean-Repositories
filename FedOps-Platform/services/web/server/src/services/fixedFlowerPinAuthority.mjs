import Task from '../models/task.js';
import CampaignRun from '../models/campaign_run.js';
import TaskRelease from '../models/task_release.js';
import {activeCampaignMatches} from '../lib/campaignReleaseBinding.js';
import {serverManagerUrl} from '../config/serverManager.js';
import {observeManagerRoute} from './standardRouteVerification.mjs';

export async function observeCurrentFixedFlowerRoute(pin) {
  async function currentBundle() {
    const tasks = await Task.find({runtimeKey:pin.runtimeKey}).limit(2).lean().maxTimeMS(2000);
    if (tasks.length !== 1) throw Error('FIXED_PIN_TASK_UNAVAILABLE');
    const task = tasks[0];
    if (task.currentCampaignRunId !== pin.campaignRunId || task.currentPublishedReleaseId !== pin.releaseId)
      throw Error('FIXED_PIN_SCOPE_CHANGED');
    const [run, release] = await Promise.all([
      CampaignRun.findOne({taskId:task._id, runId:task.currentCampaignRunId}).lean().maxTimeMS(2000),
      TaskRelease.findOne({taskId:task._id, releaseId:task.currentPublishedReleaseId, status:'published'}).lean().maxTimeMS(2000),
    ]);
    if (!activeCampaignMatches(task,run,pin.releaseId) || !release || release.withdrawnAt ||
        release.publicationPreparedBy || !/^[a-f0-9]{64}$/.test(release.bundleSha256 || ''))
      throw Error('FIXED_PIN_SCOPE_CHANGED');
    return release.bundleSha256;
  }

  const bundleSha256 = await currentBundle();
  const observation = await observeManagerRoute({
    runtimeKey:pin.runtimeKey, runId:pin.campaignRunId, releaseId:pin.releaseId, bundleSha256,
  }, {managerUrl:serverManagerUrl});
  if (await currentBundle() !== bundleSha256) throw Error('FIXED_PIN_SCOPE_CHANGED');
  return observation;
}
