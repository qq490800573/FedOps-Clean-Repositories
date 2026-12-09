// Delivery-only source identity gate. The caller must still verify publication,
// trusted approval, recipient, grant, and stored file integrity.
export async function assertDeliverySourceAuthority({manifest, binding, manifestSha256, sourceMatches, resolveAuthority}) {
  const source = manifest?.provenance?.source;
  if (!source?.serverId || !binding?.serverId) throw new Error('DELIVERY_SOURCE_BINDING_MISMATCH');
  if (source.serverId === binding.serverId) return;
  if (!binding.requestId || !binding.deviceId || !binding.recipientAccountId)
    throw new Error('DELIVERY_DEVICE_GRANT_REQUIRED');
  if (sourceMatches(manifest, binding.serverId, manifestSha256)) return;
  const evidence = await resolveAuthority(manifest, binding.serverId);
  if (!evidence || evidence.canonicalServerId !== binding.serverId || evidence.historicalServerId !== source.serverId ||
      ['taskId','releaseId','revision','modelVersionId','sourceIdentityDigest'].some(k => evidence[k] !== source[k]))
    throw new Error('DELIVERY_SOURCE_AUTHORITY_MISMATCH');
}
export function attachDeliverySourceProof(result, source, provenance) {
  if (source.serverId === result.serverId) return result;
  const proof = {schemaVersion:'1.0.0',trust:'authenticated-delivery-readback',
    deliveryServerId:result.serverId,sourceServerId:source.serverId,conversionRunId:provenance.conversionRunId};
  for (const key of ['deliveryReleaseId','recipientAccountId','deviceId','taskId','releaseId','revision',
    'sourceIdentityDigest','snapshotDigest','artifactSetId','artifactSetManifestSha256','requestId','requestAttempt','grantExpiresAt']) proof[key]=result[key];
  if (Object.values(proof).some(v=>v===null || v===undefined || v==='')) throw new Error('DELIVERY_SOURCE_PROOF_INCOMPLETE');
  return {...result,sourceAuthorityBinding:proof};
}
