import test from 'node:test';
import assert from 'node:assert/strict';
import axios from 'axios';
import Task from '../src/models/task.js';
import TaskRelease from '../src/models/task_release.js';
import ModelVersion from '../src/models/model_version.js';
import CampaignRun from '../src/models/campaign_run.js';
import {readParticipationManifest} from '../src/api/taskReleases/taskReleases.ctrl.js';
import {buildDefaultTaskRuntimeContract} from '../src/lib/taskRuntimeContract.js';

test('read-only participation never completes a Campaign; default Python Main behavior remains',async t=>{
 const saved={...process.env};t.after(()=>{for(const key of Object.keys(process.env))if(!(key in saved))delete process.env[key];Object.assign(process.env,saved);});
 Object.assign(process.env,{FL_AGGREGATION_PUBLIC_HOST:'relay.example.test',FL_SERVER_MANAGER_PUBLIC_URL:'http://manager.example.test',FL_CLIENT_PERFORMANCE_PUBLIC_URL:'http://performance.example.test'});
 let row,writes=0;
 t.mock.method(Task,'findById',async()=>row.task);
 t.mock.method(TaskRelease,'findOne',()=>({lean:async()=>row.release}));
 t.mock.method(ModelVersion,'findOne',()=>({lean:async()=>row.model}));
 t.mock.method(CampaignRun,'findOne',()=>({lean:async()=>structuredClone(row.run)}));
 t.mock.method(CampaignRun,'updateOne',async()=>{writes++;return {matchedCount:1};});
 t.mock.method(axios,'get',async url=>({data:url.includes('getConnectionInfo')?{external_ip:'relay.example.test',port:31786}:url.includes('CheckServerReady')?{ready:false}:{fl_server_info:{campaign_run_id:row.run.runId,campaign_ended_at:'2026-11-01T00:00:00Z',campaign_status:'completed',ready:false}}}));
 for(const id of ['a','c']) {
  const taskId=id.repeat(24),modelId='b'.repeat(24),releaseId='historical-release-'+id;
  row={task:{_id:taskId,ownerId:'owner',runtimeKey:'runtime-'+id,registryStatus:'published',currentPublishedReleaseId:'new-release-'+id,currentCampaignRunId:'run-'+id,runtimeContract:buildDefaultTaskRuntimeContract({version:'0.19.1'})},release:{releaseId,status:'deprecated',modelVersionId:modelId},model:{_id:modelId,checksum:'1'.repeat(64)},run:{runId:'run-'+id,releaseId,status:'running',contractVersion:'main-python-legacy'}};
  const ctx={query:{observationOnly:'true'},params:{taskId},state:{user:{_id:'owner'}},throw:(status,message)=>{throw Error(status+':'+message);}};
  const before=writes;await readParticipationManifest(ctx);
  assert.equal(writes,before);assert.equal(ctx.body.release.releaseId,releaseId);assert.equal(ctx.body.campaignRun.status,'running');
  ctx.query={};await readParticipationManifest(ctx);assert.equal(writes,before+1);assert.equal(ctx.body.campaignRun.status,'completed');
  delete process.env.FL_CLIENT_PERFORMANCE_PUBLIC_URL;
  ctx.query={observationOnly:'true'};await readParticipationManifest(ctx);
  assert.equal(ctx.body.server.clientConfigurationError,'FL_CLIENT_CONFIGURATION_UNAVAILABLE');assert.equal(ctx.body.server.ready,false);assert.equal(ctx.body.server.port,null);
  ctx.query={};await assert.rejects(readParticipationManifest(ctx),/FL_CLIENT_PERFORMANCE_PUBLIC_URL/);
  process.env.FL_CLIENT_PERFORMANCE_PUBLIC_URL='http://performance.example.test';
 }
});
