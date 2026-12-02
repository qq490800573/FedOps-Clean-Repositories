// Read-only Registry status. Never resolves delivery/download authorization.
// All DB, permission, schema and Registry operations are supplied by the existing service/controller.
export const MAX_STATUS_ARTIFACT_SETS = 16;
const hex = value => typeof value === 'string' && /^[a-f0-9]{64}$/.test(value);
const text = value => typeof value === 'string' && value.length > 0;
const id = value => value == null ? '' : String(value);
export class PublicationStatusError extends Error {
  constructor(code, status = 409) { super(code); this.status = status; }
}
const fail = (code, status) => { throw new PublicationStatusError(code, status); };
const requireThat = (condition, code) => { if (!condition) fail(code); };
const inventory = files => files.map(({path,size,sha256}) => ({path,size,sha256,status:'verified'}));

export async function resolvePlatformArtifactPublicationStatus({
  taskId, platform, expectedReleaseId, readAuthority, listPublished,
  readReadiness, validateManifest, manifestDigest, now = () => new Date(),
}) {
  const checkAuthority = async () => {
    const a = await readAuthority();
    requireThat(a && a.taskId === taskId && a.registryStatus === 'published' &&
      a.releaseStatus === 'published' && text(a.releaseId) && text(a.modelVersionId) &&
      Number.isSafeInteger(a.revision) && a.revision >= 1, 'PUBLICATION_STATUS_AUTHORITY_INVALID');
    if (expectedReleaseId != null) requireThat(a.releaseId === expectedReleaseId, 'PUBLICATION_STATUS_RELEASE_CHANGED');
    return a;
  };
  const authority = await checkAuthority();

  const inspectRows = rows => {
    requireThat(Array.isArray(rows), 'PUBLICATION_STATUS_INVALID_INVENTORY');
    requireThat(rows.length <= MAX_STATUS_ARTIFACT_SETS, 'PUBLICATION_STATUS_QUERY_LIMIT');
    // Legacy Releases can predate manifest digests. Empty independent inventory
    // is still representable, but an independent candidate requires both digests.
    if (rows.length) requireThat(hex(authority.bundleSha256) && hex(authority.manifestSha256),
      'PUBLICATION_STATUS_AUTHORITY_INVALID');
    const ids = new Set(), profiles = new Set();
    return rows.map(set => {
      const m = set?.manifest, p = m?.provenance, s = p?.source;
      requireThat(set && m && p && s && set.status === 'published' &&
        id(set.taskId) === taskId && id(set.modelVersionId) === authority.modelVersionId &&
        set.targetPlatform === platform && m.targetPlatform === platform &&
        m.taskId === taskId && m.modelVersionId === authority.modelVersionId &&
        s.taskId === taskId && s.modelVersionId === authority.modelVersionId &&
        s.releaseId === authority.releaseId && s.revision === authority.revision &&
        s.sourceReleaseBundleSha256 === authority.bundleSha256 &&
        s.sourceReleaseManifestSha256 === authority.manifestSha256 &&
        m.artifactSetId === set.artifactSetId && text(set.artifactSetId) &&
        set.schemaVersion === m.schemaVersion && m.status === 'ready',
        'PUBLICATION_STATUS_IDENTITY_MISMATCH');
      requireThat(hex(set.manifestSha256) && manifestDigest(m) === set.manifestSha256,
        'PUBLICATION_STATUS_MANIFEST_MISMATCH');
      requireThat(validateManifest(m).valid === true, 'PUBLICATION_STATUS_MANIFEST_INVALID');
      const {sourceIdentityDigest, verifiedAt, releaseStatusAtVerification, ...identity} = s;
      requireThat(hex(sourceIdentityDigest) && manifestDigest(identity) === sourceIdentityDigest &&
        set.sourceFingerprint === sourceIdentityDigest && m.sourceFingerprint === sourceIdentityDigest &&
        hex(set.modelSha256) && set.modelSha256 === m.modelSha256 && s.checkpointSha256 === m.modelSha256 &&
        text(s.parameterSignatureFingerprint) && s.parameterSignatureFingerprint === m.modelContract?.parameterSignatureFingerprint &&
        hex(p.snapshotDigest) && text(p.conversionRunId), 'PUBLICATION_STATUS_SOURCE_MISMATCH');
      requireThat(text(m.capabilityProfile) && text(m.runtime?.id) && text(m.runtime?.version),
        'PUBLICATION_STATUS_RUNTIME_INVALID');
      const profile = JSON.stringify([sourceIdentityDigest,m.capabilityProfile]);
      requireThat(!ids.has(set.artifactSetId) && !profiles.has(profile), 'PUBLICATION_STATUS_AMBIGUOUS');
      ids.add(set.artifactSetId); profiles.add(profile);
      requireThat(Array.isArray(m.files) && m.files.length > 0 && Array.isArray(set.files) &&
        set.files.length === m.files.length && new Set(m.files.map(f=>f.path)).size === m.files.length &&
        new Set(set.files.map(f=>f.path)).size === set.files.length && m.files.every(f =>
          text(f.path) && Number.isSafeInteger(f.size) && f.size >= 0 && hex(f.sha256) &&
          set.files.some(row=>row.path===f.path && row.size===f.size && row.sha256===f.sha256)),
        'PUBLICATION_STATUS_INVENTORY_MISMATCH');
      requireThat(set.publishedAt && Number.isFinite(new Date(set.publishedAt).getTime()), 'PUBLICATION_STATUS_TIMESTAMP_INVALID');
      return {
        summary: { artifactSetId:set.artifactSetId, manifestSha256:set.manifestSha256,
          sourceIdentityDigest, snapshotDigest:p.snapshotDigest, conversionRunId:p.conversionRunId,
          schemaVersion:m.schemaVersion, capabilityProfile:m.capabilityProfile,
          runtimeProviderId:m.runtime.id, runtimeVersion:m.runtime.version,
          fileCount:m.files.length, manifestStatus:m.status,
          verificationLevel:m.publicationPolicy ? 'server-verified' : 'legacy',
          publishedAt:new Date(set.publishedAt).toISOString() },
        files:inventory(m.files),
        storedInventoryDigest:manifestDigest(set.files.map(({path,size,sha256,contentType,registryFileName})=>
          ({path,size,sha256,contentType,registryFileName}))),
      };
    }).sort((a,b)=>a.summary.artifactSetId.localeCompare(b.summary.artifactSetId));
  };
  const rows = inspectRows(await listPublished(authority));
  const artifactSets = [];
  for (const row of rows) {
    const item = row.summary;
    // Existing readArtifactReadiness revalidates source authority, approval,
    // ModelVersion and stored bytes. Do not infer delivery from a PASS receipt.
    const receipt = await readReadiness(taskId,item.artifactSetId);
    requireThat(receipt?.status === 'PASS' && receipt.artifactSetId === item.artifactSetId &&
      receipt.manifestSha256 === item.manifestSha256 && receipt.sourceIdentityDigest === item.sourceIdentityDigest &&
      receipt.snapshotDigest === item.snapshotDigest && receipt.conversionRunId === item.conversionRunId &&
      receipt.currentPublishedReleaseId === authority.releaseId && receipt.releaseStatus === 'published' &&
      Array.isArray(receipt.files) && manifestDigest(receipt.files) === manifestDigest(row.files) &&
      text(receipt.checkedAt) && Number.isFinite(Date.parse(receipt.checkedAt)), 'PUBLICATION_STATUS_RECEIPT_MISMATCH');
    artifactSets.push({...item, integrityStatus:'VERIFIED', checkedAt:receipt.checkedAt});
  }
  // Re-read inventory and authority, including permission (controller readAuthority).
  // This is a point-in-time check, not a cross-collection transaction.
  requireThat(manifestDigest(inspectRows(await listPublished(authority))) === manifestDigest(rows), 'PUBLICATION_STATUS_INVENTORY_CHANGED');
  requireThat(manifestDigest(await checkAuthority()) === manifestDigest(authority), 'PUBLICATION_STATUS_AUTHORITY_CHANGED');
  return {schemaVersion:'1.0.0', taskId, releaseId:authority.releaseId,
    revision:authority.revision, modelVersionId:authority.modelVersionId, targetPlatform:platform,
    publication:{status:artifactSets.length ? 'published':'not-published', artifactSets},
    delivery:{status:'NOT_EVALUATED'}, deviceCertification:'not-certified', executionAuthorized:false,
    checkedAt:now().toISOString()};
}
