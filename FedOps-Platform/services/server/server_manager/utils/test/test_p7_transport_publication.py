import ast
import os
from pathlib import Path
from types import SimpleNamespace as NS
import unittest
from unittest.mock import Mock,patch
from utils import native_network as network

class PublicationTests(unittest.TestCase):
    def test_two_task_publications_are_uid_bound_and_never_claim_transport(self):
        def service(task,uid,port):return NS(metadata=NS(uid=uid,labels={'task_id':task}),spec=NS(type='NodePort',selector={'task_id':task},ports=[NS(port=80,target_port=8080,protocol='TCP',node_port=port)]))
        core=Mock();core.read_namespaced_endpoints.return_value=NS(subsets=[])
        with patch.dict(os.environ,{'FEDOPS_FL_NODE_HOST':'relay.example.test'}),patch.object(network,'validate_namespace'):
            for task,uid,port in [('task-a','uid-a',30001),('task-b','uid-b',30002),('task-a','replacement',30003)]:
                core.read_namespaced_service.return_value=service(task,uid,port)
                observed=network.describe_connection(core,'service-'+task,'fedops-h4-fl',task)
                self.assertEqual(observed['service_uid'],uid);self.assertEqual(observed['node_port'],port)
                self.assertEqual(observed['network_state'],'allocated');self.assertFalse(observed['transport_prepared'])
                core.read_namespaced_endpoints.return_value=NS(subsets=[NS(addresses=[NS(ip='10.0.0.1')],ports=[NS(port=8080)])])
                ready=network.describe_connection(core,'service-'+task,'fedops-h4-fl',task)
                self.assertEqual(ready['network_state'],'endpoint-ready');self.assertEqual(ready['transport_status'],'not_probed')
                core.read_namespaced_endpoints.return_value=NS(subsets=[])
            with self.assertRaises(ValueError):network.describe_connection(core,'service-a','fedops-h4-fl','foreign-task')

    def test_fresh_discovery_failure_cannot_publish_cached_port(self):
        source=Path(__file__).resolve().parents[2]/'app.py';tree=ast.parse(source.read_text())
        node=next(n for n in tree.body if isinstance(n,ast.FunctionDef) and n.name=='ensure_runtime_status')
        for recovered in [None,RuntimeError('discovery failed')]:
            recovery=Mock(side_effect=recovered) if isinstance(recovered,Exception) else Mock(return_value=None)
            cache={'task-a':{'port':30001,'external_ip':'old.test'}}
            scope={'fl_server_status':cache,'recover_runtime_status':recovery,'native_k8s':lambda:True,'logger':Mock()}
            exec(compile(ast.Module(body=[node],type_ignores=[]),str(source),'exec'),scope)
            self.assertIsNone(scope['ensure_runtime_status']('task-a',refresh_allocation=True))
            self.assertEqual(cache['task-a']['port'],30001)  # Preserve state, refuse publication.

    def test_manager_default_payload_retains_android_field_set(self):
        import asyncio
        from typing import Optional
        source=Path(__file__).resolve().parents[2]/'app.py';tree=ast.parse(source.read_text())
        node=next(n for n in tree.body if isinstance(n,ast.AsyncFunctionDef) and n.name=='get_fl_server_connection_info')
        data={'status':'FL Server created','port':30001,'external_ip':'relay.example.test',
              'service_uid':'uid-a','node_port':30001,'endpoint_ready':True,'network_state':'endpoint-ready','transport_prepared':False}
        scope={'app':NS(get=lambda *_:lambda fn:fn),'Optional':Optional,'native_k8s':lambda:True,
               'ensure_runtime_status':Mock(return_value=data),'fl_server_status':{},'os':os}
        exec(compile(ast.Module(body=[node],type_ignores=[]),str(source),'exec'),scope)
        default=asyncio.run(scope['get_fl_server_connection_info']('task-a'))
        python=asyncio.run(scope['get_fl_server_connection_info']('task-a',client_runtime='python'))
        self.assertNotIn('service_uid',default);self.assertEqual(default['port'],30001)
        self.assertEqual(python['service_uid'],'uid-a');self.assertFalse(python['transport_prepared'])
