import test from 'node:test';
import assert from 'node:assert/strict';
import {makeDeviceExecution, manifestDigest} from '../src/services/deviceExecutionCore.js';
const owner = 'a'.repeat(24), participant = 'b'.repeat(24), other = 'c'.repeat(24), taskId = 'd'.repeat(24);
const hash = char => char.repeat(64), deviceId = 'device-' + hash('1'), deliveryReleaseId = 'device-' + hash('2');
const user = _id => ({_id}), clone = x => x == null ? x : structuredClone(x);
function fixture(executionsOverride, installedProof = false) {
  const rows = new Map(), task = {_id: taskId, ownerId: owner, registryStatus: 'published', currentPublishedReleaseId: 'r6'};
  const state = {allowed: true, download: true, time: new Date('2026-10-25T00:00:00Z'), afterManifest: () => {}};
  const manifest = {serverId: 'local', recipientAccountId: participant, taskId, releaseId: 'r6',
    deliveryReleaseId, bindingSha256: hash('2'), artifactSetId: 'source-r6', artifactSetManifestSha256: hash('3'),
    manifestSha256: hash('4'), executionAuthorized: false, deviceCertification: 'not-certified',
    runtimeProfile: {id: 'onnxruntime-training-cpu', version: '1.19.2+fedops.1'},
    deviceBundle: {modelContract: {parameters: Array(14).fill({})}, files: [{path: 'contracts/training_parameter_mapping.json', sha256: hash('5')}]}};
  const device = {_id: deviceId, taskId, accountId: participant, installationId: 'installation-1', serverId: 'local',
    status: 'registered', installedArtifact: {deliveryReleaseId, manifestSha256: manifest.manifestSha256}};
  const matches = (r, q) => Object.entries(q).every(([k, v]) => String(r[k]) === String(v));
  const store = {find: async q => clone([...rows.values()].filter(r => matches(r, q))),
    findOne: async q => clone([...rows.values()].find(r => matches(r, q))),
    create: async row => {if (rows.has(row._id)) throw Object.assign(Error(), {code: 11000}); rows.set(row._id, clone(row)); return clone(row);},
    findOneAndUpdate: async (q, u) => {const r = [...rows.values()].find(r => matches(r, q)); if (!r) return null;
      Object.assign(r, u.$set); r.revision += u.$inc.revision; r.audit.push(clone(u.$push.audit)); return clone(r);}};
  const api = makeDeviceExecution({tasks: {findById: async id => id === taskId ? clone(task) : null},
    devices: {findOne: async q => matches(device, q) ? clone(device) : null}, executions: executionsOverride || store,
    permissions: async u => ({isOwner: u?._id === task.ownerId, isParticipant: state.allowed && [participant, other].includes(u?._id), canDevelop: state.allowed && [owner,participant,other].includes(u?._id)}),
    delivery: {...(installedProof ? {installedManifest: async (_t,u,id,_device,sha) => {if(!state.allowed||device.status!=='registered'||u._id!==participant||id!==deliveryReleaseId||sha!==manifest.manifestSha256)throw Error('installation rejected');return {manifest:clone(manifest),installationVerified:true};}} : {}), manifest: async (_t, u, id) => {if (!state.download || u._id !== participant || id !== deliveryReleaseId) throw Error('download revoked');
      state.afterManifest(); return clone(manifest);}}, now: () => state.time});
  const evidence = {schemaVersion: '1.0.0', runtimeProfile: manifest.runtimeProfile,
    checks: {parameterRoundtrip: true, forwardBackward: true, optimizerStep: true, nonzeroUpdate: true, optimizerParity: true},
    tensorCount: 14, numExamples: 32, loss: 0.5, inputParametersSha256: hash('6'), updatedParametersSha256: hash('7'),
    mappingSha256: hash('5'), logSha256: hash('8')};
  const body = {deviceId, deliveryReleaseId, manifestSha256: manifest.manifestSha256, evidence};
  const report = () => api.report(taskId, user(participant), body);
  const certifyBody = row => ({bindingSha256: row.bindingSha256, evidenceSha256: row.evidenceSha256, acknowledgeDeviceReportedEvidence: true});
  const authorizeBody = row => ({bindingSha256: row.bindingSha256, evidenceSha256: row.evidenceSha256, acknowledgeExecution: true, durationSeconds: 3600});
  const checkBody = row => ({deviceId, deliveryReleaseId, releaseId: 'r6', bindingSha256: row.bindingSha256, manifestSha256: manifest.manifestSha256});
  async function authorized() {let row = await report(); row = await api.certify(taskId, user(owner), row.executionId, certifyBody(row));
    return api.authorize(taskId, user(owner), row.executionId, authorizeBody(row));}
  return {api, rows, state, task, manifest, device, body, report, certifyBody, authorizeBody, checkBody, authorized};
}
test('Task-authorized device evidence gets a real scoped credential without fake Owner certification',async()=>{
 const h=fixture();const r=await h.report();assert.equal(r.status,'authorized');assert.equal(r.executionAuthorized,true);assert.equal(r.deviceCertification,'server-validated-device-evidence');assert.ok(r.audit.some(e=>e.action==='task-authorized-execution'));assert.ok(!r.audit.some(e=>e.action==='certified'));await h.api.check(taskId,user(participant),r.executionId,h.checkBody(r));
});
test('Task revocation, wrong account/device and bad evidence do not produce new execution credentials',async()=>{
 for(const mode of ['revoked','account','device','evidence']){
  const h=fixture();if(mode==='revoked')h.state.allowed=false;
  if(mode==='device')h.body.deviceId='device-'+hash('f');if(mode==='evidence')h.body.evidence.checks.optimizerParity=false;
  await assert.rejects(h.api.report(taskId,user(mode==='account'?other:participant),h.body));
 }
});
