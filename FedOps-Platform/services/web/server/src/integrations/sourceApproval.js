import {currentPublishedSourceAuthority,publishedDeliverySourceAuthority} from './sourceAuthority.js';
import {sourceServerMatches} from './sourceIdentity.js';
export const ANDROID_ARTIFACT_REVIEW_POLICY = 'TASK_AUTHORIZED';
// Operator-configured trust channel. No Owner-provided callback URL, redirects or cached approvals.
import crypto from 'node:crypto';
import got from 'got';
export function approvalTrustConfigured() {
  try { trust(); return true; } catch { return false; }
}
function trust() {
  const url = new URL(process.env.FEDOPS_SOURCE_APPROVAL_URL || '');
  const keyId = process.env.FEDOPS_SOURCE_APPROVAL_KEY_ID;
  const keys = JSON.parse(process.env.FEDOPS_SOURCE_APPROVAL_KEYS || '{}');
  const key = keys[keyId];
  if (url.username || url.password || url.hash || url.search ||
      (url.protocol !== 'https:' && !(url.protocol === 'http:' && process.env.FEDOPS_SOURCE_APPROVAL_ALLOW_HTTP === 'true')) ||
      !keyId || typeof key !== 'string' || key.length < 32 || !process.env.FEDOPS_SOURCE_SERVER_ID)
    throw new Error('ARTIFACT_APPROVAL_TRUST_UNCONFIGURED');
  return { url: url.href, keyId, key };
}
export function publishedApprovalOptions(set) {
  if (set.status !== 'published' || set.withdrawnAt)
    throw new Error('DELIVERY_REGISTRY_NOT_PUBLISHED');
  const publishedAt = new Date(set.publishedAt ?? NaN);
  if (!Number.isFinite(publishedAt.getTime()))
    throw new Error('DELIVERY_PUBLICATION_TIME_INVALID');
  return {publishedDelivery:true, publishedAt:publishedAt.toISOString()};
}
export async function verifySourceApproval(manifest, stage, manifestSha256, {publishedDelivery=false,publishedAt,trace}={}) {
  if (publishedDelivery && (stage !== 'verify' || typeof publishedAt !== 'string' || !Number.isFinite(Date.parse(publishedAt))))
    throw new Error('ARTIFACT_PUBLICATION_TIME_INVALID');
  let config;
  try { config = trust(); } catch { throw new Error('ARTIFACT_APPROVAL_TRUST_UNCONFIGURED'); }
  const sourceAuthority=sourceServerMatches(manifest,process.env.FEDOPS_SOURCE_SERVER_ID,manifestSha256)?null:
    await currentPublishedSourceAuthority(manifest) || (publishedDelivery && stage==='verify' ? await publishedDeliverySourceAuthority(manifest) : null);
  if(!sourceServerMatches(manifest,process.env.FEDOPS_SOURCE_SERVER_ID,manifestSha256)&&!sourceAuthority)throw new Error('ARTIFACT_SOURCE_SERVER_MISMATCH');
  trace?.('studio_authority_resolved');
  const nonce = crypto.randomBytes(24).toString('hex');
  let evidence;
  try {
    evidence = await got.post(config.url, { json: { manifest, stage, manifestSha256, nonce, ...(sourceAuthority?{sourceAuthority}:{}), ...(publishedDelivery?{publishedAt}:{}) },
      headers: { authorization: `Bearer ${config.key}`, 'x-fedops-key-id': config.keyId },
      followRedirect: false, retry: { limit: 0 }, timeout: { request: 15000 },
      ...(trace && {hooks:{afterResponse:[response=>{
        const {socket, dns, tcp, tls, request, firstByte, download, total}=response.timings?.phases ?? {};
        trace('studio_http_completed',{socketReused:response.request?.reusedSocket ?? null,socket,dns,tcp,tls,request,firstByte,download,total});
        return response;
      }]}}) }).json();
  } catch (error) {
    const status = error?.response?.statusCode;
    if (status === 401 || status === 403) {
      throw Object.assign(new Error('ARTIFACT_SOURCE_CALLBACK_AUTH_REJECTED'), { status });
    }
    if ([409,422].includes(status)) throw new Error('ARTIFACT_TRUSTED_APPROVAL_REJECTED');
    throw new Error('ARTIFACT_TRUSTED_APPROVAL_UNAVAILABLE');
  }
  if (publishedDelivery && evidence?.publishedAt !== publishedAt)
    throw new Error('ARTIFACT_PUBLICATION_TIME_MISMATCH');
  if (evidence?.approved !== true || evidence.registryEligible !== true || evidence.nonce !== nonce ||
      evidence.manifestSha256 !== manifestSha256 || evidence.stage !== stage ||
      evidence.snapshotDigest !== manifest.provenance.snapshotDigest ||
      evidence.sourceIdentityDigest !== manifest.provenance.source.sourceIdentityDigest ||
      evidence.approvalRecordDigest !== manifest.provenance.approvalRecordDigest ||
      evidence.runtimeEvidenceDigest !== manifest.provenance.runtimeEvidenceDigest)
    throw new Error('ARTIFACT_TRUSTED_APPROVAL_MISMATCH');
  const currentTaskPolicy = evidence.reviewPolicy === ANDROID_ARTIFACT_REVIEW_POLICY && ['OWNER_MANAGED','TASK_AUTHORIZED'].includes(evidence.reviewType);
  const historicalOwnerPolicy = evidence.reviewPolicy === 'OWNER_MANAGED' && evidence.reviewType === 'OWNER_MANAGED';
  if (['create','publish'].includes(stage) && !currentTaskPolicy && !historicalOwnerPolicy)
    throw new Error('ARTIFACT_OWNER_REVIEW_REQUIRED');
  if (manifest.publicationPolicy && (
      evidence.publicationPolicy?.schemaVersion !== '1.0.0' ||
      evidence.publicationPolicy?.stage !== 'server-artifact-publication' ||
      evidence.publicationPolicy?.deviceCertification !== 'not-certified' ||
      evidence.deviceCertification !== 'not-certified'))
    throw new Error('ARTIFACT_PUBLICATION_SCOPE_MISMATCH');
  return evidence;
}
