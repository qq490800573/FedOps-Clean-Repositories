import {findRegisteredDevice,isGlobalDevice} from './deviceIdentity.js';
import crypto from 'node:crypto';
export const manifestDigest = value => crypto.createHash('sha256').update(JSON.stringify(value, (_k, v) => v && typeof v === 'object' && !Array.isArray(v) ? Object.fromEntries(Object.keys(v).sort().map(k => [k, v[k]])) : v)).digest('hex');

const fail = (code, status = 409) => {throw Object.assign(new Error(code), {status});};
const hex = /^[a-f0-9]{64}$/;
const oid = /^[a-f0-9]{24}$/;
const deviceId = /^device-[a-f0-9]{64}$/;
const keys = (body, expected) => body && typeof body === 'object' && !Array.isArray(body)
  && Object.keys(body).sort().join(',') === [...expected].sort().join(',');
const equal = (a, b) => String(a) === String(b);

export function makeDeviceExecution({tasks, devices, executions, permissions, delivery, campaigns, now = () => new Date()} = {}) {
  async function access(taskId, user, owner = false) {
    if (!user?._id) fail('EXECUTION_LOGIN_REQUIRED', 401);
    if (!oid.test(String(taskId))) fail('EXECUTION_TASK_NOT_FOUND', 404);
    const task = await tasks.findById(taskId);
    if (!task) fail('EXECUTION_TASK_NOT_FOUND', 404);
    const p = await permissions(user, task);
    if (owner ? !p.isOwner : !(p.isOwner || p.isParticipant)) fail('EXECUTION_ACCESS_DENIED', 403);
    return task;
  }
  async function scope(taskId, user, selectedDeviceId, selectedDeliveryId, expectedManifest) {
    const task = await access(taskId, user);
    if (!deviceId.test(selectedDeviceId || '') || !deviceId.test(selectedDeliveryId || '') || !hex.test(expectedManifest || ''))
      fail('EXECUTION_SCOPE_INVALID', 400);
    const device = await findRegisteredDevice(devices,{deviceId:selectedDeviceId,taskId:task._id,accountId:user._id,serverId:process.env.FEDOPS_SOURCE_SERVER_ID});
    if (!device) fail('EXECUTION_DEVICE_MISMATCH', 403);
    const installed=delivery.installedManifest
      ? await delivery.installedManifest(taskId,user,selectedDeliveryId,device._id,expectedManifest)
      : {manifest:await delivery.manifest(taskId,user,selectedDeliveryId,device._id),installationVerified:false};
    const m=installed.manifest;
    const deviceInstallation=isGlobalDevice(device)?device.installedArtifacts?.[String(task._id)]:device.installedArtifact;
    const presenceMatches=deviceInstallation?.deliveryReleaseId===selectedDeliveryId && deviceInstallation?.manifestSha256===expectedManifest;
    if((deviceInstallation && !presenceMatches) || (!presenceMatches && installed.installationVerified!==true))fail('EXECUTION_INSTALLATION_MISMATCH');
    let assignedRelease=task.currentPublishedReleaseId;
    if(task.currentCampaignRunId) {
      if(!campaigns)fail('EXECUTION_CAMPAIGN_BINDING_UNAVAILABLE');
      const run=await campaigns.findOne({taskId:task._id,runId:task.currentCampaignRunId,
        status:{$in:['starting','running','stopping','recovering']}});
      if(run) {
        if(!run.releaseId || !run.allocationId)fail('EXECUTION_CAMPAIGN_BINDING_UNAVAILABLE');
        assignedRelease=run.releaseId;
      }
    }
    if (m.executionAuthorized !== false || m.deviceCertification !== 'not-certified' || m.manifestSha256 !== expectedManifest
      || device.serverId !== m.serverId || !equal(m.recipientAccountId, user._id)
      || task.registryStatus !== 'published' || assignedRelease !== m.releaseId)
      fail('EXECUTION_INSTALLATION_MISMATCH');
    return {manifest: m, binding: {serverId: m.serverId, taskId: String(task._id), releaseId: m.releaseId,
      deliveryReleaseId: m.deliveryReleaseId, deliveryBindingSha256: m.bindingSha256,
      artifactSetId: m.artifactSetId, artifactSetManifestSha256: m.artifactSetManifestSha256,
      manifestSha256: m.manifestSha256, ownerId: String(task.ownerId || task.user?._id),
      participantId: String(user._id), deviceId: device._id, installationId: device.installationId,
      runtimeProfile: m.runtimeProfile,...(m.requestId?{modelAccessRequestId:m.requestId}:{})}};
  }
  function validateEvidence(e, m) {
    if (!keys(e, ['schemaVersion', 'runtimeProfile', 'checks', 'tensorCount', 'numExamples', 'loss',
      'inputParametersSha256', 'updatedParametersSha256', 'mappingSha256', 'logSha256']) || e.schemaVersion !== '1.0.0'
      || manifestDigest(e.runtimeProfile) !== manifestDigest(m.runtimeProfile)
      || !keys(e.checks, ['parameterRoundtrip', 'forwardBackward', 'optimizerStep', 'nonzeroUpdate', 'optimizerParity'])
      || Object.values(e.checks).some(v => v !== true) || e.tensorCount !== m.deviceBundle?.modelContract?.parameters?.length
      || !Number.isSafeInteger(e.tensorCount) || e.tensorCount <= 0 || !Number.isSafeInteger(e.numExamples) || e.numExamples <= 0
      || typeof e.loss !== 'number' || !Number.isFinite(e.loss) || e.loss < 0
      || ![e.inputParametersSha256, e.updatedParametersSha256, e.mappingSha256, e.logSha256].every(v => hex.test(v || ''))
      || e.inputParametersSha256 === e.updatedParametersSha256
      || e.mappingSha256 !== m.deviceBundle?.files?.find(f => f.path === 'contracts/training_parameter_mapping.json')?.sha256)
      fail('EXECUTION_VERIFICATION_FAILED');
  }
  function expose(row) {
    const taskPolicy=row.audit?.some(e=>e.action==='task-authorized-execution');
    return {executionId: row._id, binding: row.binding, bindingSha256: row.bindingSha256,
      evidence: row.evidence, evidenceSha256: row.evidenceSha256,
      evidenceTrust: taskPolicy?'device-reported-technical-validation':['certified', 'authorized'].includes(row.status) ? 'device-reported-owner-reviewed' : 'device-reported',
      status: row.status, revision: row.revision, expiresAt: row.expiresAt || null, audit: row.audit,
      deviceCertification: taskPolicy?'server-validated-device-evidence':['certified', 'authorized'].includes(row.status) ? 'owner-certified' : 'not-certified',
      executionAuthorized: row.status === 'authorized' && new Date(row.expiresAt).getTime() > now().getTime()};
  }
  async function chosen(taskId, user, executionId, owner = false) {
    const task = await access(taskId, user, owner);
    const row = await executions.findOne({_id: executionId, taskId: task._id});
    if (!row) fail('EXECUTION_NOT_FOUND', 404);
    if (row.bindingSha256 !== manifestDigest(row.binding) || row.evidenceSha256 !== manifestDigest(row.evidence)
      || row._id !== 'execution-' + manifestDigest({bindingSha256: row.bindingSha256, evidenceSha256: row.evidenceSha256}))
      fail('EXECUTION_SCOPE_CORRUPT');
    if (!owner && !equal(row.binding.participantId, user._id)) fail('EXECUTION_ACCOUNT_MISMATCH', 403);
    const current = await scope(taskId, {_id: row.binding.participantId}, row.binding.deviceId,
      row.binding.deliveryReleaseId, row.binding.manifestSha256);
    // Older exact-scoped records predate the explicit Access reference; keep their original identity.
    if(row.binding.modelAccessRequestId===undefined)delete current.binding.modelAccessRequestId;
    if (manifestDigest(current.binding) !== row.bindingSha256) fail('EXECUTION_SCOPE_CHANGED');
    // Recheck requester permissions after remote approval/Registry verification in delivery.manifest.
    const authorizedTask=await access(taskId, user, owner);
    if(row.audit?.some(e=>e.action==='task-authorized-execution') &&
       (await permissions({_id:row.binding.participantId},authorizedTask)).canDevelop!==true)fail('EXECUTION_TASK_APPROVAL_REQUIRED',403);
    return row;
  }
  async function transition(row, user, status, extra = {}, action = status) {
    const event = {action, actorId: String(user._id), at: now(), evidenceSha256: row.evidenceSha256};
    const result = await executions.findOneAndUpdate({_id: row._id, status: row.status, revision: row.revision},
      {$set: {status, ...extra}, $inc: {revision: 1}, $push: {audit: event}}, {new: true});
    if (!result) fail('EXECUTION_STATE_CONFLICT');
    return result;
  }
  async function report(taskId, user, body) {
    if (!keys(body, ['deviceId', 'deliveryReleaseId', 'manifestSha256', 'evidence'])) fail('EXECUTION_REPORT_INVALID', 400);
    const requesterTask=await access(taskId,user);
    if((await permissions(user,requesterTask)).canDevelop!==true)fail('EXECUTION_TASK_APPROVAL_REQUIRED',403);
    const current = await scope(taskId, user, body.deviceId, body.deliveryReleaseId, body.manifestSha256);
    validateEvidence(body.evidence, current.manifest);
    const bindingSha256 = manifestDigest(current.binding), evidenceSha256 = manifestDigest(body.evidence);
    const executionId = 'execution-' + manifestDigest({bindingSha256, evidenceSha256});
    let row = await executions.findOne({_id: executionId});
    if (!row) {
      try {row = await executions.create({_id: executionId, taskId, binding: current.binding, bindingSha256,
        evidence: body.evidence, evidenceSha256, status: 'reported', revision: 0,
        audit: [{action: 'reported', actorId: String(user._id), at: now(), evidenceSha256}]});}
      catch (error) {if (error.code !== 11000) throw error; row = await executions.findOne({_id: executionId});}
    }
    // A deterministic evidence ID is idempotent only while its review/grant is live.
    // Re-submitting expired evidence requires fresh certification, never a renewed grant.
    row = await chosen(taskId, user, row._id);
    if (row.status === 'authorized' && (!Number.isFinite(new Date(row.expiresAt).getTime())
      || new Date(row.expiresAt).getTime() <= now().getTime())) {
      const event = {action: 'reported', actorId: String(user._id), at: now(), evidenceSha256,
        reason: 'expired-authorization-resubmitted', previousExpiresAt: row.expiresAt};
      const renewed = await executions.findOneAndUpdate({_id: row._id, status: row.status, revision: row.revision},
        {$set: {status: 'reported', expiresAt: null}, $inc: {revision: 1}, $push: {audit: event}}, {new: true});
      if (!renewed) {
        // Concurrent duplicate submissions may have already opened the same review.
        const currentRow = await chosen(taskId, user, row._id);
        if (currentRow.status !== 'reported') fail('EXECUTION_STATE_CONFLICT');
      }
    }
    row=await chosen(taskId,user,row._id);
    if(row.status==='reported') {
      const task=await access(taskId,user);const publisher=await permissions(user,task);
      if(publisher.canDevelop!==true)fail('EXECUTION_TASK_APPROVAL_REQUIRED',403);
      validateEvidence(row.evidence,current.manifest);
      // This is a measured-device technical decision, not a fabricated Owner certification.
      await chosen(taskId,user,row._id);
      await transition(row,user,'authorized',{expiresAt:new Date(now().getTime()+3600000)},'task-authorized-execution');
    }
    return expose(await chosen(taskId, user, row._id));
  }
  async function list(taskId, user) {
    const task = await access(taskId, user);
    const p = await permissions(user, task);
    const rows = await executions.find({taskId: task._id});
    const items = [];
    for (const row of rows) {
      if (!p.isOwner && !equal(row.binding.participantId, user._id)) continue;
      try {items.push({...expose(await chosen(taskId, user, row._id, p.isOwner)), scopeValid: true});}
      catch (error) {items.push({...expose(row), executionAuthorized: false, scopeValid: false, scopeError: error.message});}
    }
    await access(taskId, user, p.isOwner);
    return {items};
  }
  function review(body, row) {
    if (body.bindingSha256 !== row.bindingSha256 || body.evidenceSha256 !== row.evidenceSha256)
      fail('EXECUTION_REVIEW_REQUIRED');
  }
  async function certify(taskId, user, executionId, body) {
    const row = await chosen(taskId, user, executionId, true);
    if (!keys(body, ['bindingSha256', 'evidenceSha256', 'acknowledgeDeviceReportedEvidence'])
      || body.acknowledgeDeviceReportedEvidence !== true) fail('EXECUTION_REVIEW_REQUIRED');
    review(body, row);
    if (row.status !== 'reported') fail('EXECUTION_NOT_REPORTABLE');
    await transition(row, user, 'certified');
    return expose(await chosen(taskId, user, executionId, true));
  }
  async function authorize(taskId, user, executionId, body) {
    const row = await chosen(taskId, user, executionId, true);
    if (!keys(body, ['bindingSha256', 'evidenceSha256', 'durationSeconds', 'acknowledgeExecution'])
      || body.acknowledgeExecution !== true || !Number.isSafeInteger(body.durationSeconds)
      || body.durationSeconds < 60 || body.durationSeconds > 3600) fail('EXECUTION_REVIEW_REQUIRED');
    review(body, row);
    if (row.status !== 'certified') fail('EXECUTION_NOT_CERTIFIED');
    await transition(row, user, 'authorized', {expiresAt: new Date(now().getTime() + body.durationSeconds * 1000)});
    return expose(await chosen(taskId, user, executionId, true));
  }
  async function revoke(taskId, user, executionId, body) {
    // Revocation must remain possible after publication/download/participation changes.
    const task = await access(taskId, user);
    const row = await executions.findOne({_id: executionId, taskId: task._id});
    if (!row) fail('EXECUTION_NOT_FOUND', 404);
    const p = await permissions(user, task);
    if (!p.isOwner && !equal(row.binding.participantId, user._id)) fail('EXECUTION_ACCESS_DENIED', 403);
    if (!keys(body, ['bindingSha256']) || body.bindingSha256 !== row.bindingSha256) fail('EXECUTION_REVIEW_REQUIRED');
    return expose(row.status === 'revoked' ? row : await transition(row, user, 'revoked'));
  }
  async function check(taskId, user, executionId, body) {
    let row = await chosen(taskId, user, executionId);
    if (!keys(body, ['deviceId', 'deliveryReleaseId', 'releaseId', 'bindingSha256', 'manifestSha256'])
      || body.deviceId !== row.binding.deviceId || body.deliveryReleaseId !== row.binding.deliveryReleaseId
      || body.releaseId !== row.binding.releaseId || body.bindingSha256 !== row.bindingSha256
      || body.manifestSha256 !== row.binding.manifestSha256) fail('EXECUTION_SCOPE_MISMATCH', 403);
    // Reload after authorization/Registry I/O so a concurrent revoke is not hidden by a stale row.
    row = await executions.findOne({_id: row._id, taskId: row.taskId});
    if (!row || row.status !== 'authorized') fail('EXECUTION_NOT_AUTHORIZED', 403);
    if (!Number.isFinite(new Date(row.expiresAt).getTime()) || new Date(row.expiresAt).getTime() <= now().getTime()) fail('EXECUTION_EXPIRED', 403);
    return expose(row);
  }
  return {report, list, certify, authorize, revoke, check};
}
