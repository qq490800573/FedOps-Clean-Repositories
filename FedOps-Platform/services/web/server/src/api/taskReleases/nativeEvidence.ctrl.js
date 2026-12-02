import fs from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import CampaignRun from '../../models/campaign_run.js';
import Task from '../../models/task.js';
import TaskRelease from '../../models/task_release.js';
import PlatformArtifactSet from '../../models/platform_artifact_set.js';
import {deviceDownloadRequests} from '../../services/deviceDownloadRequests.js';
import {platformArtifactSets,manifestDigest} from '../../services/platformArtifactSets.js';
import {makeNativeEvidenceScope} from '../../services/nativeEvidenceScope.mjs';
import {makeNativeEvidenceHandlers} from '../../services/nativeEvidenceHttp.mjs';
import {makeVerifiedEvidenceReceipts} from '../../services/nativeEvidenceReceipts.mjs';
const resolveScope=makeNativeEvidenceScope({
 readiness:(...a)=>deviceDownloadRequests.readiness(...a),
 readAccount:async id=>{const User=Task.db.models.User;if(!User)throw Error('NATIVE_ACCOUNT_PROVIDER_PENDING');return User.findById(id).lean();},
 readTask:id=>Task.findById(id).lean(),
 campaigns:CampaignRun,
 readRelease:(taskId,releaseId)=>TaskRelease.findOne({taskId,releaseId,status:{$in:['published','deprecated']}}).lean(),
 readSets:(taskId,releaseId,artifactSetId)=>PlatformArtifactSet.find({taskId,...(artifactSetId?{artifactSetId}:{}),targetPlatform:'android',status:'published','manifest.provenance.source.releaseId':releaseId}).lean(),
 manifestDigest,serverId:()=>process.env.FEDOPS_SOURCE_SERVER_ID,
 readFile:async(id,name)=>{const dir=await fs.mkdtemp(path.join(os.tmpdir(),'fedops-native-contract-'));try{const dest=path.join(dir,'contract.json');await platformArtifactSets.downloadArtifactFile(id,name,dest);return await fs.readFile(dest);}finally{await fs.rm(dir,{recursive:true,force:true});}}
});
// Disabled by default. No certification/Join, no key provisioning. Do not enable until
// trusted witness, retention/rate limits and disposable Mongo integration are validated.
const enabled=()=>process.env.FEDOPS_NATIVE_EVIDENCE_ENABLED==='true';
function receipts(request){return makeVerifiedEvidenceReceipts({db:Task.db,resolveCurrentScope:()=>resolveScope(request)});}
export const nativeEvidence=makeNativeEvidenceHandlers({enabled,resolveScope,db:()=>Task.db,
 persistVerified:({request,receipt,proof,signature})=>receipts(request).record(receipt,proof,signature)});
// Server-owned caller only; no endpoint returns another account's evidence.
export async function requireCurrentNativeEvidence(request){
 if(!enabled())throw Error('NATIVE_EVIDENCE_DISABLED');
 return receipts(request).requireCurrent(await resolveScope(request));
}
