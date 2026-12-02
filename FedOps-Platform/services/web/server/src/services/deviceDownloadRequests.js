import CampaignRun from '../models/campaign_run.js';
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import Task from '../models/task.js';
import TaskRelease from '../models/task_release.js';
import Device from '../models/device_registration.js';
import Sets from '../models/platform_artifact_set.js';
import Requests from '../models/device_download_request.js';
import {taskPermissions} from '../lib/taskAccess.js';
import {sourceDeviceDelivery} from './sourceDeviceDelivery.js';
import {platformArtifactSets,manifestDigest} from './platformArtifactSets.js';
import {makeParticipantModelAccess} from './participantModelAccessCore.js';
// A verified Registry file, not an Android-supplied runtime contract, defines compatibility.
async function readRequirements(set){
 const f=set.manifest.files.find(f=>f.path==='contracts/runtime_requirements.json');
 if(!f||!Number.isSafeInteger(f.size)||f.size<1||f.size>1024*1024)throw new Error('DOWNLOAD_RUNTIME_CONTRACT_MISSING');
 const dir=fs.mkdtempSync(path.join(os.tmpdir(),'fedops-download-contract-'));
 try{const target=path.join(dir,'runtime.json');await platformArtifactSets.downloadArtifactFile(set.artifactSetId,f.path,target);
 const data=fs.readFileSync(target);if(data.length!==f.size||crypto.createHash('sha256').update(data).digest('hex')!==f.sha256)throw new Error('DOWNLOAD_RUNTIME_CONTRACT_INVALID');return JSON.parse(data);}
 finally{fs.rmSync(dir,{recursive:true,force:true});}
}
import {makeParticipantInstallation} from './participantInstallationCore.js';
import {artifactReferenceAuthority} from './androidArtifactReferenceAuthority.js';
const core=makeParticipantModelAccess({tasks:Task,releases:TaskRelease,devices:Device,sets:Sets,requests:Requests,
 permissions:taskPermissions,delivery:sourceDeviceDelivery,requirements:readRequirements,manifestDigest,campaigns:CampaignRun,
 resolveArtifactReference:artifactReferenceAuthority(process.env.FEDOPS_ANDROID_ARTIFACT_REFERENCES_FILE)});

export const deviceDownloadRequests={request:core.request,...makeParticipantInstallation({core,requests:Requests,delivery:sourceDeviceDelivery})};
