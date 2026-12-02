import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch
from urllib.error import HTTPError
from fastapi import HTTPException
from studio_api.features.android_conversion.router import registered_devices

class DiscoveryRouteTest(unittest.TestCase):
    def invoke(self, failure=None):
        task='a'*24
        module='studio_api.features.android_conversion.router'
        context={'taskId':task}
        discovery={'schemaVersion':'1.0.0','taskId':task,'serverId':'server-test','items':[]}
        def remote(_session,path,**kwargs):
            kwargs["response_observer"](200,"application/json; charset=utf-8")
            if failure: raise failure
            return context if path.endswith('/context') else discovery
        with patch('studio_api.features.android_conversion.task_authorization.task_developer',return_value={'taskId':task}), patch(module+'.require_account',return_value=(SimpleNamespace(user_id="a"*24),{})), \
             patch(module+'.project_for',return_value=({},Path('/unused'))), \
             patch('studio_runtime.federated_task.read_task_binding',return_value={'taskId':task,'workspaceRole':'owner'}), \
             patch('studio_api.server_profiles.session_server',return_value=SimpleNamespace(id='server-test')), \
             patch('studio_api.integrations.fedops_web.fedops_request',side_effect=remote) as request:
            result=registered_devices('local:task',object())
            self.assertEqual(request.call_count,2)
            self.assertTrue(all(set(c.kwargs)=={"response_observer"} for c in request.call_args_list))
            return result
    def test_registered_empty_is_read_only_not_unavailable(self):
        self.assertEqual(self.invoke()['items'],[])
    def test_http_authentication_is_not_hidden_as_service_failure(self):
        error=PermissionError('sanitized')
        error.__cause__=HTTPError('http://private',401,'secret',{},None)
        with self.assertRaises(HTTPException) as result:self.invoke(error)
        self.assertEqual(result.exception.status_code,401)
        self.assertEqual(result.exception.detail,'DEVICE_DISCOVERY_AUTHENTICATION_REQUIRED')

if __name__=='__main__':unittest.main()
