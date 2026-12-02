"""H8 authenticated authoring endpoints, without live backend or Task execution."""
from types import SimpleNamespace
from unittest.mock import Mock,patch
from pathlib import Path
import pytest
from fastapi import HTTPException
from studio_api.features.android_conversion import owner_source_export as api

BINDING=dict(authorityFingerprint='1'*64,serverId='main',accountKey='account-246cd482f28cb398',taskId='a'*24,releaseId='release-12345678-1234-1234-1234-123456789abc',revision=1,modelVersionId='b'*24,checkpointSha256='c'*64,parameterSignatureFingerprint='d'*64,sourceFingerprint='e'*64,bundleSha256='f'*64,manifestSha256='0'*64)
ACCOUNT=SimpleNamespace(account_key=BINDING['accountKey'],username='owner')
REMOTE={'releaseId':BINDING['releaseId'],'status':'published','revision':1,'sourceFingerprint':'e'*64,'bundleSha256':'f'*64,'manifestSha256':'0'*64,'model':{'modelVersionId':'b'*24,'sha256':'c'*64,'parameterSignatureFingerprint':'d'*64}}

@pytest.mark.parametrize('changed',['owner','current-release','runtime','published-model'])
def test_authority_is_read_from_authenticated_owner_not_client_claim(changed):
    task={'taskId':'a'*24,'registryStatus':'published','currentPublishedReleaseId':BINDING['releaseId'],'runtimeContract':{'name':'federated-task-v3'}}
    remote={**REMOTE}
    if changed=='current-release':task['currentPublishedReleaseId']='release-other'
    if changed=='runtime':task['runtimeContract']={'name':'legacy-v1'}
    if changed=='published-model':remote['model']={**REMOTE['model'],'sha256':'9'*64}
    owner=Mock(side_effect=PermissionError('owner required')) if changed=='owner' else Mock(return_value=('a'*24,'task-releases/tasks/'+'a'*24))
    request=Mock(side_effect=[task,remote])
    with patch.object(api,'owner_context',owner),patch.object(api,'readiness_request',request),patch.object(api,'session_server',return_value=SimpleNamespace(id='main',web_url='http://fixture.invalid/fedops')),patch.object(api,'session_authority',return_value=None):
        if changed in ('owner','current-release','runtime'):
            with pytest.raises((PermissionError,ValueError)):api.context(Path('/fixture'),ACCOUNT,{},BINDING['releaseId'])
        else:
            _,binding,_=api.context(Path('/fixture'),ACCOUNT,{},BINDING['releaseId']);assert binding!=BINDING
    assert all('publish' not in str(call.args) and 'approval' not in str(call.args) for call in request.call_args_list)

@pytest.mark.parametrize('kind',['unconfirmed','old-binding','workspace-busy','prepared','published','mismatch'])
def test_start_rejects_without_spawning_or_installing(kind,tmp_path):
    target={'localMatch':True,'prepared':False,'publishedExport':False,'reasonCodes':[]}
    body=api.ExportRequest(binding=BINDING,confirmExport=kind!='unconfirmed')
    actual={**BINDING}
    if kind=='old-binding':actual['checkpointSha256']='9'*64
    if kind=='prepared':target['prepared']=True
    if kind=='published':target['publishedExport']=True
    if kind=='mismatch':target.update(localMatch=False,reasonCodes=['SOURCE_EXPORT_LOCAL_CHECKPOINT_MISMATCH'])
    with patch.object(api,'scope',return_value=(ACCOUNT,{},tmp_path)),patch.object(api,'context',return_value=(REMOTE,actual,{})),patch.object(api.authoring,'inspect_target',return_value=target),patch.object(api.RUN_MANAGER,'active_for',return_value=kind=='workspace-busy'),patch.object(api.authoring,'prepare') as prepare:
        with pytest.raises(HTTPException) as caught:api.start_export('local:fixture',None,body)
        assert caught.value.status_code==409
        prepare.assert_not_called()

def test_job_uses_main_workspace_manager_selected_env_and_no_api_credentials(tmp_path):
    stage=tmp_path/'stage';stage.mkdir();lock=Mock()
    target={'localMatch':True,'prepared':False,'publishedExport':False,'reasonCodes':[]}
    with patch.object(api,'scope',return_value=(ACCOUNT,{},tmp_path)),patch.object(api,'context',return_value=(REMOTE,BINDING,{})),patch.object(api.authoring,'inspect_target',return_value=target),patch.object(api.RUN_MANAGER,'active_for',return_value=False),patch.object(api.authoring,'prepare',return_value=(stage,lock)),patch.object(api,'uv_run_command',return_value=(['uv','run','--locked','--no-sync','python','-B','-m','studio_runtime.owner_source_authoring',str(stage)],{'PATH':'/safe/bin','SESSION_TOKEN':'never-child','AWS_SECRET_ACCESS_KEY':'never-child'},{'environmentId':'selected'})),patch.object(api.RUN_MANAGER,'start_command',return_value={'runId':'fixture'}) as start:
        assert api.start_export('local:fixture',None,api.ExportRequest(binding=BINDING,confirmExport=True))=={'runId':'fixture'}
        kwargs=start.call_args.kwargs
        assert kwargs['namespace']==ACCOUNT.account_key and kwargs['kind']=='android-source-export'
        assert kwargs['environment_id']=='selected'
        assert 'SESSION_TOKEN' not in kwargs['environment'] and 'AWS_SECRET_ACCESS_KEY' not in kwargs['environment']
        assert kwargs['environment']['UV_OFFLINE']=='1'
        kwargs['always']();lock.close.assert_called_once()

