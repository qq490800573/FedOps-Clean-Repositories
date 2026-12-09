import {deviceDownloadRequests} from '../../services/deviceDownloadRequests.js';
import {readDeviceSnapshotEvidence} from "../../services/deviceSnapshotEvidence.js";

export function makeDeviceDownloadRequestsController(service=deviceDownloadRequests){
 const wrap=fn=>async c=>{c.set('Cache-Control','private, no-store');c.set('X-Content-Type-Options','nosniff');try{c.body=await fn(c);}catch(e){c.status=e.status||503;c.body={code:/^(DOWNLOAD|DELIVERY|ARTIFACT|ACCESS)_[A-Z_]+$/.test(e.message)?e.message:'DOWNLOAD_REQUEST_FAILED'};}};
 const device=c=>c.get('X-FedOps-Device-ID');
 const deny=()=>{throw Object.assign(Error('DOWNLOAD_DEVICE_SCOPE_MISMATCH'),{status:403});};
 return {list:wrap(c=>{if(c.query.deviceId!==device(c))deny();return service.list(c.params.taskId,c.state.user,device(c),c.query.releaseId);}),
 request:wrap(c=>{if(c.request.body?.deviceId!==device(c))deny();return service.request(c.params.taskId,c.state.user,c.request.body);}),
 manifest:wrap(c=>service.manifest(c.params.taskId,c.state.user,c.params.requestId,device(c))),
 progress:wrap(c=>service.progress(c.params.taskId,c.state.user,c.params.requestId,c.request.body,device(c))),
 installed:wrap(c=>service.installed(c.params.taskId,c.state.user,c.params.requestId,c.request.body,device(c))),
 readiness:wrap(async c=>{
  const receipt=await service.readiness(c.params.taskId,c.state.user,c.params.requestId,device(c));
  if(c.query.snapshotSha256===undefined && c.query.datasetId===undefined)return receipt;
  const binding=receipt.binding;
  if(receipt.localExecutionAllowed!==true || receipt.deviceId!==device(c) ||
      receipt.accountId!==String(c.state.user._id) || receipt.taskId!==c.params.taskId ||
      !receipt.installedVerification?.manifestSha256)return receipt;
  const expected={taskId:receipt.taskId,releaseId:binding.releaseId,artifactSetId:binding.artifactSetId,
    installationManifestSha256:receipt.installedVerification.manifestSha256,snapshotSha256:c.query.snapshotSha256};
  return {...receipt,dataEvidence:await readDeviceSnapshotEvidence({
    store:process.env.FEDOPS_DEVICE_DATA_EVIDENCE_STORE,expected,datasetId:c.query.datasetId})};
 })};
}
export const deviceDownloadRequestsController=makeDeviceDownloadRequestsController();
