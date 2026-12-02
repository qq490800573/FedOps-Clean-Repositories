// Existing Backend archive validation, synthetic readiness and mock model lookup.
// No API, Mongo connection, Candidate submission, publication or Registry write.
import {test} from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import ModelVersion from '../src/models/model_version.js';
import {inspectReleaseArchive} from '../src/lib/taskReleases.js';
const directory=process.env.H8_FIXTURE_DIR;
for(const name of ['mnisttest','calorietest'])test(name+' exported Source accepted by original archive contract (mock ModelVersion)',{skip:!directory},async()=>{
 const info=JSON.parse(fs.readFileSync(path.join(directory,name+'-test.json'),'utf8'));
 const original=ModelVersion.findOne;let wrong=false;let calls=0;
 ModelVersion.findOne=query=>{
  calls++;assert.equal(String(query._id),info.binding.modelVersionId);assert.equal(String(query.taskId),info.binding.taskId);assert.equal(query.storageBackend,'registry_api');assert.equal(query.status,'ready');
  return {lean:async()=>({checksum:wrong?'0'.repeat(64):info.binding.checkpointSha256,parameterSignatureFingerprint:info.binding.parameterSignatureFingerprint})};
 };
 try{
  const archive=path.join(directory,name+'-offline-candidate.zip');
  const result=await inspectReleaseArchive(archive,info.binding.taskId);
  assert(result.files.some(file=>file.path==='federated_task/task-execution.json'));
  assert(result.files.some(file=>file.path==='federated_task/conversion-probes.npz'));
  if(name==='calorietest')assert(result.files.some(file=>file.path==='federated_task/parameter-contract.json'));
  assert(result.manifest.readiness.testOnly,'Never treat fixture receipt as real Readiness');
  wrong=true;await assert.rejects(()=>inspectReleaseArchive(archive,info.binding.taskId),/model identity or parameter signature/);
  const before=calls;await assert.rejects(()=>inspectReleaseArchive(archive,'f'.repeat(24)),/metadata is invalid/);assert.equal(calls,before);
 }finally{ModelVersion.findOne=original}
});
