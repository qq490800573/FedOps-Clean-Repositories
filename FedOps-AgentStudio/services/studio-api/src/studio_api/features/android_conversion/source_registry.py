"""Existing Platform Registry adapter; exact source and trusted approval on every action."""
import base64
import hmac
import re
import json
import os
import tempfile
import threading
import weakref
from contextlib import contextmanager
import hashlib
import logging
import time
from pathlib import Path
from datetime import UTC, datetime
from studio_runtime.trusted_data_evidence import utc
from fastapi import APIRouter, HTTPException, Request
from pydantic import BaseModel, ConfigDict, Field
from studio_runtime.android_conversion_jobs import RUN_MANAGER
from studio_runtime.android_source import verify_provenance, published_approval_bundle, open_source_archive
from studio_runtime.android_source_snapshot import build_source_snapshot, source_snapshot_root
from studio_runtime.android_source_registry import registry_projection
from studio_runtime.device_contract_snapshot import canonical_bytes, digest
from studio_runtime.device_contract_snapshot_records import load_approved_snapshot_record
from ..federated_learning.device_artifact_local_verify import snapshot_store_root
from ..federated_learning.device_contract_approval import is_reviewer
from ...integrations.fedops_web import fedops_request, upload_fedops_binary, quote_segment, download_authenticated_fedops_artifact
from .source_conversion import output_root, conversion_run
from ...integrations.fedops_web import publication_diagnostic, publication_network_reason
from .source_review import source_snapshot

approval_router = APIRouter(prefix='/api/v1/internal', tags=['registry'])


_LOGGER = logging.getLogger(__name__)


@contextmanager
def _publication_phase_timing(phase):
    started=time.monotonic()
    try:
        yield
    finally:
        if os.environ.get('FEDOPS_ANDROID_PUBLICATION_TIMING','1')=='1':
            publication_diagnostic(
                "ANDROID_PUBLICATION_DETAIL phase=%s ms=%.2f",
                phase,
                (time.monotonic()-started)*1000,
            )

_ACTION_LOCKS = weakref.WeakValueDictionary()
_ACTION_LOCKS_GUARD = threading.Lock()


@contextmanager
def registry_operation(manifest):
    # Immutable ID includes server/account/source/configuration. No global selected Release.
    key=manifest['artifactSetId']
    with _ACTION_LOCKS_GUARD:
        lock=_ACTION_LOCKS.get(key)
        if lock is None:
            lock=threading.Lock();_ACTION_LOCKS[key]=lock
    if not lock.acquire(blocking=False): raise ValueError('REGISTRY_OPERATION_IN_PROGRESS')
    try: yield
    finally: lock.release()


class RegistryApprovalVerification(BaseModel):
    model_config = ConfigDict(extra='forbid')
    manifest: dict
    manifestSha256: str = Field(pattern=r'^[a-f0-9]{64}$')
    nonce: str = Field(pattern=r'^[a-f0-9]{48}$')
    stage: str = Field(pattern=r'^(create|verify|publish)$')
    sourceAuthority: dict | None = None
    publishedAt: str | None = Field(default=None, max_length=40)


def service_authenticated(request):
    try:
        keys=json.loads(os.environ.get('FEDOPS_SOURCE_APPROVAL_KEYS','{}'))
        key=keys.get(request.headers.get('x-fedops-key-id',''))
        if not isinstance(key,str) or len(key)<32: return False
        return hmac.compare_digest(request.headers.get('authorization','').encode(),('Bearer '+key).encode())
    except (ValueError,TypeError,AttributeError): return False


def publication_review(root,snapshot,run,legacy_digest=None):
    from .owner_review import load_owner_review,review_path
    path=review_path(root,snapshot)
    if path.exists() or path.is_symlink():
        owner=load_owner_review(root,snapshot,run)
        if legacy_digest is None or owner['approvalRecordDigest']==legacy_digest:return owner
    # Historical independent evidence may verify its existing bytes only, never create/publish under the new rule.
    if legacy_digest is not None:
        source=snapshot['sourceBinding']['sourceProvenance']
        from studio_runtime.device_contract_snapshot_records import record_paths
        old_path=record_paths(root,source['taskId'],source['modelVersionId'],snapshot['snapshotDigest'])['approved']
        if old_path.exists() or old_path.is_symlink():
            old=load_approved_snapshot_record(root,task_id=source['taskId'],model_version_id=source['modelVersionId'],snapshot_digest=snapshot['snapshotDigest'])
            if old['snapshot']==snapshot and old['approvalRecord']['approvalRecordDigest']==legacy_digest:return old['approvalRecord']
            raise ValueError('REGISTRY_APPROVAL_SOURCE_MISMATCH')
    # Pure technical evidence, not an invented human approval or a second queue.
    from .owner_review import technical
    artifact=technical(run,snapshot);source=snapshot['sourceBinding']['sourceProvenance']
    from studio_runtime.android_source_jobs import checked_release_bundle
    draft=checked_release_bundle(output_root(),run['result']).parent.parent/'snapshot-draft.json'
    if draft.is_symlink() or not draft.is_file() or json.loads(draft.read_text())!=snapshot:raise ValueError('SOURCE_SNAPSHOT_DRAFT_CHANGED')
    record={'schemaVersion':'1.0.0','recordType':'task-publication-technical-evidence',
        'reviewType':'TASK_AUTHORIZED','snapshotDigest':snapshot['snapshotDigest'],
        'sourceIdentityDigest':source['sourceIdentityDigest'],'accountKey':source['accountKey'],
        'runId':run['runId'],'artifactBundleSha256':artifact['archiveSha256'],
        'artifactInventoryDigest':digest(artifact['files'])}
    record['approvalRecordDigest']=digest(record)
    if legacy_digest is not None and record['approvalRecordDigest']!=legacy_digest:raise ValueError('TECHNICAL_EVIDENCE_DIGEST_MISMATCH')
    return record


