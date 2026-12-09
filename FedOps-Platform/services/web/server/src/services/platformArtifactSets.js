import { requireTaskPublisher } from '../lib/androidTaskPublisherAccess.js';
import {currentPublishedSourceAuthority} from '../integrations/sourceAuthority.js';
import {sourceServerMatches} from '../integrations/sourceIdentity.js';
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { validatePlatformArtifactContract } from '../lib/platformArtifactContracts.js';
import { ARTIFACT_NAMESPACE, immutableArtifactFileName, sha256File, uploadVerifiedArtifact } from '../lib/platformArtifactRegistry.js';
import { downloadRegistryFile } from '../integrations/registryApi.js';
import TaskRelease from '../models/task_release.js';
import { verifySourceApproval, publishedApprovalOptions } from '../integrations/sourceApproval.js';
import Task from '../models/task.js';
import ModelVersion from '../models/model_version.js';
import PlatformArtifactSet from '../models/platform_artifact_set.js';

const bad = (code) => { throw new Error(code); };
const hex64 = /^[a-f0-9]{64}$/;
const objectId = /^[0-9a-f]{24}$/i;

// Stable canonical JSON encoding. Converter must use the same encoding when producing manifestSha256.
export const canonicalJson = (v) => JSON.stringify(v, (_k, value) => {
  if (value && !Array.isArray(value) && typeof value === 'object') {
    return Object.fromEntries(Object.keys(value).sort().map(k => [k, value[k]]));
  }
  return value;
});
export const manifestDigest = manifest => crypto.createHash('sha256').update(canonicalJson(manifest)).digest('hex');
const equalId = (a, b) => String(a) === String(b);
// Lease is a fencing token, not a distributed lock. Every terminal update must match it.
const DEFAULT_VERIFY_LEASE_MS = 30 * 60 * 1000;
const leaseToken = () => crypto.randomBytes(16).toString('hex');

