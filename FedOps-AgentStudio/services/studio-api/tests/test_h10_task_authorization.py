from types import SimpleNamespace
import pytest
from studio_api.features.android_conversion import task_authorization as auth
from studio_api.integrations.fedops_web import FedopsPermissionError

ACCOUNT=SimpleNamespace(user_id='a'*24,username='never-use-for-authority')
TASK='b'*24
def current_permissions(role='TASK_OWNER'):
 return {'canManage': True, 'isOwner': role=='TASK_OWNER', 'isAdmin': role=='ADMIN',
         'isParticipant': False, 'subjectUserId': ACCOUNT.user_id, 'serverId': 'canonical'}

@pytest.mark.parametrize('role',['TASK_OWNER','ADMIN'])
def test_backend_current_task_role_authorizes_without_username_or_local_owner(monkeypatch,role):
 calls=[]
 def request(session,path,**kw):
  calls.append((path,kw));return {'taskId':TASK,'permissions':current_permissions(role)}
 monkeypatch.setattr(auth,'fedops_request',request);monkeypatch.setattr(auth,'session_authority',lambda s:{'canonicalServerId':'canonical'})
 assert auth.task_developer(ACCOUNT,{},TASK)['taskId']==TASK;assert calls==[('task-releases/tasks/'+TASK+'/context',{})]

@pytest.mark.parametrize('change',[
 {'canManage':False}, {'canManage':'true'}, {'isOwner':False,'isAdmin':False},
 {'isOwner':False,'isAdmin':False,'isParticipant':True},
 {'subjectUserId':'f'*24}, {'serverId':'foreign'}])
def test_revoked_pending_unknown_account_and_server_reject(monkeypatch,change):
 p=current_permissions();p.update(change)
 monkeypatch.setattr(auth,'fedops_request',lambda *a,**k:{'taskId':TASK,'permissions':p});monkeypatch.setattr(auth,'session_authority',lambda s:{'canonicalServerId':'canonical'})
 with pytest.raises(PermissionError):auth.task_developer(ACCOUNT,{},TASK)

@pytest.mark.parametrize('permissions',[{'canDevelop':True,'canPublish':True,'authorizationSource':'APPROVED_PARTICIPANT'}, {'canManage':False,'isParticipant':True,'isOwner':False,'isAdmin':False}])
def test_participant_rights_do_not_grant_task_management(monkeypatch,permissions):
 monkeypatch.setattr(auth,'fedops_request',lambda *a,**k:{'taskId':TASK,'permissions':permissions})
 monkeypatch.setattr(auth,'session_authority',lambda s:{'canonicalServerId':'canonical'})
 with pytest.raises(PermissionError,match='TASK_DEVELOPER_REQUIRED'):auth.task_developer(ACCOUNT,{},TASK)
def test_wrong_task_rejected(monkeypatch):
 monkeypatch.setattr(auth,'fedops_request',lambda *a,**k:{'taskId':'f'*24,'permissions':{}})
 with pytest.raises(PermissionError,match='TASK_IDENTITY_MISMATCH'):auth.task_developer(ACCOUNT,{},TASK)
def test_safe_error_code_preserves_status_without_credentials_or_body():
 x=FedopsPermissionError(403,'{"code":"ARTIFACT_REGISTRY_AUTH_REJECTED","token":"secret"}')
 assert x.http_status==403 and str(x)=='ARTIFACT_REGISTRY_AUTH_REJECTED' and 'secret' not in str(x)
 assert str(FedopsPermissionError(401,'garbage'))=='AUTH_SESSION_EXPIRED'

def test_technical_evidence_is_stable_read_only_and_never_fabricates_human_approval(tmp_path,monkeypatch):
 import json
 from studio_api.features.android_conversion import source_registry as reg,owner_review
 from studio_runtime import android_source_jobs
 source={'taskId':TASK,'modelVersionId':'c'*24,'sourceIdentityDigest':'d'*64,'accountKey':'account-fixture'}
 snapshot={'snapshotDigest':'e'*64,'sourceBinding':{'sourceProvenance':source}}
 run={'runId':'run-fixture','result':{}}
 archive=tmp_path/'bundle/output/bundle.zip';archive.parent.mkdir(parents=True);archive.write_bytes(b'fixture')
 draft=archive.parent.parent/'snapshot-draft.json';draft.write_text(json.dumps(snapshot))
 monkeypatch.setattr(owner_review,'review_path',lambda *a:tmp_path/'no-human-record.json')
 monkeypatch.setattr(reg,'output_root',lambda:tmp_path)
 monkeypatch.setattr(owner_review,'technical',lambda *a:{'archiveSha256':'f'*64,'files':[{'sha256':'1'*64,'status':'verified'}]})
 monkeypatch.setattr(android_source_jobs,'checked_release_bundle',lambda *a:archive)
 first=reg.publication_review(tmp_path,snapshot,run)
 assert first['reviewType']=='TASK_AUTHORIZED' and first['recordType']=='task-publication-technical-evidence'
 assert 'reviewerIdentity' not in first and 'decision' not in first and 'status' not in first
 assert not (tmp_path/'no-human-record.json').exists()
 assert reg.publication_review(tmp_path,snapshot,run,first['approvalRecordDigest'])==first
 draft.write_text('{}')
 with pytest.raises(ValueError,match='SOURCE_SNAPSHOT_DRAFT_CHANGED'):reg.publication_review(tmp_path,snapshot,run)