def _projection_with_review(source, run_id, snapshot_digest, legacy_digest=None, *, fresh_snapshot=None, expected_projection=None, publication_time=None):
    verify_provenance(source)
    run=conversion_run(source['localProjectId'],source['accountKey'],run_id)
    if run.get('localProjectId') != source['localProjectId'] or (run.get('result') or {}).get('sourceProvenance') != source:
        raise ValueError('REGISTRY_SOURCE_RUN_MISMATCH')
    from studio_runtime.authorized_source_declaration import read_authorized_declaration, configured_declaration_verifier
    result = run['result']
    authorization_digest = result.get('externalDeclarationAuthorizationDigest')
    if authorization_digest is not None:
        job = output_root() / source['sourceIdentityDigest'] / run_id
        declaration = read_authorized_declaration(job / 'authorized-declaration.json', job / 'input', source, configured_declaration_verifier(source, publication_time=publication_time))
        if digest(declaration) != authorization_digest:
            raise ValueError('EXTERNAL_DECLARATION_DIGEST_MISMATCH')
        from studio_runtime.android_source_jobs import checked_release_bundle
        archive = checked_release_bundle(output_root(), result)
        try:
            with open_source_archive(archive) as bundle:
                embedded = bundle.read('contracts/source-declaration-authorization.json')
        except KeyError as exc:
            raise ValueError('EXTERNAL_DECLARATION_BUNDLE_MISSING') from exc
        if embedded != canonical_bytes(declaration):
            raise ValueError('EXTERNAL_DECLARATION_BUNDLE_MISMATCH')
    # Only the ORT server-publication path has the full training-proof
    # verification in source_snapshot. Keep legacy/inference reconstruction.
    reuse_snapshot=(fresh_snapshot is not None
        and run['result'].get('builderProfile') == 'ort-training-v1'
        and fresh_snapshot['contracts']['runtimeRequirements'].get('publicationPolicy') is not None)
    if not reuse_snapshot:
        with _publication_phase_timing('projection_build_snapshot'):
            snapshot=build_source_snapshot(output_root(),run, **(
                {'publication_time':publication_time} if publication_time is not None else {}))
    else:
        # Only a freshly rebuilt snapshot from this invocation of session_projection.
        # No cross-file, cross-request, or cross-job caching of source/authorization.
        snapshot=fresh_snapshot
        binding=snapshot['sourceBinding']
        if (binding['sourceProvenance'] != source or binding['conversionRunId'] != run_id
                or binding['bundleSha256'] != run['result']['archiveSha256']
                or run.get('runId') != run_id or run.get('status') != 'succeeded'
                or run.get('kind') != 'generic-device-artifact-verify'
                or run['result'].get('runId') != run_id
                or run['result'].get('sourceIdentityDigest') != source['sourceIdentityDigest']
                or any(run['result'].get(k) != 'PASS' for k in
                       ('onnxNumerics','parameterVerification','parameterArchiveVerification'))):
            raise ValueError('REGISTRY_SOURCE_RUN_MISMATCH')
    if snapshot['snapshotDigest'] != snapshot_digest: raise ValueError('REGISTRY_SNAPSHOT_MISMATCH')
    root=source_snapshot_root(snapshot_store_root(),source)
    with _publication_phase_timing('projection_publication_review'):
        review=publication_review(root,snapshot,run,legacy_digest)
    if (expected_projection is not None and reuse_snapshot and legacy_digest is None
            and run['result'].get('builderProfile') == 'ort-training-v1'
            and snapshot['contracts']['runtimeRequirements'].get('publicationPolicy') is not None):
        with _publication_phase_timing('projection_recheck_inputs'):
            manifest,payloads=_recheck_projected_inputs(run,snapshot,review,expected_projection)
    else:
        with _publication_phase_timing('projection_registry_payloads'):
            manifest,payloads=registry_projection(output_root(),run,snapshot,review)
    return manifest,payloads,review


