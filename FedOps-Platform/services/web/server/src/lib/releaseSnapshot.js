import { createHash } from 'node:crypto';

// R11-0.1B candidate contract only. No database, storage or network operations.
// Input must be trusted, freshly read server records (not client request fields).
const id = v => v == null ? '' : String(v);
const hex = v => typeof v === 'string' && /^[a-f0-9]{64}$/.test(v);
const oid = v => /^[a-f0-9]{24}$/.test(id(v));
const rid = v => typeof v === 'string' && /^[A-Za-z0-9_-]{1,128}$/.test(v);
const dated = v => Boolean(v) && Number.isFinite(new Date(v).getTime());
const requireThat = (ok, code) => { if (!ok) throw Object.assign(new Error(code), { status: 409 }); };

export function buildExtendedReleaseCandidate({task, parent, artifact, releaseId, revision, actorId, manifestDigest, validateManifest, now = new Date()}) {
  const taskId = id(task?._id);
  requireThat(oid(taskId) && oid(actorId) && task.registryStatus === 'published' && !task.releasePublicationOp, 'PUBLISHED_PARENT_REQUIRED');
  requireThat(parent && id(parent.taskId) === taskId && rid(parent.releaseId) && task.currentPublishedReleaseId === parent.releaseId && parent.status === 'published' && dated(parent.publishedAt) && !parent.withdrawnAt && !parent.publicationPreparedBy, 'PUBLISHED_PARENT_REQUIRED');
  requireThat(Number.isSafeInteger(parent.revision) && parent.revision > 0 && Number.isSafeInteger(revision) && revision > parent.revision && rid(releaseId) && releaseId !== parent.releaseId, 'INVALID_NEW_REVISION');
  requireThat(oid(parent.modelVersionId) && hex(parent.bundleSha256) && hex(parent.manifestSha256) && typeof parent.bundleName === 'string' && parent.bundleName.length > 0 && Array.isArray(parent.files) && parent.files.length > 0, 'PYTHON_CONTENT_IDENTITY_INVALID');
  const m = artifact?.manifest, source = m?.provenance?.source;
  requireThat(artifact && rid(artifact.artifactSetId) && artifact.status === 'published' && dated(artifact.publishedAt) && artifact.schemaVersion === '1.2.0' && artifact.targetPlatform === 'android' && id(artifact.taskId) === taskId && id(artifact.modelVersionId) === id(parent.modelVersionId), 'ARTIFACT_IDENTITY_INVALID');
  requireThat(m?.schemaVersion === '1.2.0' && m.status === 'ready' && m.targetPlatform === 'android' && id(m.taskId) === taskId && id(m.modelVersionId) === id(parent.modelVersionId) && m.artifactSetId === artifact.artifactSetId && source?.taskId === taskId && source.modelVersionId === id(parent.modelVersionId) && source.releaseId === parent.releaseId && source.revision === parent.revision && source.sourceReleaseBundleSha256 === parent.bundleSha256 && source.sourceReleaseManifestSha256 === parent.manifestSha256, 'ARTIFACT_SOURCE_MISMATCH');
  requireThat(hex(artifact.manifestSha256) && manifestDigest(m) === artifact.manifestSha256 && validateManifest(m).valid === true && hex(artifact.modelSha256) && m.modelSha256 === artifact.modelSha256 && source.checkpointSha256 === artifact.modelSha256 && hex(source.sourceIdentityDigest) && artifact.sourceFingerprint === source.sourceIdentityDigest && m.sourceFingerprint === source.sourceIdentityDigest, 'ARTIFACT_CONTRACT_INVALID');
  requireThat(Array.isArray(m.files) && m.files.length > 0 && Array.isArray(artifact.files) && artifact.files.length === m.files.length && new Set(m.files.map(f=>f.path)).size === m.files.length && new Set(artifact.files.map(f=>f.path)).size === artifact.files.length && m.files.every(f=>artifact.files.some(a=>a.path===f.path && a.size===f.size && a.sha256===f.sha256)), 'ARTIFACT_FILE_IDENTITY_INVALID');
  const ref = {artifactSetId:artifact.artifactSetId, manifestSha256:artifact.manifestSha256, sourceReleaseId:source.releaseId, sourceRevision:source.revision, sourceIdentityDigest:source.sourceIdentityDigest};
  // The source revision remains unchanged. The new revision gets a separate identity.
  const extensionKey = createHash('sha256').update(JSON.stringify([parent.releaseId, ref.artifactSetId, ref.manifestSha256])).digest('hex');
  const data = {};
  for (const k of ['baseline','bundleName','bundleSize','bundleSha256','manifestSha256','sourceFingerprint','readme','files','modelVersionId','readiness','catalog']) if (parent[k] !== undefined) data[k] = parent[k];
  return {...data, releaseId, taskId:parent.taskId, createdBy:actorId, revision, parentReleaseId:parent.releaseId, extensionKey, androidArtifactRefs:[ref], status:'ready', readyAt:now};
}


