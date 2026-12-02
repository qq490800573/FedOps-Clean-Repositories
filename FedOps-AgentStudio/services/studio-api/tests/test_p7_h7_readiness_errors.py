"""Readiness must report facts; never submit, publish or grant to recover."""
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch
from fastapi import HTTPException
from studio_api.features.android_conversion import router as routes
from studio_api.features.android_conversion import release_readiness as readiness

class ReadinessEvidenceTests(unittest.TestCase):
    def test_provider_rejection_keeps_409_and_specific_safe_code(self):
        with patch.object(routes,'require_account',return_value=(object(),{})),patch.object(routes,'project_for',return_value=({},Path('/unused'))),patch.object(readiness,'release_readiness',side_effect=ValueError('PROVIDER_EVIDENCE_NOT_RELEASE_BOUND')):
            with self.assertRaises(HTTPException) as caught:routes.read_owner_release_readiness('local:fixture',object(),None,None)
        self.assertEqual(409,caught.exception.status_code)
        self.assertEqual('READINESS_SOURCE_EVIDENCE_NOT_RELEASE_BOUND',caught.exception.detail)

    def test_unknown_local_error_remains_rejected_without_private_text(self):
        with patch.object(routes,'require_account',return_value=(object(),{})),patch.object(routes,'project_for',return_value=({},Path('/unused'))),patch.object(readiness,'release_readiness',side_effect=ValueError('private /path?credential=hidden')):
            with self.assertRaises(HTTPException) as caught:routes.read_owner_release_readiness('local:fixture',object(),None,None)
        self.assertEqual(409,caught.exception.status_code)
        self.assertEqual('READINESS_LOCAL_EVIDENCE_REJECTED',caught.exception.detail)

    def test_missing_export_diagnostic_does_not_send_user_to_repeat_python_training(self):
        import hashlib,json
        from studio_runtime.android_source import model_export_diagnostic
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory);path=root/'model_release/manifest.json';path.parent.mkdir();path.write_text(json.dumps({'architecture':'federated_task.local_training.model:build_model'}))
            inventory=[{'path':'model_release/manifest.json','size':path.stat().st_size,'sha256':hashlib.sha256(path.read_bytes()).hexdigest()}]
            diagnostic=model_export_diagnostic(root,inventory)
        self.assertEqual('MISSING_MODEL_EXPORT',diagnostic['errorCode'])
        self.assertIn('does not attest Android eligibility',diagnostic['requiredAction'])
        self.assertIn('Only after a compatible export exists',diagnostic['requiredAction'])

    def test_no_conversion_is_a_nonready_fact_not_approval_or_publication(self):
        task='a'*24;release='release-11111111-1111-4111-8111-111111111111';prefix='task-releases/tasks/'+task
        remote={'releaseId':release,'revision':1,'status':'published','model':{'modelVersionId':'b'*24,'sha256':'c'*64,'parameterSignatureFingerprint':'d'*64}}
        def request(session,path,**kwargs):
            if path==prefix+'/context':return {'taskId':task,'registryStatus':'published','currentPublishedReleaseId':release}
            if path==prefix+'/releases':return {'items':[remote]}
            if path==prefix+'/releases/'+release:return remote
            self.fail('Unexpected remote action (Registry/review/publish): '+path)
        with tempfile.TemporaryDirectory() as directory,patch.object(readiness,'owner_context',return_value=(task,prefix)),patch.object(readiness,'readiness_request',side_effect=request),patch.object(readiness,'session_server',return_value=SimpleNamespace(id='main',web_url='http://example.invalid/fedops')),patch('studio_api.features.android_conversion.published_source.published_source_project',return_value=Path(directory)),patch.object(readiness,'describe_source',return_value=({'sourceIdentityDigest':'e'*64},[],[],{})),patch.object(readiness,'conversion_runs',return_value=[]):
            result=readiness.release_readiness(Path(directory),SimpleNamespace(account_key='fixture'),{},'local:fixture')
        self.assertEqual('NOT_GENERATED',result['conversionStatus'])
        self.assertEqual(['CONVERSION_NOT_GENERATED'],result['reasonCodes'])
        self.assertFalse(result['readinessVerified']);self.assertFalse(result['deliveryAuthorized'])
        self.assertIsNone(result['artifact']);self.assertIsNone(result['approval']);self.assertIsNone(result['conversionRunId'])

class ExactAuthorityTests(unittest.TestCase):
    def test_profile_alias_requires_the_exact_operator_origin(self):
        import os,json
        from studio_api.features.android_conversion import source_identity
        row={'schemaVersion':'1.0.0','authorityId':'fixture-h4','canonicalServerId':'canonical-fixture','historicalServerIds':['main'],'backendBaseUrl':'http://backend.invalid/fedops','sessionBaseUrls':['http://backend.invalid/fedops']}
        with patch.dict(os.environ,{'FEDOPS_SOURCE_SERVER_ID':'canonical-fixture','FEDOPS_SOURCE_AUTHORITIES':json.dumps([row])}):
            for identity,url,expected in [('main','http://backend.invalid/fedops','canonical-fixture'),('main','http://untrusted.invalid/fedops','main'),('other','http://backend.invalid/fedops','other')]:
                with self.subTest(identity=identity,url=url),patch('studio_api.server_profiles.session_server',return_value=SimpleNamespace(id=identity,web_url=url)):
                    self.assertEqual(expected,source_identity.canonical_session_server_id({}))

class DeviceDiscoveryAuthorityTests(unittest.TestCase):
    def test_exact_binding_reads_empty_devices_without_grant_or_cross_origin_alias(self):
        import os,json
        task='a'*24
        row={'schemaVersion':'1.0.0','authorityId':'fixture','canonicalServerId':'canonical-fixture','historicalServerIds':['main'],'backendBaseUrl':'http://backend.invalid/fedops','sessionBaseUrls':['http://backend.invalid/fedops']}
        def request(session,path,**kwargs):
            kwargs['response_observer'](200,'application/json')
            if path.endswith('/context'):return {'taskId':task}
            if path.endswith('/devices'):return {'schemaVersion':'1.0.0','serverId':'canonical-fixture','taskId':task,'items':[]}
            self.fail('Unexpected request')
        with patch('studio_api.features.android_conversion.task_authorization.task_developer',return_value={'taskId':task}),patch.dict(os.environ,{'FEDOPS_SOURCE_SERVER_ID':'canonical-fixture','FEDOPS_SOURCE_AUTHORITIES':json.dumps([row])}),patch.object(routes,'require_account',return_value=(SimpleNamespace(user_id='b'*24),{})),patch.object(routes,'project_for',return_value=({},Path('/unused'))),patch('studio_runtime.federated_task.read_task_binding',return_value={'workspaceRole':'owner','taskId':task}),patch('studio_api.integrations.fedops_web.fedops_request',side_effect=request):
            with patch('studio_api.server_profiles.session_server',return_value=SimpleNamespace(id='main',web_url='http://backend.invalid/fedops')):
                result=routes.registered_devices('local:fixture',object())
            self.assertEqual([],result['items']);self.assertEqual('main',result['serverId']);self.assertEqual('canonical-fixture',result['canonicalServerId'])
            with patch('studio_api.server_profiles.session_server',return_value=SimpleNamespace(id='main',web_url='http://untrusted.invalid/fedops')):
                with self.assertRaises(HTTPException) as rejected:routes.registered_devices('local:fixture',object())
            self.assertEqual(502,rejected.exception.status_code)
            self.assertEqual('DEVICE_DISCOVERY_SERVER_SCOPE_MISMATCH',rejected.exception.detail)

if __name__=='__main__':unittest.main()