def _recheck_projected_inputs(run,snapshot,review,expected_projection):
    """Revalidate every input to the deterministic ORT projection, not a cached approval.

    Caller has just rebuilt the entire Snapshot (including input hashes, provider
    contracts and server training proof) and re-read technical/approval evidence.
    The initial manifest and bytes are local to this register operation only.
    Registry runtime capability evidence is evaluated again here. Exact archive
    SHA/size plus canonical generated input bytes bind every projected payload.
    Any mismatch fails closed; final Verify/Publish still rebuild the projection.
    """
    from studio_runtime.android_source_registry import registry_runtime
    from studio_runtime.android_source_jobs import checked_release_bundle
    manifest,payloads=expected_projection
    source=snapshot['sourceBinding']['sourceProvenance']
    runtime,evidence,profile=registry_runtime(snapshot)
    policy=snapshot['contracts']['runtimeRequirements']['publicationPolicy']
    if (manifest['runtime'] != runtime or manifest['capabilityProfile'] != profile
            or manifest.get('publicationPolicy') != policy
            or manifest['provenance']['conversionRunId'] != run['runId']
            or manifest['provenance']['source'] != source
            or manifest['provenance']['snapshotDigest'] != snapshot['snapshotDigest']
            or manifest['provenance']['approvalRecordDigest'] != review['approvalRecordDigest']
            or manifest['provenance']['runtimeEvidenceDigest'] != evidence['evidenceDigest']):
        raise ValueError('REGISTRY_SOURCE_CHANGED')
    generated={
        'contracts/snapshot.json':snapshot,
        'contracts/approval-record.json':review,
        'contracts/runtime-capability-evidence.json':evidence,
        'contracts/runtime-target.json':runtime,
        'contracts/source-provenance.json':source,
    }
    for name,value in generated.items():
        if canonical_bytes(value) != payloads[name]:
            raise ValueError('REGISTRY_SOURCE_CHANGED')
    archive=checked_release_bundle(output_root(),run['result'])
    descriptor=next(f for f in manifest['files'] if f['path']=='source-bundle.zip')
    expected_sha=descriptor['sha256']
    if (run['result']['archiveSha256'] != expected_sha
            or snapshot['sourceBinding']['bundleSha256'] != expected_sha
            or manifest['provenance']['bundleSha256'] != expected_sha):
        raise ValueError('REGISTRY_SOURCE_CHANGED')
    actual=hashlib.sha256();size=0
    with archive.open('rb') as content:
        while chunk:=content.read(1024*1024):
            size+=len(chunk)
            if size>descriptor['size']:raise ValueError('REGISTRY_SOURCE_CHANGED')
            actual.update(chunk)
    if size!=descriptor['size'] or actual.hexdigest()!=expected_sha:
        raise ValueError('REGISTRY_SOURCE_CHANGED')
    return manifest,payloads


def projection_for_source(source, run_id, snapshot_digest, legacy_digest=None):
    manifest,payloads,_=_projection_with_review(source,run_id,snapshot_digest,legacy_digest)
    return manifest,payloads


@approval_router.post('/source-approvals/verify')
def verify_trusted_approval(request:Request, body:RegistryApprovalVerification):
    if not service_authenticated(request): raise HTTPException(401,'REGISTRY_SERVICE_AUTH_REQUIRED')
    try:
        provenance=body.manifest['provenance']; source=provenance['source']
        from .source_identity import source_server_matches,authority_matches_source
        if body.sourceAuthority is not None and not authority_matches_source(body.manifest,body.sourceAuthority):
            raise ValueError('REGISTRY_SOURCE_AUTHORITY_MISMATCH')
        if not source_server_matches(body.manifest, body.manifestSha256) and not authority_matches_source(body.manifest,body.sourceAuthority):
            raise ValueError('REGISTRY_SERVER_AUDIENCE_MISMATCH')
        publication = {}
        if body.publishedAt is not None:
            if body.stage != 'verify' or not re.fullmatch(
                    r'\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}Z', body.publishedAt):
                raise ValueError('REGISTRY_PUBLICATION_TIME_INVALID')
            published_at = utc(body.publishedAt)
            if published_at > datetime.now(UTC):
                raise ValueError('REGISTRY_PUBLICATION_TIME_INVALID')
            publication['publication_time'] = published_at
        # Share only digest-verified immutable bytes. Live source, review,
        # signature and revocation checks still run for every callback.
        with published_approval_bundle():
            expected,_,review=_projection_with_review(source,provenance['conversionRunId'],provenance['snapshotDigest'],
                legacy_digest=provenance['approvalRecordDigest'] if body.stage=='verify' else None, **publication)
        if expected != body.manifest or digest(expected) != body.manifestSha256:
            raise ValueError('REGISTRY_MANIFEST_SOURCE_MISMATCH')
        # Respond using the same review that produced the exact manifest just checked.
        if review['approvalRecordDigest'] != provenance['approvalRecordDigest']:
            raise ValueError('REGISTRY_APPROVAL_SOURCE_MISMATCH')
        owner_id=review.get('reviewerIdentity') if review.get('reviewType')=='OWNER_MANAGED' else (review.get('approvalAudit') or {}).get('submittedByFedOpsUserId')
        # A genuine historical reviewer is audit data, not the current publication authority.
        # The Backend rechecks the actual publisher before/after its CAS; keep exact Source account binding.
        if body.sourceAuthority is not None and source['accountKey']!=body.sourceAuthority['accountKey']:
            raise ValueError('REGISTRY_SOURCE_ACCOUNT_MISMATCH')
        response = {'sourceAccountKey':source['accountKey'],'taskId':source['taskId'],'sourceOwnerId':owner_id,'reviewPolicy':'TASK_AUTHORIZED','reviewType':review.get('reviewType','INDEPENDENT_REVIEW'),'approved':True,'registryEligible':True,'nonce':body.nonce,'stage':body.stage,
            'manifestSha256':body.manifestSha256,'snapshotDigest':provenance['snapshotDigest'],
            'sourceIdentityDigest':source['sourceIdentityDigest'],'approvalRecordDigest':provenance['approvalRecordDigest'],
            'runtimeEvidenceDigest':provenance['runtimeEvidenceDigest']}
        if expected.get('publicationPolicy'):
            response.update(publicationPolicy=expected['publicationPolicy'],deviceCertification='not-certified')
        if body.publishedAt is not None:
            response['publishedAt'] = body.publishedAt
        return response
    except (KeyError,ValueError,RuntimeError,OSError):
        raise HTTPException(409,'TRUSTED_SOURCE_APPROVAL_OR_RUNTIME_REJECTED') from None


