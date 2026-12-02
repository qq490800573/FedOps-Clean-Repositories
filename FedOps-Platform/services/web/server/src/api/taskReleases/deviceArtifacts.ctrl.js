import mongoose from 'mongoose';
import Task from '../../models/task.js';
import TaskRelease from '../../models/task_release.js';
import PlatformArtifactSet from '../../models/platform_artifact_set.js';
import { taskPermissions } from '../../lib/taskAccess.js';
import { registryFileStream } from '../../integrations/registryApi.js';
import {
  assertDevicePlatform, deviceArtifactAuthorized, resolvePublishedDeviceRef,
  validatedDeviceArtifact, makeDeviceArtifactResponse, declaredDeviceFile,
  makeDeviceDeliveryManifest,
} from '../../lib/deviceArtifactDelivery.js';

const conflict = code => { const err = new Error(code); err.status = 409; throw err; };
const setPrivate = ctx => {
  ctx.set('Cache-Control', 'private, no-store');
  ctx.set('X-Content-Type-Options', 'nosniff');
};

async function selectedRelease(ctx) {
  if (!mongoose.isValidObjectId(ctx.params.taskId)) ctx.throw(404, 'Task not found.');
  const task = await Task.findById(ctx.params.taskId).lean();
  if (!task) ctx.throw(404, 'Task not found.');
  const permissions = await taskPermissions(ctx.state.user, task);
  if (!deviceArtifactAuthorized(permissions)) ctx.throw(403, 'Approved Task participation required.');
  if (task.registryStatus !== 'published' || !task.currentPublishedReleaseId)
    ctx.throw(404, 'No Published Task Release.');
  const release = await TaskRelease.findOne({ taskId: task._id,
    releaseId: task.currentPublishedReleaseId, status: 'published' }).lean();
  if (!release) ctx.throw(404, 'No Published Task Release.');
  return { task, release };
}

async function selectedArtifact(ctx, { platform = null, artifactSetId = null } = {}) {
  const { task, release } = await selectedRelease(ctx);
  let ref;
  try { ref = resolvePublishedDeviceRef(task, release, platform, artifactSetId); }
  catch (err) { conflict(err.message); }
  if (!ref) return { task, release, ref: null };
  const set = await PlatformArtifactSet.findOne({ artifactSetId: ref.artifactSetId,
    taskId: task._id, modelVersionId: release.modelVersionId, status: 'ready' }).lean();
  let bundle;
  try { bundle = validatedDeviceArtifact(task, release, ref, set); }
  catch (err) { conflict(err.message); }
  return { task, release, ref, set, bundle };
}

// GET: unaudited capability cannot be called compatible. Android can inspect
// the immutable bundle before providing its supported runtime capabilities.
export const readDeviceArtifactManifest = async ctx => {
  setPrivate(ctx);
  let platform;
  try { platform = assertDevicePlatform(ctx.query.platform); }
  catch (err) { ctx.throw(400, err.message); }
  const chosen = await selectedArtifact(ctx, { platform });
  ctx.body = chosen.ref
    ? makeDeviceArtifactResponse(chosen)
    : { available: false, reasonCode: 'NO_PLATFORM_ARTIFACT',
      releaseId: chosen.release.releaseId, targetPlatform: platform };
};

export const readDeviceDeliveryManifestV1 = async ctx => {
  setPrivate(ctx);
  let platform;
  try { platform = assertDevicePlatform(ctx.query.platform); }
  catch (err) { ctx.throw(400, err.message); }
  const chosen = await selectedArtifact(ctx, { platform });
  if (!chosen.ref) ctx.throw(404, 'NO_PLATFORM_ARTIFACT');
  try { ctx.body = makeDeviceDeliveryManifest(chosen); }
  catch (err) { conflict(err.message); }
};

// POST: exact PR01 Device Capability contract, no implicit assumptions about
// Android's model or runtime provider.
export const resolveDeviceArtifactCapability = async ctx => {
  setPrivate(ctx);
  const capabilities = ctx.request.body;
  if (!capabilities || Array.isArray(capabilities) || typeof capabilities !== 'object')
    ctx.throw(400, 'DEVICE_CAPABILITY_REQUIRED');
  let platform;
  try { platform = assertDevicePlatform(capabilities.platform); }
  catch (err) { ctx.throw(400, err.message); }
  const chosen = await selectedArtifact(ctx, { platform });
  ctx.body = chosen.ref
    ? makeDeviceArtifactResponse({ ...chosen, capability: capabilities })
    : { available: false, reasonCode: 'NO_PLATFORM_ARTIFACT', compatible: false,
      releaseId: chosen.release.releaseId, targetPlatform: platform };
};

export const downloadDeviceArtifactFile = async ctx => {
  setPrivate(ctx);
  const selected = await selectedArtifact(ctx, { artifactSetId: ctx.params.artifactSetId });
  if (!selected.ref) ctx.throw(404, 'Artifact is not bound to the Published Release.');
  const file = declaredDeviceFile(selected.set, ctx.params.fileId);
  if (!file) ctx.throw(404, 'Artifact file not found.');
  ctx.type = file.contentType || 'application/octet-stream';
  ctx.length = file.size;
  ctx.set('ETag', `"${file.sha256}"`);
  ctx.set('X-FedOps-SHA256', file.sha256);
  // Never return the opaque registryFileName or internal Registry token.
  ctx.body = registryFileStream({ namespace: 'platform-artifacts',
    taskId: String(selected.task._id), fileName: file.registryFileName });
};
