"""Optional Android conversion transport; Main workflows are untouched."""
from pathlib import Path
from studio_runtime.android_conversion_contract import ConversionBlocked
from typing import Annotated, Literal
from fastapi import APIRouter, HTTPException, Request, Query
from fastapi.responses import FileResponse
from pydantic import AfterValidator, BaseModel, Field
from ..federated_learning.router import require_account, project_for
from ..federated_learning.device_artifact_local_verify import start_local_verification
from studio_runtime.android_conversion_jobs import RUN_MANAGER
from .release_context import validate_release_id
ReleaseId = Annotated[str, AfterValidator(validate_release_id)]

router = APIRouter(prefix="/api/v1/federated-learning", tags=["android-conversion"])

# One shared transport for all trusted conversion providers.
from pydantic import ConfigDict, StrictBool
from ..federated_learning.device_artifact_local_verify import conversion_readiness, snapshot_store_root, check_publication
from ..federated_learning.device_contract_approval import submit_snapshot_review, approve_snapshot_review
from studio_runtime.device_contract_review import build_snapshot_review
from studio_runtime.device_conversion_worker import checked_bundle


class SourceRegistryFile(BaseModel):
    model_config = ConfigDict(extra='allow')
    path: str
    fileId: str
    sha256: str = Field(pattern=r'^[a-f0-9]{64}$')
    size: Annotated[int, Field(strict=True,ge=0)]


class SourceArtifactSetReadback(BaseModel):
    model_config = ConfigDict(extra='allow')
    artifactSetId: str
    status: Literal['not-registered','uploading','verifying','ready','failed','published']
    manifestSha256: str = Field(pattern=r'^[a-f0-9]{64}$')
    manifest: dict
    provenance: dict
    files: list[SourceRegistryFile]


class SourceRecoveryFile(SourceRegistryFile):
    inspection: Literal['present','missing','inconsistent','unconfirmed']
    actualSize: int | None = None
    actualSha256: str | None = None


class SourceRecoveryReadback(BaseModel):
    status: Literal['PASS','BLOCKED']
    allowedRecovery: bool
    stage: str
    binding: dict
    registryStatus: str | None
    files: list[SourceRecoveryFile]
    error: dict | None


class ConversionRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    idempotencyKey: str | None = Field(default=None, pattern=r"^[A-Za-z0-9_-]{1,80}$")


class LocalVerificationRequest(ConversionRequest):
    releaseId: ReleaseId | None = None
    builderProfile: Literal["inference", "ort-training-v1"] = "inference"


class SnapshotApprovalRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    reviewedDigest: str = Field(pattern=r"^[a-f0-9]{64}$")
    acknowledgeDeviceNotTested: StrictBool
    sourceAccountKey: str | None = Field(default=None, pattern=r'^account-[a-zA-Z0-9_-]+$')
    runId: str | None = Field(default=None, pattern=r'^[a-f0-9-]{36}$')


class SourceReviewRequest(BaseModel):
    model_config = ConfigDict(extra='forbid')
    runId: str = Field(pattern=r'^[a-f0-9-]{36}$')
    snapshotDigest: str = Field(pattern=r'^[a-f0-9]{64}$')


class SnapshotPublishRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    snapshotDigest: str = Field(pattern=r"^[a-f0-9]{64}$")


def conversion_run(account, local_project_id: str, run_id: str):
    try:
        from .source_conversion import conversion_run as durable_run
        run = durable_run(local_project_id, account.account_key, run_id)
    except KeyError:
        raise HTTPException(404, "CONVERSION_RUN_NOT_FOUND") from None
    if (run.get("localProjectId") != local_project_id or run.get("kind") not in
            {"generic-device-artifact-verify", "generic-device-artifact-publish"}):
        raise HTTPException(404, "CONVERSION_RUN_NOT_FOUND")
    return run


@router.get('/device-conversions/{local_project_id}/source-export')
def owner_source_export_status(local_project_id: str, request: Request):
    account, session = require_account(request)
    _, project = project_for(account, local_project_id)
    from .release_readiness import owner_context
    from studio_runtime.local_source_status import local_source_status
    owner_context(project,account,session)
    return local_source_status(project)

@router.post("/device-conversions/{local_project_id}")
@router.post("/device-conversions/{local_project_id}/managed")
def retired_legacy_conversion(local_project_id: str, request: Request):
    account, _ = require_account(request)
    project_for(account, local_project_id)
    raise HTTPException(409, "LEGACY_CONVERSION_RETIRED_USE_VERIFY_LOCAL_AND_EXPLICIT_PUBLISH")


@router.get("/device-conversions/{local_project_id}/contract-preflight")
@router.get("/device-conversions/{local_project_id}/approval")
def generic_conversion_readiness(local_project_id: str, request: Request,
        runId: str | None = Query(default=None, pattern=r'^[a-f0-9-]{36}$')):
    account, session = require_account(request)
    _, project = project_for(account, local_project_id)
    try:
        if runId is not None:
            from .source_review import source_review_status
            return source_review_status(project,account,session,local_project_id,runId)
        return conversion_readiness(project, account.user_id)
    except PermissionError as exc:
        raise HTTPException(403,'SOURCE_REVIEW_ACCESS_DENIED') from exc
    except (ValueError, RuntimeError, OSError, KeyError) as exc:
        raise HTTPException(409, str(exc)) from exc


