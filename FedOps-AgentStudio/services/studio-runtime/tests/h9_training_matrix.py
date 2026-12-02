"""Real offline ORT artifacts; synthetic probes, never business/device training."""
import json,hashlib,traceback,io
from pathlib import Path
import torch
from studio_runtime.android_conversion_contract import prepare,contracts_for,parameter_contract
from studio_runtime.device_model_adapter import PreparedDeviceModel
from studio_runtime.server_training import build_training,training_semantics
from studio_runtime.device_contract_snapshot import digest

def independent_source(root,model,probe,targets,regression):
    """A new owner-authored declarative Source fixture through the real provider."""
    import copy,numpy as np
    from safetensors.torch import save_file
    from studio_runtime.owner_source_export import graph_nodes
    from studio_runtime.device_contract_snapshot import canonical_bytes
    template=Path('/h8')/('calorietest' if regression else 'mnisttest')
    c=copy.deepcopy(json.loads((template/'federated_task/task-execution.json').read_text()))
    c['model']['nodes']=graph_nodes(model)
    c['model']['frameworkVersion']=torch.__version__.split('+')[0]
    c['model']['input']={'name':'features','shape':list(probe.shape[1:]),'axes':['axis'+str(i) for i in range(probe.ndim-1)],'dtype':'float32','encoding':'numeric-tensor'}
    c['model']['output']['shape']=[2] if regression else [3]
    c['data']['input']=copy.deepcopy(c['model']['input']);c['data']['preprocessing']=[]
    c['data']['target']['name']='independent_target'
    if regression:c['data']['target']['shape']=[2]
    else:c['data']['target']['classes']=[0,1,2]
    root.mkdir(parents=True)
    files={'federated_task/local_training/model.py':'import torch\n# Independent fixture: '+str(graph_nodes(model)),
           'federated_task/local_training/data_preparation.py':'# Explicit non-private, already preprocessed tensor fixture; no dataset or Task lookup.\n',
           'federated_task/local_training/training.py':'# mean MSELoss / Adam' if regression else '# mean CrossEntropyLoss / Adam',
           'federated_task/conf/config.yaml':'random_seed: 936\n','uv.lock':'# isolated fixture, never installed or published\n'}
    for name,text in files.items():
        path=root/name;path.parent.mkdir(parents=True,exist_ok=True);path.write_text(text)
    samples=root/'federated_task/conversion-probes.npz'
    np.savez(samples,inputs=probe.numpy(),targets=targets)
    c['data']['verificationData']={'path':'federated_task/conversion-probes.npz','sha256':hashlib.sha256(samples.read_bytes()).hexdigest(),'stage':'model-input'}
    c['data']['verificationSplit']={'trainIndices':[0,1],'evalIndices':[2]}
    if regression:c['data']['sourcePreprocessing']['sha256']=hashlib.sha256((root/c['data']['sourcePreprocessing']['path']).read_bytes()).hexdigest()
    (root/'federated_task/task-execution.json').write_bytes(canonical_bytes(c))
    params=parameter_contract(model)
    checkpoint=root/'model_release/model.safetensors';checkpoint.parent.mkdir();save_file({n:p.detach().clone() for n,p in model.named_parameters()},str(checkpoint))
    manifest=json.loads((template/'model_release/manifest.json').read_text())
    manifest.update(sha256=hashlib.sha256(checkpoint.read_bytes()).hexdigest(),size=checkpoint.stat().st_size,frameworkVersion=c['model']['frameworkVersion'])
    manifest['parameterSignature'].update(params['signature']);manifest['parameterSignature']['elementCount']=sum(p.numel() for p in model.parameters())
    evidence=manifest['androidDefinition'];evidence['originalSourceHashes']={name:hashlib.sha256((root/name).read_bytes()).hexdigest() for name in files};evidence['conversionContractSha256']=digest(c)
    if regression:
        raw=canonical_bytes(params);(root/'federated_task/parameter-contract.json').write_bytes(raw);evidence['parameterContractSha256']=hashlib.sha256(raw).hexdigest()
    (root/'model_release/manifest.json').write_bytes(canonical_bytes(manifest))
    prepared=prepare(root/'federated_task',checkpoint)
    with torch.no_grad():torch.testing.assert_close(prepared.model(prepared.probe),model(prepared.probe),rtol=1e-5,atol=1e-6)
    return prepared,contracts_for(root,{'modelManifest':manifest})


