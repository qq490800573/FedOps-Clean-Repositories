"""Authenticated Owner export transport over the existing Workspace job manager."""
import json
import hashlib
import os
from pathlib import Path
import threading
import shlex
import fcntl
import re

from fastapi import APIRouter, HTTPException, Request
from pydantic import BaseModel, ConfigDict, Field, StrictBool
from studio_runtime.jobs import RUN_MANAGER
from studio_runtime.environments import uv_run_command
from studio_runtime import owner_source_authoring as authoring
from ...server_profiles import session_server
from .release_context import validate_release_id
from .source_identity import session_authority
from .release_readiness import owner_context, readiness_request

router=APIRouter(prefix='/device-conversions')


class ExportBinding(BaseModel):
    model_config=ConfigDict(extra='forbid')
    serverId: str = Field(min_length=1,max_length=128)
    authorityFingerprint: str = Field(pattern=r'^[a-f0-9]{64}$')
    accountKey: str = Field(pattern=r'^account-[a-f0-9]{16}$')
    taskId: str = Field(pattern=r'^[a-f0-9]{24}$')
    releaseId: str
    revision: int = Field(strict=True,ge=1)
    modelVersionId: str = Field(pattern=r'^[a-f0-9]{24}$')
    checkpointSha256: str = Field(pattern=r'^[a-f0-9]{64}$')
    parameterSignatureFingerprint: str = Field(pattern=r'^[a-f0-9]{64}$')
    sourceFingerprint: str = Field(pattern=r'^[a-f0-9]{64}$')
    bundleSha256: str = Field(pattern=r'^[a-f0-9]{64}$')
    manifestSha256: str = Field(pattern=r'^[a-f0-9]{64}$')


class ExportRequest(BaseModel):
    model_config=ConfigDict(extra='forbid')
    binding: ExportBinding
    confirmExport: StrictBool
    environmentId: str | None = Field(default=None,max_length=128)


def context(project,account,session,release_id=None):
    task_id,prefix=owner_context(project,account,session)
    task=readiness_request(session,prefix+'/context')
    current=task.get('currentPublishedReleaseId')
    if task.get('taskId')!=task_id or task.get('registryStatus')!='published' or not current or (release_id and current!=release_id):
        raise ValueError('SOURCE_EXPORT_CURRENT_PUBLISHED_REQUIRED')
    validate_release_id(current)
    remote=readiness_request(session,prefix+'/releases/'+current)
    remote=remote.get('release',remote)
    if remote.get('releaseId')!=current or remote.get('status')!='published':
        raise ValueError('SOURCE_EXPORT_RELEASE_CHANGED')
    runtime=task.get('runtimeContract') or {}
    if runtime.get('name')!='federated-task-v3':raise ValueError('SOURCE_EXPORT_RUNTIME_PROFILE_UNSUPPORTED')
    model=remote.get('model') or {}
    selected=session_server(session)
    authority=hashlib.sha256(json.dumps({'profileId':selected.id,'origin':selected.web_url.rstrip('/'),'canonicalAuthority':session_authority(session)},sort_keys=True,separators=(',',':')).encode()).hexdigest()
    binding=ExportBinding(serverId=selected.id,authorityFingerprint=authority,accountKey=account.account_key,
        taskId=task_id,releaseId=current,revision=remote['revision'],modelVersionId=model['modelVersionId'],
        checkpointSha256=model['sha256'],parameterSignatureFingerprint=model['parameterSignatureFingerprint'],
        sourceFingerprint=remote['sourceFingerprint'],bundleSha256=remote['bundleSha256'],manifestSha256=remote['manifestSha256']).model_dump()
    return remote,binding,runtime


def scope(project_id,request):
    from ..federated_learning.router import require_account,project_for
    account,session=require_account(request)
    _,project=project_for(account,project_id)
    return account,session,project


