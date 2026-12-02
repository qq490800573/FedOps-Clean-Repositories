import assert from 'node:assert/strict';
import test from 'node:test';
import { createRuntimeArtifactToken, verifyRuntimeArtifactToken } from '../src/lib/runtimeArtifactToken.js';
import { signParticipantCapability, verifyParticipantCapability } from '../src/lib/participantCapability.js';
import { buildDefaultTaskRuntimeContract } from '../src/lib/taskRuntimeContract.js';
import { getBundledBaselineSession } from '../src/lib/bundledBaseline.js';

process.env.JWT_SECRET = 'unit-test-only-not-a-deployment-key';
test('new Runtime capability is allocation-scoped and bounded; legacy remains readable', () => {
  const claims = { taskId: 'task-1', releaseId: 'release-1', modelVersionId: 'model-1', allocationId: 'allocation-1' };
  const decoded = verifyRuntimeArtifactToken(createRuntimeArtifactToken(claims, 99999999));
  assert.equal(decoded.version, 3);
  assert.equal(decoded.allocationId, claims.allocationId);
  assert.ok(decoded.expiresAt - decoded.issuedAt <= 7 * 86400);
  const legacy=verifyRuntimeArtifactToken(createRuntimeArtifactToken({ ...claims, allocationId: undefined }));
  assert.equal(legacy.version, 1);
  assert.ok(legacy.expiresAt > legacy.issuedAt);
  assert.ok(legacy.expiresAt - legacy.issuedAt <= 7 * 86400);
});
test('participant capability preserves exact identities and rejects alteration and expiration', () => {
  const claims = { sessionId: 'session-1', actorId: 'actor-1', taskId: 'task-1', runId: 'run-1',
    releaseId: 'release-1', expiresAt: Date.now() / 1000 + 30 };
  const token = signParticipantCapability(claims);
  assert.equal(verifyParticipantCapability(token).runId, claims.runId);
  assert.throws(() => verifyParticipantCapability('a'+token), /INVALID/);
  assert.throws(() => verifyParticipantCapability(signParticipantCapability({ ...claims, expiresAt: 1 })), /EXPIRED/);
});
test('new template stays on the proven Core while previous profile identities remain immutable', () => {
  const current = buildDefaultTaskRuntimeContract({ version: '0.20.0' });
  assert.equal(current.sourceRevision, 'ff5f44ddea2705c8d901a54a0272f517822da8f4');
  assert.equal(current.name, 'federated-task-v3');
  assert.equal(buildDefaultTaskRuntimeContract({ version: '0.19.0' }).sourceRevision, '733f1696edc234073f0c1cd1a96e6580bfbcffeb');
  assert.equal(getBundledBaselineSession().release.version, '0.19.1');
  assert.equal(getBundledBaselineSession('0.20.0').release.version, '0.20.0');
});
