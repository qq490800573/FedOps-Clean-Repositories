"""Explicit Artifact publication using the existing durable conversion WorkspaceRun manager."""
import copy
import threading
import logging
import time
from . import source_registry as registry
from ...integrations.fedops_web import android_publication_http, publication_diagnostic, publication_network_reason
from .source_conversion import conversion_run
from .task_authorization import task_developer
from .source_identity import canonical_session_server_id, session_authority
from studio_runtime.android_conversion_jobs import RUN_MANAGER

_LOGGER=logging.getLogger(__name__)
KIND='artifactset-publication'
_START_LOCK=threading.Lock()

def _scope(account,session,project_id,conversion_id):
    source=(conversion_run(project_id,account.account_key,conversion_id).get('result') or {})['sourceProvenance']
    context=task_developer(account,session,source['taskId'])
    if context.get('currentPublishedReleaseId')!=source['releaseId'] or context.get('registryStatus')!='published':
        raise ValueError('REGISTRY_SOURCE_CHANGED')
    canonical=canonical_session_server_id(session)
    source_server=source.get('serverId')
    if not source_server:raise ValueError('REGISTRY_JOB_SOURCE_SERVER_MISSING')
    if source_server!=canonical:
        authority=session_authority(session)
        if (not authority or authority.get('canonicalServerId')!=canonical
                or source_server not in authority.get('historicalServerIds',[])):
            raise ValueError('REGISTRY_JOB_SCOPE_CHANGED')
    # A trusted canonical authority may be configured after an operation was
    # accepted. Keep the immutable Source label in its existing job identity;
    # validate the current session authority separately, never relabel history.
    return {'accountKey':account.account_key,'serverId':source_server,'localProjectId':project_id,
        'conversionRunId':conversion_id,'taskId':source['taskId'],'releaseId':source['releaseId'],'sourceIdentityDigest':source['sourceIdentityDigest']}

def _latest(account,project_id,conversion_id):
    return next((r for r in sorted(RUN_MANAGER.list_for(project_id,namespace=account.account_key),key=lambda r:r['createdAt'],reverse=True)
        if r['kind']==KIND and (r.get('result')or{}).get('binding',{}).get('conversionRunId')==conversion_id),None)

@android_publication_http
def read_job(project,account,session,project_id,conversion_id):
    scope=_scope(account,session,project_id,conversion_id)
    job=_latest(account,project_id,conversion_id)
    if job and any((job.get('result')or{}).get('binding',{}).get(k)!=v for k,v in scope.items()):
        raise ValueError('REGISTRY_JOB_SCOPE_CHANGED')
    return {'job':job}