def registry_http(session,path,**kwargs):
    try: return fedops_request(session,path,**kwargs)
    except PermissionError as exc:
        code = getattr(exc, 'public_code', 'TASK_ACCESS_DENIED')
        stage = {
            'ARTIFACT_SOURCE_CALLBACK_AUTH_REJECTED': 'source-callback',
            'ARTIFACT_REGISTRY_AUTH_REJECTED': 'registry-authorization',
        }.get(code, 'backend-authorization')
        raise RegistryRecoveryError(code, stage, False, getattr(exc, 'http_status', 403)) from None
    except RuntimeError as exc:
        import urllib.error
        cause=exc.__cause__
        if isinstance(cause,urllib.error.HTTPError):
            # Preserve only documented, credential-free Registry codes from transport diagnostics.
            known={'ARTIFACT_REGISTRY_AUTH_REJECTED','ARTIFACT_REGISTRY_UPSTREAM_UNAVAILABLE','ARTIFACT_REGISTRY_REQUEST_REJECTED','ARTIFACT_REGISTRY_TOKEN_NOT_CONFIGURED','ARTIFACT_STATE_CONFLICT','ARTIFACT_UPLOAD_IN_PROGRESS','ARTIFACT_VERIFY_LEASE_LOST',
                'ARTIFACT_SOURCE_MANIFEST_CONFLICT','ARTIFACT_IDENTITY_CONFLICT','ARTIFACT_NOT_VERIFIED',
                'ARTIFACT_TRUSTED_APPROVAL_REJECTED','ARTIFACT_APPROVAL_TRUST_UNCONFIGURED',
                'ARTIFACT_TRUSTED_APPROVAL_UNAVAILABLE','ARTIFACT_REGISTRY_CHECKSUM_MISMATCH',
                'ARTIFACT_SOURCE_RELEASE_MISMATCH','ARTIFACT_SOURCE_ACCOUNT_MISMATCH',
                'ARTIFACT_SOURCE_SERVER_MISMATCH','ARTIFACT_SOURCE_DIGEST_MISMATCH',
                'ARTIFACT_SOURCE_RELEASE_NOT_CURRENT_PUBLISHED','ARTIFACT_SOURCE_AUTHORITY_UNAVAILABLE'}
            match=re.search(r'"code"\s*:\s*"(ARTIFACT_[A-Z_]+)"',str(exc))
            if match and match.group(1) in known:
                raise RegistryRecoveryError(match.group(1), 'backend-validation', False, cause.code) from exc
            code={400:'REGISTRY_BAD_REQUEST',404:'REGISTRY_NOT_FOUND',409:'REGISTRY_CONFLICT',
                422:'REGISTRY_CONTRACT_REJECTED',503:'REGISTRY_SERVICE_UNAVAILABLE'}.get(cause.code,'REGISTRY_HTTP_ERROR')
            raise ValueError(code) from exc
        if isinstance(cause, json.JSONDecodeError):
            raise RegistryRecoveryError('REGISTRY_RESPONSE_INVALID', 'readback', False, 502) from None
        raise ValueError('REGISTRY_NETWORK_UNAVAILABLE') from exc


def registry_capabilities(session,task_id):
    try:
        result=registry_http(session,f'task-releases/tasks/{quote_segment(task_id)}/platform-artifact-capabilities')
        if result.get('sourceBound') is not True or '1.2.0' not in result.get('schemaVersions',[]):
            raise ValueError('REGISTRY_SOURCE_CONTRACT_UNSUPPORTED')
        if result.get('trustedApprovalConfigured') is not True: raise ValueError('REGISTRY_APPROVAL_TRUST_UNCONFIGURED')
        if not result.get('independentPublish') or not result.get('ownerDownloads'):
            raise ValueError('REGISTRY_PUBLICATION_OR_DOWNLOAD_UNSUPPORTED')
        return result
    except ValueError as exc:
        if str(exc)=='REGISTRY_NOT_FOUND': raise ValueError('REGISTRY_SOURCE_API_UNAVAILABLE') from None
        raise


@published_approval_bundle()
def session_projection(project,account,session,project_id,run_id,snapshot_digest=None, *, expected_projection=None):
    with _publication_phase_timing('source_snapshot'):
        snapshot,_=source_snapshot(project,account,session,project_id,run_id)
    from .task_authorization import task_developer
    with _publication_phase_timing('task_authorization_before'):
        task_developer(account,session,snapshot['modelIdentity']['taskId'])
    if snapshot_digest is not None and snapshot_digest != snapshot['snapshotDigest']:
        raise ValueError('REVIEWED_SOURCE_SNAPSHOT_DIGEST_MISMATCH')
    source=snapshot['sourceBinding']['sourceProvenance']
    with _publication_phase_timing('capabilities'):
        capabilities=registry_capabilities(session,source['taskId'])
    if snapshot['contracts']['runtimeRequirements'].get('publicationPolicy') and 'server-artifact-publication-v1' not in capabilities.get('publicationPolicies',[]):
        raise ValueError('REGISTRY_SERVER_PUBLICATION_POLICY_UNSUPPORTED')
    with _publication_phase_timing('source_projection'):
        manifest,payloads,_=_projection_with_review(source,run_id,snapshot['snapshotDigest'],fresh_snapshot=snapshot,expected_projection=expected_projection)
        result=manifest,payloads
    with _publication_phase_timing('task_authorization_after'):
        task_developer(account,session,source['taskId'])
    return result


