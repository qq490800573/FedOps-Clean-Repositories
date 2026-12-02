import assert from 'node:assert/strict';
import test, { after } from 'node:test';
import { writeFileSync } from 'node:fs';
import { Readable } from 'node:stream';
import { createHash } from 'node:crypto';
import Task from '../src/models/task.js';
import Release from '../src/models/task_release.js';
import Model from '../src/models/model_version.js';
import Member from '../src/models/task_participant.js';
import { candidateReleaseResponse, makeReleaseCandidateUpload } from '../src/api/taskReleases/taskReleases.ctrl.js';
const hash = v => createHash('sha256').update(v).digest('hex');
const id = 'a'.repeat(24), owner = 'b'.repeat(24), modelId = 'c'.repeat(24);
function fixture(t, options = {}) {
  const originals = [Task.findById, Task.updateOne, Release.findOne, Release.create, Model.findById, Member.exists];
  const task = { _id: id, ownerId: owner, registryStatus: 'draft', ...options.task };
  const rows = [], puts = [], deletes = [], updates = [];
  let creates = 0;
  const model = { _id: modelId, checksum: 'e'.repeat(64), status: 'ready' };
  const doc = (extra = {}) => ({ _id: 'd'.repeat(24), releaseId: 'release-r2', taskId: id, revision: 2,
    bundleSha256: hash('payload'), manifestSha256: 'f'.repeat(64), sourceFingerprint: '1'.repeat(64),
    modelVersionId: modelId, files: [], readiness: { ok: true }, status: 'ready', ...extra,
    async save() { if (options.save) await options.save(this); },
    async deleteOne() { rows.splice(rows.indexOf(this), 1); } });
  Task.findById = async () => { if (options.authorityFailure && rows.some(r => r.status === 'ready')) throw Error('private database detail'); return { ...task }; };
  Task.updateOne = async (q, u) => { updates.push([q, u]); return { modifiedCount: 1 }; };
  Member.exists = async q => options.developer === true && String(q.taskId) === id;
  Model.findById = () => ({ lean: async () => model });
  Release.findOne = q => {
    const selected = () => rows.find(r => String(r.taskId) === String(q.taskId) &&
      (!q.releaseId || q.releaseId === r.releaseId) && (!q.bundleSha256 || q.bundleSha256 === r.bundleSha256)) || null;
    return { then(resolve, reject) { return Promise.resolve(options.missingReadback?.(q) ? null : selected()).then(resolve, reject); },
      sort() { return { lean: async () => rows.filter(r => r.taskId === q.taskId).sort((a, b) => b.revision - a.revision)[0] || null }; } };
  };
  Release.create = async input => {
    creates++;
    if (options.create) return options.create(input, { rows, doc, creates });
    if (rows.some(r => r.taskId === input.taskId && (r.revision === input.revision || r.bundleSha256 === input.bundleSha256)))
      throw Object.assign(Error('duplicate'), { code: 11000 });
    const r = doc(input); rows.push(r); return r;
  };
  t.after(() => { [Task.findById, Task.updateOne, Release.findOne, Release.create, Model.findById, Member.exists] = originals; });
  const inspectArchive = async () => ({ manifest: { baseline: { version: 'generic' }, sourceFingerprint: '1'.repeat(64), readiness: { ok: true } },
    manifestSha256: 'f'.repeat(64), files: [], modelVersion: model });
  const io = { inspectArchive, putFile: async args => { puts.push(args); if (options.put) await options.put(args); },
    readBack: async () => { if (options.readBack) await options.readBack(); },
    removeFile: async args => { deletes.push(args); if (options.remove) await options.remove(); } };
  const run = async (payload = 'payload', actor = { _id: owner }) => {
    const ctx = { state: { user: actor }, params: { taskId: id }, request: { type: 'application/octet-stream' },
      req: Readable.from([Buffer.from(payload)]), get: () => hash(payload), throw(status, message) { throw Object.assign(Error(message), { status }); } };
    await makeReleaseCandidateUpload(io)(ctx); return ctx;
  };
  return { task, rows, doc, run, puts, deletes, updates, get creates() { return creates; } };
}
for (const label of ['Generic', 'MNIST', 'Calorie', 'ECG']) {
  test(`${label}: duplicate bytes reuse Ready without task-name rules`, async t => {
    const f = fixture(t); f.rows.push(f.doc());
    const c = await f.run(); assert.equal(c.status, 200); assert.equal(c.body.candidateSubmission.outcome, 'REUSED_READY');
    assert.equal(c.body.candidateSubmission.currentPublished.availability, 'NONE'); assert.equal(f.puts.length, 0);
  });
}
test('new Generic Candidate preserves legacy fields and creates Ready with exclusive Registry name', async t => {
  const f = fixture(t), c = await f.run();
  assert.equal(c.status, 201); assert.equal(c.body.status, 'ready'); assert.equal(c.body.revision, 1);
  assert.equal(c.body.candidateSubmission.outcome, 'CREATED_READY'); assert.equal(c.body.candidateSubmission.publishEligible, true);
  assert.ok(c.body.releaseId && c.body.model && c.body.readiness); assert.match(f.puts[0].fileName, /release-r000001-.*-[a-f0-9-]{36}\.fedops\.zip$/);
  assert.ok(f.puts[0].fileName.length <= 128); assert.deepEqual(Object.keys(f.updates[0][1].$set), ['registryStatus']);
});
for (const [status, withdrawn, pointer, outcome] of [
  ['published', false, true, 'ALREADY_PUBLISHED'], ['deprecated', false, false, 'EXISTING_HISTORICAL'],
  ['ready', true, false, 'WITHDRAWN_HISTORY'], ['deprecated', true, false, 'WITHDRAWN_HISTORY'],
  ['uploading', false, false, 'UNAVAILABLE'], ['published', false, false, 'UNAVAILABLE'], ['rejected', false, false, 'UNAVAILABLE'],
]) test(`${status}, withdrawn=${withdrawn}, current=${pointer}: ${outcome}`, async t => {
  const f = fixture(t), r = f.doc({ status, ...(withdrawn ? { withdrawnAt: new Date() } : {}) }); f.rows.push(r);
  if (pointer) Object.assign(f.task, { registryStatus: 'published', currentPublishedReleaseId: r.releaseId });
  const c = await f.run(); assert.equal(c.body.candidateSubmission.outcome, outcome); assert.equal(c.body.candidateSubmission.publishEligible, false);
  assert.equal(c.status, outcome === 'UNAVAILABLE' ? 409 : 200);
});
test('historical candidate remains separate from authoritative newer Published', async t => {
  const f = fixture(t), r = f.doc({ status: 'deprecated' }), current = f.doc({ releaseId: 'release-r3', revision: 3, status: 'published' });
  f.rows.push(r, current); Object.assign(f.task, { registryStatus: 'published', currentPublishedReleaseId: current.releaseId });
  const c = await f.run(); assert.equal(c.body.releaseId, r.releaseId); assert.equal(c.body.candidateSubmission.currentPublished.release.releaseId, current.releaseId);
});
test('pointer/status conflict fails safely instead of ALREADY_PUBLISHED', async t => {
  const f = fixture(t); f.rows.push(f.doc({ status: 'deprecated' })); Object.assign(f.task, { registryStatus: 'published', currentPublishedReleaseId: 'release-r2' });
  const c = await f.run(); assert.equal(c.status, 503); assert.equal(c.body.candidateSubmission.currentPublished.availability, 'UNAVAILABLE');
});
test('authority failure after commit preserves Ready artifact and returns diagnostic 503', async t => {
  const f = fixture(t, { authorityFailure: true }); const c = await f.run();
  assert.equal(c.status, 503); assert.equal(c.body.candidateSubmission.outcome, 'UNAVAILABLE'); assert.equal(f.rows[0].status, 'ready');
  assert.equal(f.deletes.length, 0); assert.ok(!JSON.stringify(c.body).includes('private database detail'));
});
test('same Bundle simultaneous uploads never remove winner', async t => {
  const f = fixture(t); const responses = await Promise.all([f.run(), f.run()]);
  assert.equal(f.rows.length, 1); assert.equal(f.puts.length, 1); assert.equal(f.deletes.length, 0);
  assert.ok(responses.some(c => c.status === 201));
  assert.ok(responses.every(c => ['CREATED_READY', 'REUSED_READY', 'UNAVAILABLE'].includes(c.body.candidateSubmission.outcome)));
});
test('different Bundles retry conflicting revisions without overwriting', async t => {
  const f = fixture(t); const c = await Promise.all([f.run('one'), f.run('two')]);
  assert.equal(f.rows.length, 2); assert.equal(new Set(f.rows.map(r => r.revision)).size, 2);
  assert.equal(new Set(f.puts.map(r => r.fileName)).size, 2); assert.ok(c.every(x => x.status === 201)); assert.equal(f.deletes.length, 0);
});
test('revision contention is bounded and never returns false success', async t => {
  const f = fixture(t, { create() { throw Object.assign(Error('duplicate'), { code: 11000 }); } }); const c = await f.run();
  assert.equal(c.status, 409); assert.equal(f.creates, 3); assert.deepEqual(c.body.candidateSubmission.reasonCodes, ['CANDIDATE_REVISION_CONFLICT']); assert.equal(f.deletes.length, 0);
});
test('different Task with same checksum cannot reuse foreign identity', async t => {
  const f = fixture(t); f.rows.push(f.doc({ taskId: 'f'.repeat(24) })); const c = await f.run();
  assert.equal(c.status, 201); assert.equal(f.rows.length, 2); assert.notEqual(c.body.releaseId, 'release-r2');
});
for (const [name, actor, developer, status] of [
  ['Owner', { _id: owner }, false, 201], ['Admin acting on owned Task', { _id: owner, username: 'ccl@ccl.com' }, false, 201],
  ['Approved Developer', { _id: '9'.repeat(24) }, true, 201], ['Ordinary Participant', { _id: '9'.repeat(24) }, false, 403],
]) test(`existing authorization: ${name}`, async t => {
  const f = fixture(t, { developer }); const c = await f.run('payload', actor); assert.equal(c.status, status);
  if (status === 403) { assert.equal(f.creates, 0); assert.equal(f.puts.length, 0); }
});
test('unacknowledged PUT remains unknown and cannot delete/recreate stored bytes', async t => {
  const f = fixture(t, { put() { throw Object.assign(Error('socket lost'), { isRegistryApiError: true }); } });
  const c = await f.run(); assert.equal(c.status, 503); assert.equal(f.rows[0].status, 'uploading'); assert.equal(f.deletes.length, 0);
  assert.deepEqual(c.body.candidateSubmission.reasonCodes, ['REGISTRY_UPLOAD_RESULT_UNKNOWN']);
  const retry = await f.run(); assert.equal(retry.status, 409); assert.equal(f.puts.length, 1);
});
test('confirmed private PUT with failed readback cleans only its exclusive object', async t => {
  const f = fixture(t, { readBack() { throw Object.assign(Error('read failed'), { isRegistryApiError: true }); } });
  const c = await f.run(); assert.equal(c.status, 503); assert.equal(f.rows.length, 0);
  assert.equal(f.deletes.length, 1); assert.equal(f.deletes[0].fileName, f.puts[0].fileName);
});
test('cleanup failure keeps reservation and prevents unsafe reuse', async t => {
  const f = fixture(t, { readBack() { throw Error('corrupt'); }, remove() { throw Error('delete ack lost'); } });
  const c = await f.run(); assert.equal(c.status, 503); assert.equal(f.rows.length, 1);
  assert.deepEqual(c.body.candidateSubmission.reasonCodes, ['CANDIDATE_CLEANUP_UNCONFIRMED']);
});
test('lost Ready save acknowledgement never deletes possible committed Candidate', async t => {
  const f = fixture(t, { save() { throw Error('ack lost'); } }); const c = await f.run();
  assert.equal(c.status, 503); assert.equal(f.deletes.length, 0); assert.equal(f.rows.length, 1);
});
test('lost successful response followed by same upload returns authoritative reuse', async t => {
  const f = fixture(t); await f.run(); const retry = await f.run(); assert.equal(retry.status, 200);
  assert.equal(retry.body.candidateSubmission.outcome, 'REUSED_READY'); assert.equal(f.puts.length, 1);
});
test('observing Candidate never rewrites Runtime binding or Android source', async t => {
  const f = fixture(t); Object.assign(f.task, { runtimeAllocation: { releaseId: 'old' }, androidSource: { sourceIdentityDigest: 'stable' } });
  const before = JSON.stringify(f.task); f.rows.push(f.doc()); await f.run(); assert.equal(JSON.stringify(f.task), before); assert.equal(f.updates.length, 0);
});

