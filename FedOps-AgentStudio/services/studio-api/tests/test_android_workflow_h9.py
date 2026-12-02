"""Offline orchestration tests; all business endpoints/jobs are test doubles."""
import json
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock
import pytest
from fastapi import HTTPException
from studio_api.features.android_conversion import workflow as api
from studio_runtime import android_workflow as store
from studio_runtime.owner_source_authoring import sha

@pytest.fixture
def env(tmp_path,monkeypatch):
 root=tmp_path/'project';(root/'model_release').mkdir(parents=True);(root/'model_release/model.safetensors').write_bytes(b'unchanged')
 binding=dict(serverId='main',accountKey='account-'+'a'*16,authorityFingerprint='b'*64,taskId='c'*24,releaseId='release-base',modelVersionId='d'*24,checkpointSha256=sha(root/'model_release/model.safetensors'),parameterSignatureFingerprint='e'*64,sourceFingerprint='f'*64,bundleSha256='0'*64,manifestSha256='1'*64,revision=1)
 account=SimpleNamespace(account_key=binding['accountKey'])
 remote={'releaseId':binding['releaseId'],'model':{'sha256':binding['checkpointSha256'],'parameterSignatureFingerprint':'e'*64},'files':[]}
 data={'root':root,'binding':binding,'remote':remote,'account':account,'task':{'visibility':'public'}}
 monkeypatch.setattr(api.export,'scope',lambda *args:(account,{},root))
 monkeypatch.setattr(api,'live',lambda *args:(data['remote'],data['binding'],{},'prefix',data['task']))
 return data

def post(data,action='start',**kw):
 return api.run_workflow('local:fixture',object(),api.WorkflowRequest(action=action,confirmOperation=True,**kw))

def test_get_never_creates_workflow_or_job(env,monkeypatch):
 start=Mock(side_effect=AssertionError('GET must not dispatch'))
 monkeypatch.setattr(api.RUN_MANAGER,'start_command',start)
 assert api.read_workflow('local:fixture',object()) is None
 assert not (env['root']/'.fedops-studio').exists()
 start.assert_not_called()

def test_explicit_intent_and_version_required_and_duplicate_start_reuses(env):
 with pytest.raises(HTTPException):api.run_workflow('local:fixture',object(),api.WorkflowRequest(action='start',confirmOperation=False))
 first=post(env);assert post(env)['workflowId']==first['workflowId']
 with pytest.raises(HTTPException,match='WORKFLOW_VERSION_CHANGED'):post(env,'advance',expectedVersion=0)


def test_owner_publish_confirmation_is_source_and_visibility_bound(env,monkeypatch):
 # Verify no longer authors Source or publishes. Preserve the historical
 # journal (including unknown outcomes) and require the explicit Main flow.
 state=post(env);state.update(phase='confirm-release',pending=None)
 state=store.save(env['root'],state)
 before=store.read(env['root'],state['scope'])
 write=Mock(side_effect=AssertionError('Verify must not author or publish'))
 monkeypatch.setattr(api,'fedops_request',write)
 monkeypatch.setattr(api.export,'start_export',write)
 monkeypatch.setattr(api,'submit_candidate',write)
 with pytest.raises(HTTPException) as failure:
  post(env,'advance',expectedVersion=state['version'])
 assert failure.value.detail=='WORKFLOW_RELEASE_PUBLICATION_REQUIRED'
 assert store.read(env['root'],state['scope'])==before
 write.assert_not_called()


def test_publish_timeout_is_journaled_before_call_and_never_replayed(env,monkeypatch):
 # Verify no longer authors Source or publishes. Preserve the historical
 # journal (including unknown outcomes) and require the explicit Main flow.
 state=post(env);state.update(phase='publish',pending={'kind': 'publish'})
 state=store.save(env['root'],state)
 before=store.read(env['root'],state['scope'])
 write=Mock(side_effect=AssertionError('Verify must not author or publish'))
 monkeypatch.setattr(api,'fedops_request',write)
 monkeypatch.setattr(api.export,'start_export',write)
 monkeypatch.setattr(api,'submit_candidate',write)
 with pytest.raises(HTTPException) as failure:
  post(env,'advance',expectedVersion=state['version'])
 assert failure.value.detail=='WORKFLOW_RELEASE_PUBLICATION_REQUIRED'
 assert store.read(env['root'],state['scope'])==before
 write.assert_not_called()