def registry_prefix(manifest):
    return f'task-releases/tasks/{quote_segment(manifest["taskId"])}/platform-artifacts/{quote_segment(manifest["artifactSetId"])}'


def verify_readback(remote,manifest):
    if (not isinstance(remote,dict) or remote.get('artifactSetId') != manifest['artifactSetId'] or
        remote.get('taskId') != manifest['taskId'] or remote.get('modelVersionId') != manifest['modelVersionId'] or
        remote.get('schemaVersion') != '1.2.0' or remote.get('manifest') != manifest or
        remote.get('provenance') != manifest['provenance'] or remote.get('manifestSha256') != digest(manifest)):
        raise ValueError('REGISTRY_SOURCE_READBACK_MISMATCH')
    if remote.get('status') not in ('uploading','verifying','ready','failed','published'):
        raise ValueError('REGISTRY_STATUS_UNSUPPORTED')
    expected=[{k:f[k] for k in ('path','size','sha256')} for f in manifest['files']]
    if not isinstance(remote.get('files'), list) or any(not isinstance(f, dict) for f in remote['files']):
        raise RegistryRecoveryError('REGISTRY_RESPONSE_INVALID', 'readback', False, 502)
    actual=[{k:f.get(k) for k in ('path','size','sha256')} for f in remote.get('files',[])]
    if actual != expected: raise ValueError('REGISTRY_INVENTORY_READBACK_MISMATCH')
    for file in remote['files']:
        if file.get('fileId') != base64.urlsafe_b64encode(file['path'].encode()).decode().rstrip('='):
            raise ValueError('REGISTRY_FILE_ID_MISMATCH')
    return remote


def read_registry(project,account,session,project_id,run_id):
    manifest,_=session_projection(project,account,session,project_id,run_id)
    try: return verify_readback(registry_http(session,registry_prefix(manifest)),manifest)
    except ValueError as exc:
        if str(exc)=='REGISTRY_NOT_FOUND':
            return {'status':'not-registered','artifactSetId':manifest['artifactSetId'],'manifestSha256':digest(manifest),
                'manifest':manifest,'provenance':manifest['provenance'],'files':[]}
        raise registry_action_failure(exc, 'readback') from None


