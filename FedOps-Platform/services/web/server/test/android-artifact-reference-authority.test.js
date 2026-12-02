import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtemp, writeFile, rename, chmod, symlink, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { artifactReferenceAuthority } from '../src/services/androidArtifactReferenceAuthority.js';

test('operator reference scope, atomic replacement and fail-closed configuration', async () => {
  const dir = await mkdtemp(join(tmpdir(), 'fedops-reference-'));
  try {
    const path = join(dir, 'references.json');
    const scope = {taskId:'a'.repeat(24),modelVersionId:'b'.repeat(24),releaseId:'real-format',revision:3};
    const row = {...scope,artifactSetId:'source-'+'c'.repeat(64),manifestSha256:'d'.repeat(64)};
    const write = async references => {
      const candidate = join(dir, 'pending');
      await writeFile(candidate, JSON.stringify({schemaVersion:'1.0.0',references}), {mode:0o600});
      await rename(candidate,path);
    };
    const authority = artifactReferenceAuthority(path);
    assert.equal(await artifactReferenceAuthority()(scope),null);
    await assert.rejects(authority(scope),/DOWNLOAD_ARTIFACT_REFERENCE_UNAVAILABLE/);
    await write([row]);
    assert.deepEqual(await authority(scope),row);
    assert.equal(await authority({...scope,taskId:'f'.repeat(24)}),null);
    const next={...row,artifactSetId:'source-'+'e'.repeat(64)};
    await write([next]);
    assert.deepEqual(await authority(scope),next);
    await write([row,next]);
    await assert.rejects(authority(scope),/DOWNLOAD_ARTIFACT_REFERENCE_UNAVAILABLE/);
    await write([row]);
    const alias=join(dir,'alias');
    await symlink(path,alias);
    await assert.rejects(artifactReferenceAuthority(alias)(scope),/DOWNLOAD_ARTIFACT_REFERENCE_UNAVAILABLE/);
    await chmod(path,0o644);
    await assert.rejects(authority(scope),/DOWNLOAD_ARTIFACT_REFERENCE_UNAVAILABLE/);
  } finally {
    await rm(dir,{recursive:true,force:true});
  }
});
