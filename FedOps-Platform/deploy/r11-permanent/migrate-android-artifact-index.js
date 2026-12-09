// Run with mongosh on the configured Platform database. Defaults to audit only.
(() => {
  const collection = db.getCollection('fl.platform_artifact_set');
  const legacy = 'taskId_1_targetPlatform_1_sourceFingerprint_1_manifest.capabilityProfile_1';
  const replacement = 'android_source_artifact_lookup_v2';
  const source = { taskId: 1, targetPlatform: 1, sourceFingerprint: 1, 'manifest.capabilityProfile': 1 };
  const partial = { schemaVersion: '1.2.0' };
  const manifest = { taskId: 1, modelVersionId: 1, targetPlatform: 1, manifestSha256: 1 };
  const same = (a, b) => JSON.stringify(a) === JSON.stringify(b);
  const requireIndex = (condition, message) => { if (!condition) throw Error(message); };
  const verify = indexes => {
    requireIndex(indexes.some(i => same(i.key, { artifactSetId: 1 }) && i.unique === true
      && !i.sparse && !i.partialFilterExpression), 'ARTIFACT_ID_UNIQUENESS_MISSING');
    requireIndex(indexes.some(i => same(i.key, manifest) && i.unique === true
      && !i.sparse && !i.partialFilterExpression), 'ARTIFACT_MANIFEST_UNIQUENESS_MISSING');
    const old = indexes.find(i => i.name === legacy);
    if (old) requireIndex(old.unique === true && same(old.key, source)
      && same(old.partialFilterExpression, partial), 'LEGACY_INDEX_DEFINITION_CHANGED');
    const next = indexes.find(i => i.name === replacement);
    if (next) requireIndex(!next.unique && same(next.key, { ...source, status: 1 })
      && same(next.partialFilterExpression, partial), 'REPLACEMENT_INDEX_DEFINITION_CHANGED');
    return { old: Boolean(old), next: Boolean(next) };
  };
  const before = collection.getIndexes();
  const state = verify(before);
  printjson({ phase: 'before', database: db.getName(), count: collection.countDocuments({}), indexes: before });
  if (process.env.FEDOPS_APPLY_ANDROID_ARTIFACT_INDEX !== '1') return;
  requireIndex(state.old || state.next, 'EXPECTED_INDEX_LAYOUT_MISSING');
  if (!state.next) collection.createIndex({ ...source, status: 1 }, { name: replacement, partialFilterExpression: partial });
  const ready = verify(collection.getIndexes());
  requireIndex(ready.next, 'REPLACEMENT_INDEX_NOT_READY');
  if (ready.old) collection.dropIndex(legacy);
  const after = collection.getIndexes();
  const final = verify(after);
  requireIndex(!final.old && final.next, 'MIGRATION_NOT_COMPLETE');
  printjson({ phase: 'after', database: db.getName(), indexes: after });
})();
