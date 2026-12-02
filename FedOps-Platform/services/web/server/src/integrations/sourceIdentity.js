// Operator-scoped immutable identity reconciliation; never a server-wide alias.
export function sourceServerMatches(manifest, canonicalServerId, manifestSha256) {
 const s=manifest?.provenance?.source,p=manifest?.provenance;
 if(!canonicalServerId||!s)return false;
 if(s.serverId===canonicalServerId)return true;
 const expected={historicalServerId:s.serverId,canonicalServerId,taskId:s.taskId,accountKey:s.accountKey,releaseId:s.releaseId,revision:s.revision,modelVersionId:s.modelVersionId,sourceIdentityDigest:s.sourceIdentityDigest,sourceReleaseBundleSha256:s.sourceReleaseBundleSha256,sourceReleaseManifestSha256:s.sourceReleaseManifestSha256,checkpointSha256:s.checkpointSha256,snapshotDigest:p.snapshotDigest,approvalRecordDigest:p.approvalRecordDigest,manifestSha256};
 try {const rows=JSON.parse(process.env.FEDOPS_SOURCE_IDENTITY_RECONCILIATIONS||'[]');return Array.isArray(rows)&&rows.length<=64&&rows.some(r=>r&&Object.keys(r).length===Object.keys(expected).length&&Object.entries(expected).every(([k,v])=>v!==undefined&&r[k]===v));}catch{return false;}
}
