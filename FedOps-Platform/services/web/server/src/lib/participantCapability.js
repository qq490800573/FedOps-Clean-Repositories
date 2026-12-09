import { createHmac, timingSafeEqual } from 'node:crypto';
const secret = () => process.env.FEDOPS_TELEMETRY_SECRET || process.env.JWT_SECRET;
export const signParticipantCapability = (claims) => {
  if (!secret()) throw new Error('TELEMETRY_SIGNING_UNAVAILABLE');
  const body = Buffer.from(JSON.stringify({ ...claims, purpose: 'python-participant-telemetry', version: 1 })).toString('base64url');
  return `${body}.${createHmac('sha256', secret()).update(body).digest('base64url')}`;
};
export const verifyParticipantCapability = (token) => {
  const [body, signature, extra] = String(token).split('.');
  if (!body || !signature || extra || !secret()) throw new Error('INVALID_PARTICIPANT_CAPABILITY');
  const actual = Buffer.from(signature); const expected = Buffer.from(createHmac('sha256', secret()).update(body).digest('base64url'));
  if (actual.length !== expected.length || !timingSafeEqual(actual, expected)) throw new Error('INVALID_PARTICIPANT_CAPABILITY');
  const claims = JSON.parse(Buffer.from(body, 'base64url').toString());
  if (claims.purpose !== 'python-participant-telemetry' || claims.version !== 1 || claims.expiresAt <= Date.now() / 1000) throw new Error('EXPIRED_PARTICIPANT_CAPABILITY');
  return claims;
};
