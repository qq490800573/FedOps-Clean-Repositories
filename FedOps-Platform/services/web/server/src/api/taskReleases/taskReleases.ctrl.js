import { artifactReferenceAuthority } from '../../services/androidArtifactReferenceAuthority.js';
import { readGlobalModelLineage } from '../../lib/globalModelLineage.mjs';
import fs from 'node:fs';
import { isIP } from 'node:net';
import {androidReadPermissions,androidReadableRelease} from '../../lib/androidLocalReadAccess.js';
import {buildAndroidModelCatalog} from '../../lib/androidModelCatalog.js';
import {buildExtendedReleaseCandidate, extendedIndexReady, snapshotArtifactSourceIds} from '../../lib/releaseSnapshot.js';
import PlatformArtifactSet from '../../models/platform_artifact_set.js';
import {validatePlatformArtifactContract} from '../../lib/platformArtifactContracts.js';
import {manifestDigest} from '../../services/platformArtifactSets.js';
import axios from 'axios';
import { serverManagerUrl as FL_SERVER_MANAGER_URL } from '../../config/serverManager.js';
import mongoose from 'mongoose';
import os from 'node:os';
import path from 'node:path';

import {
  deleteRegistryFile,
  downloadRegistryFile,
  putRegistryFile,
  registryFileStream,
} from '../../integrations/registryApi.js';
import {
  MAX_MODEL_BYTES,
  MAX_RELEASE_ENTRY_BYTES,
  MAX_RELEASE_BUNDLE_BYTES,
  cleanupUpload,
  extractReleaseEntry,
  initialModelName,
  inspectReleaseArchive,
  newReleaseId,
  previewLanguage,
  receiveIdempotentBinaryUpload,
  releaseBundleName,
  sha256File,
  verifyRegistryReadBack,
} from '../../lib/taskReleases.js';
import {
  canManageTask,
  canViewTask,
  taskPermissions,
} from '../../lib/taskAccess.js';
import { resolveTaskRuntimeContract } from '../../lib/taskRuntimeContract.js';
import { verifyRuntimeArtifactToken } from '../../lib/runtimeArtifactToken.js';
import { normalizeCampaignConfig } from '../../lib/campaignConfig.js';
import { taskReleasePublishPolicy } from '../../lib/taskReleasePublish.js';
import { makeReleasePublication } from '../../lib/releasePublication.js';
import ModelVersion from '../../models/model_version.js';
import RegisteredModel from '../../models/registered_model.js';
import Task from '../../models/task.js';
import TaskRelease from '../../models/task_release.js';
import CampaignRun from '../../models/campaign_run.js';
import { canCompleteCampaign } from '../../lib/campaignCompletion.js';


const modelSummary = (model) => ({
  modelVersionId: String(model._id),
  version: model.version,
  role: model.role,
  origin: model.origin,
  format: model.format,
  fileName: model.registryFileName || model.fileName,
  size: model.size,
  sha256: model.checksum,
  parameterSignatureFingerprint: model.parameterSignatureFingerprint,
});

const releaseResponse = async (release) => {
  const source = typeof release.toObject === 'function' ? release.toObject() : release;
  const model = await ModelVersion.findById(source.modelVersionId).lean();
  return {
    releaseId: source.releaseId,
    revision: source.revision,
    baseline: source.baseline,
    ...(source.extensionKey ? {extensionKey:source.extensionKey,parentReleaseId:source.parentReleaseId,androidArtifactRefs:source.androidArtifactRefs}:{}),
    bundleSize: source.bundleSize,
    bundleSha256: source.bundleSha256,
    manifestSha256: source.manifestSha256,
    sourceFingerprint: source.sourceFingerprint,
    files: source.files.map((file) => {
      const value = typeof file.toObject === 'function' ? file.toObject() : file;
      return {
        ...value,
        id: Buffer.from(value.path, 'utf8').toString('base64url'),
      };
    }),
    model: model ? modelSummary(model) : null,
    readiness: source.readiness,
    catalog: source.catalog || source.readiness?.registryCatalog || null,
    status: source.status,
    createdAt: source.createdAt,
    readyAt: source.readyAt,
    publishedAt: source.publishedAt,
  };
};

const taskById = async (ctx, manage = false) => {
  if (!mongoose.isValidObjectId(ctx.params.taskId)) {
    ctx.status = 404;
    ctx.body = { message: 'Federated Task not found.' };
    return null;
  }
  const task = await Task.findById(ctx.params.taskId);
  if (!task) {
    ctx.status = 404;
    ctx.body = { message: 'Federated Task not found.' };
    return null;
  }
  const allowed = manage
    ? canManageTask(ctx.state.user, task)
    : await canViewTask(ctx.state.user, task);
  if (!allowed) {
    ctx.status = 403;
    ctx.body = { message: 'You do not have access to this Federated Task.' };
    return null;
  }
  return task;
};

const requireBinary = (ctx) => {
  if (ctx.request.type !== 'application/octet-stream' && ctx.request.type !== 'application/zip') {
    ctx.throw(415, 'Use application/octet-stream for FedOps artifact uploads.');
  }
};

const artifactErrorStatus = (error) => (
  error?.isRegistryApiError ? 503 : (error?.statusCode || 400)
);

import { publicManagerUrl, aggregationHost } from '../../config/deployment.js';

const authorizedParticipation = async (ctx) => {
  const task = await taskById(ctx, false);
  if (!task) return null;
  const permissions = await taskPermissions(ctx.state.user, task);
  if (!(permissions.isOwner || permissions.isParticipant || permissions.canManage)) {
    ctx.status = 403;
    ctx.body = {
      message: 'Owner access or approved Federated Learning participation is required.',
    };
    return null;
  }
  return { task, permissions };
};

