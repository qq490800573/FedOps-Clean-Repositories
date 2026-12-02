// Real Studio-built ZIP bytes, real Backend archive reader; mocked ModelVersion
// lookup only. No database connection, Candidate upload, or Publish operation.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import ModelVersion from '../src/models/model_version.js';
import { inspectReleaseArchive } from '../src/lib/taskReleases.js';

const fixtures = process.env.RELEASE_GRAPH_FIXTURES;
test('three distinct actual graph contracts survive Studio to Backend archive transfer', { skip: !fixtures }, async () => {
  const original = ModelVersion.findOne;
  try {
    for (const i of [0, 1, 2]) {
      const descriptor = JSON.parse(fs.readFileSync(path.join(fixtures, `fixture-${i}/model_release/manifest.json`)));
      ModelVersion.findOne = query => {
        assert.equal(query.taskId, 'a'.repeat(24));
        assert.equal(query._id, 'b'.repeat(24));
        return { lean: async () => ({ checksum: descriptor.sha256, parameterSignatureFingerprint: descriptor.parameterSignature.fingerprint }) };
      };
      const result = await inspectReleaseArchive(path.join(fixtures, `candidate-${i}.zip`), 'a'.repeat(24));
      assert.deepEqual(result.manifest.modelRelease.modelGraphDeclaration, descriptor.modelGraphDeclaration);
      assert(result.files.some(row => row.path === descriptor.modelGraphDeclaration.declarationPath));
      assert.equal(result.manifest.readiness.androidCompatibility.status, 'GRAPH_ATTESTED');
    }
  } finally {
    ModelVersion.findOne = original;
  }
});
