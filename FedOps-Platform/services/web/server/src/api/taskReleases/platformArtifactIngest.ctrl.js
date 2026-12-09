// PR05: authenticated, Owner-only ArtifactSet ingestion. Device downloads remain PR04.
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { approvalTrustConfigured } from '../../integrations/sourceApproval.js';
import mongoose from 'mongoose';
import Task from '../../models/task.js';
import PlatformArtifactSet from '../../models/platform_artifact_set.js';
import { canDevelopTask } from '../../lib/androidTaskPublisherAccess.js';
import { receiveBinaryUpload, cleanupUpload } from '../../lib/taskReleases.js';
import { platformArtifactSets, manifestDigest } from '../../services/platformArtifactSets.js';
import TaskRelease from '../../models/task_release.js';
import { artifactReferenceAuthority, publishWithArtifactReference } from '../../services/androidArtifactReferenceAuthority.js';
import { assertDevicePlatform } from '../../lib/deviceArtifactDelivery.js';
import { validatePlatformArtifactContract } from '../../lib/platformArtifactContracts.js';
import { resolvePlatformArtifactPublicationStatus, PublicationStatusError, MAX_STATUS_ARTIFACT_SETS } from '../../lib/platformArtifactPublicationStatus.js';

const MAX_FILE_BYTES = 2 * 1024 * 1024 * 1024;
const fail = (ctx, status, code) => { ctx.status = status; ctx.body = { code }; };

async function ownerTask(ctx) {
  if (!mongoose.isValidObjectId(ctx.params.taskId)) {
    fail(ctx, 404, 'TASK_NOT_FOUND'); return null;
  }
  const task = await Task.findById(ctx.params.taskId);
  if (!task) { fail(ctx, 404, 'TASK_NOT_FOUND'); return null; }
  if (!await canDevelopTask(ctx.state.user, task)) {
    fail(ctx, 403, 'TASK_DEVELOPER_REQUIRED'); return null;
  }
  return task;
}

async function ownedSet(ctx) {
  if (!await ownerTask(ctx)) return null;
  const set = await PlatformArtifactSet.findOne({
    taskId: ctx.params.taskId, artifactSetId: ctx.params.artifactSetId,
  });
  if (!set) { fail(ctx, 404, 'ARTIFACT_SET_NOT_FOUND'); return null; }
  return set;
}

function expose(set) {
  return { artifactSetId: set.artifactSetId, taskId: String(set.taskId),
    modelVersionId: String(set.modelVersionId), status: set.status,
    publicationPolicy: set.manifest.publicationPolicy || null,
    verificationLevel: set.manifest.publicationPolicy ? 'server-verified' : 'legacy',
    deviceCertification: set.manifest.publicationPolicy ? 'not-certified' : 'unspecified',
    schemaVersion: set.schemaVersion, manifest: set.manifest, provenance: set.manifest.provenance || null,
    targetPlatform: set.targetPlatform, runtimeProviderId: set.manifest?.runtime?.id,
    publishedAt: set.publishedAt || null, publishedBy: set.publishedBy ? String(set.publishedBy) : null, manifestSha256: set.manifestSha256, readyAt: set.readyAt || null,
    failureCode: set.failureCode || null,
    files: set.files.map(file => ({ path: file.path, sha256: file.sha256, size: file.size,
      fileId: Buffer.from(file.path, 'utf8').toString('base64url') })) };
}
export const errorResponse = (ctx, error) => {
  const code = String(error?.message || 'ARTIFACT_INGEST_FAILED');
  if ([401,403].includes(error?.status || error?.statusCode)) {fail(ctx,error.status || error.statusCode,(/^TASK_[A-Z_]+$/.test(code)||code==='ARTIFACT_SOURCE_CALLBACK_AUTH_REJECTED')?code:'TASK_ACCESS_DENIED');return;}
  const upstream=Number(error?.response?.statusCode);
  if(error?.isRegistryApiError && Number.isInteger(upstream) && upstream>=400 && upstream<=599){
    const publicCode=[401,403].includes(upstream)?'ARTIFACT_REGISTRY_AUTH_REJECTED':upstream>=500?'ARTIFACT_REGISTRY_UPSTREAM_UNAVAILABLE':'ARTIFACT_REGISTRY_REQUEST_REJECTED';
    fail(ctx,upstream,publicCode);return;
  }
  const conflict = /CONFLICT|NOT_UPLOADING|IN_PROGRESS|LEASE_LOST|IDENTITY/.test(code);
  fail(ctx, error?.isRegistryApiError || /UNAVAILABLE|UNCONFIGURED/.test(code) ? 503 : conflict || /NOT_VERIFIED|REJECTED|MISMATCH/.test(code) ? 409 : 422,
    code.startsWith('ARTIFACT_') ? code : 'ARTIFACT_INGEST_FAILED');
};

