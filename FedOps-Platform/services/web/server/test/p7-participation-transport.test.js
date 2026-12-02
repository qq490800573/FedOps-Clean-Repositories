import test from 'node:test';
import assert from 'node:assert/strict';
import axios from 'axios';
import Task from '../src/models/task.js';
import TaskRelease from '../src/models/task_release.js';
import ModelVersion from '../src/models/model_version.js';
import {readParticipationManifest} from '../src/api/taskReleases/taskReleases.ctrl.js';
import {buildDefaultTaskRuntimeContract} from '../src/lib/taskRuntimeContract.js';

test('two native Python manifests keep actual Service identity but never claim client transport Ready',async t=>{
 const saved={...process.env};t.after(()=>{for(const key of Object.keys(process.env))if(!(key in saved))delete process.env[key];Object.assign(process.env,saved);});
 Object.assign(process.env,{FEDOPS_FL_NETWORK_MODE:'native-k8s',FEDOPS_FL_CLIENT_SCOPE:'h4-internal',FL_SERVER_MANAGER_PUBLIC_URL:'http://manager.example.test',FL_CLIENT_PERFORMANCE_PUBLIC_URL:'http://performance.example.test',FL_AGGREGATION_PUBLIC_HOST:'obsolete.example.test'});
 let row,missing=false;
 t.mock.method(Task,'findById',async()=>row.task);
 t.mock.method(TaskRelease,'findOne',()=>({lean:async()=>row.release}));
 t.mock.method(ModelVersion,'findOne',()=>({lean:async()=>row.model}));
 t.mock.method(axios,'get',async url=>{
  if(url.includes('getConnectionInfo')){
   if(missing)throw Error('discovery unavailable');
   return {data:{external_ip:'relay.example.test',port:row.port,node_port:row.port,service_name:row.service,service_uid:row.uid,network_scope:'h4-internal',network_state:'endpoint-ready',endpoint_ready:true}};
  }
  return {data:url.includes('CheckServerReady')?{ready:true}:{fl_server_info:null}};
 });
 for(const [id,port] of [['a',30001],['c',30002]]){
  row={task:{_id:id.repeat(24),ownerId:'owner',runtimeKey:'task-'+id,registryStatus:'published',currentPublishedReleaseId:'release-'+id,runtimeContract:buildDefaultTaskRuntimeContract({version:'0.19.1'})},release:{releaseId:'release-'+id,status:'published',modelVersionId:'b'.repeat(24)},model:{_id:'b'.repeat(24),checksum:'1'.repeat(64)},port,service:'service-'+id,uid:'uid-'+id};
  const ctx={query:{clientRuntime:'python'},params:{taskId:row.task._id},state:{user:{_id:'owner'}},throw:(code,message)=>{throw Error(code+':'+message);}};
  await readParticipationManifest(ctx);
  assert.equal(ctx.body.server.aggregationServer,'relay.example.test:'+port);
  assert.equal(ctx.body.server.serviceUid,row.uid);assert.equal(ctx.body.server.nodePort,port);
  assert.equal(ctx.body.server.applicationReady,true);assert.equal(ctx.body.server.ready,false);
  assert.equal(ctx.body.server.transportPrepared,false);
  missing=true;await readParticipationManifest(ctx);
  assert.equal(ctx.body.server.aggregationServer,null);assert.equal(ctx.body.server.ready,false);
  assert.equal(ctx.body.server.transportError,'MANAGER_CONNECTION_UNAVAILABLE');missing=false;
  ctx.query={};await readParticipationManifest(ctx);assert.equal(ctx.body.server.ready,true);
  assert.equal('applicationReady' in ctx.body.server,false); // Existing Android/default response unchanged.
 }
});
