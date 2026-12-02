"""Owner explicit orchestration over Main jobs and the existing published converter."""
from datetime import datetime,timezone
import uuid
import json
from fastapi import APIRouter,Request,HTTPException
from pydantic import BaseModel,ConfigDict,StrictBool,Field
from typing import Literal
from studio_runtime import android_workflow as journal
from studio_runtime import owner_source_authoring as source
from studio_runtime.federated_task import source_fingerprint,task_action_run,release_inputs,_source_files
from studio_runtime.jobs import RUN_MANAGER
from . import owner_source_export as export
from .release_readiness import owner_context,readiness_request,ReadinessFailure
from studio_runtime.android_conversion_contract import ConversionBlocked
from ...integrations.fedops_web import fedops_request

router=APIRouter(prefix='/device-conversions')

class WorkflowRequest(BaseModel):
    model_config=ConfigDict(extra='forbid')
    action:Literal['start','advance','confirm-release']
    confirmOperation:StrictBool
    expectedVersion:int|None=Field(default=None,strict=True,ge=0)
    sourceFingerprint:str|None=None
    makePublic:StrictBool=False


def scope_for(account,project_id,binding):
    return {k:binding[k] for k in ('accountKey','serverId','authorityFingerprint','taskId')}|{'localProjectId':project_id}


def live(project,account,session):
    remote,binding,runtime=export.context(project,account,session)
    task_id,prefix=owner_context(project,account,session)
    task=readiness_request(session,prefix+'/context')
    return remote,binding,runtime,prefix,task


def releases(session,prefix):
    value=readiness_request(session,prefix+'/releases')
    return value.get('items',[]) if isinstance(value,dict) else value


def unwrap(value):return value.get('release',value)

def submit_candidate(project_id,request):
    from ..workspace.router import submit_release_candidate
    return submit_release_candidate(project_id,request)


def matches(row,state):
    model=row.get('model') or {}
    return row.get('sourceFingerprint')==state.get('sourceFingerprint') and model.get('sha256')==state['base']['checkpointSha256'] and model.get('parameterSignatureFingerprint')==state['base']['parameterSignatureFingerprint']


def dispatch(project,state,kind,call):
    # Persist intent BEFORE calling an operation that may outlive this request.
    state['pending']={'kind':kind,'since':datetime.now(timezone.utc).isoformat()}
    journal.save(project,state)
    run=call()
    state.update(phase=kind,runId=run['runId'],pending=None)
    return journal.save(project,state)


def current_run(state,account,project_id):
    if state.get('runId'):return RUN_MANAGER.get(state['runId'],account.account_key)
    pending=state.get('pending')
    if not pending:return None
    candidates=[r for r in RUN_MANAGER.list_for(project_id,namespace=account.account_key) if r['kind']==pending['kind'] and r['createdAt']>=pending['since']]
    if len(candidates)==1:return candidates[0]
    return None


def confirmation_state(project,state,remote,binding,task):
    if not source.inspect_target(project,remote,binding)['prepared']:raise ValueError('WORKFLOW_EXPORTED_SOURCE_CHANGED')
    state.update(phase='confirm-release',status='awaiting-owner',sourceFingerprint=source_fingerprint(project),pending=None,runId=None)
    old={r['path']:r['sha256'] for r in remote['files']}
    current={p.relative_to(project).as_posix():source.sha(p) for p in _source_files(project)}
    state['review']={'baseReleaseId':state['base']['releaseId'],'checkpointSha256':state['base']['checkpointSha256'],'sourceFingerprint':state['sourceFingerprint'],'target':'New Main-assigned Revision; original Published Release unchanged','taskVisibility':task.get('visibility'),'files':[{'path':n,'beforeSha256':old.get(n),'afterSha256':current.get(n)} for n in sorted(set(old)|set(current)) if old.get(n)!=current.get(n)]}
    from studio_runtime.local_source_status import local_source_status
    local=local_source_status(project)
    state['review']['conversionCapability']=local.get('conversionCapability',{'status':'REQUIRES_VERIFICATION'})
    evidence=local.get('androidExport') or {}
    state['review']['sourceExportEvidence']={k:evidence.get(k) for k in ('contractVersion','modelSourceParity','parameterFingerprint')}
    return journal.save(project,state)


