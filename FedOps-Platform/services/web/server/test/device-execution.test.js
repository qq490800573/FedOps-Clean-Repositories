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
    permissions: async u => ({isOwner: u?._id === task.ownerId, isParticipant: state.allowed && [participant, other].includes(u?._id)}),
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
test('device report, Owner certification and separate expiring execution grant with atomic audit', async () => {
  const h = fixture(), r = await h.report(); assert.equal(r.status, 'reported'); assert.equal(r.executionAuthorized, false);
  assert.equal(h.manifest.executionAuthorized, false);
  await assert.rejects(h.api.authorize(taskId, user(owner), r.executionId, h.authorizeBody(r)), /NOT_CERTIFIED/);
  const c = await h.api.certify(taskId, user(owner), r.executionId, h.certifyBody(r)); assert.equal(c.executionAuthorized, false);
  const a = await h.api.authorize(taskId, user(owner), r.executionId, h.authorizeBody(r)); assert.equal(a.executionAuthorized, true);
  const checked = await h.api.check(taskId, user(participant), r.executionId, h.checkBody(r)); assert.equal(checked.executionAuthorized, true);
  assert.deepEqual(checked.audit.map(e => e.action), ['reported', 'certified', 'authorized']);
  assert.equal(checked.audit[2].actorId, owner); assert.equal(checked.binding.ownerId, owner);
  assert.equal(checked.binding.participantId, participant); assert.equal(checked.binding.deviceId, deviceId);
});
test('unapproved and uncertified states cannot execute', async () => {const h = fixture(), r = await h.report();
  await assert.rejects(h.api.check(taskId, user(participant), r.executionId, h.checkBody(r)), /NOT_AUTHORIZED/);
  await h.api.certify(taskId, user(owner), r.executionId, h.certifyBody(r));
  await assert.rejects(h.api.check(taskId, user(participant), r.executionId, h.checkBody(r)), /NOT_AUTHORIZED/);});
for (const field of ['parameterRoundtrip', 'forwardBackward', 'optimizerStep', 'nonzeroUpdate', 'optimizerParity']) {
  test(`failed ${field} cannot request certification`, async () => {const h = fixture();h.body.evidence.checks[field] = false;
    await assert.rejects(h.report(), /VERIFICATION_FAILED/);assert.equal(h.rows.size, 0);});
}
for (const [field, value] of [['loss', NaN], ['numExamples', 0], ['tensorCount', 13], ['mappingSha256', hash('0')], ['updatedParametersSha256', hash('6')]]) {
  test(`invalid evidence ${field} rejected`, async () => {const h = fixture();h.body.evidence[field] = value;await assert.rejects(h.report(), /VERIFICATION_FAILED/);});
}
test('participant cannot certify or authorize', async () => {const h = fixture(), r = await h.report();
  await assert.rejects(h.api.certify(taskId, user(participant), r.executionId, h.certifyBody(r)), e => e.status === 403);
  await assert.rejects(h.api.authorize(taskId, user(participant), r.executionId, h.authorizeBody(r)), e => e.status === 403);});
test('cross-account and cross-device reports are refused', async () => {const h = fixture();
  await assert.rejects(h.api.report(taskId, user(other), h.body), /DEVICE_MISMATCH/);
  await assert.rejects(h.api.report(taskId, user(participant), {...h.body, deviceId: 'device-' + hash('0')}), /DEVICE_MISMATCH/);});
test('check rejects cross-account even for Task Owner', async () => {const h = fixture(), r = await h.authorized();
  for (const id of [other, owner]) await assert.rejects(h.api.check(taskId, user(id), r.executionId, h.checkBody(r)), /ACCOUNT_MISMATCH/);});
for (const field of ['deviceId', 'releaseId', 'deliveryReleaseId', 'manifestSha256', 'bindingSha256']) {
  test(`check binds ${field}`, async () => {const h = fixture(), r = await h.authorized();
    await assert.rejects(h.api.check(taskId, user(participant), r.executionId, {...h.checkBody(r), [field]: 'other'}), /SCOPE_MISMATCH/);});
}
test('explicit revoke is audited and cannot be certified or authorized again', async () => {const h = fixture(), r = await h.authorized();
  const revoked = await h.api.revoke(taskId, user(owner), r.executionId, {bindingSha256: r.bindingSha256});
  assert.equal(revoked.status, 'revoked');assert.equal(revoked.executionAuthorized, false);
  await assert.rejects(h.api.check(taskId, user(participant), r.executionId, h.checkBody(r)), /NOT_AUTHORIZED/);
  await assert.rejects(h.api.certify(taskId, user(owner), r.executionId, h.certifyBody(r)), /NOT_REPORTABLE/);
  await assert.rejects(h.api.authorize(taskId, user(owner), r.executionId, h.authorizeBody(r)), /NOT_CERTIFIED/);});
test('expired authorization refused', async () => {const h = fixture(), r = await h.authorized();h.state.time = new Date(h.state.time.getTime() + 3600000);
  await assert.rejects(h.api.check(taskId, user(participant), r.executionId, h.checkBody(r)), /EXPIRED/);});