// New snapshot references are explicit; legacy Release rows retain their previous projection.
// A revoked origin is not eligible for Android discovery, even when a snapshot retains its reference.
export function snapshotArtifactSourceIds(releases) {
  return [...new Set(releases.flatMap(r => [r.releaseId, ...(r.androidArtifactRefs || []).map(ref => ref.sourceReleaseId)]))];
}
export function snapshotArtifactEntries(release, sets, eligibleReleases) {
  if (!release.extensionKey) {
    requireThat(!release.androidArtifactRefs?.length && !release.parentReleaseId, 'MODEL_CATALOG_IDENTITY_INVALID');
    return sets.filter(s => s.manifest?.provenance?.source?.releaseId === release.releaseId).map(set => ({set, sourceRelease:release}));
  }
  const refs=release.androidArtifactRefs;
  requireThat(hex(release.extensionKey) && rid(release.parentReleaseId) && Array.isArray(refs) && refs.length===1, 'MODEL_CATALOG_IDENTITY_INVALID');
  const ref=refs[0];
  requireThat(rid(ref.artifactSetId) && rid(ref.sourceReleaseId) && ref.sourceReleaseId===release.parentReleaseId && Number.isSafeInteger(ref.sourceRevision) && ref.sourceRevision>0 && ref.sourceRevision<release.revision && hex(ref.manifestSha256) && hex(ref.sourceIdentityDigest), 'MODEL_CATALOG_IDENTITY_INVALID');
  const digest=createHash('sha256').update(JSON.stringify([release.parentReleaseId,ref.artifactSetId,ref.manifestSha256])).digest('hex');
  requireThat(digest===release.extensionKey, 'MODEL_CATALOG_IDENTITY_INVALID');
  const sourceRelease=eligibleReleases.find(r=>r.releaseId===ref.sourceReleaseId);
  // No authority from a revoked or absent source. Leave the Python snapshot readable.
  if (!sourceRelease) return [];
  requireThat(sourceRelease.revision===ref.sourceRevision && id(sourceRelease.taskId)===id(release.taskId) && id(sourceRelease.modelVersionId)===id(release.modelVersionId) && sourceRelease.bundleSha256===release.bundleSha256 && sourceRelease.manifestSha256===release.manifestSha256, 'MODEL_CATALOG_IDENTITY_INVALID');
  const matches=sets.filter(s=>s.artifactSetId===ref.artifactSetId);
  requireThat(matches.length===1 && matches[0].manifestSha256===ref.manifestSha256 && matches[0].manifest?.provenance?.source?.sourceIdentityDigest===ref.sourceIdentityDigest, 'MODEL_CATALOG_IDENTITY_INVALID');
  return [{set:matches[0],sourceRelease}];
}

const sameKey = (a,b) => JSON.stringify(Object.entries(a||{}))===JSON.stringify(Object.entries(b));
export function extendedIndexReady(indexes) {
  return Array.isArray(indexes) && indexes.some(x=>x.unique===true && !x.sparse && !x.partialFilterExpression && sameKey(x.key,{taskId:1,bundleSha256:1,extensionKey:1})) && !indexes.some(x=>x.unique===true && sameKey(x.key,{taskId:1,bundleSha256:1}));
}