test('Published pointer changing during readback yields UNAVAILABLE, never mixed identities', async t => {
  const f = fixture(t), r = f.doc(); f.rows.push(r);
  let reads = 0;
  Task.findById = async () => (++reads === 1 ? { ...f.task } : { ...f.task, currentPublishedReleaseId: 'new-pointer' });
  const value = await candidateReleaseResponse(id, r);
  assert.equal(value.candidateSubmission.outcome, 'UNAVAILABLE');
  assert.deepEqual(value.candidateSubmission.reasonCodes, ['CURRENT_PUBLISHED_CHANGED']);
  assert.equal(value.candidateSubmission.currentPublished.availability, 'UNAVAILABLE');
});
test('missing Published record is not a known absence or ALREADY_PUBLISHED', async t => {
  const f = fixture(t); f.rows.push(f.doc()); Object.assign(f.task, { registryStatus: 'published', currentPublishedReleaseId: 'missing' });
  const c = await f.run(); assert.equal(c.status, 503);
  assert.equal(c.body.candidateSubmission.currentPublished.availability, 'UNAVAILABLE');
});
test('standalone Admin retains the existing developer gate rather than gaining client-declared rights', async t => {
  const f = fixture(t); const c = await f.run('payload', { _id: '9'.repeat(24), username: 'ccl@ccl.com', canPublish: true });
  assert.equal(c.status, 403); assert.equal(f.puts.length, 0);
});
test('confirmed first-attempt Registry rejection releases only its own reservation', async t => {
  const f = fixture(t, { put() { throw Object.assign(Error('rejected'), {
    isRegistryApiError: true, request: { retryCount: 0 }, response: { statusCode: 413 },
  }); } });
  const c = await f.run(); assert.equal(c.status, 503); assert.equal(f.rows.length, 0);
  assert.equal(f.deletes.length, 0); assert.deepEqual(c.body.candidateSubmission.reasonCodes, ['REGISTRY_UPLOAD_REJECTED']);
});
test('rejection after a retry cannot prove that the previous PUT did not commit', async t => {
  const f = fixture(t, { put() { throw Object.assign(Error('rejected after retry'), {
    isRegistryApiError: true, request: { retryCount: 1 }, response: { statusCode: 413 },
  }); } });
  const c = await f.run(); assert.equal(f.rows.length, 1); assert.equal(f.deletes.length, 0);
  assert.deepEqual(c.body.candidateSubmission.reasonCodes, ['REGISTRY_UPLOAD_RESULT_UNKNOWN']);
});

