import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { validateReleaseGraph } from '../src/lib/releaseGraph.js';

function fixture() {
  const entries = new Map();
  function add(name, value) {
    const content = Buffer.from(typeof value === 'object' ? JSON.stringify(value) : value);
    entries.set(name, { content, size: content.length, sha256: createHash('sha256').update(content).digest('hex') });
  }
  add('model_release/model.safetensors', 'synthetic checkpoint');
  add('federated_task/local_training/model.py', '# synthetic source');
  const contract = { schemaVersion: '1.1.0', model: { format: 'fedops.declarative-torch-graph:v1', nodes: [{ operator: 'Linear' }], input: { name: 'features', shape: [7] }, output: { name: 'logits', shape: [2] } } };
  const name = 'federated_task/task-execution.json';
  add(name, contract);
  const row = entries.get(name);
  const proof = { schemaVersion: '1.0.0', kind: 'source-fx-graph', declarationPath: name,
    checkpointSha256: entries.get('model_release/model.safetensors').sha256,
    parameterSignatureFingerprint: 'b'.repeat(64), sourceHashes: { 'federated_task/local_training/model.py': entries.get('federated_task/local_training/model.py').sha256 },
    files: [{ path: name, sha256: row.sha256, size: row.size }], input: contract.model.input, output: contract.model.output };
  const descriptor = { sha256: proof.checkpointSha256, parameterSignature: { fingerprint: proof.parameterSignatureFingerprint }, modelGraphDeclaration: proof, androidDefinition: { originalSourceHashes: proof.sourceHashes } };
  add('model_release/manifest.json', descriptor);
  const manifest = { modelRelease: { sha256: proof.checkpointSha256, modelGraphDeclaration: proof }, readiness: { parameterSignatureFingerprint: proof.parameterSignatureFingerprint } };
  return { manifest, entries, proof, descriptor, add };
}

test('candidate and published source use one exact graph proof', () => {
  const { manifest, entries } = fixture();
  validateReleaseGraph(manifest, entries);
  validateReleaseGraph(structuredClone(manifest), entries);
});

test('legacy Python-only archives retain original eligibility', () => {
  validateReleaseGraph({ modelRelease: {} }, new Map());
});

for (const kind of ['checkpoint', 'signature', 'source', 'file', 'descriptor', 'missing']) {
  test(`rejects ${kind} mismatch`, () => {
    const { manifest, entries, proof, descriptor, add } = fixture();
    if (kind === 'checkpoint') manifest.modelRelease.sha256 = '0'.repeat(64);
    if (kind === 'signature') manifest.readiness.parameterSignatureFingerprint = '0'.repeat(64);
    if (kind === 'source') entries.get('federated_task/local_training/model.py').sha256 = '0'.repeat(64);
    if (kind === 'file') entries.get(proof.declarationPath).size++;
    if (kind === 'descriptor') { descriptor.modelGraphDeclaration = null; add('model_release/manifest.json', descriptor); }
    if (kind === 'missing') entries.delete(proof.declarationPath);
    assert.throws(() => validateReleaseGraph(manifest, entries), /RELEASE_GRAPH_/);
  });
}