@router.post("/device-conversions/{local_project_id}/verify-local", status_code=202)
def generic_verify_local(local_project_id: str, request: Request, body: LocalVerificationRequest = LocalVerificationRequest()):
    account, session = require_account(request)
    _, project = project_for(account, local_project_id)
    try:
        if body.releaseId is not None:
            from .source_conversion import start_release_conversion
            return start_release_conversion(project, account, session, local_project_id, body.releaseId, body.idempotencyKey, body.builderProfile)
        raise ValueError("MAIN_PUBLISHED_SOURCE_REQUIRED")
    except ConversionBlocked as exc:
        raise HTTPException(409, {'code':exc.code,'message':exc.detail or exc.code}) from exc
    except PermissionError as exc:
        raise HTTPException(403, str(exc)) from exc
    except (ValueError, OSError, KeyError, RuntimeError) as exc:
        raise HTTPException(409, str(exc)) from exc


@router.get("/device-conversions/{local_project_id}/runs/{run_id}")
def generic_conversion_run(local_project_id: str, run_id: str, request: Request):
    account, _ = require_account(request)
    project_for(account, local_project_id)
    return conversion_run(account, local_project_id, run_id)



@router.get("/device-conversions/{local_project_id}/runs/{run_id}/check-artifactset")
def check_artifactset_local(local_project_id: str, run_id: str, request: Request):
    """Read-only verification of an immutable, Source-bound local Bundle."""
    account, session = require_account(request)
    _, project = project_for(account, local_project_id)
    run = conversion_run(account, local_project_id, run_id)

    if run.get("kind") != "generic-device-artifact-verify":
        raise HTTPException(409, {"code": "VERIFICATION_RUN_REQUIRED"})
    if run.get("status") != "succeeded":
        raise HTTPException(409, {"code": "VERIFIED_RELEASE_BUNDLE_REQUIRED"})

    provenance = (run.get("result") or {}).get("sourceProvenance")
    if not isinstance(provenance, dict) or not provenance.get("releaseId"):
        raise HTTPException(409, {"code": "SOURCE_BOUND_CONVERSION_REQUIRED"})

    try:
        from .source_conversion import exact_source, output_root
        from .source_identity import reconciled_run_matches, session_authority
        from studio_runtime.android_source_jobs import verified_conversion_artifact

        current, *_ = exact_source(
            project, account, session, local_project_id, provenance["releaseId"]
        )
        if not reconciled_run_matches(run, current, session_authority(session)):
            raise ValueError("ARTIFACTSET_SOURCE_IDENTITY_CHANGED")

        artifact = verified_conversion_artifact(output_root(), run)
        if artifact["sourceIdentityDigest"] != current["sourceIdentityDigest"]:
            raise ValueError("ARTIFACTSET_SOURCE_IDENTITY_CHANGED")

        return {
            "status": "VERIFIED_LOCAL",
            "runId": run_id,
            "releaseId": provenance["releaseId"],
            "sourceIdentityDigest": artifact["sourceIdentityDigest"],
            "verificationBundleId": artifact["verificationBundleId"],
            "archiveSha256": artifact["archiveSha256"],
            "files": artifact["files"],
            "runtimeAbi": artifact.get("runtimeAbi"),
            "checks": {
                "sourceIdentity": "PASS",
                "immutableBundle": "PASS",
                "fileIntegrity": "PASS",
            },
            "registryStatus": artifact["registryStatus"],
            "deviceCertification": "not-certified",
            "executionAuthorized": False,
        }
    except PermissionError:
        raise HTTPException(403, {"code": "SOURCE_ACCESS_DENIED"}) from None
    except (ValueError, OSError, KeyError) as error:
        code = str(error).split(":", 1)[0]
        if not code.isupper() or not code.replace("_", "").isalnum():
            code = "ARTIFACTSET_LOCAL_VERIFICATION_FAILED"
        raise HTTPException(409, {"code": code}) from None


@router.get("/device-conversions/{local_project_id}/runs/{run_id}/bundle")
def generic_download_bundle(local_project_id: str, run_id: str, request: Request):
    account, session = require_account(request)
    _, project = project_for(account, local_project_id)
    run = conversion_run(account, local_project_id, run_id)
    if run["kind"] != "generic-device-artifact-verify" or run["status"] != "succeeded":
        raise HTTPException(404, "VERIFIED_LOCAL_BUNDLE_REQUIRED")
    try:
        result = run.get("result") or {}
        if result.get('sourceProvenance'):
            from .source_conversion import exact_source, output_root
            from studio_runtime.android_source_jobs import checked_release_bundle
            source = result['sourceProvenance']
            current, *_ = exact_source(project, account, session, local_project_id, source['releaseId'])
            from .source_identity import reconciled_run_matches, session_authority
            if not reconciled_run_matches(run,current,session_authority(session)):
                raise ValueError('BUNDLE_SOURCE_CONTEXT_CHANGED')
            archive = checked_release_bundle(output_root(), result)
        else:
            archive = checked_bundle(project, result)
    except PermissionError as exc:
        raise HTTPException(403, 'SOURCE_ACCESS_DENIED') from exc
    except (ValueError, OSError) as exc:
        raise HTTPException(409, str(exc)) from exc
    return FileResponse(archive, media_type="application/zip", filename="verified-device-inference-bundle.zip",
                        headers={"X-Content-SHA256": result["archiveSha256"], "Cache-Control": "no-store"})


