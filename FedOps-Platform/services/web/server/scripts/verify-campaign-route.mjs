import mongoose from 'mongoose';
import {readFileSync} from 'node:fs';
import Task from '../src/models/task.js';
import {observeCurrentFixedFlowerRoute} from '../src/services/fixedFlowerPinAuthority.mjs';
import {fixedGatewayPolicy} from '../src/services/standardRouteVerification.mjs';

try {
  const {taskId,runtime,pin}=JSON.parse(readFileSync(0,'utf8'));
  await mongoose.connect(process.env.MONGO_URI,{autoIndex:false,autoCreate:false,serverSelectionTimeoutMS:3000});
  const binding={runtimeKey:runtime.runtimeKey,campaignRunId:runtime.campaignRunId,releaseId:runtime.releaseId};
  if (!await Task.exists({_id:taskId,runtimeKey:runtime.runtimeKey,currentCampaignRunId:runtime.campaignRunId,currentPublishedReleaseId:runtime.releaseId}))
    throw Error('scope');
  const live=await observeCurrentFixedFlowerRoute(binding);
  if (Object.keys(live.runtime).length!==Object.keys(runtime).length ||
      Object.entries(live.runtime).some(([key,value])=>runtime[key]!==value)) throw Error('worker');
  if (pin) await fixedGatewayPolicy(pin).verifyGateway({host:pin.host,runtime:live.runtime});
  console.log('VERIFIED');
} catch {process.exitCode=1;} finally {await mongoose.disconnect();}
