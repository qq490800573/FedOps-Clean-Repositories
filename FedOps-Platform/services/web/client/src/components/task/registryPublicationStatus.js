// UI-only validation. Backend verifies actual bytes and all authority fields.
const nonempty = x => typeof x === 'string' && x.trim().length > 0;
const hex = x => typeof x === 'string' && /^[0-9a-f]{64}$/.test(x);
const check = (ok, code) => { if (!ok) throw Error(code); };
export function parseRegistryPublicationStatus(data, scope) {
  check(data && data.schemaVersion === '1.0.0' && data.taskId === String(scope.taskId) &&
    data.releaseId === scope.releaseId && data.revision === scope.revision &&
    nonempty(scope.modelVersionId) && data.modelVersionId === scope.modelVersionId &&
    data.targetPlatform === scope.platform, 'ARTIFACT_STATUS_SCOPE_MISMATCH');
  check(data.delivery?.status === 'NOT_EVALUATED' && data.deviceCertification === 'not-certified' &&
    data.executionAuthorized === false, 'ARTIFACT_STATUS_AUTHORIZATION_INVALID');
  const publication = data.publication;
  const items = publication?.artifactSets;
  check(Array.isArray(items) && ['published','not-published'].includes(publication?.status) &&
    (publication.status === 'published') === (items.length > 0), 'INVALID_ARTIFACT_STATUS_RESPONSE');
  const seen = new Set();
  for (const item of items) {
    check(item && nonempty(item.artifactSetId) && !seen.has(item.artifactSetId) &&
      hex(item.manifestSha256) && hex(item.snapshotDigest) && hex(item.sourceIdentityDigest) &&
      nonempty(item.conversionRunId) && nonempty(item.runtimeProviderId) && nonempty(item.runtimeVersion) &&
      nonempty(item.capabilityProfile) && nonempty(item.schemaVersion) &&
      Number.isSafeInteger(item.fileCount) && item.fileCount > 0 &&
      item.integrityStatus === 'VERIFIED' && item.manifestStatus === 'ready' &&
      ['server-verified','legacy'].includes(item.verificationLevel) &&
      nonempty(item.publishedAt) && Number.isFinite(Date.parse(item.publishedAt)) &&
      nonempty(item.checkedAt) && Number.isFinite(Date.parse(item.checkedAt)),
      'ARTIFACT_PUBLISHED_RECEIPT_INCOMPLETE');
    seen.add(item.artifactSetId);
  }
  return {kind:items.length ? 'published' : 'absent', items};
}
export function parseLegacyArtifactStatus(data, scope) {
  check(data && data.releaseId === scope.releaseId && data.targetPlatform === scope.platform &&
    (data.taskId == null || String(data.taskId) === String(scope.taskId)), 'LEGACY_ARTIFACT_SCOPE_MISMATCH');
  if (data.available === false && data.reasonCode === 'NO_PLATFORM_ARTIFACT') return {kind:'absent',items:[]};
  check(data.available === true && nonempty(data.artifactSetId) &&
    data.modelVersionId === scope.modelVersionId && data.revision === scope.revision &&
    hex(data.artifactSetManifestSha256), 'LEGACY_ARTIFACT_RECEIPT_INCOMPLETE');
  return {kind:'legacy', artifactSetId:data.artifactSetId, runtimeProviderId:data.runtimeProviderId};
}

// Only an authoritative empty independent inventory permits a legacy read.
// Never turn a denied, failed or stale independent query into "Not Published".
export async function loadRegistryPublicationStatus(get, scope, stillCurrent = () => true) {
  const prefix = `/fedops/api/task-releases/tasks/${encodeURIComponent(scope.taskId)}`;
  const response = await get(`${prefix}/platform-artifact-status`, {
    params:{platform:scope.platform,releaseId:scope.releaseId}, headers:{'Cache-Control':'no-cache'}, timeout:120000,
  });
  if (!stillCurrent()) return null;
  const next = parseRegistryPublicationStatus(response.data,scope);
  if (next.kind !== 'absent') return next;
  const legacy = await get(`${prefix}/device-artifacts`, {
    params:{platform:scope.platform},headers:{'Cache-Control':'no-cache'},
  });
  if (!stillCurrent()) return null;
  return parseLegacyArtifactStatus(legacy.data,scope);
}
