const RUNTIME_KINDS = new Set(['python', 'android-device']);

export class RuntimeBindingError extends Error {
  constructor(code) {
    super(code);
    this.name = 'RuntimeBindingError';
    this.code = code;
    this.status = 409;
  }
}

const same = (a, b) =>
  a !== null &&
  a !== undefined &&
  b !== null &&
  b !== undefined &&
  String(a) === String(b);

const requireMatch = (actual, expected, code) => {
  if (!same(actual, expected)) {
    throw new RuntimeBindingError(code);
  }
};

export const verifyRuntimeAllocationIdentity = ({
  allocation,
  expected,
  evidence,
}) => {
  if (!allocation || !expected || !evidence) {
    throw new RuntimeBindingError('RUNTIME_EVIDENCE_REQUIRED');
  }

  if (!RUNTIME_KINDS.has(expected.runtimeKind)) {
    throw new RuntimeBindingError('RUNTIME_KIND_UNSUPPORTED');
  }

  requireMatch(
    allocation.taskId,
    expected.taskId,
    'RUNTIME_TASK_MISMATCH'
  );

  requireMatch(
    allocation.releaseId,
    expected.releaseId,
    'RUNTIME_RELEASE_MISMATCH'
  );

  requireMatch(
    allocation.modelVersionId,
    expected.modelVersionId,
    'RUNTIME_MODEL_MISMATCH'
  );

  requireMatch(
    allocation.runtimeKind,
    expected.runtimeKind,
    'RUNTIME_KIND_MISMATCH'
  );

  requireMatch(
    allocation.bundleSha256,
    expected.bundleSha256,
    'RUNTIME_BUNDLE_MISMATCH'
  );

  requireMatch(
    allocation.checkpointSha256,
    expected.checkpointSha256,
    'RUNTIME_CHECKPOINT_MISMATCH'
  );

  requireMatch(
    allocation.parameterSignatureFingerprint,
    expected.parameterSignatureFingerprint,
    'RUNTIME_PARAMETER_ABI_MISMATCH'
  );

  requireMatch(
    evidence.releaseId,
    expected.releaseId,
    'RUNTIME_EVIDENCE_RELEASE_MISMATCH'
  );

  requireMatch(
    evidence.bundleSha256,
    expected.bundleSha256,
    'RUNTIME_EVIDENCE_BUNDLE_MISMATCH'
  );

  requireMatch(
    evidence.checkpointSha256,
    expected.checkpointSha256,
    'RUNTIME_EVIDENCE_CHECKPOINT_MISMATCH'
  );

  if (!allocation.allocationId) {
    throw new RuntimeBindingError('RUNTIME_ALLOCATION_ID_REQUIRED');
  }

  if (!['preparing', 'ready'].includes(allocation.state)) {
    throw new RuntimeBindingError('RUNTIME_ALLOCATION_NOT_ACTIVE');
  }

  if (
    !allocation.expiresAt ||
    new Date(allocation.expiresAt).getTime() <= Date.now()
  ) {
    throw new RuntimeBindingError('RUNTIME_ALLOCATION_EXPIRED');
  }

  return true;
};
