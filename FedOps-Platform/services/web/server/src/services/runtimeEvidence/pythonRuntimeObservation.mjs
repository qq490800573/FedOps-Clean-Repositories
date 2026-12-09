export function observePythonRuntime({
  task,
  run,
  connection,
  ready,
  summary
}) {
  const errors = [];
  const info = summary?.fl_server_info;
  const runtimeKey = task?.runtimeKey || task?.title;

  const validId = value =>
    typeof value === 'string' && value.length > 0;

  const validPort = value =>
    Number.isSafeInteger(value) &&
    value >= 1 && value <= 65535;

  const validVersion = value =>
    Number.isSafeInteger(value) && value >= 1;

  const port = connection?.port;
  const reportedReady = ready?.ready;

  if (!validId(runtimeKey) ||
      !task?._id ||
      !run?.taskId ||
      String(task._id) !== String(run.taskId) ||
      run?.runtimeKey !== runtimeKey) {
    errors.push('RUNTIME_TASK_SCOPE_MISMATCH');
  }

  if (!validId(run?.runId) ||
      task?.currentCampaignRunId !== run.runId ||
      run.status !== 'running' ||
      run.endedAt != null) {
    errors.push('CAMPAIGN_NOT_CURRENT_RUNNING');
  }

  if (info?.campaign_run_id !== run?.runId ||
      info?.campaign_status !== 'running') {
    errors.push('MANAGER_CAMPAIGN_MISMATCH');
  }

  if (connection?.status !== 'FL Server Running' ||
      info?.ready !== true) {
    errors.push('MANAGER_NOT_READY');
  }

  if (!validPort(port)) {
    errors.push('FLOWER_PORT_INVALID');
  }

  // Existing Manager may return true or a port.
  if (reportedReady !== true &&
      !(validPort(reportedReady) &&
        reportedReady === port)) {
    errors.push('MANAGER_READY_PORT_MISMATCH');
  }

  if (!validVersion(run?.baseGlobalModelVersion) ||
      !validVersion(run?.targetGlobalModelVersion) ||
      info?.base_global_model_version !==
        run.baseGlobalModelVersion ||
      info?.target_global_model_version !==
        run.targetGlobalModelVersion) {
    errors.push('CAMPAIGN_VERSION_MISMATCH');
  }

  return {
    observationReady: errors.length === 0,
    errors,
    taskStatus: task?.status ?? null,
    runtimeKey: runtimeKey ?? null,
    campaignRunId: run?.runId ?? null,
    baseGlobalModelVersion:
      run?.baseGlobalModelVersion ?? null,
    targetGlobalModelVersion:
      run?.targetGlobalModelVersion ?? null,
    reportedModelVersion:
      info?.model_version ?? null,

    // Observation is not a trusted allocation.
    allocationId: null,
    runtimeIdentityVerified: false,
    executionAuthorized: false,
    deviceCertified: false,
    productionJoinAllowed: false,
    flowerPort: null
  };
}