def recovery_readiness(project,account,session,project_id,run_id,expected):
    """Current-session GET-only preview. A declaration is never a stored-byte receipt."""
    stage='preflight';files=[];binding={};remote=None
    try:
        manifest,payloads=session_projection(project,account,session,project_id,run_id,expected['snapshotDigest'])
        source=manifest['provenance']['source']
        run=RUN_MANAGER.get(run_id,account.account_key)
        if (run.get('status')!='succeeded' or run.get('kind')!='generic-device-artifact-verify' or
                run.get('localProjectId')!=project_id or (run.get('result') or {}).get('builderProfile','inference')!=expected['builderProfile']):
            raise ValueError('REGISTRY_RECOVERY_RUN_PROFILE_MISMATCH')
        if (source['releaseId']!=expected['releaseId'] or source['revision']!=expected['revision'] or
                source['localProjectId']!=project_id or source['accountKey']!=account.account_key or
                manifest['provenance']['conversionRunId']!=run_id or manifest['provenance']['snapshotDigest']!=expected['snapshotDigest'] or
                manifest['artifactSetId']!=expected['artifactSetId'] or digest(manifest)!=expected['manifestSha256']):
            raise ValueError('REGISTRY_RECOVERY_BINDING_MISMATCH')
        binding={k:source[k] for k in ('serverId','accountKey','localProjectId','taskId','releaseId','revision','sourceIdentityDigest')}
        binding.update(runId=run_id,builderProfile=expected['builderProfile'],snapshotDigest=expected['snapshotDigest'],
            snapshotStatus='approved',artifactSetId=manifest['artifactSetId'],manifestSha256=digest(manifest))
        stage='read';prefix=registry_prefix(manifest)
        remote=verify_readback(registry_http(session,prefix),manifest)
        files=[{k:f[k] for k in ('path','fileId','size','sha256')} | {'inspection':'unconfirmed'} for f in remote['files']]
        if not files:raise ValueError('REGISTRY_EMPTY_INVENTORY')
        for file in files:
            data=payloads[file['path']]
            if len(data)!=file['size'] or hashlib.sha256(data).hexdigest()!=file['sha256']:
                raise ValueError('REGISTRY_UPLOAD_INTEGRITY_MISMATCH')
        stage='inspect'
        if registry_capabilities(session,manifest['taskId']).get('uploadInspectionV1') is not True:
            raise ValueError('REGISTRY_RECOVERY_INSPECTION_UNSUPPORTED')
        first_error=None
        for file in files:
            try:
                proof=registry_http(session,prefix+'/files/'+file['fileId']+'/verification')
                if not isinstance(proof,dict):raise ValueError('REGISTRY_INSPECTION_RESPONSE_INVALID')
                if (proof.get('artifactSetId')!=manifest['artifactSetId'] or proof.get('manifestSha256')!=digest(manifest) or proof.get('path')!=file['path']):
                    raise ValueError('REGISTRY_INSPECTION_IDENTITY_MISMATCH')
                if proof.get('status')=='present':
                    if type(proof.get('size')) is int:file['actualSize']=proof['size']
                    if isinstance(proof.get('sha256'),str):file['actualSha256']=proof['sha256']
                    file['inspection']='present' if type(proof.get('size')) is int and proof['size']==file['size'] and proof.get('sha256')==file['sha256'] else 'inconsistent'
                    if file['inspection']=='inconsistent':raise ValueError('REGISTRY_STORED_INTEGRITY_MISMATCH')
                elif proof.get('status')=='missing': file['inspection']='missing'
                else: raise ValueError('REGISTRY_INSPECTION_UNCONFIRMED')
            except PermissionError: raise
            except (ValueError,RuntimeError,OSError) as exc:
                # Backend rejects corrupt bytes rather than returning a bogus positive receipt.
                if str(exc)=='ARTIFACT_REGISTRY_CHECKSUM_MISMATCH':file['inspection']='inconsistent'
                if first_error is None:first_error=exc
                if str(exc) not in ('ARTIFACT_REGISTRY_CHECKSUM_MISMATCH','REGISTRY_STORED_INTEGRITY_MISMATCH'):break
        if first_error is not None: raise first_error
        stage='readback'
        current,_=session_projection(project,account,session,project_id,run_id,expected['snapshotDigest'])
        if current!=manifest:raise ValueError('REGISTRY_SOURCE_CHANGED')
        remote=verify_readback(registry_http(session,prefix),manifest)
        if remote['status'] not in ('uploading','failed','verifying','ready','published'):
            raise ValueError('REGISTRY_STATUS_UNSUPPORTED')
        if remote['status'] in ('ready','published','verifying') and any(f['inspection']!='present' for f in files):
            raise ValueError('REGISTRY_STORED_FILES_INCOMPLETE')
        return {'status':'PASS','allowedRecovery':remote['status'] in ('uploading','failed','verifying'),
            'stage':'complete','binding':binding,'registryStatus':remote['status'],'files':files,'error':None}
    except PermissionError: raise
    except (ValueError,RuntimeError,OSError,KeyError,TypeError,AttributeError) as exc:
        code=str(exc)
        if not code.isupper() or not code.replace('_','').isalnum():code='REGISTRY_RECOVERY_CHECK_FAILED'
        status=503 if code in ('REGISTRY_NETWORK_UNAVAILABLE','REGISTRY_SERVICE_UNAVAILABLE') else 404 if code=='REGISTRY_NOT_FOUND' else 409
        cause=exc
        while cause is not None:
            import urllib.error
            if isinstance(cause,urllib.error.HTTPError):status=cause.code;break
            cause=cause.__cause__
        return {'status':'BLOCKED','allowedRecovery':False,'stage':stage,'binding':binding,
            'registryStatus':remote.get('status') if remote else None,'files':files,
            'error':{'code':code,'stage':stage,'httpStatus':status,'retryable':status in (408,429,503)}}


def register_source(project,account,session,project_id,run_id,snapshot_digest,progress=None):
    manifest,payloads=session_projection(project,account,session,project_id,run_id,snapshot_digest)
    with registry_operation(manifest):
        return _register_source(project,account,session,project_id,run_id,snapshot_digest,manifest,payloads,progress)


class RegistryRecoveryError(ValueError):
    def __init__(self, code, stage, retryable=False, http_status=409):
        super().__init__(code)
        self.stage = stage
        self.retryable = retryable
        self.http_status = http_status


def registry_action_failure(exc,stage):
    if isinstance(exc, RegistryRecoveryError):
        return exc
    if isinstance(exc, TimeoutError):
        return RegistryRecoveryError('REGISTRY_UPSTREAM_TIMEOUT', stage, True, 504)
    if isinstance(exc, ConnectionError):
        return RegistryRecoveryError('REGISTRY_NETWORK_UNAVAILABLE', stage, True, 503)
    reason=publication_network_reason(exc)
    if reason:
        return RegistryRecoveryError('REGISTRY_UPSTREAM_TIMEOUT' if reason[0]=='TimeoutError' else 'REGISTRY_NETWORK_UNAVAILABLE', stage, reason[2], 504 if reason[0]=='TimeoutError' else 503)
    code=str(exc)
    if not code.isupper() or not code.replace('_','').isalnum():
        code='REGISTRY_UPLOAD_FAILED' if stage=='upload' else 'REGISTRY_REQUEST_FAILED'
    status=503 if code in ('REGISTRY_NETWORK_UNAVAILABLE','REGISTRY_SERVICE_UNAVAILABLE','ARTIFACT_APPROVAL_TRUST_UNCONFIGURED','ARTIFACT_TRUSTED_APPROVAL_UNAVAILABLE') else 409
    cause=exc
    while cause is not None:
        import urllib.error
        if isinstance(cause,urllib.error.HTTPError):status=cause.code;break
        cause=cause.__cause__
    retryable=code in {'REGISTRY_UPLOAD_FAILED','REGISTRY_NETWORK_UNAVAILABLE','REGISTRY_SERVICE_UNAVAILABLE',
        'ARTIFACT_UPLOAD_IN_PROGRESS','ARTIFACT_VERIFY_LEASE_LOST','ARTIFACT_TRUSTED_APPROVAL_UNAVAILABLE'} or status in (408,429,502,503,504)
    return RegistryRecoveryError(code,stage,retryable,status)


