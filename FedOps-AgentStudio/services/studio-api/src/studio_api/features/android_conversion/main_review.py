"""Main-authenticated facade over the existing immutable Snapshot review service."""
import json, os, re
from fastapi import APIRouter, HTTPException, Request
from pydantic import BaseModel, ConfigDict, Field
from ...server_profiles import get_server
from ...integrations.fedops_web import fedops_request
from ...account import create_account_identity, account_context
from .source_conversion import output_root
from .source_review import reviewer_source_snapshot, approve_reviewer_source
from ..federated_learning.device_contract_approval import is_reviewer
from studio_runtime.device_contract_snapshot_records import record_paths, revocation_path, load_approved_snapshot_record, load_pending_snapshot_record
from studio_runtime.android_source_snapshot import source_snapshot_root
from ..federated_learning.device_artifact_local_verify import snapshot_store_root
router=APIRouter(prefix='/api/v1/main-snapshot-review')

def main_identity(request):
    token=request.headers.get('authorization','')
    if not token.startswith('Bearer ') or len(token)>12000 or not re.fullmatch(r'[A-Za-z0-9_.-]+',token[7:]): raise HTTPException(401,'MAIN_SESSION_REQUIRED')
    server=get_server('main');session={'fedops_auth':{'accessToken':token[7:],'cookieHeader':'access_token='+token[7:],'server_profile':server}}
    try: profile=fedops_request(session,'auth/check')
    except (PermissionError,RuntimeError,OSError): raise HTTPException(401,'MAIN_SESSION_INVALID') from None
    identity=create_account_identity(profile,profile.get('username',''),server)
    session.update(user_id=identity['userId'],account_key=identity['accountKey'],username=identity['username'],mode='fedops')
    return account_context(session,create=False),session

def authority(task_id,request):
    if not re.fullmatch('[a-f0-9]{24}',task_id):raise HTTPException(400,'TASK_ID_INVALID')
    account,session=main_identity(request)
    try: remote=fedops_request(session,'task-releases/tasks/'+task_id+'/published')
    except (PermissionError,RuntimeError,OSError):raise HTTPException(403,'TASK_REVIEW_ACCESS_DENIED') from None
    if str((remote.get('task') or {}).get('taskId'))!=task_id:raise HTTPException(409,'TASK_IDENTITY_MISMATCH')
    return account,session,remote


def registry_publication_status(session, source, run_id, snapshot_digest):
    """Read actual Registry state independently of optional Owner Review history."""
    from . import source_registry as registry
    from urllib.error import HTTPError
    try:
        capabilities = registry.registry_capabilities(session, source['taskId'])
        server_policy = capabilities.get('artifactPublicationPolicy') == 'SERVER_VERIFIED_CONTENT_V1'
        projection = (getattr(registry, 'publication_projection_for_source', None) if server_policy
                      else registry.projection_for_source)
        if projection is None:
            return 'BLOCKED_OR_UNAVAILABLE'
        manifest, _ = projection(source, run_id, snapshot_digest)
        if server_policy:
            remote = registry.registry_http(session,
                'task-releases/tasks/' + source['taskId'] + '/platform-artifacts',
                query={'sourceFingerprint': source['sourceIdentityDigest'],
                       'capabilityProfile': manifest['capabilityProfile']})
            manifest, _ = projection(source, run_id, snapshot_digest, remote.get('manifest'))
        else:
            remote = registry.registry_http(session, registry.registry_prefix(manifest))
        return registry.verify_readback(remote, manifest)['status'].upper()
    except (ValueError, PermissionError, RuntimeError, OSError) as error:
        cause = error.__cause__ or error
        if isinstance(error, ValueError) and str(error) == 'REGISTRY_NOT_FOUND':
            return 'NOT_REGISTERED'
        if isinstance(cause, HTTPError) and cause.code == 404:
            return 'NOT_REGISTERED'
        if isinstance(error, PermissionError) or isinstance(cause, HTTPError) and cause.code == 403:
            return 'ACCESS_RESTRICTED'
        return 'BLOCKED_OR_UNAVAILABLE'

@router.get('/tasks/{task_id}')
def list_reviews(task_id:str,request:Request):
    from .owner_review import POLICY,review_path,load_owner_review
    from .source_registry import projection_for_source,registry_prefix
    from studio_runtime.android_source_snapshot import build_source_snapshot
    from urllib.error import HTTPError
    account,session,remote=authority(task_id,request)
    result={'reviewPolicy':POLICY,'ownerIdentity':remote.get('task',{}).get('ownerId'),
        'isOwner':(remote.get('task',{}).get('permissions') or {}).get('isOwner') is True,'items':[],
        'nextAction':'Task Owner: Studio → Check ArtifactSet → Publish ArtifactSet → Confirm Owner Review → Confirm Publish.'}
    directory=output_root()/'.commands'
    if not directory.exists():return result
    for path in directory.glob('*.json'):
        if path.is_symlink():raise HTTPException(409,'SOURCE_COMMAND_SYMLINK_REJECTED')
        row=json.loads(path.read_text());run=row.get('run',{});source=(run.get('result') or {}).get('sourceProvenance') or {}
        if source.get('taskId')!=task_id or source.get('releaseId')!=remote.get('releaseId') or run.get('status')!='succeeded':continue
        snapshot=build_source_snapshot(output_root(),run);store=source_snapshot_root(snapshot_store_root(),source)
        keys=dict(task_id=task_id,model_version_id=source['modelVersionId'],snapshot_digest=snapshot['snapshotDigest'])
        paths=record_paths(store,**keys);status='VERIFIED_LOCAL';owner_review=None;history=[];publication='NOT_REGISTERED'
        if paths['pending'].exists():load_pending_snapshot_record(store,**keys);status='OWNER_REVIEW_REQUIRED'
        if review_path(store,snapshot).exists() or review_path(store,snapshot).is_symlink():
            owner_review=load_owner_review(store,snapshot,run);status=owner_review['status']
        publication=registry_publication_status(session,source,run['runId'],snapshot['snapshotDigest'])
        if paths['approved'].exists():
            try:
                old=load_approved_snapshot_record(store,**keys)['approvalRecord']
                history.append({'reviewType':'INDEPENDENT_REVIEW','readOnly':True,'record':old})
            except (ValueError,OSError):history.append({'reviewType':'INDEPENDENT_REVIEW','readOnly':True,'status':'REVOKED_OR_UNAVAILABLE'})
        old_decision=revocation_path(store,**keys)
        if old_decision.exists() and not old_decision.is_symlink():
            history.append({'reviewType':'INDEPENDENT_REVIEW','readOnly':True,'record':json.loads(old_decision.read_text())})
        result['items'].append({'sourceAccountKey':source['accountKey'],'projectId':source['localProjectId'],'runId':run['runId'],
            'snapshotDigest':snapshot['snapshotDigest'],'sourceDigest':source['sourceIdentityDigest'],'releaseId':source['releaseId'],
            'status':status,'ownerReview':owner_review,'publicationStatus':publication,'history':history})
    return result

@router.post('/tasks/{task_id}/{action}')
def retired_independent_artifact_decision(task_id:str,action:str,request:Request):
    authority(task_id,request)
    raise HTTPException(410,'OWNER_MANAGED_REVIEW_AND_PUBLICATION_IN_STUDIO')
