import assert from 'node:assert/strict';
import test from 'node:test';
import { taskClientCompatibility } from '../src/lib/taskClientCompatibility.js';
import { buildDefaultTaskRuntimeContract } from '../src/lib/taskRuntimeContract.js';

const task = {
  _id: '64b000000000000000000001', registryStatus: 'published',
  currentPublishedReleaseId: 'release-1',
  runtimeContract: buildDefaultTaskRuntimeContract({ version: '0.19.1' }),
};
const release = {
  taskId: task._id, releaseId: 'release-1', status: 'published',
  baseline: { name: 'federated-task-baseline', version: '0.19.1', revision: 1 },
  readiness: { ok: true, mode: 'release' },
};
test('published, validated v3 Baseline is Agent Studio compatible', () => {
  assert.deepEqual(taskClientCompatibility(task, release).agentStudio, {
    available: true, status: 'compatible', reason: 'published-baseline-compatible', baselineVersion: '0.19.1',
  });
});
test('legacy/default template metadata alone never implies Studio compatibility', () => {
  assert.equal(taskClientCompatibility({ baselineTemplate: release.baseline }).agentStudio.available, false);
  assert.equal(taskClientCompatibility({ ...task, runtimeContract: undefined }, release).agentStudio.available, false);
  assert.equal(taskClientCompatibility({ ...task, runtimeContract: buildDefaultTaskRuntimeContract({ version: '0.6.0' }) }, release).agentStudio.available, false);
});
test('wrong Task, stale Release, draft and missing Release never produce a check', () => {
  for (const candidate of [null, { ...release, taskId: 'other-task' },
    { ...release, releaseId: 'old-release' }, { ...release, status: 'ready' }]) {
    assert.equal(taskClientCompatibility(task, candidate).agentStudio.available, false);
  }
  assert.equal(taskClientCompatibility({ ...task, registryStatus: 'draft' }, release).agentStudio.available, false);
});
test('invalid Baseline, mismatched version, unverified and unsupported Runtime fail closed', () => {
  for (const baseline of [{ ...release.baseline, name: 'other' },
    { ...release.baseline, revision: 0 }, { ...release.baseline, version: '' },
    { ...release.baseline, version: '0.19.0' }]) {
    assert.equal(taskClientCompatibility(task, { ...release, baseline }).agentStudio.available, false);
  }
  assert.equal(taskClientCompatibility(task, { ...release, readiness: { ok: false, mode: 'release' } }).agentStudio.available, false);
  assert.equal(taskClientCompatibility(task, { ...release, readiness: { ok: true, mode: 'participation' } }).agentStudio.available, false);
  assert.equal(taskClientCompatibility({ ...task, runtimeContract: { ...task.runtimeContract, sourceRevision: 'untrusted' } }, release).agentStudio.available, false);
});
test('availability is not the live task status or a participation permission', () => {
  for (const status of ['not_start', 'training', 'completed']) {
    assert.equal(taskClientCompatibility({ ...task, status }, release).agentStudio.available, true);
  }
  assert.equal('permissions' in taskClientCompatibility(task, release), false);
});
test('ONNX file/format alone never enables unimplemented mobile support', () => {
  const metadata = taskClientCompatibility({ ...task, primaryModel: { format: 'onnx' } },
    { ...release, files: [{ path: 'model.onnx' }] });
  assert.deepEqual(metadata.onDevice, { available: false, status: 'planned', reason: 'mobile-support-not-enabled' });
});