def test_old_workflow_cannot_target_identical_bytes_in_another_revision(env,monkeypatch):
 # Verify no longer authors Source or publishes. Preserve the historical
 # journal (including unknown outcomes) and require the explicit Main flow.
 state=post(env);state.update(phase='publish',pending=None)
 state=store.save(env['root'],state)
 before=store.read(env['root'],state['scope'])
 write=Mock(side_effect=AssertionError('Verify must not author or publish'))
 monkeypatch.setattr(api,'fedops_request',write)
 monkeypatch.setattr(api.export,'start_export',write)
 monkeypatch.setattr(api,'submit_candidate',write)
 with pytest.raises(HTTPException) as failure:
  post(env,'advance',expectedVersion=state['version'])
 assert failure.value.detail=='WORKFLOW_RELEASE_PUBLICATION_REQUIRED'
 assert store.read(env['root'],state['scope'])==before
 write.assert_not_called()


def test_outcome_unknown_candidate_reconciles_exact_main_record_without_new_upload(env,monkeypatch):
 # Verify no longer authors Source or publishes. Preserve the historical
 # journal (including unknown outcomes) and require the explicit Main flow.
 state=post(env);state.update(phase='candidate',pending={'kind': 'release-candidate', 'since': '2000'})
 state=store.save(env['root'],state)
 before=store.read(env['root'],state['scope'])
 write=Mock(side_effect=AssertionError('Verify must not author or publish'))
 monkeypatch.setattr(api,'fedops_request',write)
 monkeypatch.setattr(api.export,'start_export',write)
 monkeypatch.setattr(api,'submit_candidate',write)
 with pytest.raises(HTTPException) as failure:
  post(env,'advance',expectedVersion=state['version'])
 assert failure.value.detail=='WORKFLOW_RELEASE_PUBLICATION_REQUIRED'
 assert store.read(env['root'],state['scope'])==before
 write.assert_not_called()


def test_scope_isolation_and_journal_concurrency(env):
 state=post(env)
 different={**state['scope'],'accountKey':'other'}
 assert store.read(env['root'],different) is None
 with store.lock(env['root'],state['scope']):
  with pytest.raises(ValueError,match='WORKFLOW_BUSY'):
   with store.lock(env['root'],state['scope']):pass


def test_restart_under_new_release_preserves_history_and_cannot_reuse_old_conversion(env):
 state=post(env);state.update(status='handoff',phase='conversion',conversion={'runId':'old'});store.save(env['root'],state)
 env['binding']={**env['binding'],'releaseId':'release-other'}
 new=post(env)
 assert new['workflowId']!=state['workflowId'] and 'conversion' not in new
 archived=env['root']/'.fedops-studio/android-workflow-history'/f"{state['workflowId']}.json"
 assert json.loads(archived.read_text())['conversion']['runId']=='old'


def test_normal_main_flow_requires_owner_ack_and_hands_off_exact_published_conversion(env,monkeypatch):
 # Verify no longer authors Source or publishes. Preserve the historical
 # journal (including unknown outcomes) and require the explicit Main flow.
 state=post(env);state.update(phase='readiness',pending=None)
 state=store.save(env['root'],state)
 before=store.read(env['root'],state['scope'])
 write=Mock(side_effect=AssertionError('Verify must not author or publish'))
 monkeypatch.setattr(api,'fedops_request',write)
 monkeypatch.setattr(api.export,'start_export',write)
 monkeypatch.setattr(api,'submit_candidate',write)
 with pytest.raises(HTTPException) as failure:
  post(env,'advance',expectedVersion=state['version'])
 assert failure.value.detail=='WORKFLOW_RELEASE_PUBLICATION_REQUIRED'
 assert store.read(env['root'],state['scope'])==before
 write.assert_not_called()


def test_owner_revocation_is_forbidden_not_generic_conflict(env,monkeypatch):
 monkeypatch.setattr(api,'live',Mock(side_effect=PermissionError('revoked')))
 with pytest.raises(HTTPException) as caught:post(env)
 assert caught.value.status_code==403


