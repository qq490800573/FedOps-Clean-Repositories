"""Strict negative checks on the real generated regression Source, without writes to it."""
import copy,hashlib,json,tempfile
from pathlib import Path
import numpy as np
import torch
from studio_runtime.android_conversion_contract import validate,load_samples,ConversionBlocked,validate_owner_export
from studio_runtime.server_training import reference_loss
root=Path('/h9/unseen-vector-regression-source');c=json.loads((root/'federated_task/task-execution.json').read_text());checks=[]
def reject(name,fn):
 try:fn()
 except ValueError as error:checks.append({'check':name,'status':'PASS','code':getattr(error,'code',str(error))});return
 raise AssertionError('Unsupported capability accepted: '+name)
wrong=copy.deepcopy(c);wrong['training']['lossReduction']='sum';reject('unsupported-MSE-reduction',lambda:validate(wrong))
wrong=copy.deepcopy(c);wrong['model']['nodes'][0]['operator']='UnknownOperator';reject('unsupported-operator',lambda:validate(wrong))
reject('no-target-broadcast',lambda:reference_loss(torch.ones(2,2),torch.ones(2,1),{'training':{'loss':'MSELoss'}}))
reject('no-float64-target',lambda:reference_loss(torch.ones(2,2),torch.ones(2,2,dtype=torch.float64),{'training':{'loss':'MSELoss'}}))
manifest=json.loads((root/'model_release/manifest.json').read_text());manifest['sha256']='0'*64
reject('checkpoint-source-identity',lambda:validate_owner_export(root,manifest,c))
with tempfile.TemporaryDirectory() as directory:
 p=Path(directory);np.savez(p/'bad.npz',inputs=np.ones((3,5),dtype=np.float32),targets=np.ones((3,2),dtype=np.float64))
 wrong=copy.deepcopy(c);wrong['data']['verificationData'].update(path='bad.npz',sha256=hashlib.sha256((p/'bad.npz').read_bytes()).hexdigest())
 reject('provider-target-dtype',lambda:load_samples(p,wrong))
print(json.dumps(checks,indent=2));assert len(checks)==6