@router.post("/device-conversions/{local_project_id}/runs/{run_id}/publish", status_code=202)
def generic_publish(local_project_id: str, run_id: str, request: Request, body: SnapshotPublishRequest):
    account, session = require_account(request)
    _, project = project_for(account, local_project_id)
    run = conversion_run(account, local_project_id, run_id)
    if (run.get('result') or {}).get('sourceProvenance'):
        from .source_review import source_review_status
        try:
            state = source_review_status(project,account,session,local_project_id,run_id)
            if state['snapshot']['snapshotDigest'] != body.snapshotDigest:
                raise HTTPException(409,'REVIEWED_SOURCE_SNAPSHOT_DIGEST_MISMATCH')
            # Source-bound Registry uses separate register/verify and explicit Publish endpoints.
            raise HTTPException(409,'SOURCE_REGISTRY_PREREQUISITES_NOT_MET: ' +
                ' · '.join(state['publication']['reasonCodes']))
        except PermissionError as exc:
            raise HTTPException(403,'SOURCE_REVIEW_ACCESS_DENIED') from exc
        except (ValueError,RuntimeError,OSError,KeyError) as exc:
            raise HTTPException(409,str(exc)) from exc
    raise HTTPException(409,'MAIN_PUBLISHED_SOURCE_REQUIRED')


@router.get("/device-conversions/{local_project_id}/review-draft")
def generic_review_draft(local_project_id: str, request: Request,
        runId: str | None = Query(default=None, pattern=r'^[a-f0-9-]{36}$'),
        sourceAccountKey: str | None = Query(default=None, pattern=r'^account-[a-zA-Z0-9_-]+$'),
        snapshotDigest: str | None = Query(default=None, pattern=r'^[a-f0-9]{64}$')):
    account, session = require_account(request)
    try:
        if isinstance(sourceAccountKey, str):
            if not isinstance(runId, str) or not isinstance(snapshotDigest, str):
                raise ValueError('EXACT_PENDING_SNAPSHOT_REQUIRED')
            from .source_review import reviewer_source_snapshot
            snapshot, _ = reviewer_source_snapshot(account,session,local_project_id,runId,sourceAccountKey,snapshotDigest)
            return {'approval':'pending-review','snapshot':snapshot,'deviceVerified':False}
        _, project = project_for(account, local_project_id)
        if runId is not None:
            from .source_review import source_snapshot
            snapshot,_ = source_snapshot(project,account,session,local_project_id,runId)
            return {'approval':'pending-review','snapshot':snapshot,'deviceVerified':False}
        return build_snapshot_review(project)
    except PermissionError as exc:
        raise HTTPException(403,'SOURCE_REVIEW_ACCESS_DENIED') from exc
    except (ValueError, RuntimeError, OSError, KeyError) as exc:
        raise HTTPException(409, str(exc)) from exc


@router.post("/device-conversions/{local_project_id}/approval/submit")
def generic_submit_review(local_project_id: str, request: Request,
        body: SourceReviewRequest | ConversionRequest = ConversionRequest()):
    account, session = require_account(request)
    _, project = project_for(account, local_project_id)
    try:
        if isinstance(body,SourceReviewRequest):
            from .source_review import submit_source_review
            return submit_source_review(project,account,session,local_project_id,body.runId,body.snapshotDigest)
        submit_snapshot_review(project, account.user_id, session=session, store_root=snapshot_store_root())
        return conversion_readiness(project, account.user_id)
    except PermissionError as exc:
        raise HTTPException(403, str(exc)) from exc
    except (ValueError, RuntimeError, OSError) as exc:
        raise HTTPException(409, str(exc)) from exc


@router.post("/device-conversions/{local_project_id}/approval/approve")
def generic_approve_review(local_project_id: str, request: Request, body: SnapshotApprovalRequest):
    account, session = require_account(request)
    if body.runId is not None:
        raise HTTPException(409, 'OWNER_MANAGED_USE_EXPLICIT_OWNER_REVIEW')
    try:
        if body.sourceAccountKey is not None:
            if body.runId is None: raise ValueError('EXACT_PENDING_SNAPSHOT_REQUIRED')
            from .source_review import approve_reviewer_source
            return approve_reviewer_source(account,session,local_project_id,body.runId,body.sourceAccountKey,
                body.reviewedDigest,body.acknowledgeDeviceNotTested)
        _, project = project_for(account, local_project_id)
        if body.runId is not None:
            from .source_review import approve_source_review
            return approve_source_review(project,account,session,local_project_id,body.runId,
                body.reviewedDigest,body.acknowledgeDeviceNotTested)
        approve_snapshot_review(project, account.user_id, session=session, store_root=snapshot_store_root(),
            reviewed_digest=body.reviewedDigest, acknowledge=body.acknowledgeDeviceNotTested)
        return conversion_readiness(project, account.user_id)
    except PermissionError as exc:
        raise HTTPException(403, str(exc)) from exc
    except (ValueError, RuntimeError, OSError) as exc:
        raise HTTPException(409, str(exc)) from exc