export async function create(ctx) {
  if (!await ownerTask(ctx)) return;
  const manifest = ctx.request.body?.manifest;
  if (!manifest || typeof manifest !== 'object' || Array.isArray(manifest)) {
    fail(ctx, 400, 'ARTIFACT_MANIFEST_REQUIRED'); return;
  }
  try {
    const set = await platformArtifactSets.createArtifactSet({
      taskId: ctx.params.taskId, modelVersionId: manifest.modelVersionId,
      manifest, createdBy: String(ctx.state.user._id), actor: ctx.state.user,
    });
    ctx.status = 200;
    ctx.body = expose(set);
  } catch (error) { errorResponse(ctx, error); }
}

export async function uploadFile(ctx) {
  const set = await ownedSet(ctx);
  if (!set) return;
  let relativePath;
  try {
    relativePath = Buffer.from(ctx.params.fileId, 'base64url').toString('utf8');
    if (Buffer.from(relativePath, 'utf8').toString('base64url') !== ctx.params.fileId)
      throw new Error('bad fileId');
  } catch {
    fail(ctx, 400, 'ARTIFACT_FILE_ID_INVALID'); return;
  }
  const file = set.files.find(row => row.path === relativePath);
  if (!file) { fail(ctx, 404, 'ARTIFACT_FILE_UNDECLARED'); return; }
  if (set.status !== 'uploading') { fail(ctx, 409, 'ARTIFACT_NOT_UPLOADING'); return; }
  if (ctx.request.type !== 'application/octet-stream') {
    fail(ctx, 415, 'ARTIFACT_OCTET_STREAM_REQUIRED'); return;
  }
  const sha = String(ctx.get('X-FedOps-SHA256') || '').toLowerCase();
  if (sha !== file.sha256) { fail(ctx, 422, 'ARTIFACT_SOURCE_CHECKSUM_MISMATCH'); return; }
  if (Number(ctx.get('Content-Length')) !== file.size) {
    fail(ctx, 422, 'ARTIFACT_SIZE_MISMATCH'); return;
  }
  let upload;
  try {
    upload = await receiveBinaryUpload(ctx.req, {
      maxBytes: Math.min(file.size, MAX_FILE_BYTES), expectedSha256: sha,
    });
    const receipt = await platformArtifactSets.uploadArtifactFile(
      set.artifactSetId, relativePath, upload.filePath);
    ctx.body = { path: receipt.path, sha256: receipt.sha256, size: receipt.size };
  } catch (error) { errorResponse(ctx, error); }
  finally { await cleanupUpload(upload); }
}

export async function verify(ctx) {
  const set = await ownedSet(ctx);
  if (!set) return;
  try {
    const ready = await platformArtifactSets.verifyArtifactSet(set.artifactSetId, ctx.state.user);
    ctx.body = expose(ready);
  } catch (error) { errorResponse(ctx, error); }
}

export async function read(ctx) {
  const set = await ownedSet(ctx);
  if (set) ctx.body = expose(set);
}