export function makePlatformArtifactSetsService({
  ReleaseModel = TaskRelease, approval = verifySourceApproval, serverId = () => process.env.FEDOPS_SOURCE_SERVER_ID,
  TaskModel = Task, ModelVersionModel = ModelVersion, ArtifactSetModel = PlatformArtifactSet,
  upload = uploadVerifiedArtifact, download = downloadRegistryFile, fileHash = sha256File,
  verifyLeaseMs = DEFAULT_VERIFY_LEASE_MS, now = () => new Date(), authorize = requireTaskPublisher,
} = {}) {
  if (!Number.isSafeInteger(verifyLeaseMs) || verifyLeaseMs < 1000) bad('ARTIFACT_INVALID_VERIFY_LEASE');
  async function assertIdentity(taskId, modelVersionId, manifest) {
    if (![taskId, modelVersionId].every(v => objectId.test(String(v)))) bad('ARTIFACT_INVALID_ID');
    const [task, model] = await Promise.all([
      TaskModel.findById(taskId), ModelVersionModel.findById(modelVersionId),
    ]);
    if (!task || !model || !equalId(model.taskId, taskId)) bad('ARTIFACT_MODEL_TASK_MISMATCH');
    if (model.status !== 'ready') bad('ARTIFACT_MODEL_NOT_READY');
    if (!equalId(manifest.taskId, taskId) || !equalId(manifest.modelVersionId, modelVersionId)) bad('ARTIFACT_MANIFEST_IDENTITY_MISMATCH');
    const signature = model.parameterSignatureFingerprint;
    if (!signature || signature !== manifest.modelContract?.parameterSignatureFingerprint) bad('ARTIFACT_PARAMETER_SIGNATURE_MISMATCH');
    // ModelVersion.checksum is sometimes legacy/non-SHA-256; refuse ambiguous lineage.
    if (!hex64.test(String(model.checksum || '')) || model.checksum !== manifest.modelSha256) bad('ARTIFACT_MODEL_CHECKSUM_MISMATCH');
    return { task, model };
  }

  async function assertSource(manifest, stage, publishedProof) {
    if (manifest.schemaVersion !== '1.2.0') return;
    const source = manifest.provenance.source;
    if (!sourceServerMatches(manifest,serverId(),manifestDigest(manifest)) && !await currentPublishedSourceAuthority(manifest,serverId())) bad('ARTIFACT_SOURCE_SERVER_MISMATCH');
    const { sourceIdentityDigest, verifiedAt, releaseStatusAtVerification, ...identity } = source;
    if (manifestDigest(identity) !== sourceIdentityDigest || manifest.sourceFingerprint !== sourceIdentityDigest)
      bad('ARTIFACT_SOURCE_DIGEST_MISMATCH');
    async function currentPublished() {
      const task = await TaskModel.findById(manifest.taskId);
      const release = await ReleaseModel.findOne({ taskId: manifest.taskId, releaseId: source.releaseId });
      if (!task || task.registryStatus !== 'published' || task.currentPublishedReleaseId !== source.releaseId ||
          !release || release.status !== 'published') bad('ARTIFACT_SOURCE_RELEASE_NOT_CURRENT_PUBLISHED');
      if (source.taskId !== manifest.taskId || source.modelVersionId !== manifest.modelVersionId ||
          !equalId(release.taskId, source.taskId) || release.releaseId !== source.releaseId ||
          !equalId(release.modelVersionId, source.modelVersionId) || release.revision !== source.revision ||
          release.bundleSha256 !== source.sourceReleaseBundleSha256 || release.manifestSha256 !== source.sourceReleaseManifestSha256 ||
          source.checkpointSha256 !== manifest.modelSha256 || source.parameterSignatureFingerprint !== manifest.modelContract.parameterSignatureFingerprint)
        bad('ARTIFACT_SOURCE_RELEASE_MISMATCH');
      return task;
    }
    await currentPublished();
    const evidence = await approval(manifest, stage, manifestDigest(manifest), publishedProof);
    const task = await currentPublished();
    if (evidence?.reviewPolicy === 'TASK_AUTHORIZED') {
      if (evidence.sourceAccountKey !== source.accountKey || evidence.taskId !== String(task._id)) bad('ARTIFACT_SOURCE_ACCOUNT_MISMATCH');
    } else if (!evidence?.sourceOwnerId || !equalId(evidence.sourceOwnerId, task.ownerId || task.user?._id)) bad('ARTIFACT_SOURCE_ACCOUNT_MISMATCH');
  }

  async function createArtifactSet({ taskId, modelVersionId, manifest, createdBy, actor }) {
    await authorize(actor || {_id: createdBy}, taskId);
    if (!objectId.test(String(createdBy))) bad('ARTIFACT_INVALID_ACTOR');
    const check = validatePlatformArtifactContract('artifact-set', manifest);
    if (!check.valid) bad(`ARTIFACT_${check.code}`);
    if (manifest.status !== 'ready') bad('ARTIFACT_MANIFEST_NOT_READY');
    if (!/^[A-Za-z0-9_-]{1,128}$/.test(manifest.artifactSetId)) bad('ARTIFACT_INVALID_SET_ID');
    await assertIdentity(taskId, modelVersionId, manifest);
    await assertSource(manifest, 'create');
    const digest = manifestDigest(manifest);
    const files = manifest.files.map(f => ({
      path: f.path, size: f.size, sha256: f.sha256,
      contentType: f.contentType || 'application/octet-stream',
      registryFileName: immutableArtifactFileName(manifest.artifactSetId, f),
    }));
    const identity = { artifactSetId: manifest.artifactSetId, taskId, modelVersionId,
      targetPlatform: manifest.targetPlatform, schemaVersion: manifest.schemaVersion,
      sourceFingerprint: manifest.sourceFingerprint, modelSha256: manifest.modelSha256,
      manifestSha256: digest, manifest, files, createdBy, status: 'uploading' };
    await authorize(actor || {_id: createdBy}, taskId);
    try {
      return await ArtifactSetModel.create(identity);
    } catch (e) {
      if (e?.code !== 11000) throw e;
      const existing = await ArtifactSetModel.findOne({ artifactSetId: manifest.artifactSetId });
      if (existing && existing.manifestSha256 === digest && equalId(existing.taskId, taskId)
        && equalId(existing.modelVersionId, modelVersionId)
        && equalId(existing.createdBy, createdBy)) {
        if (existing.schemaVersion === '1.2.0' && existing.status === 'failed') {
          return await ArtifactSetModel.findOneAndUpdate({ artifactSetId: existing.artifactSetId, status: 'failed', manifestSha256: digest },
            { $set: { status: 'uploading', activeUploads: 0 }, $unset: { failureCode: '', failedAt: '' } }, { new: true }) || existing;
        }
        return existing;
      }
      if (manifest.schemaVersion === '1.2.0' && !existing) bad('ARTIFACT_SOURCE_MANIFEST_CONFLICT');
      bad('ARTIFACT_IDENTITY_CONFLICT');
    }
  }

  async function uploadArtifactFile(artifactSetId, relativePath, sourcePath) {
    // Atomic reservation: a verify claim and upload reservation cannot pass simultaneously.
    const current = await ArtifactSetModel.findOne({ artifactSetId });
    const sourceBound = current?.schemaVersion === '1.2.0';
    if (sourceBound) {
      await assertIdentity(String(current.taskId),String(current.modelVersionId),current.manifest);
      await assertSource(current.manifest,'verify');
    }
    const uploadToken = leaseToken();
    const set = sourceBound ? await ArtifactSetModel.findOneAndUpdate(
      { artifactSetId, status: 'uploading', $or: [{ activeUploads: 0 }, { uploadLeaseExpiresAt: { $lte: now() } }] },
      { $set: { activeUploads: 1, uploadLeaseId: uploadToken, uploadLeaseExpiresAt: new Date(now().getTime()+verifyLeaseMs) } }, { new: true }) :
      await ArtifactSetModel.findOneAndUpdate(
        { artifactSetId, status: 'uploading' }, { $inc: { activeUploads: 1 } }, { new: true });
    if (!set) bad('ARTIFACT_NOT_UPLOADING');
    try {
      const file = set.files.find(f => f.path === relativePath);
      if (!file) bad('ARTIFACT_FILE_UNDECLARED');
      const result = await upload({ taskId: String(set.taskId), artifactSetId, file, sourcePath });
      if (result.registryFileName !== file.registryFileName || result.sha256 !== file.sha256 || result.size !== file.size)
        bad('ARTIFACT_UPLOAD_RECEIPT_MISMATCH');
      return result;
    } finally {
      // Do not restrict by status: an upload claim must always be released.
      if (sourceBound) await ArtifactSetModel.updateOne({ artifactSetId, status: 'uploading', uploadLeaseId: uploadToken },
        { $set: { activeUploads: 0 }, $unset: { uploadLeaseId: '', uploadLeaseExpiresAt: '' } });
      else await ArtifactSetModel.updateOne({ artifactSetId, activeUploads: { $gt: 0 } }, { $inc: { activeUploads: -1 } });
    }
  }

  async function verifyStoredFiles(set, renew = async () => {}) {
    if (set.files.length !== set.manifest.files.length || new Set(set.files.map(f => f.path)).size !== set.files.length) bad('ARTIFACT_FILE_COUNT_MISMATCH');
    for (const file of set.files) {
      await renew();
      const declared = set.manifest.files.find(f => f.path === file.path);
      if (!declared || declared.sha256 !== file.sha256 || declared.size !== file.size ||
        immutableArtifactFileName(set.artifactSetId, declared) !== file.registryFileName) bad('ARTIFACT_FILE_MANIFEST_MISMATCH');
      const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'fedops-artifact-ready-'));
      try {
        const destination = path.join(dir, 'readback');
        await download({ namespace: ARTIFACT_NAMESPACE, taskId: String(set.taskId),
          fileName: file.registryFileName, destination });
        const actual = await fileHash(destination, file.size);
        if (actual.size !== file.size || actual.sha256 !== file.sha256) bad('ARTIFACT_REGISTRY_CHECKSUM_MISMATCH');
      } finally { fs.rmSync(dir, { recursive: true, force: true }); }
    }
  }

  async function verifyArtifactSet(artifactSetId, actor = null) {
    const token = leaseToken();
    const started = now();
    const deadline = new Date(started.getTime() + verifyLeaseMs);
    // Recover only a fenced expired source-upload claim after process death.
    await ArtifactSetModel.updateOne({ artifactSetId, schemaVersion: '1.2.0', status: 'uploading', uploadLeaseExpiresAt: { $lte: started } },
      { $set: { activeUploads: 0 }, $unset: { uploadLeaseId: '', uploadLeaseExpiresAt: '' } });
    // Reclaim only an expired verifier. A non-expired verification is exclusive.
    let set = await ArtifactSetModel.findOneAndUpdate(
      { artifactSetId, activeUploads: 0,
        $or: [{ status: 'uploading' },
          { status: 'verifying', verificationLeaseExpiresAt: { $lte: started } }] },
      { $set: { status: 'verifying', verificationLeaseId: token,
        verificationLeaseExpiresAt: deadline }, $unset: { failureCode: '', failedAt: '' } },
      { new: true, runValidators: true });
    if (!set) {
      const current = await ArtifactSetModel.findOne({ artifactSetId });
      if (['ready', 'published'].includes(current?.status)) {
        await assertIdentity(String(current.taskId), String(current.modelVersionId), current.manifest);
        await assertSource(current.manifest, 'verify', current.status === 'published' ? publishedApprovalOptions(current) : undefined);
        return current;
      }
      bad(current?.status === 'uploading' && current.activeUploads > 0
        ? 'ARTIFACT_UPLOAD_IN_PROGRESS' : 'ARTIFACT_STATE_CONFLICT');
    }
    // Refresh lease between files. Every renewal is fenced by the current token.
    async function renew() {
      const t = now();
      const renewed = await ArtifactSetModel.findOneAndUpdate(
        { artifactSetId, status: 'verifying', verificationLeaseId: token,
          verificationLeaseExpiresAt: { $gt: t } },
        { $set: { verificationLeaseExpiresAt: new Date(t.getTime() + verifyLeaseMs) } },
        { new: true });
      if (!renewed) bad('ARTIFACT_VERIFY_LEASE_LOST');
    }
    try {
      await assertIdentity(String(set.taskId), String(set.modelVersionId), set.manifest);
      await assertSource(set.manifest, 'verify');
      if (manifestDigest(set.manifest) !== set.manifestSha256) bad('ARTIFACT_MANIFEST_CHANGED');
      await verifyStoredFiles(set,renew);
      await assertSource(set.manifest, 'verify');
      if(actor) await authorize(actor,String(set.taskId));
      const finished = now();
      const ready = await ArtifactSetModel.findOneAndUpdate(
        { artifactSetId, status: 'verifying', verificationLeaseId: token,
          verificationLeaseExpiresAt: { $gt: finished }, manifestSha256: set.manifestSha256 },
        { $set: { status: 'ready', readyAt: finished },
          $unset: { verificationLeaseId: '', verificationLeaseExpiresAt: '' } },
        { new: true, runValidators: true });
      if (!ready) bad('ARTIFACT_VERIFY_LEASE_LOST');
      return ready;
    } catch (e) {
      // Never let an expired owner fail a record claimed by another verifier.
      await ArtifactSetModel.findOneAndUpdate(
        { artifactSetId, status: 'verifying', verificationLeaseId: token,
          verificationLeaseExpiresAt: { $gt: now() } },
        { $set: { status: 'failed', failureCode: String(e.message || 'ARTIFACT_VERIFY_FAILED').slice(0, 128), failedAt: now() },
          $unset: { verificationLeaseId: '', verificationLeaseExpiresAt: '' } },
        { runValidators: true });
      throw e;
    }
  }

  async function publishArtifactSet(artifactSetId, actor) {
    const set = await ArtifactSetModel.findOne({ artifactSetId });
    if (!set || set.schemaVersion !== '1.2.0' || !['ready', 'published'].includes(set.status)) bad('ARTIFACT_NOT_VERIFIED');
    if (manifestDigest(set.manifest) !== set.manifestSha256) bad('ARTIFACT_MANIFEST_CHANGED');
    await authorize(actor, String(set.taskId));
    await assertIdentity(String(set.taskId), String(set.modelVersionId), set.manifest);
    await assertSource(set.manifest, 'publish');
    await verifyStoredFiles(set);
    await assertSource(set.manifest, 'publish');
    await authorize(actor, String(set.taskId));
    if (set.status === 'published') return set;
    const published = await ArtifactSetModel.findOneAndUpdate(
      { artifactSetId, schemaVersion: '1.2.0', status: 'ready', manifestSha256: set.manifestSha256 },
      { $set: { status: 'published', publishedAt: now(), publishedBy: actor._id } }, { new: true, runValidators: true });
    if (!published) {
      const current = await ArtifactSetModel.findOne({ artifactSetId, status: 'published', manifestSha256: set.manifestSha256 });
      if (current) { await assertSource(current.manifest, 'publish'); return current; }
      bad('ARTIFACT_STATE_CONFLICT');
    }
    // Publication does not confer delivery authorization. A racing Main change
    // rejects the response and subsequent delivery without rewriting this immutable set.
    await assertSource(set.manifest, 'publish');
    await authorize(actor,String(set.taskId));
    return published;
  }

  async function readArtifactReadiness(taskId, artifactSetId) {
    const filter = { taskId, artifactSetId, status: 'published', schemaVersion: '1.2.0' };
    const set = await ArtifactSetModel.findOne(filter);
    if (!set || !set.publishedAt) bad('READINESS_PUBLISHED_ARTIFACT_REQUIRED');
    const { manifest, manifestSha256 } = set;
    if (manifestDigest(manifest) !== manifestSha256 || manifest.artifactSetId !== artifactSetId)
      bad('READINESS_ARTIFACT_IDENTITY_MISMATCH');

    const publishedProof = publishedApprovalOptions(set);
    await assertIdentity(taskId, String(set.modelVersionId), manifest);
    await assertSource(manifest, 'verify', publishedProof);
    await verifyStoredFiles(set);
    await assertSource(manifest, 'verify', publishedProof);
    const current = await ArtifactSetModel.findOne({ ...filter, manifestSha256 });
    if (!current || current.withdrawnAt || manifestDigest(current.manifest) !== manifestSha256 ||
        String(current.publishedAt) !== String(set.publishedAt))
      bad('READINESS_AUTHORITY_CHANGED');

    const { source, snapshotDigest, conversionRunId } = manifest.provenance;
    return {
      status: 'PASS', artifactSetId, manifestSha256, snapshotDigest, conversionRunId,
      sourceIdentityDigest: source.sourceIdentityDigest,
      currentPublishedReleaseId: source.releaseId, releaseStatus: 'published',
      checkedAt: now().toISOString(),
      files: manifest.files.map(({ path, size, sha256 }) => ({ path, size, sha256, status: 'verified' })),
    };
  }

  // Owner-only recovery inspection. Never grants a Device download or changes state.
  async function inspectArtifactFile(artifactSetId, relativePath) {
    const set = await ArtifactSetModel.findOne({ artifactSetId });
    if (!set || set.schemaVersion !== '1.2.0') bad('ARTIFACT_SOURCE_CONTRACT_REQUIRED');
    if (!['uploading', 'verifying', 'failed', 'ready', 'published'].includes(set.status)) bad('ARTIFACT_STATE_CONFLICT');
    if (manifestDigest(set.manifest) !== set.manifestSha256) bad('ARTIFACT_MANIFEST_CHANGED');
    await assertIdentity(String(set.taskId), String(set.modelVersionId), set.manifest);
    await assertSource(set.manifest, 'verify', set.status === 'published' ? publishedApprovalOptions(set) : undefined);
    const file = set.files.find(f => f.path === relativePath);
    const declared = set.manifest.files.find(f => f.path === relativePath);
    if (!file || !declared || declared.sha256 !== file.sha256 || declared.size !== file.size ||
        immutableArtifactFileName(artifactSetId, declared) !== file.registryFileName) bad('ARTIFACT_FILE_MANIFEST_MISMATCH');
    const receipt = { artifactSetId, manifestSha256: set.manifestSha256, path: relativePath };
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'fedops-owner-inspection-'));
    try {
      const destination = path.join(dir, 'readback');
      try {
        await download({ namespace: ARTIFACT_NAMESPACE, taskId: String(set.taskId), fileName: file.registryFileName, destination });
      } catch (error) {
        // Only the storage server's explicit 404 is absence. Auth/network errors stop recovery.
        if (error?.response?.statusCode === 404) return { ...receipt, status: 'missing' };
        throw error;
      }
      const actual = await fileHash(destination, file.size);
      if (actual.sha256 !== file.sha256 || actual.size !== file.size) bad('ARTIFACT_REGISTRY_CHECKSUM_MISMATCH');
      return { ...receipt, status: 'present', ...actual };
    } finally { fs.rmSync(dir, { recursive: true, force: true }); }
  }

  async function downloadArtifactFile(artifactSetId, relativePath, destination) {
    const set = await ArtifactSetModel.findOne({ artifactSetId });
    if (!set || !['ready', 'published'].includes(set.status)) bad('ARTIFACT_NOT_VERIFIED');
    if (manifestDigest(set.manifest) !== set.manifestSha256) bad('ARTIFACT_MANIFEST_CHANGED');
    const file = set.files.find(f => f.path === relativePath);
    const declared = set.manifest.files.find(f => f.path === relativePath);
    if (!file || !declared || declared.sha256 !== file.sha256 || declared.size !== file.size ||
        immutableArtifactFileName(artifactSetId, declared) !== file.registryFileName) bad('ARTIFACT_FILE_UNDECLARED');
    // Versioned Server publication rechecks revocation/authority on Owner download.
    if (set.manifest.publicationPolicy) {
      await assertIdentity(String(set.taskId), String(set.modelVersionId), set.manifest);
      await assertSource(set.manifest, 'verify', set.status === 'published' ? publishedApprovalOptions(set) : undefined);
    }
    // Owner read-back is independent of Main Published Release. Device authorization remains separate.
    await download({ namespace: ARTIFACT_NAMESPACE, taskId: String(set.taskId), fileName: file.registryFileName, destination });
    const actual = await fileHash(destination, file.size);
    if (actual.size !== file.size || actual.sha256 !== file.sha256) bad('ARTIFACT_REGISTRY_CHECKSUM_MISMATCH');
    return file;
  }

  async function getReadyArtifactSet(artifactSetId) {
    const set = await ArtifactSetModel.findOne({ artifactSetId, status: 'ready' });
    return set?.schemaVersion === '1.2.0' ? null : set;
  }
  return { readArtifactReadiness, createArtifactSet, uploadArtifactFile, verifyArtifactSet, getReadyArtifactSet, publishArtifactSet, downloadArtifactFile, inspectArtifactFile };
}

export const platformArtifactSets = makePlatformArtifactSetsService();