@router.get("/device-conversions/{local_project_id}/runs")
def list_conversion_runs(local_project_id: str, request: Request):
    account, _ = require_account(request)
    project_for(account, local_project_id)
    from .source_conversion import conversion_runs
    return {"items": conversion_runs(local_project_id, account.account_key)}


@router.get("/device-conversions/{local_project_id}/release-context")
def read_release_context(local_project_id: str, request: Request,
                         releaseId: ReleaseId | None = Query(default=None),
                         publicationOnly: bool = False):
    from .release_context import resolve_release_context
    account, session = require_account(request)
    _, project = project_for(account, local_project_id)
    try:
        return resolve_release_context(project, account, session, local_project_id, releaseId, publication_only=publicationOnly)
    except PermissionError as exc:
        raise HTTPException(403, 'RELEASE_ACCESS_DENIED') from exc


@router.get('/device-conversions/{local_project_id}/runs/{run_id}/registry',response_model=SourceArtifactSetReadback)
def source_registry_read(local_project_id:str,run_id:str,request:Request):
    return source_registry_action(local_project_id,run_id,request,'read')


@router.get('/device-conversions/{local_project_id}/runs/{run_id}/registry/recovery-readiness',response_model=SourceRecoveryReadback,response_model_exclude_unset=True)
def source_recovery_readiness(local_project_id:str,run_id:str,request:Request,
        snapshotDigest:str=Query(pattern=r'^[a-f0-9]{64}$'),builderProfile:Literal['inference','ort-training-v1']=Query(),
        releaseId:ReleaseId=Query(),revision:int=Query(ge=1),artifactSetId:str=Query(min_length=1,max_length=128),
        manifestSha256:str=Query(pattern=r'^[a-f0-9]{64}$')):
    account,session=require_account(request)
    _,project=project_for(account,local_project_id)
    conversion_run(account,local_project_id,run_id)
    from .source_registry import recovery_readiness
    try:
        return recovery_readiness(project,account,session,local_project_id,run_id,
            dict(snapshotDigest=snapshotDigest,builderProfile=builderProfile,releaseId=releaseId,revision=revision,
                artifactSetId=artifactSetId,manifestSha256=manifestSha256))
    except PermissionError:
        raise HTTPException(403,{'code':'REGISTRY_SOURCE_ACCESS_DENIED','stage':'preflight','retryable':False}) from None


@router.post('/device-conversions/{local_project_id}/runs/{run_id}/registry',response_model=SourceArtifactSetReadback)
def source_registry_register(local_project_id:str,run_id:str,request:Request,body:SnapshotPublishRequest):
    return source_registry_action(local_project_id,run_id,request,'register',body.snapshotDigest)


@router.post('/device-conversions/{local_project_id}/runs/{run_id}/registry/publish',response_model=SourceArtifactSetReadback)
def source_registry_publish(local_project_id:str,run_id:str,request:Request,body:SnapshotPublishRequest):
    return source_registry_action(local_project_id,run_id,request,'publish',body.snapshotDigest)


def source_registry_action(local_project_id,run_id,request,action,snapshot_digest=None):
    account,session=require_account(request)
    _,project=project_for(account,local_project_id)
    conversion_run(account,local_project_id,run_id)
    from .source_registry import read_registry,register_source,publish_source,RegistryRecoveryError
    try:
        if action=='read': return read_registry(project,account,session,local_project_id,run_id)
        handler=register_source if action=='register' else publish_source
        return handler(project,account,session,local_project_id,run_id,snapshot_digest)
    except PermissionError as exc:
        code=getattr(exc,'public_code',str(exc))
        if not code.startswith(('TASK_','AUTH_','SOURCE_','ARTIFACT_')) or not code.isupper():code='REGISTRY_SOURCE_ACCESS_DENIED'
        raise HTTPException(getattr(exc,'http_status',403),{'code':code,'stage':'authorization','retryable':False}) from None
    except RegistryRecoveryError as exc:
        raise HTTPException(exc.http_status, {'code':str(exc),'stage':exc.stage,'retryable':exc.retryable}) from None
    except (ValueError,RuntimeError,OSError,KeyError) as exc:
        code=str(exc).split(':',1)[0]
        if not code.isupper() or not code.replace('_','').isalnum(): code='REGISTRY_REQUEST_FAILED'
        status=404 if code=='REGISTRY_NOT_FOUND' else 503 if code in ('REGISTRY_NETWORK_UNAVAILABLE','REGISTRY_SERVICE_UNAVAILABLE','ARTIFACT_APPROVAL_TRUST_UNCONFIGURED','ARTIFACT_TRUSTED_APPROVAL_UNAVAILABLE') else 400 if code=='REGISTRY_BAD_REQUEST' else 409
        raise HTTPException(status,{'code':code,'stage':'readback' if action=='read' else 'preflight','retryable':status==503}) from None


