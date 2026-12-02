"""Source contract adapter tests. CPU-only; never device or FL evidence."""
import ast,json,hashlib
from pathlib import Path
import pytest
from studio_runtime.main_python_device_provider import config,input_shape,model_namespace,device_declaration
from studio_runtime.android_conversion_contract import ConversionBlocked

@pytest.fixture
def source(tmp_path):
 d=tmp_path/'federated_task';(d/'conf').mkdir(parents=True);(d/'local_training').mkdir()
 return tmp_path

def write_contract(root,regression=True,width=2):
 import yaml
 c={'model':{'output_size':width},'execution_contract':{'version':'maincompat-python/1','training_type':'regression' if regression else 'classification','loss':'MSE' if regression else 'CrossEntropy','output':{'semantic':'continuous' if regression else 'logits','dtype':'float32','width':width}}}
 (root/'federated_task/conf/config.yaml').write_text(yaml.safe_dump(c));return c

def test_classification_and_regression_are_explicit(source):
 for regression in (True,False):
  expected=write_contract(source,regression);assert config(source)==expected
  expected['execution_contract']['output']['width']=99
  import yaml
  (source/'federated_task/conf/config.yaml').write_text(yaml.safe_dump(expected))
  with pytest.raises(ConversionBlocked,match='MISSING_DATA_CONTRACT'):config(source)

def test_shape_comes_from_contract_probe_not_task_name(source):
 p=source/'federated_task/local_training/data_preparation.py'
 for shape in [(3,19),(1,11,13),(7,)]:
  p.write_text('def build_contract_probe(batch_size=2):\n return torch.zeros(batch_size,'+','.join(map(str,shape))+',dtype=torch.float32)\n')
  assert input_shape(source)==list(shape)
 p.write_text('def build_contract_probe(batch_size=2):\n return open("private-data")\n')
 with pytest.raises(ConversionBlocked):input_shape(source)

def test_model_import_does_not_allow_task_side_effects(source):
 p=source/'model.py';p.write_text('import os\nos.system("false")')
 with pytest.raises(ConversionBlocked):model_namespace(p)


def test_declared_unsupported_runtime_is_never_ready(source):
 write_contract(source)
 directory=source/'federated_task/local_training'
 raw=b'# Fixture has no declared raw mapping.\n'
 (directory/'data_preparation.py').write_bytes(raw)
 (directory/'training.py').write_text('def train_model(): pass\n')
 c={'data':{'descriptor':{'input':{'shape':[9]},'target':{'shape':[2],'dtype':'float32','semantic':'continuous'}},'catalog':{'label':{'classes':[]}},'sourceContractSha256':hashlib.sha256(raw).hexdigest()},'training':{'loss':'MSELoss'}}
 d=device_declaration(source,c)
 assert d['scope']=='pre-fl-compatibility'
 assert d['data']['target']['dtype']=='float32' and d['model']['output']['shape']==[2]
 assert 'executionReady' not in d
