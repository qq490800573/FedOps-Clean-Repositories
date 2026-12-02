import json
from pathlib import Path
from types import SimpleNamespace as NS
import subprocess
import time
import unittest
from unittest.mock import patch
from studio_runtime.flower_transport import probe_transport,current_transport,transport_identity
from studio_runtime.federated_learning import _server_availability

class FlowerTransportTests(unittest.TestCase):
    def server(self,task='a',port=30001):
        return {'aggregationServer':'relay.example.test:'+str(port),'nodePort':port,'serviceName':'service-'+task,
            'serviceUid':'uid-'+task,'applicationReady':True,'endpointReady':True,'networkMode':'native-k8s'}

    def test_selected_client_environment_and_two_service_identity_isolation(self):
        for server in [self.server(),self.server('b',30002)]:
            with patch('studio_runtime.flower_transport.uv_run_command',return_value=(['selected-python'],{'PROBE_ENV':'yes'},{})),patch('studio_runtime.flower_transport.subprocess.run',return_value=NS(returncode=0,stdout=json.dumps({'state':'grpc-ready','stage':'grpc','error':None}))) as run:
                result=probe_transport(Path('.'),'project',server)
            self.assertEqual(result['state'],'grpc-ready');self.assertTrue(current_transport(server,result))
            self.assertEqual(run.call_args.kwargs['timeout'],8);self.assertEqual(run.call_args.kwargs['env']['PROBE_ENV'],'yes')
            self.assertTrue(_server_availability(server,result)['ready'])
            self.assertFalse(current_transport({**server,'serviceUid':'replacement'},result))
            self.assertFalse(current_transport(self.server('other',30003),result))
            result['checkedAtEpoch']=time.time()-31;self.assertFalse(current_transport(server,result))

    def test_no_readiness_from_tcp_endpoint_or_manager_flags(self):
        server=self.server();self.assertFalse(_server_availability(server)['ready'])
        for output in ['not-json',json.dumps({'state':'allocated'}),json.dumps({'state':'transport-unreachable','stage':'grpc','error':'connection refused'})]:
            with patch('studio_runtime.flower_transport.uv_run_command',return_value=(['selected-python'],{},{})),patch('studio_runtime.flower_transport.subprocess.run',return_value=NS(returncode=0,stdout=output)):
                result=probe_transport(Path('.'),'project',server)
                self.assertFalse(_server_availability(server,result)['ready'])
        with patch('studio_runtime.flower_transport.uv_run_command',return_value=(['selected-python'],{},{})),patch('studio_runtime.flower_transport.subprocess.run',side_effect=subprocess.TimeoutExpired('probe',8)) as run:
            result=probe_transport(Path('.'),'project',server);self.assertEqual(result['state'],'transport-unreachable');self.assertEqual(run.call_count,1)

    def test_invalid_publication_never_starts_a_probe(self):
        for change in [{'aggregationServer':'relay.test:39999'},{'serviceUid':None},{'endpointReady':False},{'transportError':'MANAGER_CONNECTION_UNAVAILABLE'}]:
            with patch('studio_runtime.flower_transport.subprocess.run') as run:
                result=probe_transport(Path('.'),'project',{**self.server(),**change});run.assert_not_called()
                self.assertEqual(result['state'],'transport-unreachable')
        for bad in [None,{}, {'identity':transport_identity(self.server()),'checkedAtEpoch':'bad'}]:
            self.assertFalse(current_transport(self.server(),bad))