def inspect_registry_file(session, path, recheck):
    """Retry one unavailable approval callback on an idempotent file inspection."""
    try:
        return registry_http(session, path)
    except RegistryRecoveryError as error:
        if str(error) != 'ARTIFACT_TRUSTED_APPROVAL_UNAVAILABLE' or error.http_status not in (502, 503, 504):
            raise
    recheck(file_only=True)
    return registry_http(session, path)


def _register_source(project,account,session,project_id,run_id,snapshot_digest,manifest,payloads,progress=None):
    stage = 'read'
    substage = 'initial-read'
    current_file = None

    @contextmanager
    def measured(phase):
        started=time.monotonic()
        try:
            yield
        finally:
            publication_diagnostic(
                "ANDROID_PUBLICATION_TIMING phase=%s file=%s ms=%.2f",
                phase,
                current_file or "-",
                (time.monotonic()-started)*1000,
            )

    def recheck(*, file_only=False):
        # Only the durable upload/inspection loop may reuse its own projection.
        # Create, final Verify, readback and Publish use the complete projector.
        options={'expected_projection':(manifest,payloads)} if file_only and progress is not None else {}
        current,_=session_projection(project,account,session,project_id,run_id,snapshot_digest,**options)
        if current != manifest: raise ValueError('REGISTRY_SOURCE_CHANGED')
    prefix=registry_prefix(manifest)
    try:
        # Read first: an already complete set causes no repeated create/verify writes.
        try:
            created=verify_readback(registry_http(session,prefix),manifest)
        except ValueError as exc:
            if str(exc) != 'REGISTRY_NOT_FOUND': raise
            created=None
        if created is None or created['status'] == 'failed':
            stage='create'; recheck()
            created=verify_readback(registry_http(session,prefix.rsplit('/',1)[0],method='POST',payload={'manifest':manifest}),manifest)
        if created['status'] == 'uploading':
            completed=[]
            stage='inspect'
            capabilities=registry_capabilities(session,manifest['taskId'])
            if capabilities.get('uploadInspectionV1') is not True:
                raise ValueError('REGISTRY_RECOVERY_INSPECTION_UNSUPPORTED')
            with tempfile.TemporaryDirectory(prefix='fedops-registry-upload-') as directory:
                for file in created['files']:
                    current_file=file['path']
                    file_started=time.monotonic()
                    stage='inspect'
                    substage='inspection-progress'
                    if progress:progress(stage,completed,file['path'],len(created['files']))
                    substage='inspection-recheck'
                    with measured('inspection_recheck'):
                        recheck(file_only=True)
                    substage='inspection-http'
                    with measured('verification_http'):
                        proof=inspect_registry_file(session,prefix+'/files/'+file['fileId']+'/verification',recheck)
                    # This receipt is computed from stored bytes, never from the inventory.
                    if (proof.get('artifactSetId') != manifest['artifactSetId'] or
                            proof.get('manifestSha256') != digest(manifest) or proof.get('path') != file['path']):
                        raise ValueError('REGISTRY_INSPECTION_IDENTITY_MISMATCH')
                    if proof.get('status') == 'present':
                        if proof.get('size') != file['size'] or proof.get('sha256') != file['sha256']:
                            raise ValueError('REGISTRY_STORED_INTEGRITY_MISMATCH')
                        completed.append({'path':file['path'],'state':'verified-existing'})
                        substage='existing-file-progress'
                        if progress:progress(stage,completed,None,len(created['files']))
                        publication_diagnostic(
                            "ANDROID_PUBLICATION_TIMING phase=file_total_existing file=%s ms=%.2f",
                            current_file,(time.monotonic()-file_started)*1000
                        )
                        continue
                    if proof.get('status') != 'missing':
                        raise ValueError('REGISTRY_INSPECTION_UNCONFIRMED')
                    data=payloads[file['path']]
                    if len(data)!=file['size'] or hashlib.sha256(data).hexdigest()!=file['sha256']:
                        raise ValueError('REGISTRY_UPLOAD_INTEGRITY_MISMATCH')
                    stage='upload'
                    substage='upload-progress'
                    if progress:progress(stage,completed,file['path'],len(created['files']))
                    substage='upload-recheck'
                    with measured('upload_recheck'):
                        recheck(file_only=True)
                    substage='temporary-file-write'
                    with measured('temporary_file_write'):
                        path=Path(directory)/'upload';path.write_bytes(data)
                    substage='upload-http'
                    with measured('upload_http'):
                        receipt=upload_fedops_binary(session,prefix+'/files/'+file['fileId'],path,
                            content_type='application/octet-stream',method='PUT',headers={'X-FedOps-SHA256':file['sha256']})
                    substage='upload-receipt-validation'
                    if any(receipt.get(k) != file[k] for k in ('path','size','sha256')):
                        raise ValueError('REGISTRY_UPLOAD_RECEIPT_MISMATCH')
                    completed.append({'path':file['path'],'state':'uploaded-verified'})
                    substage='upload-completed-progress'
                    if progress:progress(stage,completed,None,len(created['files']))
                    publication_diagnostic(
                        "ANDROID_PUBLICATION_TIMING phase=file_total_uploaded file=%s ms=%.2f",
                        current_file,(time.monotonic()-file_started)*1000
                    )
        if created['status'] in ('uploading','verifying'):
            stage='verify'
            current_file=None
            substage='final-verify-progress'
            if progress:progress(stage,locals().get('completed',[]),None,len(created['files']))
            substage='final-verify-recheck'
            with measured('final_verify_recheck'):
                recheck()
            substage='final-verify-http'
            with measured('final_verify_http'):
                registry_http(session,prefix+'/verify',method='POST',payload={},**({'timeout':60} if progress else {}))
        stage='readback'
        current_file=None
        substage='final-readback-recheck'
        with measured('final_readback_recheck'):
            recheck()
        substage='final-readback-http'
        with measured('final_readback_http'):
            result=verify_readback(registry_http(session,prefix),manifest)
        if result['status'] not in ('ready','published'): raise ValueError('REGISTRY_NOT_VERIFIED')
        return result
    except PermissionError:
        raise
    except Exception as exc:
        if isinstance(exc, PermissionError):
            raise
        if progress is None and not isinstance(exc,(ValueError,RuntimeError,OSError)):
            raise
        failure=registry_action_failure(exc,stage)
        diagnostic={
            'exceptionType':type(exc).__name__,
            'substage':substage,
            'file':current_file,
        }
        if exc.__cause__ is not None:
            diagnostic['causeType']=type(exc.__cause__).__name__
        reason=publication_network_reason(exc)
        if reason:
            diagnostic.update(networkReason=reason[0],networkErrno=reason[1])
        failure.diagnostic=diagnostic
        _LOGGER.error(
            "ANDROID_PUBLICATION_REGISTRY_FAILURE "
            "type=%s cause=%s stage=%s substage=%s file=%s",
            diagnostic['exceptionType'],
            diagnostic.get('causeType','none'),
            stage,substage,current_file or "-"
        )
        raise failure from None