@android_publication_http
def start_job(project,account,session,project_id,conversion_id,snapshot_digest,*,confirm=False,resume=False):
    if confirm is not True:raise ValueError('REGISTRY_PUBLICATION_CONFIRMATION_REQUIRED')
    scope=_scope(account,session,project_id,conversion_id)
    with _START_LOCK:
        old=_latest(account,project_id,conversion_id)
        if old:
            previous=(old.get('result')or{}).get('binding',{})
            if any(previous.get(k)!=v for k,v in scope.items()) or previous.get('snapshotDigest')!=snapshot_digest:
                raise ValueError('REGISTRY_JOB_SCOPE_CHANGED')
            if old['status'] in ('queued','running','succeeded') or not resume:return {'job':old}
        manifest,_=registry.session_projection(project,account,session,project_id,conversion_id,snapshot_digest)
        binding=scope|{'snapshotDigest':snapshot_digest,'artifactSetId':manifest['artifactSetId'],'manifestSha256':registry.digest(manifest)}
        binding['jobId']=registry.digest(binding)
        if old and previous!=binding:raise ValueError('REGISTRY_JOB_IDENTITY_CHANGED')
        # Credentials are only in this process closure, never durable result/output/command.
        worker_session=copy.deepcopy(session)
        uncertain=bool(old and ((old.get('result')or{}).get('commitAttempted') or (old.get('result')or{}).get('error',{}).get('outcomeUnknown')))
        @android_publication_http
        def operation(run):
            def progress(stage,files,current,total):
                value={'stage':stage,'total':total,'completed':len(files),'remaining':max(0,total-len(files)),
                    'verifiedExisting':sum(f['state']=='verified-existing' for f in files),
                    'uploadedVerified':sum(f['state']=='uploaded-verified' for f in files),'currentFile':current,'files':list(files)}
                run.result=(run.result or {})|{'binding':binding,'previousRunId':old['runId'] if old else None,'publicationProgress':value}
                timing_file=current
                if timing_file is None and files and stage in ('inspect','upload'):
                    timing_file=files[-1]['path']
                progress_started=time.monotonic()
                RUN_MANAGER.update_progress(run,stage='exporting',percent=min(95,len(files)*95/max(total,1)),message=f"{stage}: {len(files)}/{total} verified; remaining {value['remaining']}")
                publication_diagnostic(
                    "ANDROID_PUBLICATION_TIMING "
                    "phase=progress_persist file=%s ms=%.2f",
                    timing_file or "-",
                    (time.monotonic()-progress_started)*1000,
                )
            stage='readback'
            try:
                # Old unknown final commit is reconciled READ ONLY. Never blindly repeat Publish.
                if uncertain:
                    result=registry.read_registry(project,account,worker_session,project_id,conversion_id)
                    if result['status']!='published':raise ValueError('REGISTRY_PUBLICATION_OUTCOME_UNKNOWN')
                else:
                    stage='upload-verify'
                    registry.register_source(project,account,worker_session,project_id,conversion_id,snapshot_digest,progress)
                    stage='publish'
                    run.result=(run.result or {})|{'commitAttempted':True}
                    progress(stage,(run.result or {}).get('publicationProgress',{}).get('files',[]),None,len(manifest['files']))
                    result=registry.publish_source(project,account,worker_session,project_id,conversion_id,snapshot_digest,request_timeout=60)
                if result['status']!='published' or result['artifactSetId']!=binding['artifactSetId'] or result['manifestSha256']!=binding['manifestSha256']:
                    raise ValueError('REGISTRY_PUBLICATION_UNCONFIRMED')
                known={f['path']:f['state'] for f in (run.result or {}).get('publicationProgress',{}).get('files',[])}
                progress('published',[{'path':f['path'],'state':known.get(f['path'],'verified-existing')}for f in result['files']],None,len(result['files']))
                return run.result|{'artifactSet':result}
            except Exception as error:
                code=str(error)
                diagnostic=getattr(error,'diagnostic',{}) or {}
                reason=publication_network_reason(error)
                if reason:
                    diagnostic.update(networkReason=reason[0],networkErrno=reason[1])
                current=(run.result or {}).get('publicationProgress',{})
                exception_type=diagnostic.get(
                    'exceptionType',type(error).__name__
                )
                _LOGGER.error(
                    "ANDROID_PUBLICATION_FAILURE "
                    "type=%s stage=%s substage=%s file=%s",
                    exception_type,
                    getattr(error,'stage',stage),
                    diagnostic.get('substage','unknown'),
                    current.get('currentFile') or "-",
                )
                if not code.startswith(('REGISTRY_','ARTIFACT_','TASK_','AUTH_','SOURCE_')) or not code.replace('_','').isalnum():code='REGISTRY_JOB_FAILED'
                run.result=(run.result or {})|{'error':{'code':code,'stage':getattr(error,'stage',stage),
                    'httpStatus':getattr(error,'http_status',None),
                    'outcomeUnknown':uncertain or stage=='publish',
                    'exceptionType':exception_type,
                    'causeType':diagnostic.get('causeType'),
                    'networkReason':diagnostic.get('networkReason'),
                    'networkErrno':diagnostic.get('networkErrno'),
                    'substage':diagnostic.get('substage','unknown'),
                    'file':diagnostic.get('file',current.get('currentFile'))}}
                raise RuntimeError(code) from None
        job=RUN_MANAGER.start_operation(kind=KIND,local_project_id=project_id,namespace=account.account_key,
            command='Explicit ArtifactSet publication',operation=operation,
            initial_result={'binding':binding,'previousRunId':old['runId']if old else None},
            initial_progress={'schemaVersion':1,'stage':'preparing','percent':0,'message':'Publication accepted; read this durable job before retrying','metrics':{}})
        return {'job':job}
