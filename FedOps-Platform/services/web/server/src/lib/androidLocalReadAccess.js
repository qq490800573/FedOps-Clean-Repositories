export function androidReadPermissions(permissions,user,serverId=process.env.FEDOPS_SOURCE_SERVER_ID) {
  if(!user?._id) throw Object.assign(new Error('DEVICE_LOGIN_REQUIRED'),{status:401});
  if(permissions?.canDownloadModels!==true || !(permissions?.isOwner===true || permissions?.isParticipant===true))
    throw Object.assign(new Error('DEVICE_PARTICIPATION_REQUIRED'),{status:403});
  if(typeof serverId!=='string'||!serverId.trim())throw Object.assign(new Error('DEVICE_SERVER_UNCONFIGURED'),{status:503});
  return {...permissions,subjectUserId:String(user._id),serverId};
}
export function androidReadableRelease(release) {
  return Boolean(release && ['published','deprecated'].includes(release.status) && !release.withdrawnAt &&
    release.publishedAt && Number.isFinite(new Date(release.publishedAt).getTime()));
}
