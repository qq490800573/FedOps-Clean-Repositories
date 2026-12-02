import test from 'node:test';
import assert from 'node:assert/strict';
import { createEmailVerifier } from '../src/lib/emailVerification.js';
import apiLogger from '../src/lib/apiLogger.js';

test('authentication requests and responses are not logged', async () => {
  const original = console.log;
  const logs = [];
  console.log = (...args) => logs.push(args);
  try {
    await apiLogger({ url: '/fedops/api/auth/email/verify', request: { body: { code: 'private-code' } } }, async () => {});
    assert.equal(logs.length, 0);
  } finally { console.log = original; }
});

test('external verification forwards only email/code over the configured API', async () => {
  const calls = [];
  const http = { post: async (...args) => { calls.push(args); return { data: { verified: true } }; } };
  const api = createEmailVerifier(http, { baseUrl: 'https://example.test/fedops/api/', transport: 'fedops-web' });
  await api.send('test@example.test');
  assert.equal(await api.verify('test@example.test', '123456'), true);
  assert.equal(calls[0][0], 'https://example.test/fedops/api/auth/email/send-verification');
  assert.deepEqual(calls[0][1], { email: 'test@example.test' });
  assert.deepEqual(calls[1][1], { email: 'test@example.test', code: '123456' });
  assert.deepEqual(calls[1][2], { timeout: 15000, maxRedirects: 0 });
});
test('invalid code returns false; upstream failures are not treated as success', async () => {
  const api = createEmailVerifier({ post: async () => { throw { response: { status: 400 } }; } },
    { baseUrl: 'https://example.test', transport: 'fedops-web' });
  assert.equal(await api.verify('test@example.test', 'wrong'), false);
  const unavailable = createEmailVerifier({ post: async () => { throw new Error('unavailable'); } },
    { baseUrl: 'https://example.test', transport: 'fedops-web' });
  await assert.rejects(unavailable.verify('test@example.test', '123456'), /unavailable/);
});
test('internal Gateway remains compatible', async () => {
  const calls = [];
  const http = { post: async (...args) => calls.push(args), get: async (...args) => {
    calls.push(args); return { data: { data: { verified: true } } };
  } };
  const api = createEmailVerifier(http, { baseUrl: 'http://gateway:8080' });
  await api.send('test@example.test');
  assert.equal(await api.verify('test@example.test', '123456'), true);
  assert.equal(calls[0][0], 'http://gateway:8080/members/emails/verification-requests');
  assert.equal(calls[1][0], 'http://gateway:8080/members/emails/verifications');
});
