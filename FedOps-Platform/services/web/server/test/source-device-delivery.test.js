// Isolated in-memory persistence and local bytes only. Never connects to Main, Registry or MongoDB.
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { EventEmitter } from 'node:events';
import { serverManifest } from './fixtures/server-artifact-sample.mjs';
import { bytes, owner } from './fixtures/source-artifact-sample.mjs';
import { makeSourceDeviceDelivery } from '../src/services/sourceDeviceDelivery.js';
import { makeSourceDeviceDeliveryController } from '../src/api/taskReleases/sourceDeviceDelivery.ctrl.js';
import { manifestDigest } from '../src/services/platformArtifactSets.js';
import { immutableArtifactFileName } from '../src/lib/platformArtifactRegistry.js';

const participant = 'f'.repeat(24), other = 'd'.repeat(24), admin = '9'.repeat(24);
const user = _id => ({ _id });
const clone = value => value == null ? value : structuredClone(value);
const matches = (row, query) => Object.entries(query).every(([key, value]) => String(row[key]) === String(value));

function harness() {
  const manifest = serverManifest(), source = manifest.provenance.source;
  const task = { _id: manifest.taskId, ownerId: owner, runtimeKey: 'isolated-runtime', registryStatus: 'published', currentPublishedReleaseId: source.releaseId };
  const release = { taskId: task._id, releaseId: source.releaseId, revision: 6, modelVersionId: manifest.modelVersionId,
    status: 'published', bundleSha256: source.sourceReleaseBundleSha256, manifestSha256: source.sourceReleaseManifestSha256 };
  const historical = { ...clone(release), releaseId: 'revision-five', revision: 5, status: 'deprecated' };
  const set = { artifactSetId: manifest.artifactSetId, taskId: task._id, modelVersionId: manifest.modelVersionId,
    status: 'published', schemaVersion: '1.2.0', manifest, manifestSha256: manifestDigest(manifest),
    files: manifest.files.map(file => ({ ...file, registryFileName: immutableArtifactFileName(manifest.artifactSetId, file) })) };
  const body = { artifactSetId: set.artifactSetId, artifactSetManifestSha256: set.manifestSha256,
    releaseId: source.releaseId, snapshotDigest: manifest.provenance.snapshotDigest, sourceIdentityDigest: source.sourceIdentityDigest,
    runtimeProfile: { id: manifest.runtime.id, version: manifest.runtime.version } };
  const rows = new Map();
  const state = { participantAllowed: true, approvalAllowed: true, corrupted: false, writes: 0, reads: 0,
    afterDownload: async () => {}, afterApproval: async () => {}, afterWrite: async () => {}, evidence: {} };
  const deliveries = {
    find: async query => clone([...rows.values()].filter(row => matches(row, query))),
    findOne: async query => clone([...rows.values()].find(row => matches(row, query))),
    create: async row => {
      if (rows.has(row.deliveryReleaseId)) throw Object.assign(new Error('duplicate'), { code: 11000 });
      rows.set(row.deliveryReleaseId, clone(row)); state.writes++; await state.afterWrite(); return clone(row);
    },
    findOneAndUpdate: async (query, update) => {
      const row = [...rows.values()].find(value => matches(value, query));
      if (!row) return null;
      Object.assign(row, update.$set); state.writes++; await state.afterWrite(); return clone(row);
    },
  };
  const service = makeSourceDeviceDelivery({
    tasks: { findById: async id => String(id) === task._id ? clone(task) : null },
    releases: { findOne: async query => clone([release, historical].find(row => matches(row, query))) },
    sets: { findOne: async query => matches(set, query) ? clone(set) : null }, deliveries,
    permissions: async account => ({ isOwner: account._id === owner, isParticipant: state.participantAllowed && [participant, other].includes(account._id), isAdmin: account._id === admin }),
    approval: async (m, stage, sha) => {
      await state.afterApproval();
      return { approved: state.approvalAllowed, registryEligible: state.approvalAllowed, sourceOwnerId: owner,
        stage, manifestSha256: sha, sourceIdentityDigest: m.provenance.source.sourceIdentityDigest,
        snapshotDigest: m.provenance.snapshotDigest, approvalRecordDigest: m.provenance.approvalRecordDigest,
        runtimeEvidenceDigest: m.provenance.runtimeEvidenceDigest, ...state.evidence };
    },
    serverId: () => 'local',
    registry: { downloadArtifactFile: async (_id, _path, destination) => {
      state.reads++; fs.writeFileSync(destination, state.corrupted ? Buffer.from('corrupted') : bytes); await state.afterDownload();
    } },
  });
  const create = () => service.create(task._id, user(owner), body);
  async function authorize() {
    const draft = await create();
    await service.authorize(task._id, user(owner), draft.deliveryReleaseId,
      { bindingSha256: draft.bindingSha256, acknowledgeDeviceNotCertified: true });
    return draft;
  }
  async function download(draft, account = participant, expected = null) {
    const m = await service.manifest(task._id, user(participant), draft.deliveryReleaseId);
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'source-delivery-unit-'));
    try {
      const file = await service.download(task._id, user(account), draft.deliveryReleaseId,
        m.downloads[0].fileId, expected ?? m.manifestSha256, path.join(dir, 'artifact'));
      return { file, bytes: fs.readFileSync(path.join(dir, 'artifact')) };
    } finally { fs.rmSync(dir, { recursive: true, force: true }); }
  }
  return { task, release, historical, set, body, rows, state, service, create, authorize, download };
}