export async function capabilities(ctx) {
  if (!await ownerTask(ctx)) return;
  ctx.body = { publicationPolicies: ['server-artifact-publication-v1'], deviceExecutionCertificationRequired: true, schemaVersions: ['1.0.0','1.1.0','1.2.0'], sourceBound: true,
    trustedApprovalConfigured: approvalTrustConfigured(), independentPublish: true,
    uploadInspectionV1: true, ownerDownloads: true, deviceReleasePublication: false, taskPublisherAuthorization: 'participants-once-v1' };
}
export async function publish(ctx) {
  const set = await ownedSet(ctx);
  if (!set) return;
  try {
    const referencePath = process.env.FEDOPS_ANDROID_ARTIFACT_REFERENCES_FILE;
    const published = await publishWithArtifactReference(referencePath, async () => {
      // Read inside the writer queue. Repeating Publish for a historical
      // artifact must never move the current pointer back to it.
      const before = await PlatformArtifactSet.findOne({artifactSetId:set.artifactSetId});
      const result = await platformArtifactSets.publishArtifactSet(set.artifactSetId, ctx.state.user);
      return {result, newlyPublished:before?.status === 'ready'};
    }, async ({result, newlyPublished}) => {
      if (!newlyPublished || result.targetPlatform !== 'android') return null;
      const source = result.manifest.provenance.source;
      const receipt = await platformArtifactSets.readArtifactReadiness(String(result.taskId), result.artifactSetId);
      if (receipt.status !== 'PASS' || receipt.artifactSetId !== result.artifactSetId
          || receipt.manifestSha256 !== result.manifestSha256 || receipt.currentPublishedReleaseId !== source.releaseId
          || receipt.sourceIdentityDigest !== source.sourceIdentityDigest
          || receipt.files?.length !== result.manifest.files.length)
        throw new PublicationStatusError('PUBLICATION_ACTIVE_REFERENCE_VERIFICATION_REQUIRED');
      return {taskId:String(result.taskId), releaseId:source.releaseId, revision:source.revision,
              modelVersionId:String(result.modelVersionId), artifactSetId:result.artifactSetId,
              manifestSha256:result.manifestSha256};
    });
    ctx.body = expose(published.result);
  }
  catch (error) { errorResponse(ctx, error); }
}
export async function downloadFile(ctx) {
  const set = await ownedSet(ctx);
  if (!set) return;
  let name;
  try {
    name = Buffer.from(ctx.params.fileId, 'base64url').toString('utf8');
    if (Buffer.from(name).toString('base64url') !== ctx.params.fileId) throw new Error();
  } catch { fail(ctx, 400, 'ARTIFACT_FILE_ID_INVALID'); return; }
  if (!set.files.some(f => f.path === name)) { fail(ctx,404,'ARTIFACT_FILE_UNDECLARED'); return; }
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'fedops-owner-artifact-'));
  try {
    const destination = path.join(dir,'verified');
    const file = await platformArtifactSets.downloadArtifactFile(set.artifactSetId, name, destination);
    ctx.set('X-Content-SHA256',file.sha256); ctx.set('X-FedOps-SHA256',file.sha256); ctx.set('Cache-Control','no-store');
    ctx.set('Content-Length',String(file.size)); ctx.type = 'application/octet-stream';
    ctx.attachment(path.basename(name));
    const stream = fs.createReadStream(destination);
    const cleanup = () => fs.rmSync(dir,{recursive:true,force:true});
    stream.once('close',cleanup); stream.once('error',cleanup); ctx.res.once('close',() => stream.destroy());
    ctx.body = stream;
  } catch (error) { fs.rmSync(dir,{recursive:true,force:true}); errorResponse(ctx,error); }
}

export async function inspectFile(ctx) {
  const set = await ownedSet(ctx);
  if (!set) return;
  let name;
  try {
    name = Buffer.from(ctx.params.fileId, 'base64url').toString('utf8');
    if (Buffer.from(name).toString('base64url') !== ctx.params.fileId) throw new Error();
  } catch { fail(ctx, 400, 'ARTIFACT_FILE_ID_INVALID'); return; }
  if (!set.files.some(f => f.path === name)) { fail(ctx, 404, 'ARTIFACT_FILE_UNDECLARED'); return; }
  try {
    ctx.set('Cache-Control', 'no-store');
    ctx.body = await platformArtifactSets.inspectArtifactFile(set.artifactSetId, name);
  } catch (error) { errorResponse(ctx, error); }
}

// Explicit Owner audit only; Ready source never becomes delivery eligible here.
export async function readiness(ctx) {
 if(!await ownedSet(ctx))return;
 try {
  const result=await platformArtifactSets.readArtifactReadiness(ctx.params.taskId,ctx.params.artifactSetId);
  if(!await ownerTask(ctx))return;
  ctx.set('Cache-Control','no-store');ctx.body=result;
 } catch (error) {
   const code = error.message;
   if (/^READINESS_[A-Z_]+$/.test(code)) return fail(ctx, 409, code);
   if (error.response?.statusCode === 404) return fail(ctx, 409, 'READINESS_STORED_FILE_MISSING');
   if (code === 'ARTIFACT_REGISTRY_CHECKSUM_MISMATCH') return fail(ctx, 409, 'READINESS_STORED_FILE_MISMATCH');
   return errorResponse(ctx, error);
 }
}

