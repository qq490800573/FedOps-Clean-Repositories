import crypto from 'node:crypto';
const hash=tuple=>'device-'+crypto.createHash('sha256').update(JSON.stringify(tuple)).digest('hex');
export const globalDeviceId=(server,account,installation)=>hash([server,String(account),installation]);
export const legacyDeviceId=(server,task,account,installation)=>hash([server,String(task),String(account),installation]);
export const isGlobalDevice=row=>row?.registrationScope==='global-v1';
export const deviceTaskAllowed=(row,task)=>row&&(isGlobalDevice(row)||String(row.taskId)===String(task))&&!(row.revokedTasks||[]).some(id=>String(id)===String(task));
// Legacy aliases identify the same registered installation, never another account/server or Task grant.
export async function findRegisteredDevice(devices,{deviceId,taskId,accountId,serverId}) {
 const query={accountId,status:'registered',...(serverId?{serverId}:{})};
 let row=await devices.findOne({_id:deviceId,...query});
 if(!row&&typeof devices.find==='function'){const rows=await devices.find(query);row=rows.find(r=>isGlobalDevice(r)&&legacyDeviceId(r.serverId,taskId,accountId,r.installationId)===deviceId);}
 if(!deviceTaskAllowed(row,taskId))return null;
 return row._id===deviceId?row:{...(row.toObject?row.toObject():row),_id:deviceId,registrationId:row._id};
}

export const deviceInstallationForTask=(row,taskId)=>isGlobalDevice(row)?row?.installedArtifacts?.[String(taskId)]:row?.installedArtifact;
