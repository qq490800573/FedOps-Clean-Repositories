import {activeCampaignMatches} from '../lib/campaignReleaseBinding.js';
import {resolveDeliverySnapshot,deliveryIdentityMatches} from '../lib/deliverySnapshot.js';
import axios from 'axios';
import {standardAccountEnabled} from './standardCommunicationPolicy.mjs';
import Task from '../models/task.js';
import TaskRelease from '../models/task_release.js';
import CampaignRun from '../models/campaign_run.js';
import PlatformArtifactSet from '../models/platform_artifact_set.js';
import { taskPermissions } from '../lib/taskAccess.js';
import { serverManagerUrl } from '../config/serverManager.js';
import { deviceDownloadRequests } from './deviceDownloadRequests.js';
import { evaluateAndroidFlAdmission } from './androidFlAdmissionPolicy.mjs';

const id24 = /^[a-f\d]{24}$/i;
const requestIdPattern = /^download-[a-f\d]{64}$/;
const deviceIdPattern = /^device-[a-f\d]{64}$/;
const sha = /^[a-f\d]{64}$/;
const fail = (code, status=409) => { throw Object.assign(Error(code), { status }); };
const identical = (a,b) => String(a) === String(b);

/** All runtime evidence is sourced from the authenticated server-side state.
 * No persistence, no download token reissue, no Python Manager mutations. */