@pytest.mark.parametrize('wrong',['project','kind'])
def test_history_cannot_read_another_workspace_or_operation(wrong,tmp_path):
    run={'kind':'android-source-export','localProjectId':'local:fixture'}
    run['localProjectId' if wrong=='project' else 'kind']='other'
    with patch.object(api,'scope',return_value=(ACCOUNT,{},tmp_path)),patch.object(api,'owner_context'),patch.object(api.RUN_MANAGER,'get',return_value=run) as get:
        with pytest.raises(HTTPException) as caught:api.export_run('local:fixture','run',None)
        assert caught.value.status_code==404
        get.assert_called_once_with('run',ACCOUNT.account_key)

def test_unknown_exception_is_not_echoed_as_secret():
    with pytest.raises(HTTPException) as caught:api.failure(RuntimeError('private-token-secret'))
    assert caught.value.detail=='SOURCE_EXPORT_UNAVAILABLE'

def test_same_profile_and_release_cannot_hide_origin_or_canonical_authority_change():
    task={'taskId':'a'*24,'registryStatus':'published','currentPublishedReleaseId':BINDING['releaseId'],'runtimeContract':{'name':'federated-task-v3'}}
    def binding(origin,authority):
        with patch.object(api,'owner_context',return_value=('a'*24,'prefix')),patch.object(api,'readiness_request',side_effect=[task,REMOTE]),patch.object(api,'session_server',return_value=SimpleNamespace(id='main',web_url=origin)),patch.object(api,'session_authority',return_value=authority):
            return api.context(Path('/fixture'),ACCOUNT,{},BINDING['releaseId'])[1]
    first=binding('http://fixture.invalid/fedops',{'authorityId':'fixture'})
    assert first['authorityFingerprint']!=binding('http://other.invalid/fedops',{'authorityId':'fixture'})['authorityFingerprint']
    assert first['authorityFingerprint']!=binding('http://fixture.invalid/fedops',{'authorityId':'changed'})['authorityFingerprint']


@pytest.mark.parametrize('failure',[None,'wrong-project','wrong-kind','running','exit-failure','different-code','wrong-stage','active'])
def test_finished_export_recovery_reuses_only_the_original_scoped_run(tmp_path,failure):
    stage=tmp_path/'.fedops-studio/android-export-staging'/('a'*32)
    (stage/'source').mkdir(parents=True)
    (stage/'input.json').write_text('{}');(stage/'result.json').write_text('{}')
    run={'runId':'original','kind':'android-source-export','localProjectId':'local:fixture','status':'failed','exitCode':0,'endedAt':'2026-11-11T01:00:00Z',
         'command':'python -B -m studio_runtime.owner_source_authoring '+str(stage),'result':{'code':'SOURCE_EXPORT_LOCAL_SOURCE_CHANGED'}}
    if failure=='wrong-project':run['localProjectId']='local:other'
    if failure=='wrong-kind':run['kind']='conversion'
    if failure=='running':run['status']='running'
    if failure=='exit-failure':run['exitCode']=2
    if failure=='different-code':run['result']['code']='SOURCE_EXPORT_FAILED'
    if failure=='wrong-stage':run['command']='python -B -m studio_runtime.owner_source_authoring /tmp/other'
    with patch.object(api,'scope',return_value=(ACCOUNT,{},tmp_path)),patch.object(api,'context',return_value=(REMOTE,BINDING,{})) as context,patch.object(api.RUN_MANAGER,'get',return_value=run) as get,patch.object(api.RUN_MANAGER,'active_for',return_value=failure=='active'),patch.object(api.authoring,'commit',return_value={'sourceFingerprint':'new'}) as commit,patch.object(api.RUN_MANAGER,'start_command') as start:
        if failure is None:
            result=api.recover_completed_export('local:fixture',None,'original')
            assert result['recoveredRunId']=='original'
            commit.call_args.args[4]() # fresh authority at commit time
            assert context.call_count==2
            get.assert_called_once_with('original',ACCOUNT.account_key)
        else:
            with pytest.raises(ValueError):api.recover_completed_export('local:fixture',None,'original')
            commit.assert_not_called()
        start.assert_not_called()
