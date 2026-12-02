export function verifyReleaseCompatibility(input) {

  const errors = [];

  const a = input?.deployed;
  const b = input?.published;
  const files = input?.fileComparison;
  const runtimeKey = input?.runtimeKey;
  const scopeValid = typeof runtimeKey === "string" && /^[a-z0-9][a-z0-9-]{0,47}$/.test(runtimeKey);
  const localPrefix = scopeValid ? `local_model/${runtimeKey}/` : null;

  const validHash = x =>
    typeof x === 'string' &&
    /^[a-f0-9]{64}$/i.test(x);

  const sameHash = (x,y) =>
    validHash(x) &&
    validHash(y) &&
    x.toLowerCase() === y.toLowerCase();

  if (!a || !b)
    errors.push('RELEASE_MISSING');

  if (a?.status !== 'deprecated' ||
      b?.status !== 'published')
    errors.push('RELEASE_STATUS_INVALID');

  if (!Number.isSafeInteger(a?.revision) ||
      !Number.isSafeInteger(b?.revision) ||
      b.revision <= a.revision)
    errors.push('RELEASE_REVISION_INVALID');

  if (!a?.releaseId ||
      !b?.releaseId ||
      a.releaseId === b.releaseId)
    errors.push('RELEASE_IDENTITY_INVALID');

  if (!a?.baseline ||
      !b?.baseline ||
      a.baseline.name !== b.baseline.name ||
      a.baseline.version !== b.baseline.version ||
      a.baseline.revision !== b.baseline.revision)
    errors.push('BASELINE_MISMATCH');

  if (!a?.modelVersionId ||
      a.modelVersionId !== b?.modelVersionId ||
      a.model?._id !== a.modelVersionId ||
      b?.model?._id !== b.modelVersionId)
    errors.push('MODEL_VERSION_MISMATCH');

  if (a?.model?.role !== 'initial' ||
      b?.model?.role !== 'initial')
    errors.push('MODEL_ROLE_MISMATCH');

  if (!sameHash(
        a?.model?.checksum,
        b?.model?.checksum))
    errors.push('INITIAL_CHECKPOINT_MISMATCH');

  if (!sameHash(
        a?.model?.parameterSignatureFingerprint,
        b?.model?.parameterSignatureFingerprint))
    errors.push('PARAMETER_ABI_MISMATCH');

  if (!a?.model?.format ||
      a.model.format !== b?.model?.format)
    errors.push('MODEL_FORMAT_MISMATCH');

  if (!validHash(a?.bundleSha256) ||
      !validHash(b?.bundleSha256) ||
      !validHash(a?.manifestSha256) ||
      !validHash(b?.manifestSha256))
    errors.push('RELEASE_HASH_MISSING');

  const added = [];
  const seen = new Set();
  let matched = 0;

  if (!Array.isArray(files) || files.length === 0) {

    errors.push('FILE_COMPARISON_MISSING');

  } else {

    for (const file of files) {

      if (typeof file.path !== 'string' ||
          !file.path ||
          seen.has(file.path)) {
        errors.push('FILE_PATH_INVALID');
        continue;
      }

      seen.add(file.path);

      if (file.status === 'MATCH') {
        matched++;
        continue;
      }

      // A server-owned manifest can identify an additive task-scoped runtime file.
      // This is a diagnostic candidate, NEVER proof that the live loader used it.
      // Require exact scope, safe single filename and complete registry metadata.
      const suffix = localPrefix && file.path.startsWith(localPrefix)
        ? file.path.slice(localPrefix.length) : null;
      const allowed =
        file.status === 'ADDED' && file.role === 'runtime' &&
        suffix !== null && /^[A-Za-z0-9_][A-Za-z0-9_.-]{0,240}\.(?:pth|pt|safetensors)$/.test(suffix) &&
        !suffix.includes('..') && validHash(file.sha256) &&
        Number.isSafeInteger(file.size) && file.size > 0;

      if (allowed) {
        added.push(file.path);
      } else {
        errors.push('UNAPPROVED_RELEASE_DELTA');
      }
    }
  }

  if (matched !== a?.fileCount ||
      matched + added.length !== b?.fileCount)
    errors.push('FILE_COUNT_MISMATCH');

  return {
    registryCompatibilityCandidate:
      errors.length === 0,

    deployedReleaseId:
      a?.releaseId ?? null,

    publishedReleaseId:
      b?.releaseId ?? null,

    matchedFiles: matched,
    addedLocalModels: added,
    addedRuntimeFilesRequireLoaderEvidence: added.length > 0,
    errors,

    // Registry comparison is not runtime proof.
    liveRuntimeVerified: false,
    runtimeIdentityVerified: false,
    allocationId: null,
    executionAuthorized: false,
    productionJoinAllowed: false
  };
}
