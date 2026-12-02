import test from 'node:test';
import assert from 'node:assert/strict';

import {
  verifyRuntimeAllocationIdentity,
} from '../src/lib/runtimeAllocationIdentity.js';

const base = () => {
  const expected = {
    taskId: 'task-A',
    releaseId: 'release-A',
    modelVersionId: 'model-A',
    runtimeKind: 'python',
    bundleSha256: 'bundle-A',
    checkpointSha256: 'checkpoint-A',
    parameterSignatureFingerprint: 'abi-A',
  };

  return {
    expected,
    allocation: {
      ...expected,
      allocationId: 'allocation-A',
      state: 'preparing',
      expiresAt: new Date(Date.now() + 60000),
    },
    evidence: {
      releaseId: 'release-A',
      bundleSha256: 'bundle-A',
      checkpointSha256: 'checkpoint-A',
    },
  };
};

test('valid Python allocation', () => {
  assert.equal(
    verifyRuntimeAllocationIdentity(base()),
    true
  );
});

test('reject cross-task allocation', () => {
  const input = base();
  input.allocation.taskId = 'task-B';

  assert.throws(
    () => verifyRuntimeAllocationIdentity(input),
    { code: 'RUNTIME_TASK_MISMATCH' }
  );
});

test('reject cross-release allocation', () => {
  const input = base();
  input.allocation.releaseId = 'release-B';

  assert.throws(
    () => verifyRuntimeAllocationIdentity(input),
    { code: 'RUNTIME_RELEASE_MISMATCH' }
  );
});

test('reject incompatible parameter ABI', () => {
  const input = base();
  input.allocation.parameterSignatureFingerprint = 'abi-B';

  assert.throws(
    () => verifyRuntimeAllocationIdentity(input),
    { code: 'RUNTIME_PARAMETER_ABI_MISMATCH' }
  );
});

test('same identity rules apply to Android', () => {
  const input = base();
  input.expected.runtimeKind = 'android-device';
  input.allocation.runtimeKind = 'android-device';

  assert.equal(
    verifyRuntimeAllocationIdentity(input),
    true
  );
});

test('reject expired allocation', () => {
  const input = base();
  input.allocation.expiresAt = new Date(Date.now() - 1000);

  assert.throws(
    () => verifyRuntimeAllocationIdentity(input),
    { code: 'RUNTIME_ALLOCATION_EXPIRED' }
  );
});