test('publication, device, participation, download, Owner and installation changes invalidate grants', async () => {
  for (const change of [h => h.task.currentPublishedReleaseId = 'r7', h => h.task.registryStatus = 'withdrawn',
    h => h.device.status = 'revoked', h => h.state.allowed = false, h => h.state.download = false,
    h => h.task.ownerId = other, h => h.device.installationId = 'other-install', h => h.manifest.bindingSha256 = hash('0')]) {
    const h = fixture(), r = await h.authorized();change(h);
    await assert.rejects(h.api.check(taskId, user(participant), r.executionId, h.checkBody(r)));
  }
});
test('revocation still works after download/publication invalidation', async () => {const h = fixture(), r = await h.authorized();
  h.state.download = false;h.task.currentPublishedReleaseId = 'r7';
  assert.equal((await h.api.revoke(taskId, user(owner), r.executionId, {bindingSha256: r.bindingSha256})).status, 'revoked');});
test('revocation during manifest I/O cannot return authorized', async () => {const h = fixture(), r = await h.authorized();
  h.state.afterManifest = () => {h.rows.get(r.executionId).status = 'revoked';};
  await assert.rejects(h.api.check(taskId, user(participant), r.executionId, h.checkBody(r)), /NOT_AUTHORIZED/);});
test('Owner removal during manifest I/O cannot certify', async () => {const h = fixture(), r = await h.report();
  h.state.afterManifest = () => {h.task.ownerId = other;};
  await assert.rejects(h.api.certify(taskId, user(owner), r.executionId, h.certifyBody(r)));});
test('review requires exact evidence/binding and explicit acknowledgement', async () => {const h = fixture(), r = await h.report();
  await assert.rejects(h.api.certify(taskId, user(owner), r.executionId, {...h.certifyBody(r), evidenceSha256: hash('0')}), /REVIEW_REQUIRED/);
  await assert.rejects(h.api.certify(taskId, user(owner), r.executionId, {...h.certifyBody(r), acknowledgeDeviceReportedEvidence: false}), /REVIEW_REQUIRED/);});
test('anonymous report is rejected', async () => {const h = fixture();
  await assert.rejects(h.api.report(taskId, null, h.body), e => e.status === 401);
});
test('participant listing does not disclose other devices/accounts; Owner listing includes all requests', async () => {
  const h = fixture(); await h.report();
  assert.equal((await h.api.list(taskId, user(participant))).items.length, 1);
  assert.equal((await h.api.list(taskId, user(other))).items.length, 0);
  assert.equal((await h.api.list(taskId, user(owner))).items.length, 1);
});

test('expired same-evidence resubmission opens one persistent Owner review and requires both approvals again', async () => {
  const h = fixture(), old = await h.authorized();
  h.state.time = new Date(h.state.time.getTime() + 3600000);
  const r = await h.report();
  assert.equal(r.executionId, old.executionId);
  assert.equal(r.status, 'reported'); assert.equal(r.executionAuthorized, false);
  assert.equal(r.deviceCertification, 'not-certified'); assert.equal(r.expiresAt, null);
  assert.equal(r.evidenceTrust, 'device-reported');
  assert.equal(r.audit[3].reason, 'expired-authorization-resubmitted');
  assert.equal((await h.api.list(taskId, user(owner))).items[0].status, 'reported');
  assert.equal((await h.report()).revision, r.revision); assert.equal(h.rows.size, 1);
  await assert.rejects(h.api.authorize(taskId, user(owner), r.executionId, h.authorizeBody(r)), /NOT_CERTIFIED/);
  await assert.rejects(h.api.check(taskId, user(participant), r.executionId, h.checkBody(r)), /NOT_AUTHORIZED/);
  await h.api.certify(taskId, user(owner), r.executionId, h.certifyBody(r));
  await h.api.authorize(taskId, user(owner), r.executionId, h.authorizeBody(r));
  assert.equal((await h.api.check(taskId, user(participant), r.executionId, h.checkBody(r))).executionAuthorized, true);
});
test('different evidence is visible beside expired grant and cannot inherit it', async () => {
  const h = fixture(), old = await h.authorized();
  h.state.time = new Date(h.state.time.getTime() + 3600000); h.body.evidence.logSha256 = hash('9');
  const r = await h.report(), items = (await h.api.list(taskId, user(owner))).items;
  assert.notEqual(r.executionId, old.executionId); assert.equal(items.length, 2);
  assert.equal(items.find(x => x.executionId === old.executionId).executionAuthorized, false);
  assert.equal(r.status, 'reported'); assert.equal(r.executionAuthorized, false);
});
test('changed installation binding cannot inherit old certification', async () => {
  const h = fixture(), old = await h.authorized(); h.device.installationId = 'installation-2';
  const r = await h.report(); assert.notEqual(r.bindingSha256, old.bindingSha256);
  assert.equal(r.status, 'reported'); assert.equal(r.executionAuthorized, false);
  const items = (await h.api.list(taskId, user(owner))).items;
  assert.equal(items.find(x => x.executionId === old.executionId).scopeValid, false);
});
test('live grant duplicate is idempotent; revoked evidence never reopens implicitly', async () => {
  const h = fixture(), r = await h.authorized(); assert.equal((await h.report()).revision, r.revision);
  await h.api.revoke(taskId, user(owner), r.executionId, {bindingSha256:r.bindingSha256});
  assert.equal((await h.report()).status, 'revoked');
});
test('new publication and removed Owner cannot review an old scope', async () => {
  const h = fixture(), r = await h.report(); h.task.currentPublishedReleaseId = 'r7';
  await assert.rejects(h.api.certify(taskId, user(owner), r.executionId, h.certifyBody(r)), /INSTALLATION_MISMATCH/);
  h.task.currentPublishedReleaseId = 'r6'; h.task.ownerId = other;
  await assert.rejects(h.api.certify(taskId, user(owner), r.executionId, h.certifyBody(r)), e => e.status === 403);
});

