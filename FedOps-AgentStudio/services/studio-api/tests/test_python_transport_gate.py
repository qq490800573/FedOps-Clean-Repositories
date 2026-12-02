import asyncio
from pathlib import Path
from types import SimpleNamespace as NS
import unittest
from unittest.mock import patch,Mock
from fastapi import BackgroundTasks,HTTPException
from studio_api.features.federated_learning.router import manifest_for,start_participation,ParticipationActionRequest

MODULE='studio_api.features.federated_learning.router'
class PythonTransportGateTests(unittest.TestCase):
    def test_python_manifest_opts_in_without_changing_default_android_request(self):
        with patch(MODULE+'.fedops_request',return_value={}) as request:
            asyncio.run(manifest_for({},'task-a'))
        self.assertEqual(request.call_args.kwargs['query'],{'clientRuntime':'python'})

    def test_failed_grpc_cannot_create_authorization_or_spawn_client(self):
        account=NS(account_key='account',workspace_root=Path('/tmp/workspace'))
        with patch(MODULE+'.require_account',return_value=(account,{})),patch(MODULE+'.project_for',return_value=(None,Path('.'))),patch(MODULE+'.read_task_binding',return_value={'taskId':'task-a'}),patch(MODULE+'.manifest_for',return_value={'participantSessionRequired':True,'server':{}}),patch(MODULE+'.refresh_binding'),patch('studio_runtime.flower_transport.probe_transport',return_value={'state':'transport-unreachable','error':'refused'}),patch(MODULE+'.fedops_request') as business,patch(MODULE+'.PARTICIPATION_MANAGER.start') as spawn:
            with self.assertRaises(HTTPException) as error:
                asyncio.run(start_participation('project',ParticipationActionRequest(),NS(),BackgroundTasks()))
            self.assertEqual(error.exception.status_code,422)
            self.assertIn('PARTICIPATION_TRANSPORT_UNREACHABLE',str(error.exception.detail))
            business.assert_not_called();spawn.assert_not_called()
