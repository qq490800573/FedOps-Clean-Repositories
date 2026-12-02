import assert from 'node:assert/strict';
import test from 'node:test';
import Task from '../src/models/task.js';
import TaskRelease from '../src/models/task_release.js';
import { listPublic, readPublic } from '../src/api/tasks/tasks.ctrl.js';
import { buildDefaultTaskRuntimeContract } from '../src/lib/taskRuntimeContract.js';

const modern = {
  _id: '64b000000000000000000001', title: 'modern', slug: 'modern', ownerHandle: 'owner',
  visibility: 'public', registryStatus: 'published', currentPublishedReleaseId: 'release-1',
  runtimeContract: buildDefaultTaskRuntimeContract({ version: '0.19.1' }),
  yamlConfig: 'private configuration', user: { username: 'private@example.com' },
};
const release = {
  taskId: modern._id, releaseId: 'release-1', status: 'published',
  baseline: { name: 'federated-task-baseline', version: '0.19.1', revision: 1 },
  readiness: { ok: true, mode: 'release' },
};
const legacy = { _id: '64b000000000000000000002', title: 'legacy', slug: 'legacy', ownerHandle: 'owner', visibility: 'public' };
const context = () => ({ query: {}, state: {}, params: { handle: 'owner', slug: 'modern' },
  set() {}, throw(code, error) { throw error || Error(String(code)); } });

test('Registry list batches Release reads and exposes only compatibility metadata', async (t) => {
  const query = { sort() { return this; }, limit() { return this; }, skip() { return this; },
    lean() { return this; }, exec: async () => [modern, legacy] };
  t.mock.method(Task, 'find', () => query);
  t.mock.method(Task, 'countDocuments', () => ({ exec: async () => 2 }));
  let reads = 0;
  t.mock.method(TaskRelease, 'find', (filter) => {
    reads += 1;
    assert.deepEqual(filter.releaseId.$in, ['release-1']);
    return { select() { return this; }, lean() { return this; }, exec: async () => [release] };
  });
  t.mock.method(TaskRelease, 'findOne', () => { throw Error('Unexpected per-card DB query'); });
  const ctx = context();
  await listPublic(ctx);
  assert.equal(reads, 1);
  assert.equal(ctx.body[0].clientCompatibility.agentStudio.available, true);
  assert.equal(ctx.body[1].clientCompatibility.agentStudio.available, false);
  assert.equal(ctx.body[0].permissions.canDownloadModels, false);
  assert.equal('yamlConfig' in ctx.body[0], false);
  assert.equal('readiness' in ctx.body[0], false);
  assert.equal('username' in ctx.body[0].owner, false);
});

test('Registry detail uses the same published Release compatibility policy', async (t) => {
  t.mock.method(Task, 'findOne', async () => modern);
  t.mock.method(TaskRelease, 'findOne', (filter) => {
    assert.equal(filter.taskId, modern._id);
    assert.equal(filter.releaseId, 'release-1');
    return { select() { return this; }, lean: async () => release };
  });
  const ctx = context();
  await readPublic(ctx);
  assert.equal(ctx.body.clientCompatibility.agentStudio.available, true);
  assert.equal(ctx.body.clientCompatibility.onDevice.available, false);
});
