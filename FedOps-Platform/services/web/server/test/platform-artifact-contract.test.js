import test from 'node:test';
import assert from 'node:assert/strict';
import { validatePlatformArtifactContract as validate } from '../src/lib/platformArtifactContracts.js';
import { bundle, device, binding, artifactSet } from './fixtures/platform-artifact-samples.mjs';
const copy = v => structuredClone(v);
test('valid Device Bundle, Device Capability and Artifact Set contracts', () => {
  for (const [name, object] of [['device-bundle', bundle], ['device-capabilities', device], ['artifact-set', artifactSet], ['release-binding', binding]]) assert.equal(validate(name, object).valid, true, name);
});
test('Standard Python-only Release may omit Android artifacts', () => { const x=copy(binding); x.artifactSets=[]; assert.equal(validate('release-binding', x).valid, true); });
test('unknown major is rejected', () => { const x=copy(bundle); x.schemaVersion='2.0.0'; assert.equal(validate('device-bundle', x).valid, false); });
test('unsafe path is rejected', () => { for (const path of ['../etc/passwd','/root/file','a/../b','C:/a','a\\b']) { const x=copy(bundle); x.files[0].path=path; assert.equal(validate('device-bundle', x).valid, false, path); } });
test('duplicate file and parameter names are rejected', () => { const x=copy(bundle); x.files.push(copy(x.files[0])); assert.equal(validate('device-bundle', x).code, 'DUPLICATE_FILE'); const y=copy(bundle); y.modelContract.parameters.push(copy(y.modelContract.parameters[0])); assert.equal(validate('device-bundle',y).code,'DUPLICATE_PARAMETER'); });
test('invalid SHA-256 is rejected', () => { const x=copy(bundle); x.files[0].sha256='bad'; assert.equal(validate('device-bundle',x).valid,false); });
test('duplicate release binding is rejected', () => { const x=copy(binding); x.artifactSets.push(copy(x.artifactSets[0])); assert.equal(validate('release-binding', x).code, 'DUPLICATE_ARTIFACT_SET'); });
test('storage entries must match artifact files', () => { const x=copy(artifactSet); x.fileStorage[0].path='wrong'; assert.equal(validate('artifact-set',x).code,'STORAGE_FILE_MISMATCH'); });
test('invalid device minor range rejected', () => { const x=copy(device); x.supportedContracts[0].minMinor=2; assert.equal(validate('device-capabilities',x).code,'INVALID_VERSION_RANGE'); });