def failure(error):
    from .release_readiness import ReadinessFailure
    if isinstance(error,HTTPException):raise error
    if isinstance(error,PermissionError):raise HTTPException(getattr(error,'http_status',403),getattr(error,'public_code','TASK_DEVELOPER_REQUIRED')) from None
    if isinstance(error,ReadinessFailure):raise HTTPException(error.status,error.code) from None
    code=str(error)
    if not code.startswith('SOURCE_EXPORT_') or not code.replace('_','').isalnum():code='SOURCE_EXPORT_UNAVAILABLE'
    raise HTTPException(409 if isinstance(error,(ValueError,RuntimeError)) else 503,code) from None


@router.get('/{local_project_id}/source-export/target')
def export_target(local_project_id:str,request:Request,releaseId:str|None=None):
    account,session,project=scope(local_project_id,request)
    try:
        remote,binding,_=context(project,account,session,releaseId)
        return authoring.inspect_target(project,remote,binding)
    except Exception as error:failure(error)


@router.post('/{local_project_id}/source-export',status_code=202)
def start_export(local_project_id:str,request:Request,body:ExportRequest):
    account,session,project=scope(local_project_id,request)
    stage=None;lock=None
    try:
        if body.confirmExport is not True:raise ValueError('SOURCE_EXPORT_EXPLICIT_CONFIRMATION_REQUIRED')
        remote,binding,runtime=context(project,account,session,body.binding.releaseId)
        if binding!=body.binding.model_dump():raise ValueError('SOURCE_EXPORT_TARGET_CHANGED')
        target=authoring.inspect_target(project,remote,binding)
        if not target['localMatch']:raise ValueError(target['reasonCodes'][0])
        if target['publishedExport']:raise ValueError('SOURCE_EXPORT_ALREADY_PUBLISHED_USE_VERIFY_RELEASE')
        if target['prepared']:raise ValueError('SOURCE_EXPORT_ALREADY_PREPARED_RUN_RELEASE_READINESS')
        if RUN_MANAGER.active_for(local_project_id,namespace=account.account_key):raise ValueError('SOURCE_EXPORT_WORKSPACE_BUSY')
        stage,lock=authoring.prepare(project,remote,binding,runtime)
        argv,environment,selected=uv_run_command(project,local_project_id,
            ['python','-B','-m','studio_runtime.owner_source_authoring',str(stage)],body.environmentId)
        allowed={'PATH','LANG','LC_ALL','LD_LIBRARY_PATH','SYSTEMROOT','UV_CACHE_DIR','UV_PYTHON_INSTALL_DIR','VIRTUAL_ENV','UV_PROJECT_ENVIRONMENT'}
        clean={k:v for k,v in {**os.environ,**environment}.items() if k in allowed}
        import studio_runtime
        clean.update(PYTHONPATH=str(Path(studio_runtime.__file__).parent.parent),PYTHONDONTWRITEBYTECODE='1',UV_OFFLINE='1')
        timer=None
        def fresh():
            latest,new_binding,_=context(project,account,session,binding['releaseId'])
            if new_binding!=binding:raise ValueError('SOURCE_EXPORT_AUTHORITY_CHANGED')
            return latest
        def before(run):
            nonlocal timer
            try:fresh();authoring.workspace_match(project,remote,binding)
            except Exception:raise ValueError('SOURCE_EXPORT_AUTHORITY_OR_SOURCE_CHANGED') from None
            def timeout():
                try:RUN_MANAGER.cancel(run.run_id,account.account_key)
                except (KeyError,RuntimeError,ValueError):pass
            timer=threading.Timer(180,timeout)
            timer.daemon=True;timer.start()
        def success(run):
            def current():
                if run.cancel_requested:raise ValueError('SOURCE_EXPORT_CANCELLED')
                try:fresh()
                except Exception:raise ValueError('SOURCE_EXPORT_AUTHORITY_CHANGED') from None
            run.result=authoring.commit(project,stage,remote,binding,current)
            run.result['runId']=run.run_id
            RUN_MANAGER.append(run,'Local Android Source installed. Release Readiness and explicit Candidate/Owner Publish are still required.\n')
        def failed(run,error):
            result={'status':'BLOCKED','code':'SOURCE_EXPORT_FAILED','published':False,'approved':False}
            try:
                value=json.loads((stage/'result.json').read_text())
                if value.get('status')=='BLOCKED':result=value
            except (OSError,ValueError):pass
            if str(error).startswith('SOURCE_EXPORT_'):result['code']=str(error)
            run.result=result
        def finish():
            if timer:timer.cancel()
            lock.close()
        return RUN_MANAGER.start_command(kind='android-source-export',local_project_id=local_project_id,
            environment_id=selected['environmentId'],argv=argv,cwd=project,namespace=account.account_key,
            environment=clean,before_command=before,after_success=success,after_failure=failed,
            after_cancel=lambda run:failed(run,ValueError('SOURCE_EXPORT_CANCELLED')),always=finish,
            initial_output='Explicit Owner Android Source export; no training or publication.\n')
    except Exception as error:
        if lock:lock.close()
        failure(error)


