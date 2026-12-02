import test from 'node:test';
import assert from 'node:assert/strict';
import {
  resolveRecordedPythonExecutionContract,
} from '../src/lib/runtimeExecutionContract.js';

test('preserve existing Python execution contract', () => {
  assert.equal(
    resolveRecordedPythonExecutionContract({
      allocation: { contractVersion: 'maincompat-python/1' },
    }),
    'maincompat-python/1'
  );
});

test('preserve legacy execution contract', () => {
  assert.equal(
    resolveRecordedPythonExecutionContract({
      campaignRun: { contractVersion: 'main-python-legacy' },
    }),
    'main-python-legacy'
  );
});

test('reject conflicting execution contracts', () => {
  assert.throws(
    () => resolveRecordedPythonExecutionContract({
      allocation: { contractVersion: 'main-python-legacy' },
      campaignRun: { contractVersion: 'maincompat-python/1' },
    }),
    /PYTHON_EXECUTION_CONTRACT_MISMATCH/
  );
});

test('do not infer missing execution contract', () => {
  assert.throws(
    () => resolveRecordedPythonExecutionContract({}),
    /PYTHON_EXECUTION_CONTRACT_UNVERIFIED/
  );
});
