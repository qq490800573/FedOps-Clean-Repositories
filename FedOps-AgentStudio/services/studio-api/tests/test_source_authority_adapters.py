import json,os,unittest
from types import SimpleNamespace
from unittest.mock import patch
from studio_api.features.android_conversion.router import registered_devices
from studio_api.features.android_conversion.source_identity import canonical_session_server_id,authority_matches_source
from fastapi import HTTPException

from synthetic_source_fixtures import authority_binding

class AuthorityAdapterTest(unittest.TestCase):
    def setUp(self):
        self.binding=authority_binding();self.task='a'*24
        self.env=patch.dict(os.environ,{'FEDOPS_SOURCE_AUTHORITIES':json.dumps([self.binding]),'FEDOPS_SOURCE_SERVER_ID':self.binding['canonicalServerId']});self.env.start();self.addCleanup(self.env.stop)
    def query(self,url=None,result_server=None,content_type='application/json',items=None):
        profile=SimpleNamespace(id='main',web_url=url or self.binding['sessionBaseUrls'][-1]);reply={'schemaVersion':'1.0.0','serverId':result_server or self.binding['canonicalServerId'],'taskId':self.task,'items':items or []}
        def remote(_session,path,**kw):
            kw['response_observer'](200,content_type)
            return {'taskId':self.task} if path.endswith('/context') else reply
        with patch('studio_api.features.android_conversion.task_authorization.task_developer',return_value={'taskId':self.task}),patch('studio_api.server_profiles.session_server',return_value=profile),patch('studio_api.features.android_conversion.router.require_account',return_value=(SimpleNamespace(user_id='b'*24),{})),patch('studio_api.features.android_conversion.router.project_for',return_value=({},object())),patch('studio_runtime.federated_task.read_task_binding',return_value={'taskId':self.task,'workspaceRole':'owner'}),patch('studio_api.integrations.fedops_web.fedops_request',side_effect=remote):return registered_devices('local:task',object())
    def test_actual_main_fqdn_alias_accepts_canonical_empty_devices(self):
        response=self.query();self.assertEqual(response['items'],[]);self.assertEqual(response['serverId'],'main');self.assertEqual(response['canonicalServerId'],self.binding['canonicalServerId'])
    def test_unconfigured_main_origin_is_not_globally_aliased(self):
        with self.assertRaises(HTTPException) as error:self.query(url='https://untrusted.example/fedops')
        self.assertEqual(error.exception.detail,'DEVICE_DISCOVERY_SERVER_SCOPE_MISMATCH')
    def test_foreign_server_empty_result_still_rejected(self):
        with self.assertRaises(HTTPException) as error:self.query(result_server='foreign-server')
        self.assertEqual(error.exception.status_code,502)
    def test_html_response_is_not_accepted_as_json(self):
        with self.assertRaises(HTTPException) as error:self.query(content_type='text/html')
        self.assertEqual(error.exception.detail,'DEVICE_DISCOVERY_CONTENT_TYPE_MISMATCH')
    def test_global_identity_row_is_preserved_and_foreign_task_is_rejected(self):
        row={'serverId':self.binding['canonicalServerId'],'taskId':self.task,'accountId':'b'*24,'deviceId':'device-'+'1'*64,'registrationId':'device-'+'2'*64,'deviceCertification':'not-certified','executionAuthorized':False}
        self.assertEqual(self.query(items=[row])['items'][0]['registrationId'],row['registrationId'])
        wrong={**row,'taskId':'f'*24}
        with self.assertRaises(HTTPException) as error:self.query(items=[wrong])
        self.assertEqual(error.exception.detail,'DEVICE_DISCOVERY_ITEM_SCOPE_MISMATCH')