def recover_completed_export(local_project_id, request, run_id):
    """Explicit Workflow POST only: install verified output of the SAME finished job.

    Historical Run status is retained. No worker, Candidate upload or Publish is repeated.
    """
    account,session,project=scope(local_project_id,request)
    run=RUN_MANAGER.get(run_id,account.account_key)
    if (run.get('kind')!='android-source-export' or run.get('localProjectId')!=local_project_id
            or run.get('status') not in ('failed','succeeded') or run.get('exitCode')!=0
            or not run.get('endedAt')):
        raise ValueError('SOURCE_EXPORT_OUTCOME_UNKNOWN')
    if run['status']=='failed' and (run.get('result') or {}).get('code')!='SOURCE_EXPORT_LOCAL_SOURCE_CHANGED':
        raise ValueError('SOURCE_EXPORT_RECOVERY_NOT_APPLICABLE')
    if RUN_MANAGER.active_for(local_project_id,namespace=account.account_key):
        raise ValueError('SOURCE_EXPORT_WORKSPACE_BUSY')
    argv=shlex.split(run['command'])
    if len(argv)<3 or argv[-3:-1]!=['-m','studio_runtime.owner_source_authoring']:
        raise ValueError('SOURCE_EXPORT_STAGE_IDENTITY_MISMATCH')
    stage=Path(argv[-1])
    parent=authoring.safe(project,'.fedops-studio/android-export-staging')
    if stage.parent!=parent or not re.fullmatch('[a-f0-9]{32}',stage.name):
        raise ValueError('SOURCE_EXPORT_STAGE_IDENTITY_MISMATCH')
    for suffix in ('input.json','result.json','source'):
        authoring.safe(project,'.fedops-studio/android-export-staging/'+stage.name+'/'+suffix)
    remote,binding,_=context(project,account,session)
    lock=authoring.safe(project,'.fedops-studio/android-export.lock').open('a')
    try:
        try:fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
        except OSError:raise ValueError('SOURCE_EXPORT_IN_PROGRESS') from None
        def current():
            _,latest,_=context(project,account,session,binding['releaseId'])
            if latest!=binding:raise ValueError('SOURCE_EXPORT_AUTHORITY_CHANGED')
        value=authoring.commit(project,stage,remote,binding,current)
        return {**value,'recoveredRunId':run_id}
    finally:lock.close()


@router.get('/{local_project_id}/source-export/runs')
def export_runs(local_project_id:str,request:Request):
    account,session,project=scope(local_project_id,request)
    try:owner_context(project,account,session)
    except Exception as error:failure(error)
    return {'items':[run for run in RUN_MANAGER.list_for(local_project_id,namespace=account.account_key) if run['kind']=='android-source-export']}


@router.get('/{local_project_id}/source-export/runs/{run_id}')
def export_run(local_project_id:str,run_id:str,request:Request):
    account,session,project=scope(local_project_id,request)
    try:
        owner_context(project,account,session)
        run=RUN_MANAGER.get(run_id,account.account_key)
        if run['kind']!='android-source-export' or run['localProjectId']!=local_project_id:raise KeyError(run_id)
        return run
    except KeyError:raise HTTPException(404,'SOURCE_EXPORT_RUN_NOT_FOUND') from None
    except Exception as error:failure(error)