def publish_source(project,account,session,project_id,run_id,snapshot_digest,request_timeout=10):
    stage='preflight'
    try:
        manifest,_=session_projection(project,account,session,project_id,run_id,snapshot_digest)
        with registry_operation(manifest):
            stage='readback';prefix=registry_prefix(manifest)
            current=verify_readback(registry_http(session,prefix),manifest)
            if current['status']=='published':return current
            if current['status']!='ready':raise ValueError('REGISTRY_NOT_VERIFIED')
            stage='publish'
            refreshed,_=session_projection(project,account,session,project_id,run_id,snapshot_digest)
            if refreshed != manifest: raise ValueError('REGISTRY_SOURCE_CHANGED')
            verify_readback(registry_http(session,prefix+'/publish',method='POST',payload={},**({'timeout':request_timeout}if request_timeout!=10 else {})),manifest)
            stage='readback';result=read_registry(project,account,session,project_id,run_id)
            if result['status'] != 'published': raise ValueError('REGISTRY_NOT_PUBLISHED')
            return result
    except PermissionError:raise
    except (ValueError,RuntimeError,OSError,KeyError) as exc:
        raise registry_action_failure(exc,stage) from None


def download_registry_file(project,account,session,project_id,run_id,file_id,destination):
    manifest,_=session_projection(project,account,session,project_id,run_id)
    remote=verify_readback(registry_http(session,registry_prefix(manifest)),manifest)
    if remote['status'] not in ('ready','published'): raise ValueError('REGISTRY_NOT_VERIFIED')
    file=next((f for f in remote['files'] if f['fileId']==file_id),None)
    if not file: raise FileNotFoundError('REGISTRY_FILE_NOT_DECLARED')
    download_authenticated_fedops_artifact(session,registry_prefix(manifest)+'/files/'+quote_segment(file_id),
        destination,expected_size=file['size'],expected_sha256=file['sha256'])
    return file


def revoke_source_approval(project,account,session,project_id,run_id,snapshot_digest,reason):
    from datetime import datetime,timezone
    from ..federated_learning.device_contract_approval import _snapshot_account,_immutable_create
    from studio_runtime.device_contract_snapshot_records import revocation_path,checked_path
    _snapshot_account(account.user_id,session,reviewer=True)
    snapshot,root=source_snapshot(project,account,session,project_id,run_id)
    if snapshot['snapshotDigest'] != snapshot_digest: raise ValueError('REVIEWED_SOURCE_SNAPSHOT_DIGEST_MISMATCH')
    identity=snapshot['modelIdentity']
    keys=dict(task_id=identity['taskId'],model_version_id=identity['modelVersionId'],snapshot_digest=snapshot_digest)
    record=load_approved_snapshot_record(root,**keys)['approvalRecord']
    value={'schemaVersion':'1.0.0','recordType':'revoked-source-snapshot-approval','snapshotDigest':snapshot_digest,
        'approvalRecordDigest':record['approvalRecordDigest'],'revokedByFedOpsUserId':account.user_id,
        'revokedAt':datetime.now(timezone.utc).isoformat(),'reason':reason}
    value['revocationDigest']=digest(value)
    path=revocation_path(root,**keys);checked_path(path.parent,create=True)
    _immutable_create(path,value)
    return {'status':'revoked','snapshotDigest':snapshot_digest,'revocationDigest':value['revocationDigest']}