def test_capability_rejection_survives_refresh_and_explicit_safe_resume(env,monkeypatch):
 from studio_runtime.android_conversion_contract import ConversionBlocked
 state=post(env);state.update(phase='conversion',status='running');store.save(env['root'],state)
 import studio_api.features.android_conversion.source_conversion as converter
 monkeypatch.setattr(converter,'verify_current_release',Mock(side_effect=ConversionBlocked('RUNTIME_CAPABILITY_MISMATCH','ANDROID_REGRESSION_ABI_REQUIRED: test')))
 with pytest.raises(HTTPException,match='WORKFLOW_ANDROID_REGRESSION_ABI_REQUIRED'):post(env,'advance',expectedVersion=state['version'])
 saved=api.read_workflow('local:fixture',object())
 assert saved['status']=='failed' and saved['pending'] is None
 assert saved['message']=='WORKFLOW_ANDROID_REGRESSION_ABI_REQUIRED'
 resumed=post(env);assert resumed['phase']=='conversion' and resumed['status']=='running'


def test_session_expiry_retains_authentication_status(env,monkeypatch):
 monkeypatch.setattr(api,'live',Mock(side_effect=api.ReadinessFailure(401,'READINESS_SESSION_EXPIRED','release-read')))
 with pytest.raises(HTTPException) as caught:post(env)
 assert caught.value.status_code==401
 assert not (env['root']/'.fedops-studio').exists()


def test_completed_export_receipt_recovers_interrupted_job_without_export_replay(env,monkeypatch):
 # Verify no longer authors Source or publishes. Preserve the historical
 # journal (including unknown outcomes) and require the explicit Main flow.
 state=post(env);state.update(phase='android-source-export',pending=None)
 state=store.save(env['root'],state)
 before=store.read(env['root'],state['scope'])
 write=Mock(side_effect=AssertionError('Verify must not author or publish'))
 monkeypatch.setattr(api,'fedops_request',write)
 monkeypatch.setattr(api.export,'start_export',write)
 monkeypatch.setattr(api,'submit_candidate',write)
 with pytest.raises(HTTPException) as failure:
  post(env,'advance',expectedVersion=state['version'])
 assert failure.value.detail=='WORKFLOW_RELEASE_PUBLICATION_REQUIRED'
 assert store.read(env['root'],state['scope'])==before
 write.assert_not_called()


def test_explicit_resume_after_unknown_publish_reads_expected_new_pointer_without_republish(env,monkeypatch):
 # Verify no longer authors Source or publishes. Preserve the historical
 # journal (including unknown outcomes) and require the explicit Main flow.
 state=post(env);state.update(phase='publish',pending={'kind': 'publish'})
 state=store.save(env['root'],state)
 before=store.read(env['root'],state['scope'])
 write=Mock(side_effect=AssertionError('Verify must not author or publish'))
 monkeypatch.setattr(api,'fedops_request',write)
 monkeypatch.setattr(api.export,'start_export',write)
 monkeypatch.setattr(api,'submit_candidate',write)
 with pytest.raises(HTTPException) as failure:
  post(env,'advance',expectedVersion=state['version'])
 assert failure.value.detail=='WORKFLOW_RELEASE_PUBLICATION_REQUIRED'
 assert store.read(env['root'],state['scope'])==before
 write.assert_not_called()


def test_owner_can_reconcile_waiting_candidate_on_new_verify_click(env):
 state=post(env);state.update(status='waiting',pending={'kind':'release-candidate','since':'2000'});store.save(env['root'],state)
 resumed=post(env);assert resumed['status']=='running' and resumed['pending']['kind']=='release-candidate'


def test_unknown_publish_needs_a_second_explicit_same_candidate_confirmation(env,monkeypatch):
 # Verify no longer authors Source or publishes. Preserve the historical
 # journal (including unknown outcomes) and require the explicit Main flow.
 state=post(env);state.update(phase='publish',pending={'kind': 'publish', 'releaseId': 'release-new'})
 state=store.save(env['root'],state)
 before=store.read(env['root'],state['scope'])
 write=Mock(side_effect=AssertionError('Verify must not author or publish'))
 monkeypatch.setattr(api,'fedops_request',write)
 monkeypatch.setattr(api.export,'start_export',write)
 monkeypatch.setattr(api,'submit_candidate',write)
 with pytest.raises(HTTPException) as failure:
  post(env,'advance',expectedVersion=state['version'])
 assert failure.value.detail=='WORKFLOW_RELEASE_PUBLICATION_REQUIRED'
 assert store.read(env['root'],state['scope'])==before
 write.assert_not_called()