test('v2 reuses the original R6 ArtifactSet after Publish, with separate explicit authorization and no Main writes', async () => {
  const h = harness(), before = clone([h.task, h.release, h.historical, h.set]);
  assert.equal(h.set.manifest.provenance.source.releaseStatusAtVerification, 'ready');
  const draft = await h.create();
  assert.equal(draft.status, 'draft');
  assert.equal(h.state.writes, 1);
  await assert.rejects(h.service.manifest(h.task._id, user(participant), draft.deliveryReleaseId), /NOT_AUTHORIZED/);
  const authorized = await h.authorize();
  assert.equal(authorized.deliveryReleaseId, draft.deliveryReleaseId);
  const m = await h.service.manifest(h.task._id, user(participant), draft.deliveryReleaseId);
  assert.equal(m.deviceCertification, 'not-certified'); assert.equal(m.executionAuthorized, false);
  assert.equal(m.recipientAccountId, participant); assert.equal(m.artifactSetId, h.set.artifactSetId);
  assert.ok(m.downloads.every(file => file.url.includes('/device-delivery/v2/') && !file.url.includes('/platform-artifacts/')));
  assert.deepEqual((await h.download(draft)).bytes, bytes);
  assert.deepEqual([h.task, h.release, h.historical, h.set], before);
});