def accept_export(project,state):
    # Only called after inspect_target verified the exact local authoring receipt.
    record=source.safe(project,source.RECORD)
    evidence=json.loads(record.read_text()) if record.is_file() else {}
    state.update(phase='readiness',status='running',pending=None,runId=None,
                 sourceFingerprint=source_fingerprint(project),
                 exportEvidence={'runId':state.get('runId') or state.get('recoveredExportRunId') or state.get('exportRunId'),
                    'inputSourceFingerprint':evidence.get('inputSourceFingerprint'),
                    'outputSourceFingerprint':source_fingerprint(project),
                    'generatedFiles':evidence.get('generatedFiles',[])})
    return journal.save(project,state)


def valid_main_readiness(project):
    try:
        inputs=release_inputs(project)
        return inputs['readiness'].get('mode')=='release' and bool(inputs['readiness'].get('checkerVersion'))
    except (ValueError,OSError,KeyError):return False


def advance(project,account,session,project_id,request,state,remote,binding,runtime,prefix,task,body):
    # Verify consumes immutable Published bytes only. Historical journals are
    # retained, but may no longer author Source or submit/publish a Revision.
    if state['phase'] not in ('source','conversion','published-readback'):
        raise ValueError('WORKFLOW_RELEASE_PUBLICATION_REQUIRED')
    if binding['releaseId']!=state['base']['releaseId']:
        if state.get('candidateReleaseId') and binding['releaseId']!=state['candidateReleaseId']:raise ValueError('WORKFLOW_PUBLISHED_RELEASE_IDENTITY_CHANGED')
        if state.get('candidateModelVersionId') and binding['modelVersionId']!=state['candidateModelVersionId']:raise ValueError('WORKFLOW_PUBLISHED_MODEL_IDENTITY_CHANGED')
        if not state.get('confirmedSource') or not matches(remote,state):raise ValueError('WORKFLOW_PUBLISHED_SOURCE_CHANGED')
        state.update(publishedReleaseId=binding['releaseId'],phase='conversion',pending=None)
        journal.save(project,state)
    phase=state['phase']
    pending=state.get('pending')
    if pending and pending['kind']=='publish':
        candidate=unwrap(readiness_request(session,prefix+'/releases/'+state['candidateReleaseId']))
        if candidate.get('status')!='ready' or not matches(candidate,state) or candidate['model']['modelVersionId']!=state.get('candidateModelVersionId'):
            raise ValueError('WORKFLOW_PUBLISH_OUTCOME_REQUIRES_RECONCILIATION')
        state.update(status='awaiting-owner',message='WORKFLOW_PUBLISH_OUTCOME_UNKNOWN: explicit reconfirmation of SAME candidate required; no automatic retry')
        state['review']={**state.get('review',{}),'sourceFingerprint':state['confirmedSource'],'taskVisibility':task.get('visibility'),'reconfirmPublication':True,'candidateReleaseId':candidate['releaseId'],'candidateModelVersionId':candidate['model']['modelVersionId'],'target':'Reconfirm SAME existing Candidate using Main idempotence and Published-pointer CAS. No new Candidate/Model upload.'}
        if body.action=='confirm-release':
            if body.sourceFingerprint!=state['confirmedSource']:raise ValueError('WORKFLOW_CONFIRMATION_SOURCE_CHANGED')
            if task.get('visibility')!='public' and not body.makePublic:raise ValueError('WORKFLOW_PUBLICATION_VISIBILITY_CONFIRMATION_REQUIRED')
            state.update(phase='publish',status='running',pending=None,makePublic=body.makePublic)
        return journal.save(project,state)
    if (pending and pending['kind']=='release-candidate') or phase=='release-candidate':
        found=[r for r in releases(session,prefix) if matches(r,state) and r.get('status') in ('ready','published')]
        if len(found)==1:
            state.update(candidateReleaseId=found[0]['releaseId'],candidateModelVersionId=found[0]['model']['modelVersionId'],phase='publish',pending=None)
            return journal.save(project,state)
    if (phase=='android-source-export' or pending and pending['kind']=='android-source-export') and not RUN_MANAGER.active_for(project_id,namespace=account.account_key):
        from studio_runtime.local_source_status import local_source_status
        if source.inspect_target(project,remote,binding)['prepared'] and local_source_status(project)['ready']:
            return accept_export(project,state)
    if pending and pending['kind']=='release-readiness' and valid_main_readiness(project):return confirmation_state(project,state,remote,binding,task)
    if pending or phase in ('android-source-export','release-readiness','release-candidate'):
        run=current_run(state,account,project_id)
        if not run:
            state.update(status='waiting',message='WORKFLOW_OPERATION_OUTCOME_UNKNOWN: reconcile existing Main jobs/Release before replay')
            return journal.save(project,state)
        state['runId']=run['runId']
        if run['status'] in ('queued','running'):
            state.update(status='running',message=run.get('progress',{}).get('message') if run.get('progress') else run['status'])
            return journal.save(project,state)
        kind=run['kind']
        recovered=False
        if (run['kind']=='android-source-export' and run['status']=='failed' and run.get('exitCode')==0
                and (run.get('result') or {}).get('code')=='SOURCE_EXPORT_LOCAL_SOURCE_CHANGED'):
            try:result=export.recover_completed_export(project_id,request,run['runId'])
            except ValueError as error:
                code=str(error)
                if code.startswith('SOURCE_EXPORT_') and code.replace('_','').isalnum():raise ValueError('WORKFLOW_'+code) from None
                raise
            if not source.inspect_target(project,remote,binding)['prepared']:
                raise ValueError('WORKFLOW_EXPORTED_SOURCE_CHANGED')
            state['recoveredExportRunId']=result['recoveredRunId']
            return accept_export(project,state)
        if run['status']!='succeeded' and run['kind']=='android-source-export':
            from studio_runtime.local_source_status import local_source_status
            recovered=source.inspect_target(project,remote,binding)['prepared'] and local_source_status(project)['ready']
        if run['status']!='succeeded' and run['kind']=='release-readiness':
            try:recovered=bool(release_inputs(project)) and source.inspect_target(project,remote,binding)['prepared']
            except (ValueError,OSError,KeyError):pass
        if run['status']!='succeeded' and not recovered:
            reason=str((run.get('result') or {}).get('code') or '')
            if not reason.isupper() or not reason.replace('_','').isalnum() or len(reason)>128:reason='JOB_'+run['status'].upper()
            state.update(status='waiting' if kind=='release-candidate' else 'failed',message='WORKFLOW_'+reason,run=run)
            return journal.save(project,state)
        if kind=='android-source-export':state['exportRunId']=run['runId']
        state.update(pending=None,runId=None,status='running')
        if kind=='android-source-export':
            if not source.inspect_target(project,remote,binding)['prepared']:raise ValueError('WORKFLOW_EXPORTED_SOURCE_CHANGED')
            return accept_export(project,state)
        elif kind=='release-readiness':
            return confirmation_state(project,state,remote,binding,task)
        else:
            value=unwrap(run.get('result') or {})
            if not value.get('releaseId'):raise ValueError('WORKFLOW_CANDIDATE_RESULT_UNKNOWN')
            candidate=unwrap(readiness_request(session,prefix+'/releases/'+value['releaseId']))
            if not matches(candidate,state):raise ValueError('WORKFLOW_CANDIDATE_IDENTITY_MISMATCH')
            state.update(candidateReleaseId=candidate['releaseId'],candidateModelVersionId=candidate['model']['modelVersionId'],phase='publish')
        return journal.save(project,state)
    if phase=='source':
        # The converter validates the authenticated Published archive, never
        # replaces a missing graph with mutable Workspace files.
        state.update(phase='conversion',publishedReleaseId=binding['releaseId'])
        return journal.save(project,state)
    if phase=='readiness':
        if not source.inspect_target(project,remote,binding)['prepared']:raise ValueError('WORKFLOW_EXPORTED_SOURCE_CHANGED')
        if valid_main_readiness(project):return confirmation_state(project,state,remote,binding,task)
        if RUN_MANAGER.active_for(project_id,namespace=account.account_key):raise ValueError('WORKFLOW_WORKSPACE_BUSY')
        return dispatch(project,state,'release-readiness',lambda:task_action_run(project,project_id,'release-readiness',runtime_namespace=account.account_key))
    if phase=='confirm-release':
        state.update(status='awaiting-owner',message='Review Source difference and explicitly confirm creating/publishing a new Main Revision')
        if body.action=='confirm-release':
            if body.sourceFingerprint!=state['sourceFingerprint'] or source_fingerprint(project)!=state['sourceFingerprint']:raise ValueError('WORKFLOW_CONFIRMATION_SOURCE_CHANGED')
            if task.get('visibility')!='public' and not body.makePublic:raise ValueError('WORKFLOW_PUBLICATION_VISIBILITY_CONFIRMATION_REQUIRED')
            state.update(confirmedSource=body.sourceFingerprint,makePublic=body.makePublic,phase='candidate',status='running')
        return journal.save(project,state)
    if phase=='candidate':
        if source_fingerprint(project)!=state['confirmedSource']:raise ValueError('WORKFLOW_CONFIRMED_SOURCE_CHANGED')
        found=[r for r in releases(session,prefix) if matches(r,state) and r.get('status') in ('ready','published')]
        if len(found)>1:raise ValueError('WORKFLOW_CANDIDATE_AMBIGUOUS')
        if len(found)==1:
            state.update(candidateReleaseId=found[0]['releaseId'],candidateModelVersionId=found[0]['model']['modelVersionId'],phase='publish');return journal.save(project,state)
        if RUN_MANAGER.active_for(project_id,namespace=account.account_key):raise ValueError('WORKFLOW_WORKSPACE_BUSY')
        return dispatch(project,state,'release-candidate',lambda:submit_candidate(project_id,request))
    if phase=='publish':
        candidate=unwrap(readiness_request(session,prefix+'/releases/'+state['candidateReleaseId']))
        if not matches(candidate,state) or not state.get('confirmedSource'):raise ValueError('WORKFLOW_PUBLICATION_IDENTITY_MISMATCH')
        state['pending']={'kind':'publish','releaseId':candidate['releaseId']};journal.save(project,state)
        # Main performs CAS on Published pointer; no separate publication policy.
        value=unwrap(fedops_request(session,prefix+'/releases/'+candidate['releaseId']+'/publish',method='POST',payload={'makePublic':state.get('makePublic',False),'expectedCurrentPublishedReleaseId':state['base']['releaseId']}))
        if value.get('releaseId')!=candidate['releaseId']:raise ValueError('WORKFLOW_PUBLISH_RESULT_UNKNOWN')
        state.update(status='running',phase='published-readback')
        return journal.save(project,state)
    if phase in ('conversion','published-readback'):
        if state.get('confirmedSource') and not matches(remote,state):raise ValueError('WORKFLOW_PUBLISHED_READBACK_REQUIRED')
        from .source_conversion import verify_current_release
        conversion=verify_current_release(project,account,session,project_id,state['workflowId'],'ort-training-v1')
        state.update(phase='conversion',status='handoff',conversion=conversion,publishedReleaseId=binding['releaseId'])
        return journal.save(project,state)
    return state


