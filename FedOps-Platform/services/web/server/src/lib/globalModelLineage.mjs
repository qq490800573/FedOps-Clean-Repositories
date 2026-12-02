import { performanceDatabase } from './performanceDatabase.mjs';

const validVersion = value => Number.isSafeInteger(value) && value > 0;
const validDate = value => value != null && Number.isFinite(new Date(value).getTime());
const MAX_QUERY_MS = 1500;

// Observation only: registry revisions and FL versions are distinct sequences.
// Never use planned target, a newer unrelated run, or manager counters as output evidence.
export async function readGlobalModelLineage({ task, release, campaignRun, ModelVersion, connection }) {
  const result = { latestReadyGlobalModelVersion: null, actualOutputGlobalModelVersion: null };
  const taskId = task?._id;
  const runtimeKey = task?.runtimeKey || task?.title;
  if (!taskId || !runtimeKey) return result;
  const ready = { taskId, role: 'global', status: 'ready' };
  try {
    const latest = await ModelVersion.findOne({ ...ready, globalModelVersion: { $type: 'number', $gt: 0 } })
      .sort({ globalModelVersion: -1, _id: -1 }).select('globalModelVersion').maxTimeMS(MAX_QUERY_MS).lean();
    if (validVersion(latest?.globalModelVersion)) result.latestReadyGlobalModelVersion = latest.globalModelVersion;
  } catch {
    // Optional observation must not block the established participation contract.
  }
  const run = campaignRun;
  const rounds = run?.campaign?.rounds;
  if (!run || run.status !== 'completed' || !validDate(run.endedAt)
      || String(run.taskId) !== String(taskId) || run.runtimeKey !== runtimeKey
      || typeof run.runId !== 'string' || !run.runId || run.runId !== task.currentCampaignRunId
      || !release?.releaseId || run.releaseId !== release.releaseId
      || !validVersion(rounds)) return result;
  try {
    const collection = performanceDatabase(connection).collection('fl-gl_model_evaluation_log');
    const versions = await collection.distinct('gl_model_v', {
      fl_task_id: runtimeKey, campaign_run_id: run.runId, round: rounds,
    }, { maxTimeMS: MAX_QUERY_MS });
    if (versions.length !== 1 || !validVersion(versions[0])) return result;
    const version = versions[0];
    const registered = await ModelVersion.findOne({ ...ready, globalModelVersion: version,
      $or: [{ sourceReleaseId: null }, { sourceReleaseId: run.releaseId }],
    }).select('globalModelVersion').maxTimeMS(MAX_QUERY_MS).lean();
    if (registered?.globalModelVersion === version) result.actualOutputGlobalModelVersion = version;
  } catch {
    // Missing, inaccessible or delayed metrics remain unknown; never synthesize success.
  }
  return result;
}
