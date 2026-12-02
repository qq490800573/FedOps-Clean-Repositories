import { resolveTaskRuntimeContract } from './taskRuntimeContract.js';

// Discovery metadata only. Never grants artifact access or starts a Runtime.
// Mobile execution needs a future validated ONNX/OnDevice contract; a filename
// or model format alone is deliberately not treated as proof of support.
export const taskClientCompatibility = (task = {}, release = null) => {
  let reason = 'published-baseline-required';
  let available = false;
  const baseline = release?.baseline;
  const published = task.registryStatus === 'published'
    && Boolean(task.currentPublishedReleaseId)
    && release?.status === 'published'
    && release.releaseId === task.currentPublishedReleaseId
    && String(release.taskId) === String(task._id);
  const baselineReady = baseline?.name === 'federated-task-baseline'
    && /^\d+\.\d+\.\d+$/.test(baseline?.version || '')
    && Number.isInteger(baseline?.revision) && baseline.revision > 0
    && release?.readiness?.ok === true && release.readiness.mode === 'release';

  if (published && baselineReady) {
    try {
      const runtime = resolveTaskRuntimeContract(task);
      available = runtime.name === 'federated-task-v3'
        && runtime.baselineVersion === baseline.version;
      reason = available ? 'published-baseline-compatible' : 'runtime-not-compatible';
    } catch {
      reason = 'runtime-not-compatible';
    }
  }
  return {
    agentStudio: {
      available,
      status: available ? 'compatible' : 'not-compatible',
      reason,
      baselineVersion: available ? baseline.version : null,
    },
    onDevice: {
      available: false,
      status: 'planned',
      reason: 'mobile-support-not-enabled',
    },
  };
};
