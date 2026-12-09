import {devicePresence} from '../../services/devicePresence.js';
const publicDeliveryCodes = new Set([
  'DELIVERY_DEVICE_GRANT_REQUIRED',
  'DELIVERY_INSTALLATION_RECEIPT_INVALID',
  'DELIVERY_ACCOUNT_MANIFEST_MISMATCH',
  'ARTIFACT_SOURCE_AUTHORITY_UNAVAILABLE',
]);
export function makeDevicePresenceController(service=devicePresence) {
  const wrap=action=>async ctx=>{ctx.set('Cache-Control','private, no-store');try{ctx.body=await action(ctx);}
    catch(error){ctx.status=error.status||409;ctx.body={code:(/^DEVICE_[A-Z_]+$/.test(error.message)||publicDeliveryCodes.has(error.message))?error.message:'DEVICE_REQUEST_REJECTED'};}};
  return {list:wrap(c=>service.list(c.params.taskId,c.state.user)),register:wrap(c=>service.register(c.params.taskId,c.state.user,c.request.body)),
    presence:wrap(c=>service.presence(c.params.taskId,c.state.user,c.request.body,c.params.deviceId)),
    revoke:wrap(c=>service.revoke(c.params.taskId,c.state.user,c.params.deviceId))};
}
export const devicePresenceController=makeDevicePresenceController();