@router.get('/device-conversions/{local_project_id}/runs/{run_id}/registry/files/{file_id}')
def source_registry_download(local_project_id:str,run_id:str,file_id:str,request:Request):
    import tempfile
    import shutil
    from starlette.background import BackgroundTask
    from .source_registry import download_registry_file
    account,session=require_account(request)
    _,project=project_for(account,local_project_id)
    conversion_run(account,local_project_id,run_id)
    directory=Path(tempfile.mkdtemp(prefix='fedops-registry-download-'))
    try:
        destination=directory/'artifact'
        file=download_registry_file(project,account,session,local_project_id,run_id,file_id,destination)
        return FileResponse(destination,media_type='application/octet-stream',filename=Path(file['path']).name,
            headers={'X-Content-SHA256':file['sha256'],'Cache-Control':'no-store'},
            background=BackgroundTask(shutil.rmtree,directory))
    except Exception as exc:
        shutil.rmtree(directory)
        if isinstance(exc,PermissionError): raise HTTPException(403,'REGISTRY_SOURCE_ACCESS_DENIED') from None
        if isinstance(exc,FileNotFoundError): raise HTTPException(404,'REGISTRY_FILE_NOT_DECLARED') from None
        raise HTTPException(409,{'code':'REGISTRY_DOWNLOAD_OR_INTEGRITY_FAILED','stage':'download','retryable':False}) from None


class SourceRevocationRequest(SourceReviewRequest):
    reason: str = Field(min_length=1,max_length=500)


@router.post('/device-conversions/{local_project_id}/approval/revoke')
def source_approval_revoke(local_project_id:str,request:Request,body:SourceRevocationRequest):
    account,session=require_account(request)
    _,project=project_for(account,local_project_id)
    from .source_registry import revoke_source_approval
    try: return revoke_source_approval(project,account,session,local_project_id,body.runId,body.snapshotDigest,body.reason)
    except PermissionError: raise HTTPException(403,'SOURCE_REVIEWER_AUTHORITY_REQUIRED') from None
    except (ValueError,RuntimeError,OSError,KeyError): raise HTTPException(409,'SOURCE_APPROVAL_REVOCATION_REJECTED') from None


@router.get('/device-conversions/{local_project_id}/devices')
def registered_devices(local_project_id: str, request: Request):
    """Read-only Main registration proxy; auth/session observations never imply presence."""
    import re
    from studio_runtime.federated_task import read_task_binding
    from ...integrations.fedops_web import fedops_request, quote_segment
    from ...server_profiles import session_server
    account, session = require_account(request)
    _, project = project_for(account, local_project_id)
    binding = read_task_binding(project) or {}
    task_id = str(binding.get('taskId') or '')
    from .task_authorization import task_developer
    try: task_developer(account, session, task_id)
    except PermissionError as error:
        raise HTTPException(getattr(error, 'http_status', 403), str(error)) from None
    import logging
    observations={}
    def read_main(path,operation):
        def observe(status,content_type):
            media=str(content_type).split(';',1)[0].strip().lower()
            if not re.fullmatch(r'[a-z0-9.+/-]{0,64}',media):media='invalid'
            observations[operation]=(status,media)
            logging.getLogger(__name__).info('device-discovery operation=%s task=%s account=%s status=%s contentType=%s',operation,task_id,account.user_id,status,media)
        value=fedops_request(session,path,response_observer=observe)
        status,media=observations.get(operation,(None,''))
        if status is None or not (media=='application/json' or media.endswith('+json')):
            raise ValueError('DEVICE_DISCOVERY_CONTENT_TYPE_MISMATCH')
        return value
    try:
        prefix = f'task-releases/tasks/{quote_segment(task_id)}'
        task = read_main(prefix + '/context','context')
        if not isinstance(task, dict) or str(task.get('taskId')) != task_id:
            raise ValueError('DEVICE_TASK_SCOPE_MISMATCH')
        result = read_main(prefix + '/devices','devices')
        from .source_identity import canonical_session_server_id
        expected_server=canonical_session_server_id(session)
        if (not isinstance(result, dict) or result.get('schemaVersion') != '1.0.0' or not isinstance(result.get('items'), list)):
            raise ValueError('DEVICE_DISCOVERY_SCHEMA_MISMATCH')
        if result.get('taskId') != task_id:raise ValueError('DEVICE_DISCOVERY_TASK_SCOPE_MISMATCH')
        if result.get('serverId') != expected_server:raise ValueError('DEVICE_DISCOVERY_SERVER_SCOPE_MISMATCH')
        # Account membership is enforced by Main; never accept a cross-Task/server row.
        if any(not isinstance(item,dict) or item.get('serverId')!=expected_server or str(item.get('taskId'))!=task_id
               or not re.fullmatch(r'[a-f0-9]{24}',str(item.get('accountId',''))) for item in result['items']):
            raise ValueError('DEVICE_DISCOVERY_ITEM_SCOPE_MISMATCH')
        # No implicit registration, authorization or certification writes.
        if any(not isinstance(item, dict) or item.get('deviceCertification') != 'not-certified'
               or item.get('executionAuthorized') is not False for item in result['items']):
            raise ValueError('DEVICE_DISCOVERY_UNSUPPORTED_CERTIFICATION')
        # Keep the existing Studio profile/cache contract while exposing validated canonical authority.
        return {**result,'canonicalServerId':result['serverId'],'serverId':session_server(session).id}
    except (PermissionError, ValueError, RuntimeError, OSError, KeyError) as exc:
        from .device_discovery_errors import discovery_failure
        status, code = discovery_failure(exc)
        logging.getLogger(__name__).warning('device-discovery rejected task=%s exception=%s code=%s status=%s',task_id,type(exc).__name__,code,status)
        raise HTTPException(status, code) from None