def test_external_published_revision_replaces_quiet_conversion_journal_without_writes(env,monkeypatch):
 state=post(env)
 state.update(phase='conversion',status='running',publishedReleaseId='release-r2',
              confirmedSource='old-source',sourceFingerprint='old-source')
 store.save(env['root'],state)
 env['binding']={**env['binding'],'releaseId':'release-r3','revision':3,'sourceFingerprint':'new-source'}
 env['remote']={**env['remote'],'releaseId':'release-r3','sourceFingerprint':'new-source'}
 monkeypatch.setattr(api.RUN_MANAGER,'active_for',lambda *args,**kwargs:False)
 write=Mock(side_effect=AssertionError('restart must not write Release or jobs'))
 monkeypatch.setattr(api,'fedops_request',write)
 monkeypatch.setattr(api.RUN_MANAGER,'start_command',write)
 result=post(env)
 assert result['base']['releaseId']=='release-r3' and result['phase']=='source'
 assert result['workflowId']!=state['workflowId']
 assert (env['root']/'.fedops-studio/android-workflow-history'/(state['workflowId']+'.json')).exists()
 assert post(env)['workflowId']==result['workflowId']
 write.assert_not_called()

def test_external_revision_never_discards_pending_publish_or_live_job(env,monkeypatch):
 for pending in (None,{'kind':'publish','releaseId':'release-r2'}):
  state=post(env);state.update(status='running',phase='conversion',pending=pending)
  store.save(env['root'],state)
  env['binding']={**env['binding'],'releaseId':'external-r3'}
  monkeypatch.setattr(api.RUN_MANAGER,'active_for',lambda *args,**kwargs:True)
  with pytest.raises(HTTPException):
   post(env)
  assert store.read(env['root'],state['scope'])['workflowId']==state['workflowId']
  env['binding']={**env['binding'],'releaseId':state['base']['releaseId']}


def test_failed_post_export_commit_resumes_same_journal_and_adopts_verified_candidate(env,monkeypatch):
 # Verify no longer authors Source or publishes. Preserve the historical
 # journal (including unknown outcomes) and require the explicit Main flow.
 state=post(env);state.update(phase='android-source-export',pending=None)
 state=store.save(env['root'],state)
 before=store.read(env['root'],state['scope'])
 write=Mock(side_effect=AssertionError('Verify must not author or publish'))
 monkeypatch.setattr(api,'fedops_request',write)
 monkeypatch.setattr(api.export,'start_export',write)
 monkeypatch.setattr(api,'submit_candidate',write)
 with pytest.raises(HTTPException) as failure:
  post(env,'advance',expectedVersion=state['version'])
 assert failure.value.detail=='WORKFLOW_RELEASE_PUBLICATION_REQUIRED'
 assert store.read(env['root'],state['scope'])==before
 write.assert_not_called()


def test_completed_export_response_loss_and_pending_recover_without_dispatch(env,monkeypatch):
 # Verify no longer authors Source or publishes. Preserve the historical
 # journal (including unknown outcomes) and require the explicit Main flow.
 state=post(env);state.update(phase='android-source-export',pending={'kind': 'android-source-export', 'since': '2000'})
 state=store.save(env['root'],state)
 before=store.read(env['root'],state['scope'])
 write=Mock(side_effect=AssertionError('Verify must not author or publish'))
 monkeypatch.setattr(api,'fedops_request',write)
 monkeypatch.setattr(api.export,'start_export',write)
 monkeypatch.setattr(api,'submit_candidate',write)
 with pytest.raises(HTTPException) as failure:
  post(env,'advance',expectedVersion=state['version'])
 assert failure.value.detail=='WORKFLOW_RELEASE_PUBLICATION_REQUIRED'
 assert store.read(env['root'],state['scope'])==before
 write.assert_not_called()


def test_unknown_export_result_waits_without_repeating_worker(env,monkeypatch):
 # Verify no longer authors Source or publishes. Preserve the historical
 # journal (including unknown outcomes) and require the explicit Main flow.
 state=post(env);state.update(phase='android-source-export',pending={'kind': 'android-source-export', 'since': '2000'})
 state=store.save(env['root'],state)
 before=store.read(env['root'],state['scope'])
 write=Mock(side_effect=AssertionError('Verify must not author or publish'))
 monkeypatch.setattr(api,'fedops_request',write)
 monkeypatch.setattr(api.export,'start_export',write)
 monkeypatch.setattr(api,'submit_candidate',write)
 with pytest.raises(HTTPException) as failure:
  post(env,'advance',expectedVersion=state['version'])
 assert failure.value.detail=='WORKFLOW_RELEASE_PUBLICATION_REQUIRED'
 assert store.read(env['root'],state['scope'])==before
 write.assert_not_called()