const participationPerformanceUrl = (managerUrl) => {
  const configured = String(
    process.env.FL_CLIENT_PERFORMANCE_PUBLIC_URL || ''
  ).trim();

  if (configured) {
    const url = new URL(configured);
    if (!['http:', 'https:'].includes(url.protocol)
      || !url.hostname || url.username || url.password
      || url.search || url.hash) {
      throw new Error('Invalid FL_CLIENT_PERFORMANCE_PUBLIC_URL.');
    }
    return url.href.replace(/\/+$/, '');
  }

  const manager = new URL(managerUrl);
  const suffix = '/fedops/services/manager';

  if (manager.pathname.replace(/\/+$/, '') === suffix) {
    manager.pathname = '/fedops/services/performance';
    return manager.href.replace(/\/+$/, '');
  }

  return null;
};

// Explicit Python transport observation is opt-in. Existing default clients keep
// their current configured address and readiness contract until transport is proven.
const managerPythonTransport = (connection, readyInfo, runtimeKey) => {
  const host = connection?.external_ip;
  const port = connection?.port;
  const validHost = typeof host === 'string' && host.length <= 253 &&
    (isIP(host) === 4 || (!/^[0-9.]+$/.test(host) && host.split('.').every(label =>
      /^[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?$/.test(label))));
  const validPort = Number.isSafeInteger(port) && port > 0 && port <= 65535;
  const identity = connection?.task_id == null || connection.task_id === runtimeKey;
  const locationValid = Boolean(validHost && validPort && identity && !connection?.error);
  const serviceIdentity = locationValid && typeof connection.service_uid === 'string' &&
    connection.service_uid.length > 0 && typeof connection.service_name === 'string' &&
    connection.service_name.length > 0 && connection.node_port === port;
  return {
    aggregationServer: serviceIdentity ? `${host}:${port}` : null,
    host: serviceIdentity ? host : null, port: serviceIdentity ? port : null,
    serviceUid: serviceIdentity ? connection.service_uid : null,
    serviceName: serviceIdentity ? connection.service_name : null,
    nodePort: serviceIdentity ? port : null,
    networkScope: serviceIdentity ? connection.network_scope || null : null,
    networkState: serviceIdentity ? connection.network_state || null : null,
    endpointReady: Boolean(serviceIdentity && connection.endpoint_ready === true),
    applicationReady: Boolean(readyInfo?.ready || readyInfo?.FLSeReady),
    ready: false, transportPrepared: false,
    transportError: !locationValid ? 'MANAGER_CONNECTION_UNAVAILABLE' :
      !serviceIdentity ? 'MANAGER_SERVICE_IDENTITY_UNAVAILABLE' : null,
  };
};

const managerSnapshot = async (runtimeKey, pythonObservation = false) => {
  const encoded = encodeURIComponent(runtimeKey);
  const [connection, readiness, summary] = await Promise.allSettled([
    axios.get(`${FL_SERVER_MANAGER_URL}/FLSe/getConnectionInfo/${encoded}`, { timeout: 5000 }),
    axios.get(`${FL_SERVER_MANAGER_URL}/FLSe/CheckServerReady/${encoded}`, { timeout: 5000 }),
    axios.get(`${FL_SERVER_MANAGER_URL}/FLSe/GetTaskSummary/${encoded}`, { timeout: 5000 }),
  ]);
  const connectionInfo = connection.status === 'fulfilled' ? connection.value.data : null;
  const readyInfo = readiness.status === 'fulfilled' ? readiness.value.data : null;
  const summaryInfo = summary.status === 'fulfilled' ? summary.value.data : null;
  const host = pythonObservation ? null : aggregationHost();
  const port = Number(connectionInfo?.port || 0) || null;
  return {
    state: readyInfo?.ready || readyInfo?.FLSeReady ? 'ready' : (port ? 'allocated' : 'not_allocated'),
    ready: Boolean(readyInfo?.ready || readyInfo?.FLSeReady),
    managerUrl: publicManagerUrl(),
    performanceUrl: participationPerformanceUrl(publicManagerUrl()),
    aggregationServer: port ? `${host}:${port}` : null,
    host: port ? host : null,
    port,
    campaignRun: summaryInfo?.fl_server_info || null,
    observedAt: new Date().toISOString(),
    ...(pythonObservation ? managerPythonTransport(connectionInfo, readyInfo, runtimeKey) : {}),
  };
};

export const uploadInitialModel = async (ctx) => {
  const task = await taskById(ctx, true);
  if (!task) return;
  requireBinary(ctx);
  const checksum = ctx.get('X-FedOps-SHA256').toLowerCase();
  const signature = ctx.get('X-FedOps-Parameter-Signature').toLowerCase();
  const requestedModelName = String(ctx.get('X-FedOps-Model-Name') || '').trim().slice(0, 120);
  const registeredModelName = requestedModelName
    || task.primaryModel?.workingName
    || task.displayName
    || task.title;
  if (!/^[a-f0-9]{64}$/.test(signature)) ctx.throw(400, 'A parameter signature fingerprint is required.');
  let upload;
  let registryFileName = null;
  try {
    const received = await receiveIdempotentBinaryUpload(
      ctx.req,
      {
        maxBytes: MAX_MODEL_BYTES,
        expectedSha256: checksum,
      },
      () => ModelVersion.findOne({
        taskId: task._id,
        checksum,
        role: 'initial',
        storageBackend: 'registry_api',
        status: 'ready',
      }).lean(),
    );
    upload = received.upload;
    const { existing } = received;
    if (existing) {
      ctx.body = modelSummary(existing);
      return;
    }
    const registered = await RegisteredModel.findOneAndUpdate(
      { taskId: task._id, name: registeredModelName },
      {
        $setOnInsert: {
          taskId: task._id,
          ownerId: task.ownerId || task.user?._id,
          name: registeredModelName,
          visibility: 'inherit',
        },
      },
      { new: true, upsert: true, setDefaultsOnInsert: true },
    );
    const latest = await ModelVersion.findOne({ registeredModelId: registered._id })
      .sort({ version: -1 }).select('version').lean();
    const version = Number(latest?.version || 0) + 1;
    registryFileName = initialModelName(version, checksum);
    await putRegistryFile({
      namespace: 'global-models',
      taskId: task._id,
      fileName: registryFileName,
      filePath: upload.filePath,
      contentType: 'application/octet-stream',
    });
    await verifyRegistryReadBack(
      (destination) => downloadRegistryFile({
        namespace: 'global-models', taskId: task._id, fileName: registryFileName, destination,
      }),
      upload,
    );
    const model = await ModelVersion.create({
      registeredModelId: registered._id,
      taskId: task._id,
      version,
      artifactKey: `registry:${task._id}:${registryFileName}`,
      storageBackend: 'registry_api',
      registryFileName,
      fileName: registryFileName,
      contentType: 'application/octet-stream',
      size: upload.size,
      checksum,
      framework: ctx.get('X-FedOps-Framework') || 'pytorch',
      format: ctx.get('X-FedOps-Model-Format') || 'safetensors',
      role: 'initial',
      origin: ctx.get('X-FedOps-Model-Origin') || 'centrally-trained',
      parameterSignatureFingerprint: signature,
      status: 'ready',
      createdBy: ctx.state.user._id,
    });
    registered.latestVersionId = model._id;
    registered.aliases.latest = model._id;
    await registered.save();
    ctx.status = 201;
    ctx.body = modelSummary(model);
  } catch (error) {
    if (registryFileName) {
      try {
        await deleteRegistryFile({ namespace: 'global-models', taskId: task._id, fileName: registryFileName });
      } catch (cleanupError) {
        console.error('Registry model cleanup failed:', cleanupError);
      }
    }
    ctx.status = artifactErrorStatus(error);
    ctx.body = { message: error.message };
  } finally {
    await cleanupUpload(upload);
  }
};

const requirePythonReleaseManager = async (user, taskId) => {
  const task = await Task.findById(taskId);
  if (!task || !canManageTask(user, task)) {
    throw Object.assign(new Error('PYTHON_RELEASE_MANAGER_REQUIRED'), {
      status: user?._id ? 403 : 401,
      statusCode: user?._id ? 403 : 401,
    });
  }
  return task;
};

// Candidate results are observations, never publication capabilities. Keep the
// legacy Release fields intact and read the current pointer independently.
export const candidateReleaseResponse = async (taskId, selected, created = false) => {
  let release = selected;
  let currentPublished = { availability: 'UNAVAILABLE', release: null, reasonCodes: ['AUTHORITY_READBACK_FAILED'] };
  const result = (outcome, reasons) => ({
    contractVersion: '1.0.0', outcome, created,
    publishEligible: ['CREATED_READY', 'REUSED_READY'].includes(outcome),
    reasonCodes: reasons, observedAt: new Date().toISOString(), currentPublished,
  });
  let reason = null;
  try {
    const task = await Task.findById(taskId);
    if (!task) throw new Error('TASK_READBACK_UNAVAILABLE');
    if (!selected?.releaseId) throw new Error('RELEASE_READBACK_UNAVAILABLE');
    const observed = await TaskRelease.findOne({ taskId, releaseId: selected.releaseId });
    if (!observed) throw new Error('RELEASE_READBACK_UNAVAILABLE');
    release = observed;
    const pointer = task.currentPublishedReleaseId || null;
    if (task.registryStatus === 'published' && pointer) {
      const current = pointer === release.releaseId ? release
        : await TaskRelease.findOne({ taskId, releaseId: pointer });
      if (!current || current.withdrawnAt || current.status !== 'published')
        throw new Error('CURRENT_PUBLISHED_STATE_CONFLICT');
      currentPublished = { availability: 'AVAILABLE', release: {
        releaseId: current.releaseId, revision: current.revision,
        modelVersionId: String(current.modelVersionId), bundleSha256: current.bundleSha256,
        manifestSha256: current.manifestSha256, sourceFingerprint: current.sourceFingerprint,
        status: current.status,
      }, reasonCodes: [] };
    } else if (task.registryStatus === 'published' || pointer) {
      throw new Error('CURRENT_PUBLISHED_STATE_CONFLICT');
    } else {
      currentPublished = { availability: 'NONE', release: null, reasonCodes: [] };
    }
    const after = await Task.findById(taskId);
    if (!after || (after.currentPublishedReleaseId || null) !== pointer
        || after.registryStatus !== task.registryStatus)
      throw new Error('CURRENT_PUBLISHED_CHANGED');
  } catch (error) {
    const known = ['TASK_READBACK_UNAVAILABLE', 'RELEASE_READBACK_UNAVAILABLE',
      'CURRENT_PUBLISHED_STATE_CONFLICT', 'CURRENT_PUBLISHED_CHANGED'];
    reason = known.includes(error.message) ? error.message : 'AUTHORITY_READBACK_FAILED';
    currentPublished = { availability: 'UNAVAILABLE', release: null, reasonCodes: [reason] };
  }
  let outcome = 'UNAVAILABLE';
  let reasons = reason ? [reason] : [];
  if (!reason) {
    if (release.withdrawnAt) outcome = 'WITHDRAWN_HISTORY';
    else if (release.status === 'published' && currentPublished.release?.releaseId === release.releaseId)
      outcome = 'ALREADY_PUBLISHED';
    else if (release.status === 'ready' && currentPublished.release?.releaseId !== release.releaseId)
      outcome = created ? 'CREATED_READY' : 'REUSED_READY';
    else if (release.status === 'deprecated') outcome = 'EXISTING_HISTORICAL';
    else reasons = [release.status === 'uploading' ? 'CANDIDATE_UPLOAD_IN_PROGRESS' : 'RELEASE_STATE_CONFLICT'];
  }
  let legacy;
  try { legacy = release ? await releaseResponse(release) : {}; }
  catch { outcome = 'UNAVAILABLE';
    if (!reason) reasons = ['RELEASE_MODEL_READBACK_FAILED'];
    legacy = release ? { releaseId: release.releaseId, revision: release.revision, status: release.status,
      bundleSha256: release.bundleSha256 } : {}; }
  return { ...legacy, candidateSubmission: result(outcome, reasons) };
};

// Dependencies are local I/O seams for isolated tests; authentication and DB
// uniqueness remain the same trusted Backend implementation.
export const makeReleaseCandidateUpload = ({ inspectArchive = inspectReleaseArchive,
  putFile = putRegistryFile, readBack = verifyRegistryReadBack,
  removeFile = deleteRegistryFile } = {}) => async (ctx) => {
  const task = await taskById(ctx, true);
  if (!task) return;
  requireBinary(ctx);
  const checksum = ctx.get('X-FedOps-SHA256').toLowerCase();
  let upload;
  let release = null;
  let putStarted = false;
  let putConfirmed = false;
  let readyCommitted = false;
  const respond = async (selected, created = false) => {
    const body = await candidateReleaseResponse(task._id, selected, created);
    ctx.status = body.candidateSubmission.outcome === 'UNAVAILABLE'
      ? (body.candidateSubmission.currentPublished.availability === 'UNAVAILABLE'
        || body.candidateSubmission.reasonCodes.includes('RELEASE_MODEL_READBACK_FAILED') ? 503 : 409)
      : (created ? 201 : 200);
    ctx.body = body;
  };
  const unavailable = (code, status = 503) => {
    ctx.status = status;
    ctx.body = { message: code, ...(release ? { releaseId: release.releaseId, revision: release.revision, status: release.status } : {}),
      candidateSubmission: { contractVersion: '1.0.0', outcome: 'UNAVAILABLE', created: Boolean(release),
        publishEligible: false, reasonCodes: [code], observedAt: new Date().toISOString(),
        currentPublished: { availability: 'UNAVAILABLE', release: null, reasonCodes: ['NOT_OBSERVED'] } } };
  };
  try {
    const received = await receiveIdempotentBinaryUpload(ctx.req, {
      maxBytes: MAX_RELEASE_BUNDLE_BYTES, expectedSha256: checksum,
    }, () => TaskRelease.findOne({ taskId: task._id, bundleSha256: checksum, extensionKey: null }));
    upload = received.upload;
    await requirePythonReleaseManager(ctx.state.user, task._id);
    if (received.existing) { await respond(received.existing); return; }
    const inspected = await inspectArchive(upload.filePath, task._id);
    // Bounded retry only for a DB revision race; never retry Registry writes here.
    for (let attempt = 0; attempt < 3; attempt += 1) {
      const latest = await TaskRelease.findOne({ taskId: task._id }).sort({ revision: -1 }).lean();
      const revision = Number(latest?.revision || 0) + 1;
      const releaseId = newReleaseId();
      // The random Release identity makes this request's Registry key exclusive,
      // including if a failed reservation is later retried at the same revision.
      const bundleName = releaseBundleName(revision, checksum).replace('.fedops.zip', `-${releaseId.slice(8)}.fedops.zip`);
      try {
        await requirePythonReleaseManager(ctx.state.user, task._id);
        release = await TaskRelease.create({
          releaseId, taskId: task._id, createdBy: ctx.state.user._id, revision,
          baseline: inspected.manifest.baseline, bundleName, bundleSize: upload.size,
          bundleSha256: checksum, manifestSha256: inspected.manifestSha256,
          sourceFingerprint: inspected.manifest.sourceFingerprint, readme: inspected.readme,
          files: inspected.files.map(file => ({ ...file, previewable: Boolean(previewLanguage(file.path)) })),
          modelVersionId: inspected.modelVersion._id, readiness: inspected.manifest.readiness,
          catalog: inspected.catalog, status: 'uploading',
        });
        break;
      } catch (error) {
        if (error.code !== 11000) throw error;
        const winner = await TaskRelease.findOne({ taskId: task._id, bundleSha256: checksum, extensionKey: null });
        if (winner) { await respond(winner); return; }
        if (attempt === 2) { unavailable('CANDIDATE_REVISION_CONFLICT', 409); return; }
      }
    }
    putStarted = true;
    await putFile({ namespace: 'task-assets', taskId: task._id, fileName: release.bundleName,
      filePath: upload.filePath, contentType: 'application/octet-stream' });
    putConfirmed = true;
    await readBack(destination => downloadRegistryFile({ namespace: 'task-assets',
      taskId: task._id, fileName: release.bundleName, destination }), upload);
    await requirePythonReleaseManager(ctx.state.user, task._id);
    release.status = 'ready'; release.readyAt = new Date();
    // A failed acknowledgement may still have committed; do not clean after this point.
    readyCommitted = true;
    await release.save();
    await Task.updateOne({ _id: task._id, currentPublishedReleaseId: { $in: [null, ''] },
      registryStatus: { $ne: 'withdrawn' } }, { $set: { registryStatus: 'ready' } });
    await respond(release, true);
  } catch (error) {
    if (readyCommitted) { unavailable('CANDIDATE_COMMIT_RESULT_UNKNOWN'); return; }
    if (putStarted && !putConfirmed) {
      // A first-attempt validation/auth rejection is different from a lost PUT
      // acknowledgement. If got retried already, an earlier attempt may have
      // committed: keep treating that result as unknown.
      const rejected = error.isRegistryApiError && error.request?.retryCount === 0
        && [400, 401, 403, 404, 405, 413, 415, 422].includes(error.response?.statusCode);
      if (rejected) {
        try { await release.deleteOne(); }
        catch { unavailable('CANDIDATE_CLEANUP_UNCONFIRMED'); return; }
        unavailable('REGISTRY_UPLOAD_REJECTED'); return;
      }
      // A transport error cannot prove the PUT failed. Preserve this reservation
      // and its exclusive key for inspection; no blind deletion or replacement.
      unavailable('REGISTRY_UPLOAD_RESULT_UNKNOWN'); return;
    }
    if (release) {
      try {
        if (putConfirmed) await removeFile({ namespace: 'task-assets', taskId: task._id, fileName: release.bundleName });
        await release.deleteOne();
      } catch { unavailable('CANDIDATE_CLEANUP_UNCONFIRMED'); return; }
    }
    ctx.status = artifactErrorStatus(error);
    ctx.body = { message: error.message };
    if (putConfirmed) unavailable(error.isRegistryApiError ? 'REGISTRY_READBACK_UNAVAILABLE'
      : error.statusCode === 403 ? 'TASK_AUTHORIZATION_CHANGED' : 'REGISTRY_READBACK_FAILED', ctx.status);
  } finally { await cleanupUpload(upload); }
};
export const uploadRelease = makeReleaseCandidateUpload();

// Ready candidate only. The route is staged, never activated by the R11-0.1B test script.
export const createExtendedRelease = async ctx => {
  if (process.env.FEDOPS_R11_EXTENDED_RELEASE_ENABLED !== 'true') ctx.throw(409,'EXTENDED_RELEASE_NOT_ENABLED');
  const task=await taskById(ctx,true);
  if(!task) return;
  const body=ctx.request.body;
  const rid=v=>typeof v==='string' && /^[A-Za-z0-9_-]{1,128}$/.test(v);
  if(!body || Array.isArray(body) || Object.keys(body).sort().join(',')!=='artifactSetId,parentReleaseId' || !rid(body.parentReleaseId) || !rid(body.artifactSetId)) ctx.throw(400,'EXTENDED_RELEASE_REQUEST_INVALID');
  if(!extendedIndexReady(await TaskRelease.collection.indexes())) ctx.throw(409,'EXTENDED_RELEASE_INDEX_NOT_READY');
  const current=async()=>{
    const t=await Task.findById(task._id).select('+releasePublicationOp');
    if(!t || !canManageTask(ctx.state.user,t)) ctx.throw(403,'PYTHON_RELEASE_MANAGER_REQUIRED');
    if(t.registryStatus!=='published' || t.currentPublishedReleaseId!==body.parentReleaseId || t.releasePublicationOp) ctx.throw(409,'PUBLISHED_PARENT_REQUIRED');
    return t;
  };
  await current();
  const parent=await TaskRelease.findOne({taskId:task._id,releaseId:body.parentReleaseId}).lean();
  const artifact=await PlatformArtifactSet.findOne({taskId:task._id,artifactSetId:body.artifactSetId}).lean();
  if(!parent || !artifact) ctx.throw(404,'EXTENDED_RELEASE_SOURCE_NOT_FOUND');
  const model=await ModelVersion.findById(parent.modelVersionId).lean();
  const source=artifact.manifest?.provenance?.source;
  if(!model || model.status!=='ready' || String(model.taskId)!==String(task._id) || model.checksum!==artifact.modelSha256 || !model.parameterSignatureFingerprint || model.parameterSignatureFingerprint!==source?.parameterSignatureFingerprint || model.parameterSignatureFingerprint!==artifact.manifest?.modelContract?.parameterSignatureFingerprint) ctx.throw(409,'EXTENDED_RELEASE_MODEL_IDENTITY_INVALID');
  const {sourceIdentityDigest,verifiedAt,releaseStatusAtVerification,...sourceIdentity}=source;
  if(manifestDigest(sourceIdentity)!==sourceIdentityDigest) ctx.throw(409,'EXTENDED_RELEASE_SOURCE_DIGEST_INVALID');
  for(let i=0;i<4;i++) {
    const latest=await TaskRelease.findOne({taskId:task._id}).sort({revision:-1}).lean();
    const input=buildExtendedReleaseCandidate({task:await current(),parent,artifact,releaseId:newReleaseId(),revision:Number(latest?.revision||0)+1,actorId:ctx.state.user._id,manifestDigest,validateManifest:m=>validatePlatformArtifactContract('artifact-set',m)});
    const existing=await TaskRelease.findOne({taskId:task._id,bundleSha256:input.bundleSha256,extensionKey:input.extensionKey});
    if(existing) {
      const row=existing.toObject();
      if(row.status!=='ready' || row.withdrawnAt || row.parentReleaseId!==input.parentReleaseId || manifestDigest(row.androidArtifactRefs)!==manifestDigest(input.androidArtifactRefs) || String(row.modelVersionId)!==String(input.modelVersionId)) ctx.throw(409,'EXTENDED_RELEASE_IDENTITY_CONFLICT');
      await current(); ctx.status=200;ctx.body=await releaseResponse(existing);return;
    }
    await current();
    try {
      const release=await TaskRelease.create(input);
      // A concurrent publish can leave a stale READY candidate, never a published one.
      // The CAS publication guard rejects that candidate if the parent has changed.
      await current();ctx.status=201;ctx.body=await releaseResponse(release);return;
    } catch(err) {if(err?.code!==11000)throw err;}
  }
  ctx.throw(409,'EXTENDED_RELEASE_REVISION_CONFLICT');
};

export const listReleases = async (ctx) => {
  if (ctx.query?.view === 'android') {
    const task = await taskById(ctx, false);
    if (!task) return;
    ctx.set('Cache-Control','private, no-store');
    try {
      const permission=androidReadPermissions(await taskPermissions(ctx.state.user,task),ctx.state.user);
      const releases=await TaskRelease.find({taskId:task._id,status:{$in:['published','deprecated']}}).sort({revision:-1}).lean();
      const ids=snapshotArtifactSourceIds(releases.filter(androidReadableRelease));
      const sets=await PlatformArtifactSet.find({taskId:task._id,targetPlatform:'android',schemaVersion:'1.2.0',status:'published','manifest.provenance.source.releaseId':{$in:ids}}).lean();
      const resolve = artifactReferenceAuthority(process.env.FEDOPS_ANDROID_ARTIFACT_REFERENCES_FILE);
      const scopes = releases.filter(release => androidReadableRelease(release) && !release.extensionKey);
      const active = await Promise.all(scopes.map(release => resolve({taskId:String(task._id),
        releaseId:release.releaseId, revision:release.revision, modelVersionId:String(release.modelVersionId)})));
      const references = new Map(scopes.map((release, index) => [release.releaseId, active[index]]));
      const body=buildAndroidModelCatalog(task,releases,sets,{validateManifest:m=>validatePlatformArtifactContract('artifact-set',m),manifestDigest,references});
      const after = await Promise.all(scopes.map(release => resolve({taskId:String(task._id),
        releaseId:release.releaseId, revision:release.revision, modelVersionId:String(release.modelVersionId)})));
      if (manifestDigest(active) !== manifestDigest(after)) {
        ctx.status=409;ctx.body={code:'MODEL_CATALOG_REFERENCE_CHANGED'};return;
      }
      const live=await Task.findById(task._id);
      if (!live || live.registryStatus!==task.registryStatus || (live.currentPublishedReleaseId||null)!==(task.currentPublishedReleaseId||null)) {
        ctx.status=409;ctx.body={code:'MODEL_CATALOG_RELEASE_CHANGED'};return;
      }
      const livePermission=androidReadPermissions(await taskPermissions(ctx.state.user,live),ctx.state.user);
      if (livePermission.serverId!==permission.serverId) {ctx.status=409;ctx.body={code:'MODEL_CATALOG_SCOPE_MISMATCH'};return;}
      ctx.body=body;
    } catch(error) {
      ctx.status=error.status||503;
      ctx.body={code:/^(MODEL_CATALOG|DEVICE)_[A-Z_]+$/.test(error.message)?error.message:'MODEL_CATALOG_UNAVAILABLE'};
    }
    return;
  }
  const task = await taskById(ctx, true);
  if (!task) return;
  const releases = await TaskRelease.find({ taskId: task._id }).sort({ revision: -1 });
  ctx.body = { items: await Promise.all(releases.map(releaseResponse)) };
};

export const issueDeclarationAssertion = async (ctx) => {
  const task = await taskById(ctx, true);
  if (!task) return;
  ctx.set('Cache-Control', 'private, no-store');
  const release = await TaskRelease.findOne({taskId:task._id, releaseId:ctx.params.releaseId, status:'published'}).lean();
  if (!release) { ctx.status = 409; return; }
  const model = await ModelVersion.findById(release.modelVersionId).lean();
  const currentTask = await taskById(ctx, true);
  if (!currentTask) return;
  const permissions = await taskPermissions(ctx.state.user, currentTask);
  if (!permissions.isOwner) { ctx.status = 403; return; }
  const {issueSourceAssertion} = await import('../../lib/sourceDeclarationAssertion.js');
  try {
    ctx.body = await issueSourceAssertion({
      owner:String(ctx.state.user._id), currentReleaseId:currentTask.currentPublishedReleaseId,
      release, files:release.files, model, request:ctx.request.body,
    }, process.env.FEDOPS_SOURCE_ASSERTION_PRIVATE_KEY_FILE);
  } catch (error) {
    ctx.status = error.status || 503;
    ctx.body = {code:ctx.status === 409 ? 'SOURCE_ASSERTION_SCOPE_MISMATCH' : 'SOURCE_ASSERTION_UNAVAILABLE'};
  }
};

export const readTaskContext = async (ctx) => {
  const android = ctx.query?.view === 'android';
  const task = await taskById(ctx, !android);
  if (!task) return;
  let permissions = await taskPermissions(ctx.state.user, task);
  if (android) {
    try { permissions = androidReadPermissions(permissions,ctx.state.user); }
    catch (error) { ctx.status=error.status||503; ctx.body={code:error.message}; return; }
    ctx.set('Cache-Control','private, no-store');
  }
  ctx.body = {
    permissions,
    taskId: String(task._id),
    title: task.displayName || task.title,
    displayName: task.displayName || task.title,
    runtimeKey: task.runtimeKey || task.title,
    ownerHandle: task.ownerHandle || null,
    visibility: task.visibility || 'private',
    registryStatus: task.registryStatus || 'legacy',
    currentPublishedReleaseId: task.currentPublishedReleaseId || null,
    baselineTemplate: task.baselineTemplate || null,
    runtimeContract: resolveTaskRuntimeContract(task),
    primaryModel: task.primaryModel || null,
    taskCategory: task.taskCategory || null,
    dataModality: task.dataModality || null,
  };
};

export const readRelease = async (ctx) => {
  const android = ctx.query?.view === 'android';
  const task = await taskById(ctx, !android);
  if (!task) return;
  if (android) {
    try { androidReadPermissions(await taskPermissions(ctx.state.user,task),ctx.state.user); }
    catch (error) { ctx.status=error.status||503; ctx.body={code:error.message}; return; }
    ctx.set('Cache-Control','private, no-store');
  }
  const release = await TaskRelease.findOne({ taskId: task._id, releaseId: ctx.params.releaseId });
  if (!release) ctx.throw(404, 'Task Release not found.');
  if (android && !androidReadableRelease(release)) { ctx.status=409;ctx.body={code:'LOCAL_RELEASE_NOT_PUBLISHED'};return; }
  ctx.body = await releaseResponse(release);
};

const releasePublication = makeReleasePublication({
  Task, Release: TaskRelease, Model: ModelVersion, RegisteredModel,
  canManageTask, publishPolicy: taskReleasePublishPolicy,
});

export const publishRelease = async (ctx) => {
  const task = await taskById(ctx, true);
  if (!task) return;
  const release = await releasePublication.publish({
    taskId: task._id, releaseId: ctx.params.releaseId,
    user: ctx.state.user, body: ctx.request.body || {},
  });
  ctx.body = await releaseResponse(release);
};

export const withdrawRelease = async (ctx) => {
  const task = await taskById(ctx, true);
  if (!task) return;
  const release = await releasePublication.withdraw({
    taskId: task._id, releaseId: ctx.params.releaseId,
    user: ctx.state.user, body: ctx.request.body || {},
  });
  ctx.body = await releaseResponse(release);
};

const publishedFor = async (ctx) => {
  const authorized = await authorizedParticipation(ctx);
  if (!authorized) return null;
  const { task } = authorized;
  if (task.registryStatus !== 'published' || !task.currentPublishedReleaseId) {
    ctx.status = 404;
    ctx.body = { message: 'No Published Task Release is available.' };
    return null;
  }
  const release = await TaskRelease.findOne({
    taskId: task._id,
    releaseId: task.currentPublishedReleaseId,
    status: 'published',
  });
  if (!release) {
    ctx.status = 404;
    ctx.body = { message: 'Published Task Release metadata is unavailable.' };
    return null;
  }
  return { task, release };
};

export const readPublishedRelease = async (ctx) => {
  const selected = await publishedFor(ctx);
  if (selected) {
    const permissions = await taskPermissions(ctx.state.user, selected.task);
    ctx.body = {
      ...await releaseResponse(selected.release),
      task: {
        taskId: String(selected.task._id),
        title: selected.task.displayName || selected.task.title,
        displayName: selected.task.displayName || selected.task.title,
        runtimeKey: selected.task.runtimeKey || selected.task.title,
        ownerHandle: selected.task.ownerHandle || null,
        registryStatus: selected.task.registryStatus,
        runtimeContract: resolveTaskRuntimeContract(selected.task),
        primaryModel: selected.task.primaryModel || null,
        permissions,
      },
    };
  }
};

export const downloadPublishedArchive = async (ctx) => {
  const selected = await publishedFor(ctx);
  if (!selected) return;
  ctx.type = 'application/zip';
  ctx.set('X-Content-Type-Options', 'nosniff');
  ctx.set('ETag', `"${selected.release.bundleSha256}"`);
  ctx.set('Content-Disposition', `attachment; filename="${selected.release.bundleName}"`);
  ctx.body = registryFileStream({
    namespace: 'task-assets',
    taskId: selected.task._id,
    fileName: selected.release.bundleName,
  });
};

export const previewPublishedFile = async (ctx) => {
  const selected = await publishedFor(ctx);
  if (!selected) return;
  let filePath;
  try {
    filePath = Buffer.from(ctx.params.fileId, 'base64url').toString('utf8');
  } catch {
    ctx.throw(404, 'Release file not found.');
  }
  const file = selected.release.files.find((entry) => entry.path === filePath);
  const language = file && previewLanguage(file.path);
  if (!file || !language) ctx.throw(415, 'This release file cannot be previewed.');
  const directory = await fs.promises.mkdtemp(path.join(os.tmpdir(), 'fedops-preview-'));
  const archive = path.join(directory, selected.release.bundleName);
  try {
    await downloadRegistryFile({
      namespace: 'task-assets',
      taskId: selected.task._id,
      fileName: selected.release.bundleName,
      destination: archive,
    });
    if (await sha256File(archive) !== selected.release.bundleSha256) {
      throw new Error('Published Task Release failed checksum verification.');
    }
    const content = await extractReleaseEntry(archive, file.path);
    const fileSource = typeof file.toObject === 'function' ? file.toObject() : file;
    ctx.body = {
      file: { id: ctx.params.fileId, ...fileSource },
      language,
      content: content.toString('utf8'),
      truncated: false,
      previewBytes: content.length,
    };
  } finally {
    await fs.promises.rm(directory, { recursive: true, force: true });
  }
};

export const downloadPublishedFile = async (ctx) => {
  const selected = await publishedFor(ctx);
  if (!selected) return;
  let filePath;
  try {
    filePath = Buffer.from(ctx.params.fileId, 'base64url').toString('utf8');
  } catch {
    ctx.throw(404, 'Release file not found.');
  }
  const file = selected.release.files.find((entry) => entry.path === filePath);
  if (!file) ctx.throw(404, 'Release file not found.');
  const directory = await fs.promises.mkdtemp(path.join(os.tmpdir(), 'fedops-file-'));
  const archive = path.join(directory, selected.release.bundleName);
  try {
    await downloadRegistryFile({
      namespace: 'task-assets',
      taskId: selected.task._id,
      fileName: selected.release.bundleName,
      destination: archive,
    });
    if (await sha256File(archive) !== selected.release.bundleSha256) {
      throw new Error('Published Task Release failed checksum verification.');
    }
    ctx.type = file.contentType || 'application/octet-stream';
    ctx.set('X-Content-Type-Options', 'nosniff');
    ctx.set('ETag', `"${file.sha256}"`);
    ctx.set('Content-Disposition', `attachment; filename="${path.basename(file.path)}"`);
    ctx.body = await extractReleaseEntry(archive, file.path, MAX_RELEASE_ENTRY_BYTES);
  } finally {
    await fs.promises.rm(directory, { recursive: true, force: true });
  }
};

export const downloadModelArtifact = async (ctx) => {
  const authorized = await authorizedParticipation(ctx);
  if (!authorized) return;
  const { task } = authorized;
  if (!mongoose.isValidObjectId(ctx.params.modelVersionId)) ctx.throw(404, 'Model Version not found.');
  const model = await ModelVersion.findOne({
    _id: ctx.params.modelVersionId,
    taskId: task._id,
    storageBackend: 'registry_api',
    status: 'ready',
  }).lean();
  if (!model?.registryFileName) ctx.throw(404, 'Model Version not found.');
  ctx.type = model.contentType || 'application/octet-stream';
  ctx.set('X-Content-Type-Options', 'nosniff');
  ctx.set('ETag', `"${model.checksum}"`);
  ctx.set('Content-Disposition', `attachment; filename="${model.registryFileName}"`);
  ctx.body = registryFileStream({
    namespace: 'global-models',
    taskId: task._id,
    fileName: model.registryFileName,
  });
};

export const readParticipationManifest = async (ctx) => {
  const selected = await authorizedParticipation(ctx);
  if (!selected) return;
  const { task, permissions } = selected;
  if (!(permissions.isOwner || permissions.isParticipant)) {
    ctx.status = 403;
    ctx.body = {
      message: 'Owner access or approved Federated Learning participation is required.',
    };
    return;
  }
  if (task.registryStatus !== 'published' || !task.currentPublishedReleaseId) {
    ctx.throw(409, 'A Published Task Release is required for participation.');
  }
  const release = await TaskRelease.findOne({
    taskId: task._id,
    releaseId: task.currentPublishedReleaseId,
    status: 'published',
  }).lean();
  if (!release) ctx.throw(409, 'Published Task Release metadata is unavailable.');
  const model = await ModelVersion.findOne({
    _id: release.modelVersionId,
    taskId: task._id,
    status: 'ready',
  }).lean();
  if (!model) ctx.throw(409, 'The Published Task Release has no Ready Initial Model.');
  const runtimeKey = task.runtimeKey || task.title;
  const pythonObservation = ctx.query?.clientRuntime === 'python';
  const observationOnly = ctx.query?.observationOnly === 'true' || pythonObservation;
  let server = await managerSnapshot(runtimeKey, pythonObservation);
  // Observation is not a usable connection offer when client configuration is incomplete.
  // Preserve the existing default Python participation response unchanged.
  if (observationOnly && !server.performanceUrl) {
    server = { ...server, ready: false, aggregationServer: null, host: null,
      port: null, clientConfigurationError: 'FL_CLIENT_CONFIGURATION_UNAVAILABLE' };
  }
  const campaignRun = task.currentCampaignRunId
    ? await CampaignRun.findOne({
      taskId: task._id,
      runId: task.currentCampaignRunId,
    }).lean()
    : null;
  const managerCampaignRun = server.campaignRun;
  // Observation must not reconcile or mutate the Campaign lifecycle.
  if (!observationOnly && canCompleteCampaign(campaignRun, managerCampaignRun)) {
    campaignRun.status = 'completed';
    campaignRun.endedAt = new Date(managerCampaignRun.campaign_ended_at);
    await CampaignRun.updateOne(
      { _id: campaignRun._id, status: { $in: ['starting', 'running'] } },
      { $set: { status: 'completed', endedAt: campaignRun.endedAt } },
    );
  }
  const recommendedCampaign = release.catalog?.federation?.recommendedCampaign || {};
  const supportedStrategies = release.catalog?.federation?.supportedStrategies
    || [task.strategy || 'FedAvg'];
  const campaign = normalizeCampaignConfig(
    task.campaignConfig || {
      rounds: recommendedCampaign.rounds || Number(task.numRounds || 2),
      clientsPerRound: recommendedCampaign.clients_per_round
        || recommendedCampaign.clientsPerRound
        || Number(task.clientPerRound || 1),
      strategy: recommendedCampaign.strategy || task.strategy || supportedStrategies[0],
    },
    supportedStrategies,
  );
  const lineage = await readGlobalModelLineage({ task, release, campaignRun, ModelVersion, connection: Task.db });
  const issuedAt = new Date();
  const expiresAt = new Date(issuedAt.getTime() + 5 * 60 * 1000);
  ctx.body = {
    schemaVersion: 1,
    issuedAt: issuedAt.toISOString(),
    expiresAt: expiresAt.toISOString(),
    task: {
      taskId: String(task._id),
      runtimeKey,
      title: task.displayName || task.title,
      primaryModel: task.primaryModel || null,
      runtimeContract: resolveTaskRuntimeContract(task),
    },
    participation: {
      role: permissions.isOwner
        ? 'owner'
        : permissions.isParticipant
          ? 'participant'
          : 'admin',
      status: 'approved',
    },
    release: {
      releaseId: release.releaseId,
      revision: release.revision,
      bundleSha256: release.bundleSha256,
      bundleSize: release.bundleSize,
      sourceFingerprint: release.sourceFingerprint,
    },
    latestReadyGlobalModelVersion: lineage.latestReadyGlobalModelVersion,
    globalModel: {
      modelVersionId: String(model._id),
      version: model.version,
      role: model.role,
      format: model.format,
      size: model.size,
      sha256: model.checksum,
      parameterSignatureFingerprint: model.parameterSignatureFingerprint,
      artifactUrl: `/fedops/api/task-releases/tasks/${task._id}/models/${model._id}/artifact`,
    },
    campaign: {
      ...campaign,
      updatedAt: task.campaignConfig?.updatedAt || null,
    },
    campaignRun: campaignRun ? {
      runId: campaignRun.runId,
      status: campaignRun.status,
      releaseId: campaignRun.releaseId,
      baseGlobalModelVersion: campaignRun.baseGlobalModelVersion,
      targetGlobalModelVersion: campaignRun.targetGlobalModelVersion,
      actualOutputGlobalModelVersion: lineage.actualOutputGlobalModelVersion,
      campaign: campaignRun.campaign,
      startedAt: campaignRun.startedAt,
      endedAt: campaignRun.endedAt,
    } : null,
    server,
  };
};

const runtimeArtifactSelection = async (ctx) => {
  let claims;
  try {
    claims = verifyRuntimeArtifactToken(ctx.params.token);
  } catch (error) {
    ctx.throw(403, error.message);
  }
  if (!mongoose.isValidObjectId(claims.taskId) || !mongoose.isValidObjectId(claims.modelVersionId)) {
    ctx.throw(403, 'Invalid runtime artifact identity.');
  }
  const task = await Task.findById(claims.taskId).lean();
  if (
    !task
    || task.currentPublishedReleaseId !== claims.releaseId
    || task.registryStatus !== 'published'
  ) {
    ctx.throw(409, 'The runtime artifact token no longer identifies the Published Release.');
  }
  const release = await TaskRelease.findOne({
    taskId: task._id,
    releaseId: claims.releaseId,
    status: 'published',
  }).lean();
  const model = await ModelVersion.findOne({
    _id: claims.modelVersionId,
    taskId: task._id,
    status: 'ready',
  }).lean();
  if (!release || !model || String(release.modelVersionId) !== String(model._id)) {
    ctx.throw(409, 'The runtime Release and Initial Model do not match.');
  }
  return { task, release, model };
};

export const downloadRuntimeArchive = async (ctx) => {
  const { task, release } = await runtimeArtifactSelection(ctx);
  ctx.type = 'application/zip';
  ctx.set('X-Content-Type-Options', 'nosniff');
  ctx.set('ETag', `"${release.bundleSha256}"`);
  ctx.set('X-FedOps-SHA256', release.bundleSha256);
  ctx.body = registryFileStream({
    namespace: 'task-assets',
    taskId: task._id,
    fileName: release.bundleName,
  });
};

export const downloadRuntimeModel = async (ctx) => {
  const { task, model } = await runtimeArtifactSelection(ctx);
  if (!model.registryFileName) ctx.throw(409, 'The Initial Model artifact is unavailable.');
  ctx.type = model.contentType || 'application/octet-stream';
  ctx.set('X-Content-Type-Options', 'nosniff');
  ctx.set('ETag', `"${model.checksum}"`);
  ctx.set('X-FedOps-SHA256', model.checksum);
  ctx.body = registryFileStream({
    namespace: 'global-models',
    taskId: task._id,
    fileName: model.registryFileName,
  });
};