def test_current_authority_is_rechecked_after_projection_before_protected_result(monkeypatch):
 from studio_api.features.android_conversion import source_registry as reg
 snapshot={'snapshotDigest':'e'*64,'modelIdentity':{'taskId':TASK},'sourceBinding':{'sourceProvenance':{'taskId':TASK}}}
 monkeypatch.setattr(reg,'source_snapshot',lambda *a:(snapshot,None))
 monkeypatch.setattr(reg,'registry_capabilities',lambda *a:{})
 snapshot['contracts']={'runtimeRequirements':{}}
 # Stub only the actual projection boundary to exercise the authorization recheck.
 monkeypatch.setattr(reg,'_projection_with_review',lambda *a,**kw:({},{},{}))
 calls=[]
 def permission(*args):
  calls.append(1)
  if len(calls)>1:raise PermissionError('TASK_DEVELOPER_REQUIRED')
 monkeypatch.setattr(auth,'task_developer',permission)
 with pytest.raises(PermissionError,match='TASK_DEVELOPER_REQUIRED'):reg.session_projection(None,ACCOUNT,{},'project','run')
 assert len(calls)==2

def test_obsolete_human_review_cannot_create_new_record_or_change_artifact_identity(tmp_path,monkeypatch):
 from fastapi import HTTPException
 from studio_api.features.android_conversion import router as api,source_review,owner_review
 snapshot={'snapshotDigest':'e'*64}
 monkeypatch.setattr(api,'require_account',lambda request:(SimpleNamespace(account_key='account-fixture'),{}))
 monkeypatch.setattr(api,'project_for',lambda *args:({},tmp_path))
 monkeypatch.setattr(source_review,'source_snapshot',lambda *args:(snapshot,tmp_path))
 monkeypatch.setattr(owner_review,'review_path',lambda *args:tmp_path/'human-review.json')
 with pytest.raises(HTTPException) as exc:api.owner_artifact_review('p','r',None,api.OwnerArtifactReviewRequest(snapshotDigest='e'*64,confirmReview=True))
 assert exc.value.status_code==409 and exc.value.detail['code']=='TASK_AUTHORIZED_REVIEW_NOT_REQUIRED'
 assert not list(tmp_path.iterdir())

def test_participant_workspace_resolves_original_published_release_without_owner_role(monkeypatch,tmp_path):
 from studio_api.features.android_conversion import release_context as ctx
 release='release-fixture'; model='c'*24
 context={'taskId':TASK,'currentPublishedReleaseId':release,'registryStatus':'published'}
 monkeypatch.setattr(ctx,'read_task_binding',lambda p:{'taskId':TASK,'workspaceRole':'participant'})
 monkeypatch.setattr(ctx,'session_server',lambda s:SimpleNamespace(id='canonical',web_url='https://example.invalid'))
 monkeypatch.setattr(auth,'task_developer',lambda *a:context)
 def remote(session,path):
  if path.endswith('/context'):return context
  return {'releaseId':release,'revision':2,'status':'published','model':{'modelVersionId':model,'sha256':'d'*64,'parameterSignatureFingerprint':'e'*64}}
 monkeypatch.setattr(ctx,'fedops_request',remote)
 result=ctx.resolve_release_context(tmp_path,SimpleNamespace(account_key='account-fixture'),{},'project',publication_only=True)
 assert result['status']=='resolved' and result['release']['releaseId']==release

def test_check_device_uses_backend_participant_authority_and_account_scoped_devices(monkeypatch,tmp_path):
 from studio_api.features.android_conversion import router as api,source_identity
 from studio_api.integrations import fedops_web
 from studio_runtime import federated_task
 monkeypatch.setattr(api,'require_account',lambda r:(ACCOUNT,{}))
 monkeypatch.setattr(api,'project_for',lambda *a:({},tmp_path))
 monkeypatch.setattr(federated_task,'read_task_binding',lambda p:{'taskId':TASK,'workspaceRole':'participant'})
 monkeypatch.setattr(source_identity,'canonical_session_server_id',lambda s:'canonical')
 calls=[]
 monkeypatch.setattr(auth,'task_developer',lambda *a:calls.append('backend-permission'))
 def remote(session,path,**kw):
  kw['response_observer'](200,'application/json')
  return {'taskId':TASK} if path.endswith('/context') else {'schemaVersion':'1.0.0','taskId':TASK,'serverId':'canonical','items':[]}
 monkeypatch.setattr(fedops_web,'fedops_request',remote)
 monkeypatch.setattr(api,'session_server',lambda s:SimpleNamespace(id='profile')) if hasattr(api,'session_server') else None
 from studio_api import server_profiles
 monkeypatch.setattr(server_profiles,'session_server',lambda s:SimpleNamespace(id='profile'))
 assert api.registered_devices('project',None)['items']==[] and calls==['backend-permission']


def test_incomplete_provenance_is_not_accepted():
 from studio_runtime.android_source import verify_provenance
 with pytest.raises(ValueError,match='SOURCE_PROVENANCE_MISMATCH'):
  verify_provenance({'taskId':TASK})
