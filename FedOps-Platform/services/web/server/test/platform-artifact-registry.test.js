import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import crypto from 'node:crypto';
import { artifactStateTransition, immutableArtifactFileName, uploadVerifiedArtifact } from '../src/lib/platformArtifactRegistry.js';

test('ready artifacts cannot transition or be rewritten', () => {
  assert.equal(artifactStateTransition('uploading', 'verifying'), 'verifying');
  assert.equal(artifactStateTransition('verifying', 'ready'), 'ready');
  assert.throws(() => artifactStateTransition('ready', 'uploading'), /ARTIFACT_STATE_CONFLICT/);
  assert.throws(() => artifactStateTransition('failed', 'ready'), /ARTIFACT_STATE_CONFLICT/);
});

test('immutable Registry name depends on identity, relative path, and digest', () => {
  const digest = 'a'.repeat(64);
  const a = immutableArtifactFileName('set_abc', { path: 'models/model.bin', sha256: digest });
  assert.notEqual(a, immutableArtifactFileName('set_abc', { path: 'weights/model.bin', sha256: digest }));
  assert.throws(() => immutableArtifactFileName('../bad', { path: 'x', sha256: digest }));
});

test('Registry readback checksum is required before accepting a file', async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'fedops-registry-test-'));
  try {
    const sourcePath = path.join(dir, 'model.bin');
    const bytes = Buffer.from('test model payload');
    fs.writeFileSync(sourcePath, bytes);
    const file = { path: 'model.bin', size: bytes.length,
      sha256: crypto.createHash('sha256').update(bytes).digest('hex') };
    const registry = {
      async putRegistryFile({ filePath }) { assert.equal(filePath, sourcePath); },
      async downloadRegistryFile({ destination }) { fs.writeFileSync(destination, bytes); },
    };
    const result = await uploadVerifiedArtifact({ taskId: 'task', artifactSetId: 'set_abc',
      file, sourcePath, registry });
    assert.equal(result.sha256, file.sha256);
    await assert.rejects(() => uploadVerifiedArtifact({ taskId: 'task', artifactSetId: 'set_abc',
      file, sourcePath, registry: { ...registry,
        async downloadRegistryFile({ destination }) { fs.writeFileSync(destination, 'tampered'); } } }),
    /ARTIFACT_REGISTRY_CHECKSUM_MISMATCH/);
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
});