for (const status of ['ready', 'deprecated', 'withdrawn']) test(`v2 denies ${status} Release before draft or authorization writes`, async () => {
  const h = harness(); h.release.status = status;
  const before = clone([h.task, h.release, h.historical, h.set]);
  await assert.rejects(h.create(), /SOURCE_RELEASE_NOT_CURRENT_PUBLISHED/);
  assert.equal(h.state.writes, 0); assert.deepEqual([h.task, h.release, h.historical, h.set], before);
});
test('v2 denies a published Release that is no longer current', async () => {
  const h = harness(); h.task.currentPublishedReleaseId = 'another-release';
  await assert.rejects(h.create(), /SOURCE_RELEASE_NOT_CURRENT_PUBLISHED/); assert.equal(h.state.writes, 0);
});
test('v2 Registry ready does not imply Registry publication or delivery authorization', async () => {
  const h = harness(); h.set.status = 'ready';
  await assert.rejects(h.create(), /REGISTRY_NOT_PUBLISHED/); assert.equal(h.state.writes, 0);
});
test('login, owner and current participant scopes are required; public/admin access grants nothing', async () => {
  const h = harness();
  for (const account of [null, user(participant), user(admin), user('8'.repeat(24))]) {
    await assert.rejects(h.service.create(h.task._id, account, h.body), error => [401, 403].includes(error.status));
  }
  const draft = await h.authorize();
  await assert.rejects(h.service.manifest(h.task._id, user(admin), draft.deliveryReleaseId), error => error.status === 403);
  h.state.participantAllowed = false;
  await assert.rejects(h.service.manifest(h.task._id, user(participant), draft.deliveryReleaseId), error => error.status === 403);
  assert.equal(h.state.reads, 0);
});
test('missing explicit authorization prevents file reads, including by Owner', async () => {
  const h = harness(), draft = await h.create();
  for (const account of [owner, participant]) await assert.rejects(h.service.download(h.task._id, user(account),
    draft.deliveryReleaseId, 'file', '0'.repeat(64), 'unused'), /NOT_AUTHORIZED/);
  assert.equal(h.state.reads, 0);
  await assert.rejects(h.service.authorize(h.task._id, user(owner), draft.deliveryReleaseId,
    { bindingSha256: draft.bindingSha256, acknowledgeDeviceNotCertified: false }), /REVIEW_REQUIRED/);
  assert.equal(h.rows.get(draft.deliveryReleaseId).status, 'draft');
});
for (const field of ['releaseId', 'snapshotDigest', 'sourceIdentityDigest', 'artifactSetManifestSha256']) test(`v2 exact binding rejects changed ${field}`, async () => {
  const h = harness(), body = clone(h.body); body[field] = field === 'releaseId' ? 'wrong-release' : '0'.repeat(64);
  await assert.rejects(h.service.create(h.task._id, user(owner), body), /SOURCE_BINDING_MISMATCH/);
  assert.equal(h.state.writes, 0);
});
for (const field of ['taskId', 'modelVersionId', 'bundleSha256', 'manifestSha256']) test(`v2 frozen source rejects Release ${field} mismatch`, async () => {
  const h = harness(); h.release[field] = '0'.repeat(field.endsWith('Id') ? 24 : 64);
  await assert.rejects(h.create(), /SOURCE_RELEASE_NOT_CURRENT_PUBLISHED/); assert.equal(h.state.writes, 0);
});
for (const field of ['sourceOwnerId', 'snapshotDigest', 'sourceIdentityDigest', 'manifestSha256', 'approvalRecordDigest', 'runtimeEvidenceDigest']) test(`v2 trusted approval rejects wrong ${field}`, async () => {
  const h = harness(); h.state.evidence[field] = '0'.repeat(field === 'sourceOwnerId' ? 24 : 64);
  await assert.rejects(h.create(), /APPROVAL_REJECTED/); assert.equal(h.state.writes, 0);
});
test('Owner cannot authorize another Task binding; same revision never grants reuse', async () => {
  const h = harness();
  await assert.rejects(h.service.create('7'.repeat(24), user(owner), h.body), error => error.status === 404);
  h.release.releaseId = 'another-release-with-revision-six';
  h.task.currentPublishedReleaseId = h.release.releaseId;
  await assert.rejects(h.create(), /SOURCE_RELEASE_NOT_CURRENT_PUBLISHED/); assert.equal(h.state.writes, 0);
});
test('account-bound manifest blocks replay and missing download digest before storage read', async () => {
  const h = harness(), draft = await h.authorize();
  for (const account of [owner, other]) await assert.rejects(h.download(draft, account), error => error.status === 403);
  await assert.rejects(h.download(draft, participant, ''), error => error.status === 403);
  assert.equal(h.state.reads, 0);
});
test('revocation remains available while approval trust is unavailable', async () => {
  const h = harness(), draft = await h.authorize(); h.state.approvalAllowed = false;
  const revoked = await h.service.revoke(h.task._id, user(owner), draft.deliveryReleaseId, { bindingSha256: draft.bindingSha256 });
  assert.equal(revoked.status, 'revoked');
  await assert.rejects(h.service.manifest(h.task._id, user(participant), draft.deliveryReleaseId)); assert.equal(h.state.reads, 0);
});
for (const change of ['source', 'release-status', 'approval', 'participant', 'grant', 'registry']) test(`download revalidates ${change} after obtaining Registry bytes`, async () => {
  const h = harness(), draft = await h.authorize();
  h.state.afterDownload = async () => {
    if (change === 'source') h.task.currentPublishedReleaseId = 'replacement';
    if (change === 'release-status') h.release.status = 'deprecated';
    if (change === 'approval') h.state.approvalAllowed = false;
    if (change === 'participant') h.state.participantAllowed = false;
    if (change === 'grant') h.rows.get(draft.deliveryReleaseId).status = 'revoked';
    if (change === 'registry') h.set.status = 'ready';
  };
  await assert.rejects(h.download(draft)); assert.equal(h.state.reads, 1);
  assert.equal(h.rows.get(draft.deliveryReleaseId).binding.releaseId, h.body.releaseId);
});
test('Publish replacement during approval lookup rejects before draft persistence', async () => {
  const h = harness(); h.state.afterApproval = async () => { h.task.currentPublishedReleaseId = 'replacement'; };
  await assert.rejects(h.create(), /SOURCE_RELEASE_NOT_CURRENT_PUBLISHED/); assert.equal(h.state.writes, 0);
});
test('Publish replacement during draft persistence cannot return a grant or serve bytes', async () => {
  const h = harness(); h.state.afterWrite = async () => { h.task.currentPublishedReleaseId = 'replacement'; };
  await assert.rejects(h.create(), /SOURCE_RELEASE_NOT_CURRENT_PUBLISHED/);
  assert.equal(h.state.writes, 1); assert.equal([...h.rows.values()][0].status, 'draft'); assert.equal(h.state.reads, 0);
});
test('concurrent same-binding drafts are idempotent and never authorize automatically', async () => {
  const h = harness(), results = await Promise.all([h.create(), h.create()]);
  assert.equal(results[0].deliveryReleaseId, results[1].deliveryReleaseId);
  assert.equal(h.state.writes, 1); assert.ok(results.every(row => row.status === 'draft'));
});
test('controller checks actual bytes before exposing the download stream', async () => {
  const h = harness(), draft = await h.authorize();
  const m = await h.service.manifest(h.task._id, user(participant), draft.deliveryReleaseId);
  const controller = makeSourceDeviceDeliveryController(h.service);
  const context = () => ({ params: { taskId: h.task._id, deliveryReleaseId: draft.deliveryReleaseId, fileId: m.downloads[0].fileId },
    state: { user: user(participant) }, set() {}, get: () => m.manifestSha256, res: new EventEmitter() });
  const success = context(); await controller.download(success);
  const chunks = []; for await (const chunk of success.body) chunks.push(chunk);
  assert.deepEqual(Buffer.concat(chunks), bytes);
  h.state.corrupted = true;
  const corrupt = context(); await controller.download(corrupt);
  assert.equal(corrupt.status, 409); assert.match(corrupt.body.code, /INTEGRITY_MISMATCH/);
});
test('controller rejects an unauthenticated download without reading Registry', async () => {
  const h = harness(), controller = makeSourceDeviceDeliveryController(h.service);
  const ctx = { params: { taskId: h.task._id, deliveryReleaseId: 'unknown', fileId: 'unknown' }, state: {}, set() {}, get: () => '', res: new EventEmitter() };
  await controller.download(ctx); assert.equal(ctx.status, 401); assert.equal(h.state.reads, 0);
});
test('v2 model import cannot create a collection or index and binding remains immutable', async () => {
  const { default: Model } = await import('../src/models/device_delivery_release.js');
  assert.equal(Model.schema.options.autoCreate, false); assert.equal(Model.schema.options.autoIndex, false);
  for (const name of ['binding', 'bindingSha256', 'taskId', 'deliveryReleaseId']) assert.equal(Model.schema.path(name).options.immutable, true);
});