class VerifyReleaseCommand(BaseModel):
    model_config = ConfigDict(extra='forbid')
    idempotencyKey: str = Field(min_length=1, max_length=128)
    builderProfile: Literal['inference','ort-training-v1'] = 'ort-training-v1'
    publishedConversionConfirmation: str | None = Field(default=None, pattern=r'^[a-f0-9]{64}$')


@router.post('/device-conversions/{local_project_id}/verify-release',status_code=202)
def verify_release_command(local_project_id:str,request:Request,body:VerifyReleaseCommand):
    account,session=require_account(request)
    _,project=project_for(account,local_project_id)
    from .source_conversion import verify_current_release
    from .release_readiness import ReadinessFailure
    try:
        expected_identity = None
        if body.publishedConversionConfirmation is not None:
            from .release_readiness import release_readiness
            from .source_conversion import published_conversion_confirmation
            receipt = release_readiness(project, account, session, local_project_id)
            candidate = published_conversion_confirmation(project, account, session, local_project_id, receipt, body.builderProfile)
            if candidate is None or candidate[0] != body.publishedConversionConfirmation:
                raise ValueError('CONVERSION_CONFIRMATION_STALE')
            expected_identity = candidate[1]
        return verify_current_release(project,account,session,local_project_id,body.idempotencyKey,body.builderProfile,expected_identity=expected_identity)
    except PermissionError as error:raise HTTPException(getattr(error,'http_status',403),str(error)) from None
    except ReadinessFailure as error:
        raise HTTPException(error.status, dict(code=error.code, stage=error.stage, retryable=False)) from None
    except (ValueError,RuntimeError,OSError,KeyError,TypeError) as error:
        code=str(error).split(':',1)[0]
        if not code.isupper() or not code.replace('_','').isalnum():code='SOURCE_CONVERSION_COMMAND_FAILED'
        raise HTTPException(409,dict(code=code,stage='source-or-reuse',retryable=False)) from None


