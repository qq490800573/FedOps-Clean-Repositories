"""LC-00 isolated contract/Workspace operation tests; no server or Registry writes."""
import copy
import json
import os
import subprocess
import importlib
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch
from studio_runtime.jobs import ManagedRun, WorkspaceRunManager

api = importlib.import_module('studio_api.features.workspace.router')
TASK = 'a' * 24

def response(outcome='REUSED_READY', **changes):
    status = {'ALREADY_PUBLISHED':'published','EXISTING_HISTORICAL':'deprecated'}.get(outcome,'ready')
    current = {'availability':'NONE','release':None,'reasonCodes':[]}
    if outcome == 'ALREADY_PUBLISHED':
        current = {'availability':'AVAILABLE','release':{'releaseId':'release-r2','revision':2,'status':'published','modelVersionId':'b'*24,'bundleSha256':'c'*64},'reasonCodes':[]}
    result = {'releaseId':'release-r2','revision':2,'status':status,'bundleSha256':'c'*64,
        'candidateSubmission':{'contractVersion':'1.0.0','outcome':outcome,'created':outcome=='CREATED_READY',
        'publishEligible':outcome in {'CREATED_READY','REUSED_READY'},'reasonCodes':['READBACK_UNAVAILABLE'] if outcome=='UNAVAILABLE' else [],
        'observedAt':'2026-11-13T00:00:00Z','currentPublished':current}}
    result['candidateSubmission'].update(changes)
    return result

