import Task from '../models/task.js';
import DeviceRegistration from '../models/device_registration.js';
import {taskPermissions} from './taskAccess.js';
import {findRegisteredDevice} from '../services/deviceIdentity.js';
const reject=(ctx,status,code)=>{ctx.status=status;ctx.body={code};return null;};

export async function authorizeRealtimeTask(ctx,{producer=false}={}) {
  const user=ctx.state.user;
  if(!user?._id)return reject(ctx,401,'AUTH_SESSION_REQUIRED');
  if(Number.isFinite(ctx.state.authenticationExpiresAt) && ctx.state.authenticationExpiresAt<=Date.now()/1000)
    return reject(ctx,401,'AUTH_SESSION_EXPIRED');
  const key=String(ctx.params.taskId||'');
  if(!key || key.length>256 || /[\x00-\x20/\\?#]/.test(key))return reject(ctx,404,'REALTIME_TASK_NOT_FOUND');
  let task;
  if(/^[a-f0-9]{24}$/i.test(key))task=await Task.findById(key);
  else {
    const candidates=await Task.find({$or:[{runtimeKey:key},{title:key}]}).limit(2);
    if(candidates.length>1)return reject(ctx,409,'REALTIME_TASK_IDENTITY_AMBIGUOUS');
    task=candidates[0];
  }
  if(!task)return reject(ctx,404,'REALTIME_TASK_NOT_FOUND');
  const permissions=await taskPermissions(user,task);
  if(!(permissions.isOwner||permissions.isParticipant||permissions.isAdmin))return reject(ctx,403,'REALTIME_TASK_ACCESS_DENIED');
  if(producer && !permissions.isOwner && !permissions.isAdmin) {
    const authority=process.env.FEDOPS_SOURCE_SERVER_ID;
    if(!authority)return reject(ctx,503,'REALTIME_SERVER_AUTHORITY_UNAVAILABLE');
    const deviceId=ctx.get('X-FedOps-Device-ID');
    if(!/^device-[a-f0-9]{64}$/.test(deviceId)||!await findRegisteredDevice(DeviceRegistration,
      {deviceId,taskId:task._id,accountId:user._id,serverId:authority}))
      return reject(ctx,403,'REALTIME_REGISTERED_PRODUCER_REQUIRED');
  }
  return {task,permissions};
}
