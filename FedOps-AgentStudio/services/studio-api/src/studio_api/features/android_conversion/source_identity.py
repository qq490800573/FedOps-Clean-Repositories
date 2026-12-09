"""Exact operator-authorized historical Source reconciliation; no global alias."""
import json
import os


def source_server_matches(manifest, manifest_sha256):
    source=manifest.get('provenance',{}).get('source',{})
    canonical=os.environ.get('FEDOPS_SOURCE_SERVER_ID')
    if not canonical or not source:return False
    if source.get('serverId')==canonical:return True
    provenance=manifest['provenance']
    expected={'historicalServerId':source.get('serverId'),'canonicalServerId':canonical,
        **{k:source.get(k) for k in ('taskId','accountKey','releaseId','revision','modelVersionId','sourceIdentityDigest','sourceReleaseBundleSha256','sourceReleaseManifestSha256','checkpointSha256')},
        'snapshotDigest':provenance.get('snapshotDigest'),'approvalRecordDigest':provenance.get('approvalRecordDigest'),'manifestSha256':manifest_sha256}
    try:
        rows=json.loads(os.environ.get('FEDOPS_SOURCE_IDENTITY_RECONCILIATIONS','[]'))
        return isinstance(rows,list) and len(rows)<=64 and all(v is not None for v in expected.values()) and any(isinstance(row,dict) and row==expected and all(type(row[k]) is type(v) for k,v in expected.items()) for row in rows)
    except (ValueError,TypeError):return False


def reconciled_run_matches(run, current, authority=None):
    """Require live-session Source equality except the explicitly reconciled server label."""
    historical=(run.get('result') or {}).get('sourceProvenance') or {}
    if historical.get('sourceIdentityDigest')==current.get('sourceIdentityDigest'):
        return True
    allowed_current=[os.environ.get('FEDOPS_SOURCE_SERVER_ID')]+(authority.get('historicalServerIds',[]) if authority else [])
    if current.get('serverId') not in allowed_current:
        return False
    ignored={'serverId','sourceIdentityDigest','verifiedAt','releaseStatusAtVerification'}
    if {k:v for k,v in historical.items() if k not in ignored}!={k:v for k,v in current.items() if k not in ignored}:
        return False
    try:
        from studio_runtime.android_source import verify_provenance
        from studio_runtime.android_source_snapshot import build_source_snapshot,source_snapshot_root
        from studio_runtime.android_source_registry import registry_projection
        from studio_runtime.device_contract_snapshot import digest
        from .source_conversion import output_root
        from .owner_review import load_owner_review
        from ..federated_learning.device_artifact_local_verify import snapshot_store_root
        verify_provenance(historical)
        verify_provenance(current)
        snapshot=build_source_snapshot(output_root(),run)
        if (authority and authority.get('canonicalServerId')==os.environ.get('FEDOPS_SOURCE_SERVER_ID')
                and historical.get('serverId') in authority.get('historicalServerIds',[])):
            # Caller obtained this binding from the authenticated session's exact configured origin.
            # exact_source already checks current Published bytes and real Task ownership.
            return True
        review=load_owner_review(source_snapshot_root(snapshot_store_root(),historical),snapshot,run)
        manifest,_=registry_projection(output_root(),run,snapshot,review)
        return source_server_matches(manifest,digest(manifest))
    except (ValueError,RuntimeError,OSError,KeyError):
        return False


def authority_bindings():
    try:
        rows=json.loads(os.environ.get('FEDOPS_SOURCE_AUTHORITIES','[]'))
        return rows if isinstance(rows,list) and len(rows)<=16 else []
    except (ValueError,TypeError):return []


def session_authority(session):
    from ...server_profiles import session_server
    selected=session_server(session)
    for row in authority_bindings():
        if (row.get('schemaVersion')=='1.0.0' and row.get('canonicalServerId')==os.environ.get('FEDOPS_SOURCE_SERVER_ID')
                and selected.web_url.rstrip('/') in row.get('sessionBaseUrls',[])
                and selected.id in [row['canonicalServerId']]+row.get('historicalServerIds',[])):
            return row
    return None


def canonical_session_server_id(session):
    from ...server_profiles import session_server
    authority=session_authority(session)
    return authority['canonicalServerId'] if authority else session_server(session).id


def authority_matches_source(manifest,proof):
    if not isinstance(proof,dict):return False
    s=manifest.get('provenance',{}).get('source',{})
    for row in authority_bindings():
        if (row.get('canonicalServerId')!=os.environ.get('FEDOPS_SOURCE_SERVER_ID')
                or s.get('serverId') not in row.get('historicalServerIds',[])):continue
        expected={'schemaVersion':'1.0.0','authorityId':row.get('authorityId'),
            'canonicalServerId':row.get('canonicalServerId'),'historicalServerId':s.get('serverId'),
            'backendBaseUrl':row.get('backendBaseUrl'),'ownerId':proof.get('ownerId'),
            **{k:s.get(k) for k in ('taskId','accountKey','releaseId','revision','modelVersionId','sourceIdentityDigest','sourceReleaseBundleSha256','sourceReleaseManifestSha256','checkpointSha256','parameterSignatureFingerprint')}}
        import re
        if (all(v is not None for v in expected.values()) and re.fullmatch('[a-f0-9]{24}',str(proof.get('ownerId','')))
                and proof==expected and all(type(proof[k]) is type(v) for k,v in expected.items())):return True
    return False
