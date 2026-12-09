import axios from 'axios';
import Task from '../models/task.js';
import CampaignRun from '../models/campaign_run.js';
import TaskRelease from '../models/task_release.js';
import ModelVersion from '../models/model_version.js';
import {taskPermissions} from '../lib/taskAccess.js';
import {serverManagerUrl} from '../config/serverManager.js';
import {createObjectStorage} from '../config/objectStorage.js';
import {makeLegacyRuntimeProvider} from './runtimeEvidence/composition.mjs';
// Opt-in only, invoked from the already authenticated Flower Join service.
export async function inspectCurrentLegacyRuntime(scope) {
 const configured=new URL(serverManagerUrl);
 if(!['http:','https:'].includes(configured.protocol)||configured.pathname!=='/'||configured.username||configured.password||configured.search||configured.hash)throw Error('MANAGER_CONFIG_INVALID');
 const baseUrl=configured.href;
 const provider=makeLegacyRuntimeProvider({Task,CampaignRun,TaskRelease,ModelVersion,permissions:taskPermissions,
  s3:createObjectStorage(),bucket:process.env.BUCKET_NAME,baseUrl,secret:process.env.FEDOPS_CONTROL_SECRET,
  managerGet:async(op,key)=>(await axios.get(new URL('/FLSe/'+op+'/'+encodeURIComponent(key),baseUrl).href,{timeout:5000,maxRedirects:0,maxContentLength:65536})).data});
 return provider(scope);
}
