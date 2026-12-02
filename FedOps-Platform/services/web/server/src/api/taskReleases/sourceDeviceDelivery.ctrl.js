import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { sourceDeviceDelivery } from '../../services/sourceDeviceDelivery.js';
import { sha256File } from '../../lib/platformArtifactRegistry.js';

export function makeSourceDeviceDeliveryController(service=sourceDeviceDelivery) {
  const wrap=handler=>async ctx=>{
    ctx.set('Cache-Control','private, no-store');ctx.set('X-Content-Type-Options','nosniff');
    try {await handler(ctx);}
    catch(error){ctx.status=error.status || 503;ctx.body={code:/^(DELIVERY|ARTIFACT)_[A-Z_]+$/.test(error.message)?error.message:'DELIVERY_REQUEST_FAILED'};}
  };
  return {
    list:wrap(async ctx=>{ctx.body=await service.list(ctx.params.taskId,ctx.state.user,ctx.get('X-FedOps-Device-ID'));}),
    manifest:wrap(async ctx=>{ctx.body=await service.manifest(ctx.params.taskId,ctx.state.user,ctx.params.deliveryReleaseId,ctx.get('X-FedOps-Device-ID'));}),
    download:wrap(async ctx=>{
      const dir=fs.mkdtempSync(path.join(os.tmpdir(),'fedops-participant-delivery-'));
      try {
        const destination=path.join(dir,'verified');
        const file=await service.download(ctx.params.taskId,ctx.state.user,ctx.params.deliveryReleaseId,ctx.params.fileId,ctx.get('X-FedOps-Delivery-Manifest-SHA256'),destination,ctx.get('X-FedOps-Device-ID'));
        const actual=await sha256File(destination,file.size);
        if(actual.size!==file.size || actual.sha256!==file.sha256)throw Object.assign(new Error('DELIVERY_DOWNLOAD_INTEGRITY_MISMATCH'),{status:409});
        ctx.type='application/octet-stream';ctx.length=file.size;ctx.set('X-Content-SHA256',file.sha256);ctx.set('X-FedOps-SHA256',file.sha256);
        const stream=fs.createReadStream(destination);
        stream.once('close',()=>fs.rmSync(dir,{recursive:true,force:true}));
        stream.once('error',()=>fs.rmSync(dir,{recursive:true,force:true}));
        ctx.res.once('close',()=>stream.destroy());ctx.body=stream;
      }catch(error){fs.rmSync(dir,{recursive:true,force:true});throw error;}
    }),
  };
}
export const sourceDeviceDeliveryController=makeSourceDeviceDeliveryController();