@router.get('/device-conversions/{local_project_id}/release-readiness')
def read_owner_release_readiness(local_project_id: str, request: Request, releaseId: ReleaseId | None = Query(default=None), runId: str | None = Query(default=None, pattern=r'^[a-f0-9-]{36}$')):
    from .release_readiness import release_readiness, ReadinessFailure
    account, session = require_account(request)
    _, project = project_for(account, local_project_id)
    try:
        try:
            result = release_readiness(
                project, account, session, local_project_id,
                releaseId,
                run_id=runId if isinstance(runId,str) else None
            )
        except Exception as _diag_error:
            import logging as _diag_logging
            import re as _diag_re

            raw = getattr(_diag_error, "code", None)
            if not isinstance(raw, str):
                raw = str(_diag_error).split(":", 1)[0]

            safe_code = (
                raw if _diag_re.fullmatch(
                    r"[A-Z][A-Z0-9_]{1,100}", raw
                ) else "UNCLASSIFIED_ERROR"
            )

            _diag_logging.getLogger(__name__).warning(
                "P2A8_READINESS_DIAG "
                "kind=exception type=%s code=%s statusHint=%s",
                type(_diag_error).__name__,
                safe_code,
                getattr(_diag_error, "status", "unknown")
            )
            import traceback as _diag_traceback
            from pathlib import Path as _diag_Path

            _diag_frames = _diag_traceback.extract_tb(
                _diag_error.__traceback__
            )

            _diag_chain = [
                f"{_diag_Path(frame.filename).name}:"
                f"{frame.name}:{frame.lineno}"
                for frame in _diag_frames[-10:]
            ]

            _diag_missing = getattr(
                _diag_error, "filename", None
            )

            _diag_missing_name = (
                _diag_Path(str(_diag_missing)).name
                if _diag_missing else "unspecified"
            )

            _diag_logging.getLogger(__name__).warning(
                "P2A8_READINESS_TRACE "
                "missing_name=%s frame_chain=%s",
                _diag_missing_name,
                " > ".join(_diag_chain)
            )
            raise

        import logging as _diag_logging

        _diag_logging.getLogger(__name__).warning(
            "P2A8_READINESS_DIAG "
            "kind=response HTTP=200 "
            "authorizationSource=%s status=%s "
            "conversionStatus=%s reasonCodes=%s canPrepare=%s",
            result.get("authorizationSource"),
            result.get("status"),
            result.get("conversionStatus"),
            result.get("reasonCodes"),
            result.get("canPrepare")
        )
        from fastapi.responses import JSONResponse
        if runId is None and request.headers.get('X-FedOps-Conversion-Profile') in ('inference', 'ort-training-v1'):
            from .source_conversion import published_conversion_confirmation
            try:
                candidate = published_conversion_confirmation(project, account, session, local_project_id, result,
                                                              request.headers['X-FedOps-Conversion-Profile'])
            except (ValueError, RuntimeError, OSError, KeyError, TypeError, PermissionError) as error:
                import re
                raw = str(error).split(':', 1)[0]
                code = raw if re.fullmatch(r'[A-Z][A-Z0-9_]{1,100}', raw) else 'UNCLASSIFIED_ERROR'
                _diag_logging.getLogger(__name__).warning('ANDROID_CONVERSION_PREFLIGHT outcome=blocked code=%s', code)
                candidate = None
            else:
                _diag_logging.getLogger(__name__).warning('ANDROID_CONVERSION_PREFLIGHT outcome=%s',
                                                         'confirmation-required' if candidate else 'unchanged')
            if candidate:
                result = {**result, 'publishedConversionConfirmation': candidate[0]}
        return JSONResponse(result, headers={'Cache-Control': 'no-store'})
    except ReadinessFailure as exc:
        raise HTTPException(exc.status, dict(code=exc.code, stage=exc.stage, retryable=exc.status in (503,504))) from None
    except FileNotFoundError:
        raise HTTPException(409, dict(code='READINESS_LOCAL_EVIDENCE_MISSING', stage='local-evidence', retryable=False)) from None
    except PermissionError as error:
        raise HTTPException(getattr(error,'http_status',403),str(error)) from None
    except (ValueError, RuntimeError, OSError, KeyError, TypeError) as exc:
        code = str(exc)
        if code == 'PROVIDER_EVIDENCE_NOT_RELEASE_BOUND':
            code = 'READINESS_SOURCE_EVIDENCE_NOT_RELEASE_BOUND'
        if not code.startswith(('READINESS_', 'REGISTRY_', 'SOURCE_', 'SNAPSHOT_', 'VERIFIED_')) or not code.replace('_', '').isalnum(): code = 'READINESS_LOCAL_EVIDENCE_REJECTED' if isinstance(exc, ValueError) else 'READINESS_INVALID_RESPONSE'
        raise HTTPException(409 if isinstance(exc, ValueError) else 503, code) from None


class DeliveryDraftRequest(BaseModel):
    model_config = ConfigDict(extra='forbid')
    releaseId: ReleaseId
    artifactSetId: str = Field(pattern=r'^source-[a-f0-9]{64}$')
    manifestSha256: str = Field(pattern=r'^[a-f0-9]{64}$')


class DeliveryAuthorizeRequest(DeliveryDraftRequest):
    bindingSha256: str = Field(pattern=r'^[a-f0-9]{64}$')
    acknowledgeDeviceNotCertified: StrictBool


def owner_delivery_action(local_project_id, request, body, authorize=False):
    from .release_readiness import delivery_action
    from .release_readiness import ReadinessFailure
    account, session = require_account(request)
    _, project = project_for(account, local_project_id)
    try: return delivery_action(project, account, session, local_project_id, body, authorize)
    except ReadinessFailure as exc:
        raise HTTPException(exc.status, dict(code=exc.code, stage=exc.stage, retryable=exc.status in (503,504))) from None
    except FileNotFoundError:
        raise HTTPException(409, 'READINESS_LOCAL_EVIDENCE_MISSING') from None
    except PermissionError: raise HTTPException(403, 'DELIVERY_OWNER_REQUIRED') from None
    except (ValueError, RuntimeError, OSError, KeyError) as exc:
        code = str(exc)
        if not code.startswith(('DELIVERY_', 'OWNER_', 'READINESS_')) or not code.replace('_', '').isalnum(): code = 'DELIVERY_REQUEST_UNCONFIRMED_REFRESH_REQUIRED'
        raise HTTPException(409, code) from None


@router.post('/device-conversions/{local_project_id}/delivery-draft')
def owner_delivery_draft(local_project_id: str, request: Request, body: DeliveryDraftRequest):
    return owner_delivery_action(local_project_id, request, body)


@router.post('/device-conversions/{local_project_id}/delivery-authorize')
def owner_delivery_authorize(local_project_id: str, request: Request, body: DeliveryAuthorizeRequest):
    # Retain the route for old clients without issuing grants from Studio.
    raise HTTPException(410, 'TASK_ACCOUNT_ACCESS_USE_BACKEND')



class OwnerArtifactReviewRequest(BaseModel):
    model_config = ConfigDict(extra='forbid')
    snapshotDigest: str = Field(pattern=r'^[a-f0-9]{64}$')
    confirmReview: StrictBool

