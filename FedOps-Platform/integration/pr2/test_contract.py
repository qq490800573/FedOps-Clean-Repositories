import importlib.util,json,os,unittest
from pathlib import Path
root=Path('/source/services/web/server/assets/federated-task-baseline/0.20.0/files/federated_task/runtime')
spec=importlib.util.spec_from_file_location('execution_contract',root/'execution_contract.py');contract=importlib.util.module_from_spec(spec);spec.loader.exec_module(contract)
class ContractTests(unittest.TestCase):
 def task(self,kind,width):
  return {'model':{'output_size':width},'execution_contract':{'version':contract.VERSION,'training_type':kind,
   'loss':'MSE' if kind=='regression' else 'CrossEntropy','output':{'semantic':'continuous' if kind=='regression' else 'logits','dtype':'float32','width':width}}}
 def test_three_task_semantics(self):
  for kind,width in [('classification',10),('regression',1),('sequence-classification',3)]:
   self.assertEqual(contract.validate(self.task(kind,width))['training_type'],kind)
 def test_missing_output_size_rejected_before_client(self):
  x=self.task('classification',10);del x['model']['output_size']
  with self.assertRaisesRegex(ValueError,'CONTRACT_MODEL_OUTPUT_SIZE'):contract.validate(x)
 def test_loss_output_width_and_dtype_mismatch(self):
  for key,value in [('loss','CrossEntropy'),('output',{'semantic':'logits','dtype':'float32','width':1})]:
   x=self.task('regression',1);x['execution_contract'][key]=value
   with self.assertRaises(ValueError):contract.validate(x)
 def test_regression_metric_semantics(self):
  self.assertEqual(contract.normalize_metrics({'test_loss':2.,'accuracy':.5,'val_accuracy':.4},True),{'test_loss':2.,'mae':.5,'val_mae':.4})
 def test_mac_not_used_as_runtime_identity(self):
  with unittest.mock.patch.dict(os.environ,{'FEDOPS_CLIENT_ID':'session:'+'a'*64}):self.assertEqual(contract.client_identity(),'session:'+'a'*64)
  with unittest.mock.patch.dict(os.environ,{},clear=True):
   with self.assertRaises(ValueError):contract.client_identity()
if __name__=='__main__':
 import unittest.mock
 unittest.main()