export async function androidFlAdmission({taskId,user,deviceId,requestId,releaseId,artifactSetId,manifestSha256}) {
  if (!id24.test(taskId) || !user?._id) fail('ANDROID_ADMISSION_SCOPE_INVALID',400);
  if (!deviceIdPattern.test(deviceId) || !requestIdPattern.test(requestId) ||
      !/^[A-Za-z0-9_-]{1,128}$/.test(releaseId) ||
      !/^[A-Za-z0-9_-]{1,128}$/.test(artifactSetId) || !sha.test(manifestSha256)) {
    fail('ANDROID_ADMISSION_INPUT_INVALID',400);
  }

  // The existing R2 installationProof reads server-owned rows, checks current
  // user/registered device, and revalidates the persisted installed manifest.
  // It does not authorize FL execution by itself.
  const receipt = await deviceDownloadRequests.readiness(taskId,user,requestId,deviceId);
  const binding = receipt.binding || {};
  if (receipt.status !== 'INSTALLED' || receipt.modelAccess?.state !== 'INSTALLED_VERIFIED' ||
      receipt.localExecutionAllowed !== true || receipt.installedVerification?.manifestSha256 !== manifestSha256 ||
      !identical(receipt.accountId,user._id) || receipt.deviceId !== deviceId ||
      !identical(receipt.taskId,taskId) || binding.releaseId !== releaseId ||
      binding.artifactSetId !== artifactSetId) fail('ANDROID_ADMISSION_INSTALLATION_SCOPE_MISMATCH',403);

  const task = await Task.findById(taskId).lean();
  if (!task) fail('ANDROID_ADMISSION_TASK_NOT_FOUND',404);
  const permission = await taskPermissions(user,task);
  if (!permission.isOwner && !permission.isParticipant) fail('ANDROID_ADMISSION_PARTICIPATION_REVOKED',403);

  const runtimeKey = task.runtimeKey || task.title;
  const run = task.currentCampaignRunId ? await CampaignRun.findOne({taskId:task._id,
    runId:task.currentCampaignRunId}).lean() : null;
  const campaignRunning = activeCampaignMatches(task,run,releaseId);
  const historical=task.currentPublishedReleaseId!==releaseId;
  const release = await TaskRelease.findOne({taskId:task._id,releaseId,status:historical?'deprecated':'published'}).lean();
  const ref=release?.extensionKey ? release.androidArtifactRefs?.find(r=>r.artifactSetId===artifactSetId) : null;
  const sets = release?.extensionKey && !ref ? [] : await PlatformArtifactSet.find({taskId:task._id,targetPlatform:'android',status:'published',
    ...(ref?{artifactSetId:ref.artifactSetId}:{'manifest.provenance.source.releaseId':releaseId})}).lean();
  const set = sets.length === 1 ? sets[0] : null;
  const currentRelease = task.registryStatus === 'published' && (!historical || campaignRunning) &&
    release && identical(release.taskId,task._id) && !release.withdrawnAt && !release.publicationPreparedBy;
  let extendedIdentityValid=false;
  if(set && currentRelease){
    const origin=ref?await TaskRelease.findOne({taskId:task._id,releaseId:ref.sourceReleaseId}).lean():release;
    try{extendedIdentityValid=deliveryIdentityMatches(binding,resolveDeliverySnapshot({task,included:release,origin,set,allowHistorical:historical&&campaignRunning}));}catch{extendedIdentityValid=false;}
  }
  const artifactCurrent = Boolean(currentRelease && extendedIdentityValid && set && set.artifactSetId === artifactSetId &&
    set.manifestSha256 === binding.artifactSetManifestSha256 &&
    identical(set.modelVersionId,release.modelVersionId) &&
    set.manifest?.artifactSetId === artifactSetId &&
    set.manifest?.status === 'ready' && set.manifest?.schemaVersion === '1.2.0' &&
    set.manifest?.targetPlatform === 'android' &&
    set.manifest?.provenance?.source?.releaseId === (ref?.sourceReleaseId??releaseId) &&
    set.manifest?.provenance?.source?.sourceIdentityDigest === binding.sourceIdentityDigest &&
    set.manifest?.provenance?.snapshotDigest === binding.snapshotDigest &&
    set.manifest?.runtime?.id === binding.runtimeProfile?.id &&
    set.manifest?.runtime?.version === binding.runtimeProfile?.version);


  // Fail closed if Manager is unreachable or does not report the same Run.
  let connection, ready, summary;
  if (campaignRunning && artifactCurrent) {
    const encoded = encodeURIComponent(runtimeKey);
    try {
      [connection,ready,summary] = (await Promise.all([
        axios.get(`${serverManagerUrl}/FLSe/getConnectionInfo/${encoded}`,{timeout:5000}),
        axios.get(`${serverManagerUrl}/FLSe/CheckServerReady/${encoded}`,{timeout:5000}),
        axios.get(`${serverManagerUrl}/FLSe/GetTaskSummary/${encoded}`,{timeout:5000}),
      ])).map(r => r.data);
    } catch { /* No Manager permission can be inferred from a timeout. */ }
  }
  const port = Number(connection?.port);
  const managerInfo = summary?.fl_server_info;
  const managerReady = Boolean(ready?.ready && managerInfo?.ready === true &&
    connection?.status === 'FL Server Running');
  const managerRunMatches = Boolean(campaignRunning && managerInfo?.campaign_run_id &&
    managerInfo.campaign_run_id === run.runId && managerInfo.campaign_status === 'running');
  const policy = evaluateAndroidFlAdmission({
    participationApproved:permission.isOwner || permission.isParticipant,
    deviceScopeValid:receipt.status === 'INSTALLED',
    installationVerified:receipt.modelAccess?.installedVerification?.status === 'INSTALLED_VERIFIED',
    releaseCurrent:Boolean(currentRelease),artifactCurrent,
    runtimeCompatible:receipt.compatibility?.status === 'DOWNLOAD_COMPATIBLE' &&
      receipt.compatibility?.trainingApiAvailable === true,
    campaignRunning,managerReady,managerRunMatches,flowerPort:port,
  }, {standardAccount:standardAccountEnabled()});

  // Detect revocation, release and Campaign changes during Manager I/O.
  if (policy.admissionReady) {
    const again = await deviceDownloadRequests.readiness(taskId,user,requestId,deviceId);
    const latest = await Task.findById(taskId).lean();
    const freshRun = latest?.currentCampaignRunId ? await CampaignRun.findOne({taskId:latest._id,
      runId:latest.currentCampaignRunId}).lean() : null;
    const freshPermissions = latest ? await taskPermissions(user,latest) : {};
    if (again.status !== 'INSTALLED' || again.installedVerification?.manifestSha256 !== manifestSha256 ||
        again.binding?.releaseId !== releaseId || again.binding?.artifactSetId !== artifactSetId ||
        again.binding?.sourceReleaseId !== binding.sourceReleaseId || again.binding?.sourceRevision !== binding.sourceRevision ||
        !activeCampaignMatches(latest,freshRun,releaseId) || freshRun?.runId !== run.runId || freshRun?.runtimeKey !== run.runtimeKey ||
        (!freshPermissions.isOwner && !freshPermissions.isParticipant)) {
      fail('ANDROID_ADMISSION_SCOPE_CHANGED',409);
    }
  }
  return {...policy,taskId,deviceId,requestId,releaseId,artifactSetId,manifestSha256,
    campaignRunId:run?.runId || null,flowerPort:null, // No direct Flower connection offer from an observation.
    observedAt:new Date().toISOString()};
}