torch.set_num_threads(1);torch.manual_seed(936)
base=Path('/h8');output=Path('/h9');results=[]
for case in ('published-image-classification','published-tensor-regression','time-series-fixture','unseen-vector-regression'):
 try:
  if case.startswith('published'):
   root=base/('mnisttest' if case=='published-image-classification' else 'calorietest')
   manifest=json.loads((root/'model_release/manifest.json').read_text())
   prepared=prepare(root/'federated_task',root/'model_release/model.safetensors')
   contracts=contracts_for(root,{'modelManifest':manifest})
  else:
   regression=case=='unseen-vector-regression'
   model=(torch.nn.Sequential(torch.nn.Linear(5,7),torch.nn.ReLU(),torch.nn.Linear(7,2)) if regression else torch.nn.Sequential(torch.nn.Conv1d(2,4,3),torch.nn.ReLU(),torch.nn.Flatten(),torch.nn.Linear(40,3)))
   probe=torch.randn(3,5) if regression else torch.randn(3,2,12)
   specs=parameter_contract(model)['signature']['tensors'];weights={n:p.detach().clone() for n,p in model.named_parameters()}
   prepared=PreparedDeviceModel(model,probe,weights,specs,digest(specs),'features','prediction' if regression else 'logits',lambda m,x:m(x))
   prepared.verification_targets=torch.randn(3,2).numpy() if regression else torch.tensor([0,2,1]).numpy()
   contracts={'parameter':{'tensors':specs,'signatureFingerprint':digest(specs)},'data':{'descriptor':{'target':{'shape':[2]}},'catalog':{'label':{'classes':[] if regression else [0,1,2]}}},'training':{'conversionSchemaVersion':'1.2.0' if regression else '1.1.0','optimizer':'Adam','loss':'MSELoss' if regression else 'CrossEntropyLoss','lossReduction':'mean','optimizerParameters':{'weightDecay':0.,'epsilon':1e-8,'betas':[.9,.999],'maxGradientNorm':None},'learningRate':.001}}
  if not case.startswith('published'):
   prepared,contracts=independent_source(output/(case+'-source'),model,probe,prepared.verification_targets,regression)
  checkpoint=io.BytesIO();torch.save(prepared.weights,checkpoint)
  from studio_runtime.owner_source_export import graph_nodes
  identity={'isolatedFixture':True,'graph':graph_nodes(prepared.model),'checkpointSha256':hashlib.sha256(checkpoint.getvalue()).hexdigest(),'parameterSignatureFingerprint':prepared.parameter_fingerprint,'inputShape':list(prepared.probe.shape),'training':contracts['training']}
  source={'sourceIdentityDigest':digest(identity),'modelVersionId':digest(identity)[:24],'parameterSignatureFingerprint':prepared.parameter_fingerprint}
  files,proof=build_training(prepared,contracts,source,'h9-isolated-'+case,output/case)
  payload=output/case/'payloads'
  for name,raw in files.items():
   path=payload/name;path.parent.mkdir(parents=True,exist_ok=True);path.write_bytes(raw)
  (output/case/'isolated-source-identity.json').write_text(json.dumps(identity,indent=2))
  assert all(v=='PASS' for v in proof['checks'].values())
  for name in ('training_model.onnx','eval_model.onnx','optimizer_model.onnx','checkpoint'):assert files['model/'+name]
  results.append({'case':case,'status':'PASS','source':source,'checks':proof['checks'],'semantics':proof['semantics'],'changedParameterTensorCount':proof['changedParameterTensorCount'],'artifacts':proof['files'],'trainingMapping':json.loads(files['contracts/training_parameter_mapping.json']),'deviceTrainingVerified':False})
 except Exception as error:
  traceback.print_exc();results.append({'case':case,'status':'FAIL','error':str(error),'errorType':type(error).__name__})
(output/'results.json').write_text(json.dumps(results,indent=2)+'\n')
print(json.dumps([{k:r[k] for k in ('case','status','error') if k in r} for r in results],indent=2))
raise SystemExit(0 if all(r['status']=='PASS' for r in results) else 1)