// Independent Registry publication status. Uses the same developer authorization
// as existing ArtifactSet read/readiness; never delegates to delivery/download.
export async function publicationStatus(ctx) {
  ctx.set('Cache-Control', 'private, no-store');
  ctx.set('X-Content-Type-Options', 'nosniff');
  let platform;
  try { platform = assertDevicePlatform(ctx.query.platform); }
  catch (_) { return fail(ctx, 400, 'DEVICE_PLATFORM_UNSUPPORTED'); }
  const expectedReleaseId = ctx.query.releaseId;
  if (expectedReleaseId != null && (typeof expectedReleaseId !== 'string' || !expectedReleaseId || expectedReleaseId.length > 256))
    return fail(ctx, 400, 'PUBLICATION_STATUS_RELEASE_ID_INVALID');
  const taskId = ctx.params.taskId;
  const readAuthority = async () => {
    const task = await ownerTask(ctx);
    if (!task) throw new PublicationStatusError(ctx.body?.code || 'TASK_ACCESS_DENIED', ctx.status);
    if (task.registryStatus !== 'published' || !task.currentPublishedReleaseId)
      throw new PublicationStatusError('PUBLICATION_STATUS_NO_CURRENT_RELEASE', 409);
    const release = await TaskRelease.findOne({ taskId:task._id,
      releaseId:task.currentPublishedReleaseId, status:'published' }).lean();
    if (!release || String(release.taskId) !== String(task._id))
      throw new PublicationStatusError('PUBLICATION_STATUS_NO_CURRENT_RELEASE', 409);
    return {taskId:String(task._id), registryStatus:task.registryStatus,
      releaseId:release.releaseId, releaseStatus:release.status, revision:release.revision,
      modelVersionId:release.modelVersionId == null ? null : String(release.modelVersionId),
      bundleSha256:release.bundleSha256, manifestSha256:release.manifestSha256};
  };
  try {
    ctx.body = await resolvePlatformArtifactPublicationStatus({
      taskId, platform, expectedReleaseId, readAuthority,
      listPublished: async authority => {
        const current = platform === 'android'
          ? await artifactReferenceAuthority(process.env.FEDOPS_ANDROID_ARTIFACT_REFERENCES_FILE)(authority)
          : null;
        const rows = await PlatformArtifactSet.find({taskId, targetPlatform:platform,
          status:'published', 'manifest.provenance.source.releaseId':authority.releaseId,
          ...(current ? {artifactSetId:current.artifactSetId} : {})})
          .limit(MAX_STATUS_ARTIFACT_SETS+1).lean();
        if (current && (rows.length !== 1 || rows[0].manifestSha256 !== current.manifestSha256))
          throw new PublicationStatusError('PUBLICATION_STATUS_ACTIVE_REFERENCE_MISMATCH');
        if (!current && platform === 'android' && rows.length > 1)
          throw new PublicationStatusError('PUBLICATION_STATUS_ACTIVE_REFERENCE_REQUIRED');
        return rows;
      },
      readReadiness: (task, artifact) => platformArtifactSets.readArtifactReadiness(task,artifact),
      validateManifest: manifest => validatePlatformArtifactContract('artifact-set',manifest),
      manifestDigest,
    });
    ctx.status = 200;
  } catch (error) {
    if (error instanceof PublicationStatusError) return fail(ctx,error.status,error.message);
    if (/^READINESS_[A-Z_]+$/.test(error?.message || '')) return fail(ctx,409,error.message);
    if (error?.response?.statusCode === 404) return fail(ctx,409,'READINESS_STORED_FILE_MISSING');
    if (error?.message === 'ARTIFACT_REGISTRY_CHECKSUM_MISMATCH') return fail(ctx,409,'READINESS_STORED_FILE_MISMATCH');
    return errorResponse(ctx,error);
  }
}