test('concurrent expired resubmissions produce one review event', async () => {
 const h=fixture(); await h.authorized(); h.state.time=new Date(h.state.time.getTime()+3600000);
 const rows=await Promise.all([h.report(),h.report()]);
 assert.equal(rows[0].executionId,rows[1].executionId); assert.equal(h.rows.size,1);
 assert.equal([...h.rows.values()][0].audit.length,4);
});
test('persistent-store create failure cannot return a successful submission', async () => {
 const h=fixture({findOne:async()=>null,create:async()=>{throw Error('storage unavailable');}});
 await assert.rejects(h.report(),/storage unavailable/);
});
test('separate device identity cannot inherit a grant', async () => {
 const h=fixture(), old=await h.authorized();h.device._id='device-'+hash('9');h.body.deviceId=h.device._id;
 const r=await h.report();assert.notEqual(r.executionId,old.executionId);assert.equal(r.executionAuthorized,false);
 assert.equal((await h.api.list(taskId,user(owner))).items.length,2);
});
if (process.env.EXECUTION_TEST_MONGO_URI) test('Mongo persistence survives service reconstruction and reconnect', async () => {
 const mongoose=(await import('mongoose')).default;
 const Model=(await import('../src/models/device_execution.js')).default;
 await mongoose.connect(process.env.EXECUTION_TEST_MONGO_URI);
 try {
  const h=fixture(Model), r=await h.report();
  await mongoose.disconnect(); await mongoose.connect(process.env.EXECUTION_TEST_MONGO_URI);
  const restarted=fixture(Model);const items=(await restarted.api.list(taskId,user(owner))).items;
  assert.equal(items.length,1);assert.equal(items[0].executionId,r.executionId);
  assert.equal(items[0].status,'reported');assert.equal(items[0].executionAuthorized,false);
  await restarted.api.certify(taskId,user(owner),r.executionId,restarted.certifyBody(r));
  await restarted.api.authorize(taskId,user(owner),r.executionId,restarted.authorizeBody(r));
  assert.equal((await restarted.api.check(taskId,user(participant),r.executionId,restarted.checkBody(r))).executionAuthorized,true);
 } finally {await mongoose.disconnect();}
});
test('generic execution accepts exact dynamic contracts for 6, 8 and legacy 14 tensors',async()=>{for(const count of [6,8,14]){const h=fixture();h.manifest.deviceBundle.modelContract.parameters=Array(count).fill({});h.body.evidence.tensorCount=count;const reported=await h.report();assert.equal(reported.status,'reported');assert.equal(reported.executionAuthorized,false);h.body.evidence.tensorCount=count+1;await assert.rejects(h.report(),/VERIFICATION_FAILED/);}});
test('new Access reference is server-derived while historical execution identities remain valid',async()=>{const h=fixture();h.manifest.requestId='download-'+hash('a');const row=await h.report();assert.equal(row.binding.modelAccessRequestId,h.manifest.requestId);const legacy=fixture();const old=await legacy.authorized();legacy.manifest.requestId='download-'+hash('b');assert.equal((await legacy.api.check(taskId,user(participant),old.executionId,legacy.checkBody(old))).executionAuthorized,true);});

test('persisted installed proof accepts idempotent pending evidence without live download or Presence; never authorizes execution',async()=>{
 const h=fixture(undefined,true);h.state.download=false;h.device.installedArtifact=null;
 const r=await h.report();assert.equal(r.status,'reported');assert.equal(r.executionAuthorized,false);
 assert.equal((await h.report()).executionId,r.executionId);assert.equal(h.rows.size,1);
 const listed=await h.api.list(taskId,user(owner));assert.equal(listed.items[0].scopeValid,true);
 await assert.rejects(h.api.check(taskId,user(participant),r.executionId,h.checkBody(r)),/NOT_AUTHORIZED/);
 h.device.installedArtifact={deliveryReleaseId:'wrong',manifestSha256:h.manifest.manifestSha256};await assert.rejects(h.report(),/INSTALLATION_MISMATCH/);
 h.device.installedArtifact=null;h.device.status='revoked';await assert.rejects(h.report());
});