@router.post('/device-conversions/{local_project_id}/runs/{run_id}/owner-review')
def owner_artifact_review(local_project_id:str,run_id:str,request:Request,body:OwnerArtifactReviewRequest):
    account,session=require_account(request)
    _,project=project_for(account,local_project_id)
    from .owner_review import OwnerReviewFailure
    try:
        # Existing genuine history is readable. No new human approval may change the
        # immutable technical ArtifactSet identity after Task authorization replaced it.
        from .source_review import source_snapshot
        from .owner_review import review_path,load_owner_review
        snapshot,root=source_snapshot(project,account,session,local_project_id,run_id)
        if body.confirmReview is not True or snapshot['snapshotDigest']!=body.snapshotDigest:raise ValueError('OWNER_REVIEW_SNAPSHOT_MISMATCH')
        path=review_path(root,snapshot)
        if not path.exists() and not path.is_symlink():
            raise HTTPException(409,{'code':'TASK_AUTHORIZED_REVIEW_NOT_REQUIRED','stage':'owner-review','retryable':False})
        from .source_conversion import conversion_run as existing_run
        return load_owner_review(root,snapshot,existing_run(local_project_id,account.account_key,run_id))
    except OwnerReviewFailure as exc:
        raise HTTPException(exc.status,{'code':exc.code,'stage':'owner-review','check':exc.check,'exceptionType':exc.exception_type,'retryable':exc.status>=500}) from None
    except PermissionError:raise HTTPException(403,'OWNER_REVIEW_TASK_OWNER_REQUIRED') from None
    except (ValueError,RuntimeError,OSError,KeyError) as exc:
        code=str(exc).split(':',1)[0]
        if not code.isupper() or not code.replace('_','').isalnum():code='OWNER_REVIEW_EVIDENCE_REJECTED'
        raise HTTPException(409,{'code':code,'stage':'owner-review','retryable':False}) from None

# Explicit owner authoring uses the existing Workspace job/process lifecycle.
from .owner_source_export import router as owner_source_export_router
router.include_router(owner_source_export_router)

from .workflow import router as workflow_router
router.include_router(workflow_router)

class PublicationJobRequest(SnapshotPublishRequest):
    confirmPublication: StrictBool
    resume: StrictBool = False

@router.get('/device-conversions/{local_project_id}/runs/{run_id}/registry/publication-job')
def read_publication_job(local_project_id:str,run_id:str,request:Request):
    account,session=require_account(request);_,project=project_for(account,local_project_id)
    from .publication_job import read_job
    try:return read_job(project,account,session,local_project_id,run_id)
    except PermissionError as e:raise HTTPException(getattr(e,'http_status',403),str(e)) from None
    except (ValueError,RuntimeError,KeyError):raise HTTPException(409,'REGISTRY_JOB_READ_REJECTED') from None

@router.post('/device-conversions/{local_project_id}/runs/{run_id}/registry/publication-job',status_code=202)
def start_publication_job(local_project_id:str,run_id:str,request:Request,body:PublicationJobRequest):
    account,session=require_account(request);_,project=project_for(account,local_project_id)
    from .publication_job import start_job
    try:return start_job(project,account,session,local_project_id,run_id,body.snapshotDigest,confirm=body.confirmPublication,resume=body.resume)
    except PermissionError as e:raise HTTPException(getattr(e,'http_status',403),str(e)) from None
    except (ValueError,RuntimeError,KeyError) as e:
        code=str(e);code=code if code.startswith(('REGISTRY_','ARTIFACT_','TASK_')) and code.replace('_','').isalnum() else 'REGISTRY_JOB_START_REJECTED'
        raise HTTPException(409,code) from None


class ExtendedCandidateRequest(BaseModel):
    model_config = ConfigDict(extra='forbid')
    confirmCandidate: StrictBool


@router.post('/device-conversions/{local_project_id}/runs/{run_id}/registry/extended-candidate')
def submit_android_extended_candidate(local_project_id: str, run_id: str, request: Request, body: ExtendedCandidateRequest):
    if body.confirmCandidate is not True:
        raise HTTPException(400, 'EXTENDED_CONFIRMATION_REQUIRED')
    account, session = require_account(request)
    _, project = project_for(account, local_project_id)
    conversion_run(account, local_project_id, run_id)
    from .source_registry import read_registry, registry_http, RegistryRecoveryError, quote_segment
    from .extended_candidate import submit_extended_candidate
    try:
        artifact = read_registry(project, account, session, local_project_id, run_id)
        return submit_extended_candidate(artifact=artifact, confirm=body.confirmCandidate,
            request=lambda path, **kw: registry_http(session, path, **kw), quote_segment=quote_segment)
    except PermissionError:
        raise HTTPException(403, 'EXTENDED_CANDIDATE_ACCESS_DENIED') from None
    except RegistryRecoveryError as exc:
        raise HTTPException(exc.http_status, 'EXTENDED_CANDIDATE_REQUEST_FAILED') from None
    except (ValueError, RuntimeError, OSError, KeyError, TypeError):
        raise HTTPException(409, 'EXTENDED_CANDIDATE_REQUEST_REJECTED') from None
