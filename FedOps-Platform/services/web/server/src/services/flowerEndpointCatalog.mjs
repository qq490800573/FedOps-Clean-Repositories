/** P-FIT-34: publish location, never an FL execution token. Fail closed.
 * A dedicated Gateway authorization provider must verify each gRPC Join stream.
 */
import { readFileSync } from 'node:fs';
import { createHash } from 'node:crypto';

const dns = /^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$/;
const safeStr = x => typeof x === 'string' && x.length >= 1 && x.length <= 128;
export function expectedFlowerRuntimeHost(runtimeKey, campaignRunId, domain) {
  if (!safeStr(runtimeKey) || !safeStr(campaignRunId) || !dns.test(domain)) throw Error('FLOWER_DISCOVERY_SCOPE_INVALID');
  const part = s => createHash('sha256').update(s, 'utf8').digest('hex').slice(0, 12);
  return `rt-${part(runtimeKey)}-${part(campaignRunId)}.${domain}`;
}
export function resolvePublishedFlowerEndpoint({catalog, domain, runtimeKey, campaignRunId, releaseId, now = new Date()}) {
  if (catalog?.schemaVersion !== 'pfit34-route-catalog-v1' || !Array.isArray(catalog.entries)) return null;
  const host = expectedFlowerRuntimeHost(runtimeKey, campaignRunId, domain);
  const matching = catalog.entries.filter(e => e && e.runtimeKey === runtimeKey && e.campaignRunId === campaignRunId &&
    e.releaseId === releaseId && e.host === host && e.port === 443 && e.security === 'tls');
  if (matching.length !== 1) return null;
  const e = matching[0];
  if (e.state !== 'READY' || e.tlsVerified !== true || e.h2Verified !== true ||
      e.gatewayAuthorizationVerified !== true || e.routeAcceptedVerified !== true) return null;
  const expiry = Date.parse(e.expiresAt);
  if (!Number.isFinite(expiry) || expiry <= now.getTime() || expiry > now.getTime() + 10 * 60 * 1000) return null;
  return Object.freeze({ protocol: 'grpc', security: 'tls', host, port: 443, tlsServerName: host,
    expiresAt: e.expiresAt, purpose: 'endpoint-location-only',
    note: 'Transport discovery does not authorize Flower Join, FIT or device execution.' });
}
export function readVerifiedFlowerEndpoint(args) {
  // Both explicit enablement AND a controller-provided route catalog required.
  if (process.env.FEDOPS_FLOWER_GATEWAY_ENABLED !== 'true') return null;
  const file = process.env.FEDOPS_FLOWER_GATEWAY_CATALOG;
  const domain = process.env.FEDOPS_FLOWER_GATEWAY_DNS_SUFFIX;
  if (!file || !domain) return null;
  try {
    const catalog = JSON.parse(readFileSync(file,'utf8'));
    return resolvePublishedFlowerEndpoint({...args,catalog,domain});
  } catch { return null; }
}
