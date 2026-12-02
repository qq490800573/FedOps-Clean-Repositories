import os,sys,unittest
from unittest.mock import patch,Mock
sys.path.insert(0,'/source/services/web/server/assets/federated-task-baseline/0.20.0/files')
from federated_task.runtime.client_adapter import install
class AdapterTests(unittest.TestCase):
 def test_failed_observation_does_not_raise_or_change_training_contract(self):
  config={'model':{'output_size':1},'execution_contract':{'version':'maincompat-python/1','training_type':'regression',
    'loss':'MSE','output':{'semantic':'continuous','dtype':'float32','width':1}}}
  with patch.dict(os.environ,{'FEDOPS_CLIENT_ID':'session:'+'d'*64,'FEDOPS_PARTICIPANT_SESSION_ID':'session-test',
      'FEDOPS_PARTICIPANT_CAPABILITY':'unit-test-only-capability','FEDOPS_SERVER_MANAGER_URL':'http://manager.test',
      'FEDOPS_CLIENT_PERFORMANCE_URL':'http://performance.test'}):
   install(config)
   from fedops.client import client_api,client_utils
   self.assertEqual(client_utils.get_mac_address(),'session:'+'d'*64)
   api=client_api.ClientServerAPI('runtime-test')
   import requests
   with patch('requests.put',side_effect=requests.ConnectionError('unit-test network failure')):
    self.assertEqual(api.put_test_result({'round':1,'gl_model_v':1,'test_loss':.3,'test_accuracy':.2})['status'],'Failed')
   with patch('requests.put',return_value=Mock(ok=False,status_code=403)) as send:
    self.assertEqual(api.put_test_result({'round':1,'gl_model_v':1,'test_loss':.3,'test_accuracy':.2})['httpStatus'],403)
    payload=send.call_args.kwargs['json'];self.assertNotIn('test_accuracy',payload);self.assertEqual(payload['test_mae'],.2)
if __name__=='__main__':unittest.main()