// These are emitted from the actual Candidate handler for the Studio contract
// test, never a separately hand-authored expected wire fixture.
const contractExamples = [];
after(() => {
  if (process.env.FEDOPS_LC00_CONTRACT_OUTPUT)
    writeFileSync(process.env.FEDOPS_LC00_CONTRACT_OUTPUT, JSON.stringify(contractExamples));
});
function assertUnavailable(c, { created, reason }) {
  assert.equal(c.status, 503);
  assert.deepEqual(Object.keys(c.body.candidateSubmission).sort(),
    ['contractVersion','outcome','created','publishEligible','reasonCodes','observedAt','currentPublished'].sort());
  const observation = c.body.candidateSubmission;
  assert.equal(observation.contractVersion, '1.0.0');
  assert.equal(observation.outcome, 'UNAVAILABLE');
  assert.equal(observation.created, created);
  assert.equal(observation.publishEligible, false);
  assert.deepEqual(observation.reasonCodes, [reason]);
  assert.ok(Number.isFinite(Date.parse(observation.observedAt)));
  assert.deepEqual(observation.currentPublished,
    { availability:'UNAVAILABLE', release:null, reasonCodes:[reason] });
  assert.ok(c.body.releaseId && Number.isInteger(c.body.revision));
  contractExamples.push({ scenario:reason, status:c.status, body:c.body });
}
test('P1-A created Candidate final readback null keeps creation evidence and Registry object', async t => {
  const f=fixture(t,{missingReadback:q=>Boolean(q.releaseId)});
  const c=await f.run();
  assertUnavailable(c,{created:true,reason:'RELEASE_READBACK_UNAVAILABLE'});
  assert.equal(f.puts.length,1);assert.equal(f.deletes.length,0);assert.equal(f.rows.length,1);
});
test('P1-A duplicate-key winner disappearing before final readback returns structured unavailability', async t => {
  const f=fixture(t,{missingReadback:q=>Boolean(q.releaseId),create(input,{rows,doc}) {
    rows.push(doc({...input,status:'ready'}));throw Object.assign(Error('duplicate winner'),{code:11000});
  }});
  const c=await f.run();
  assertUnavailable(c,{created:false,reason:'RELEASE_READBACK_UNAVAILABLE'});
  assert.equal(f.puts.length,0);assert.equal(f.deletes.length,0);
});
test('P1-A Current Published readback null after new Candidate is not known absence', async t => {
  const f=fixture(t,{task:{registryStatus:'published',currentPublishedReleaseId:'release-old'},missingReadback:q=>q.releaseId==='release-old'});
  f.rows.push(f.doc({releaseId:'release-old',status:'published',bundleSha256:hash('old')}));
  const c=await f.run();
  assertUnavailable(c,{created:true,reason:'CURRENT_PUBLISHED_STATE_CONFLICT'});
  assert.equal(f.deletes.length,0);
});
test('P1-A Published pointer with missing target returns complete diagnostic result', async t => {
  const f=fixture(t,{task:{registryStatus:'published',currentPublishedReleaseId:'release-missing'}});
  f.rows.push(f.doc());
  assertUnavailable(await f.run(),{created:false,reason:'CURRENT_PUBLISHED_STATE_CONFLICT'});
  assert.equal(f.puts.length,0);assert.equal(f.deletes.length,0);
});
for(const [created, finalStatus, withdrawn, expected] of [
  [true,'ready',false,'CREATED_READY'],[true,'published',false,'ALREADY_PUBLISHED'],
  [true,'deprecated',false,'EXISTING_HISTORICAL'],[true,'deprecated',true,'WITHDRAWN_HISTORY'],
  [false,'ready',false,'REUSED_READY'],[false,'published',false,'ALREADY_PUBLISHED'],
  [false,'deprecated',false,'EXISTING_HISTORICAL'],[false,'deprecated',true,'WITHDRAWN_HISTORY'],
]) test(`P1-B actual handler created=${created} final=${expected}`,async t=>{
  let f;
  function transition(r) {
    r.status=finalStatus;
    if(withdrawn){r.withdrawnAt=new Date();f.task.registryStatus='withdrawn';delete f.task.currentPublishedReleaseId;}
    else if(finalStatus==='published'){f.task.registryStatus='published';f.task.currentPublishedReleaseId=r.releaseId;}
    else if(finalStatus==='deprecated'){
      const newer=f.doc({releaseId:'release-newer',revision:r.revision+1,status:'published',bundleSha256:hash('newer')});
      f.rows.push(newer);f.task.registryStatus='published';f.task.currentPublishedReleaseId=newer.releaseId;
    }
  }
  f=fixture(t,{save:transition});
  if(!created){const r=f.doc();f.rows.push(r);transition(r);}
  const c=await f.run();
  assert.equal(c.status,created?201:200);
  assert.equal(c.body.candidateSubmission.created,created);
  assert.equal(c.body.candidateSubmission.outcome,expected);
  assert.equal(c.body.candidateSubmission.publishEligible,['CREATED_READY','REUSED_READY'].includes(expected));
  assert.equal(f.deletes.length,0);
  contractExamples.push({scenario:`${created}:${expected}`,status:c.status,body:c.body});
});