@router.get('/{project_id}/workflow')
def read_workflow(project_id:str,request:Request):
    account,session,project=export.scope(project_id,request)
    try:
        _,binding,_,_,_=live(project,account,session)
        return journal.read(project,scope_for(account,project_id,binding))
    except Exception as error:export.failure(error)


@router.post('/{project_id}/workflow')
def run_workflow(project_id:str,request:Request,body:WorkflowRequest):
    account,session,project=export.scope(project_id,request)
    try:
        if not body.confirmOperation:raise ValueError('WORKFLOW_EXPLICIT_OPERATION_REQUIRED')
        remote,binding,runtime,prefix,task=live(project,account,session)
        scope=scope_for(account,project_id,binding)
        with journal.lock(project,scope):
            state=journal.read(project,scope)
            if state is not None and binding['releaseId']==state['base']['releaseId'] and binding!=state['base']:raise ValueError('WORKFLOW_BASE_IDENTITY_CHANGED')
            if state is not None and binding['releaseId'] not in (state['base']['releaseId'],state.get('publishedReleaseId')) and body.action=='start':
                expected=(state.get('candidateReleaseId')==binding['releaseId'] and matches(remote,state))
                if not expected:
                    if state.get('pending'):
                        raise ValueError('WORKFLOW_PUBLISHED_SOURCE_CHANGED')
                    if RUN_MANAGER.active_for(project_id,namespace=account.account_key):
                        raise ValueError('WORKFLOW_WORKSPACE_BUSY')
                    # An external Published Revision supersedes this journal. Preserve
                    # its history and begin from the new authenticated Published base.
                    state=None
            if state is None:
                if body.action!='start':raise ValueError('WORKFLOW_START_REQUIRED')
                state={'workflowId':str(uuid.uuid4()),'scope':scope,'base':binding,'phase':'source','status':'running','version':0,'pending':None}
                return journal.save(project,state)
            if body.action=='start':
                if state['status']=='waiting':
                    state.update(status='running',message='Explicit Owner reconciliation; unknown Candidate/Publish will not be replayed')
                    return journal.save(project,state)
                if (state['status']=='failed' and state['phase']=='android-source-export' and state.get('runId')
                        and state.get('message')=='WORKFLOW_SOURCE_EXPORT_LOCAL_SOURCE_CHANGED'):
                    state.update(status='running',message='Explicit recovery of the same completed Source Export; no worker replay')
                    return journal.save(project,state)
                if state['status']=='failed' and state['phase'] in ('android-source-export','release-readiness') and not state.get('pending'):
                    replacement={'workflowId':str(uuid.uuid4()),'scope':scope,'base':binding,'phase':'source','status':'running','version':0,'pending':None}
                    return journal.save(project,replacement)
                if state['status']=='failed' and state['phase']=='conversion' and not state.get('pending'):
                    state.update(status='running',message='Explicit Owner resume of idempotent conversion capability check')
                    return journal.save(project,state)
                return state
            if body.expectedVersion!=state['version']:raise ValueError('WORKFLOW_VERSION_CHANGED')
            return advance(project,account,session,project_id,request,state,remote,binding,runtime,prefix,task,body)
    except HTTPException:raise
    except PermissionError as error:raise HTTPException(getattr(error,'http_status',403),getattr(error,'public_code','TASK_DEVELOPER_REQUIRED')) from None
    except ReadinessFailure as error:raise HTTPException(error.status,error.code) from None
    except ConversionBlocked as error:
        code='WORKFLOW_ANDROID_REGRESSION_ABI_REQUIRED' if 'ANDROID_REGRESSION_ABI_REQUIRED' in error.detail else 'WORKFLOW_CONVERSION_CAPABILITY_'+error.code
        if 'state' in locals() and state.get('phase')=='conversion':
            with journal.lock(project,state['scope']):
                current=journal.read(project,state['scope'])
                if current and current['workflowId']==state['workflowId'] and current['version']==state['version']:
                    state.update(status='failed',message=code,pending=None);journal.save(project,state)
        raise HTTPException(409,code) from None
    except Exception as error:
        __import__('logging').getLogger(__name__).exception(
            'P2A7_WORKFLOW_EXCEPTION type=%s phase=%s action=%s',
            type(error).__name__,
            state.get('phase') if 'state' in locals() and isinstance(state,dict) else 'unknown',
            body.action,
        )
        code=str(error)
        known_source_errors = {
            'MISSING_DATA_CONTRACT',
            'MISSING_MODEL_EXPORT',
            'UNSUPPORTED_OPERATOR',
            'UNSUPPORTED_OPTIMIZER',
            'PARAMETER_CONTRACT_MISMATCH',
            'SOURCE_IDENTITY_MISMATCH',
            'RUNTIME_CAPABILITY_MISMATCH',
            'CONVERSION_PROVIDER_MISSING',
            'CONVERSION_PROVIDER_AMBIGUOUS',
            'EXACT_RELEASE_NOT_VERIFIED',
            'OWNER_PUBLISH_REQUIRED',
        }
        if not (code.startswith('WORKFLOW_') or
                (isinstance(error, ValueError) and code in known_source_errors)):
            code = 'WORKFLOW_STEP_REJECTED'
        raise HTTPException(409,code) from None
