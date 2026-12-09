/** Android FL admission policy. All booleans must be computed on the server from
 * authenticated DB records, persisted installation evidence, and live Manager.
 * An admission observation is not a portable token or device certification. */
export function evaluateAndroidFlAdmission(f, {standardAccount = false} = {}) {
  const checks = [
    ['PARTICIPATION_NOT_APPROVED', f.participationApproved],
    ['DEVICE_SCOPE_INVALID', f.deviceScopeValid],
    ['INSTALLATION_NOT_VERIFIED', f.installationVerified],
    ['RELEASE_NOT_CURRENT', f.releaseCurrent],
    ['ARTIFACT_NOT_CURRENT', f.artifactCurrent],
    ['RUNTIME_CONTRACT_UNVERIFIED', f.runtimeCompatible],
    ['CAMPAIGN_NOT_RUNNING', f.campaignRunning],
    ['MANAGER_NOT_READY', f.managerReady],
    ['MANAGER_CAMPAIGN_IDENTITY_MISMATCH', f.managerRunMatches],
    ['FLOWER_ENDPOINT_UNAVAILABLE', Number.isSafeInteger(f.flowerPort) && f.flowerPort > 0 && f.flowerPort <= 65535],
  ];
  const reasonCodes = checks.filter(([, pass]) => pass !== true).map(([code]) => code);
  return {
    schemaVersion: '1.0.0',
    purpose: 'android-fl-admission-observation',
    status: reasonCodes.length ? 'ADMISSION_BLOCKED' : 'ADMISSION_READY',
    admissionReady: reasonCodes.length === 0,
    // This observation can never grant an FL execution permission.
    executionAuthorized: false,
    executionBlockReason: standardAccount ? 'FLOWER_JOIN_GRANT_REQUIRED' : 'DEVICE_FL_CERTIFICATION_REQUIRED',
    ...(standardAccount ? {authorizationMode:'standard-account'} : {}),
    reasonCodes,
    deviceCertification: 'not-certified',
    evidenceTrust: 'server-checked-identity-and-persisted-device-reported-installation',
  };
}
