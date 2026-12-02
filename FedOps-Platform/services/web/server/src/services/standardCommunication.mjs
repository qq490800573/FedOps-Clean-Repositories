import Task from '../models/task.js';
import CampaignRun from '../models/campaign_run.js';
import TaskRelease from '../models/task_release.js';
import {taskPermissions} from '../lib/taskAccess.js';
import {activeCampaignMatches} from '../lib/campaignReleaseBinding.js';
import {serverManagerUrl} from '../config/serverManager.js';
import {standardAccountEnabled} from './standardCommunicationPolicy.mjs';
import {boundedJson,verifyManagerRoute,inspectGateway,routeRevision} from './standardRouteVerification.mjs';
const need=(ok,code,status=409)=>{if(!ok)throw Object.assign(Error('FLOWER_JOIN_'+code),{status});};
export async function inspectStandardCommunication({observation,installation,accountId,user}) {
 need(standardAccountEnabled(),'STANDARD_DISABLED',503);
 const {task,run,endpoint,admission}=observation;
 const taskId=String(task._id), releaseId=installation.releaseId;
 need(String(user?._id)===accountId&&/^[a-f0-9]{24}$/i.test(accountId),'ACCOUNT_SCOPE_INVALID',403);
 // observe() has performed androidFlAdmission against persisted installation and Registry, not client booleans.
 need(admission?.admissionReady===true&&admission.authorizationMode==='standard-account'&&admission.executionAuthorized===false&&admission.taskId===taskId&&admission.campaignRunId===run.runId&&['deviceId','requestId','releaseId','artifactSetId','manifestSha256'].every(k=>admission[k]===installation[k]),'STANDARD_ADMISSION_SCOPE');
 const User=Task.db.models.User;need(User,'ACCOUNT_PROVIDER_PENDING',503);
 async function current(){
  const [account,t]=await Promise.all([User.findById(accountId).lean(),Task.findById(taskId).lean()]);
  need(account&&t,'ACCOUNT_OR_TASK_REVOKED',403);
  const [permission,r,release]=await Promise.all([taskPermissions(account,t),CampaignRun.findOne({taskId:t._id,runId:run.runId}).lean(),TaskRelease.findOne({taskId:t._id,releaseId,status:'published'}).lean()]);
  need(permission.isOwner||permission.isParticipant,'PARTICIPATION_REVOKED',403);
  need(activeCampaignMatches(t,r,releaseId)&&t.currentPublishedReleaseId===releaseId&&r.runtimeKey===run.runtimeKey&&r.runId===run.runId&&release&&!release.withdrawnAt&&!release.publicationPreparedBy&&/^[a-f0-9]{64}$/.test(release.bundleSha256||''),'STANDARD_RELEASE_CAMPAIGN_MISMATCH');
  return release.bundleSha256;
 }
 const bundleSha256=await current();
 const base=new URL(serverManagerUrl);need(['http:','https:'].includes(base.protocol)&&base.pathname==='/'&&!base.username&&!base.password&&!base.search&&!base.hash,'MANAGER_CONFIG_INVALID',503);
 const secret=process.env.FEDOPS_CONTROL_SECRET;need(typeof secret==='string'&&secret.length>0&&!/[\r\n]/.test(secret),'MANAGER_AUTH_PENDING',503);
 const url=new URL('/internal/standard-runtime-route/'+encodeURIComponent(run.runtimeKey),base);url.searchParams.set('runId',run.runId);url.searchParams.set('releaseId',releaseId);
 const row=await boundedJson(url,{headers:{'x-fedops-control':secret,accept:'application/json'},timeout:8000,maxBytes:65536});
 const runtime=verifyManagerRoute(row,{runtimeKey:run.runtimeKey,runId:run.runId,releaseId,bundleSha256});
 need(endpoint?.security==='tls'&&endpoint.port===443&&endpoint.tlsServerName===endpoint.host,'ROUTE_ENDPOINT_INVALID',503);
 const gatewayRevision=await inspectGateway({host:endpoint.host,serviceHost:runtime.serviceHost,serviceClusterIp:runtime.serviceClusterIp});
 need(await current()===bundleSha256,'STANDARD_SCOPE_CHANGED');
 need(standardAccountEnabled(),'STANDARD_POLICY_CHANGED',503);
 const now=Date.now(),routeExpiresAt=Math.min(Date.parse(endpoint.expiresAt),row.observedAtMs+30000);
 need(Number.isSafeInteger(routeExpiresAt)&&routeExpiresAt>now+5000,'ROUTE_EVIDENCE_EXPIRED',503);
 return {authorizationMode:'standard-account',accountAuthorized:true,participationApproved:true,deviceScopeValid:true,installationVerified:true,certified:false,executionContractVerified:true,routeVerified:true,routeRevision:routeRevision(runtime,endpoint.host,gatewayRevision),routeExpiresAt,authorizationExpiresAt:now+60000};
}