class CandidateResultTest(unittest.TestCase):
    def test_all_outcomes_preserved_without_relabeling_historical_results(self):
        for outcome in ['CREATED_READY','REUSED_READY','ALREADY_PUBLISHED','EXISTING_HISTORICAL','WITHDRAWN_HISTORY','UNAVAILABLE']:
            with self.subTest(outcome=outcome):
                value=response(outcome); before=copy.deepcopy(value)
                self.assertEqual(api._candidate_submission_result(value),before)
                self.assertEqual(value,before)

    def test_p1_created_fact_survives_published_deprecated_and_withdrawn_readback(self):
        for outcome in ['ALREADY_PUBLISHED','EXISTING_HISTORICAL','WITHDRAWN_HISTORY']:
            with self.subTest(outcome=outcome):
                original=response(outcome,created=True)
                if outcome=='WITHDRAWN_HISTORY':original['status']='deprecated'
                value=api._candidate_submission_result(original)
                self.assertEqual(value,original)
                self.assertTrue(value['candidateSubmission']['created'])
                self.assertFalse(value['candidateSubmission']['publishEligible'])

    def test_cross_repository_actual_platform_responses_pass_studio_validator(self):
        node=os.environ.get('FEDOPS_LC00_NODE')
        if not node:self.skipTest('Set FEDOPS_LC00_NODE to execute the actual Platform handler')
        platform=Path(__file__).resolve().parents[4]/'FedOps-Platform-main-compatible'
        self.assertTrue((platform/'services/web/server/test/release-candidate-outcomes.test.js').is_file())
        # On WSL, put exchange bytes on a Windows-visible temp directory for the
        # existing Windows Node executable. Only local fixtures are exchanged.
        with tempfile.TemporaryDirectory(prefix='lc00-contract-',dir=os.environ.get('FEDOPS_LC00_EXCHANGE_DIR')) as directory:
            path=Path(directory)/'platform-responses.json'
            target=str(path)
            if os.name!='nt' and node.lower().endswith('.exe'):
                target=subprocess.check_output(['wslpath','-w',target],text=True).strip()
            environment=dict(os.environ,FL_SERVER_MANAGER_URL='http://127.0.0.1:9',REGISTRY_API_BASE_URL='http://127.0.0.1:9',FEDOPS_LC00_CONTRACT_OUTPUT=target)
            if os.name!='nt' and node.lower().endswith('.exe'):
                environment['WSLENV']=':'.join(filter(None,[environment.get('WSLENV',''),
                    'FL_SERVER_MANAGER_URL','REGISTRY_API_BASE_URL','FEDOPS_LC00_CONTRACT_OUTPUT']))
            process=subprocess.run([node,'--test','test/release-candidate-outcomes.test.js'],cwd=platform/'services/web/server',env=environment,capture_output=True,text=True,encoding='utf-8',timeout=60)
            self.assertEqual(process.returncode,0,process.stdout+'\n'+process.stderr)
            examples=json.loads(path.read_text(encoding='utf-8'))
            self.assertEqual(len(examples),12)
            for example in examples:
                with self.subTest(scenario=example['scenario']):
                    self.assertEqual(api._candidate_submission_result(example['body']),example['body'])

    def test_legacy_ready_keeps_original_fields_but_never_invents_created(self):
        original={'releaseId':'old-r2','revision':2,'status':'ready'}
        value=api._candidate_submission_result(original)
        self.assertEqual({k:value[k] for k in original},original)
        self.assertEqual(value['candidateSubmission']['outcome'],'UNAVAILABLE')
        self.assertFalse(value['candidateSubmission']['publishEligible'])
        self.assertEqual(value['candidateSubmission']['currentPublished']['availability'],'UNAVAILABLE')
        self.assertNotIn('candidateSubmission',original)

    def test_invalid_or_contradictory_results_fail_closed(self):
        bad=[None,{},[],response('REUSED_READY',publishEligible=False),response('REUSED_READY',created=True),
             response('EXISTING_HISTORICAL',publishEligible=True),response('NEW_UNKNOWN'),
             response('REUSED_READY',contractVersion='2.0.0'),response('REUSED_READY',observedAt='not-a-date')]
        wrong=response('ALREADY_PUBLISHED');wrong['candidateSubmission']['currentPublished']['release']['releaseId']='wrong';bad.append(wrong)
        wrong=response();wrong['candidateSubmission']['currentPublished']={'availability':'NONE','release':{'releaseId':'fake'},'reasonCodes':[]};bad.append(wrong)
        wrong=response();wrong['candidateSubmission']['currentPublished']={'availability':'UNAVAILABLE','release':None,'reasonCodes':['FAILED']};bad.append(wrong)
        for item in bad:
            with self.subTest(item=item):
                value=api._candidate_submission_result(item)['candidateSubmission']
                self.assertEqual(value['outcome'],'UNAVAILABLE');self.assertFalse(value['publishEligible'])
                self.assertIn('INVALID_CANDIDATE_RESULT',value['reasonCodes'])

    def test_no_published_and_failed_published_read_are_distinct(self):
        none=api._candidate_submission_result(response())
        unavailable=response('UNAVAILABLE');unavailable['candidateSubmission']['currentPublished']={'availability':'UNAVAILABLE','release':None,'reasonCodes':['DATABASE_UNAVAILABLE']}
        self.assertEqual(none['candidateSubmission']['currentPublished']['availability'],'NONE')
        self.assertEqual(api._candidate_submission_result(unavailable)['candidateSubmission']['currentPublished']['availability'],'UNAVAILABLE')

    def test_unavailable_readback_preserves_both_known_creation_facts(self):
        for created in [False,True]:
            with self.subTest(created=created):
                original=response('UNAVAILABLE',created=created)
                original['candidateSubmission']['currentPublished']={
                    'availability':'UNAVAILABLE','release':None,'reasonCodes':['RELEASE_READBACK_UNAVAILABLE']}
                self.assertEqual(api._candidate_submission_result(original),original)

    def test_p1_relaxation_still_rejects_contradictory_creation_and_status(self):
        invalid=[response('CREATED_READY',created=False),response('REUSED_READY',created=True),
                 response('UNAVAILABLE',created=True,publishEligible=True),
                 response('ALREADY_PUBLISHED',created=True)]
        invalid[-1]['status']='ready'
        for value in invalid:
            with self.subTest(value=value):
                checked=api._candidate_submission_result(value)['candidateSubmission']
                self.assertEqual(checked['outcome'],'UNAVAILABLE')
                self.assertFalse(checked['publishEligible'])
                self.assertEqual(checked['reasonCodes'],['INVALID_CANDIDATE_RESULT'])

    def test_workspace_operation_preserves_outcome_and_does_not_touch_runtime_or_android(self):
        for outcome in ['CREATED_READY','EXISTING_HISTORICAL','ALREADY_PUBLISHED','WITHDRAWN_HISTORY']:
            with self.subTest(outcome=outcome), tempfile.TemporaryDirectory() as directory:
                root=Path(directory);model=root/'model.safetensors';model.write_bytes(b'isolated-model')
                account=SimpleNamespace(account_key='account-test')
                manager=WorkspaceRunManager()
                def start_operation(**kw):
                    run=ManagedRun(run_id='run-test',kind=kw['kind'],status='queued',local_project_id=kw['local_project_id'],environment_id=None,command=kw['command'],progress=kw['initial_progress'])
                    manager._execute_operation(run,kw['operation']);return run.serialize()
                adapter_calls=[]
                def upload(session,path,source,**kwargs):
                    adapter_calls.append((path,kwargs))
                    return {'modelVersionId':'b'*24} if path.endswith('/models') else response(outcome)
                def build(project,model_id,destination):destination.write_bytes(b'isolated-bundle');return {'sha256':'c'*64}
                with patch.object(api,'require_account',return_value=account),patch.object(api,'project_for',return_value=({},root)), \
                     patch.object(api,'_release_submission_error',return_value=None),patch.object(api,'require_fedops_session',return_value={}), \
                     patch('studio_api.features.android_conversion.task_authorization.task_developer',return_value={}) as auth, \
                     patch('studio_runtime.federated_task.read_task_binding',return_value={'taskId':TASK}), \
                     patch.object(api,'release_inputs',return_value={'binding':{'taskId':TASK},'modelPath':model,'modelManifest':{'sha256':'d'*64,'parameterSignature':{'fingerprint':'e'*64}}}), \
                     patch.object(api,'build_release_archive',side_effect=build),patch.object(api,'upload_fedops_binary',side_effect=upload), \
                     patch.object(api,'RUN_MANAGER') as run_manager:
                    run_manager.start_operation.side_effect=start_operation
                    result=api.submit_release_candidate('project-test',object())
                self.assertEqual(result['status'],'succeeded');self.assertEqual(result['exitCode'],0)
                self.assertEqual(result['result']['candidateSubmission']['outcome'],outcome)
                self.assertIn(outcome,result['progress']['message'])
                self.assertEqual([p for p,_ in adapter_calls],[f'task-releases/tasks/{TASK}/models',f'task-releases/tasks/{TASK}/releases'])
                self.assertEqual(auth.call_count,2)
                self.assertEqual(model.read_bytes(),b'isolated-model')

    def test_failed_operation_is_not_created_ready(self):
        manager=WorkspaceRunManager()
        run=ManagedRun(run_id='unknown',kind='release-candidate',status='queued',local_project_id='p',environment_id=None,command='submit')
        def failed(_):raise RuntimeError('REGISTRY_UPLOAD_RESULT_UNKNOWN')
        manager._execute_operation(run,failed)
        self.assertEqual(run.status,'failed');self.assertEqual(run.exit_code,1);self.assertIsNone(run.result)
        self.assertIn('REGISTRY_UPLOAD_RESULT_UNKNOWN',run.output)

    def test_non_candidate_operation_keeps_previous_progress_behavior(self):
        manager=WorkspaceRunManager();run=ManagedRun(run_id='other',kind='unrelated-operation',status='queued',local_project_id='p',environment_id=None,command='other',progress={'message':'before'})
        manager._execute_operation(run,lambda _:{'value':'unchanged'})
        self.assertEqual(run.status,'succeeded');self.assertEqual(run.result,{'value':'unchanged'})
        self.assertEqual(run.progress['message'],'Release Candidate submitted')

if __name__ == '__main__':unittest.main()
