"""Versioned model-input tensor regression Source authoring, not a device trainer.

Raw column preprocessing remains Source-bound. No CSV coercion, target bucketing,
Runtime certification, or training artifact is inferred from smoke probes.
"""
import ast, hashlib, io, json, math, re
from pathlib import Path
from .android_conversion_contract import (ARCHITECTURE, COMMON_DECLARATION, OPERATORS, MAX_ELEMENTS,
    blocked, tensor_schema, parameter_contract, validate_owner_export, safe_file)
from .device_contract_snapshot import canonical_bytes, digest

VERSION='1.2.0'
CAPABILITY='tensor-regression-mse-v1'


def validate(c):
    if not isinstance(c,dict) or set(c)!={'schemaVersion','model','data','training','runtime'} or c['schemaVersion']!=VERSION:
        blocked('MISSING_MODEL_EXPORT','Versioned tensor-regression declaration required')
    m,d,t,r=(c[k] for k in ('model','data','training','runtime'))
    if not all(isinstance(x,dict) for x in (m,d,t,r)):blocked('MISSING_DATA_CONTRACT','Model/data/training/runtime objects required')
    if m.get('format')!=ARCHITECTURE or m.get('frameworkVersion') not in ('2.5.1','2.8.0'):
        blocked('RUNTIME_CAPABILITY_MISMATCH','Unsupported graph/framework')
    for row in (m.get('input'),m.get('output'),d.get('input'),d.get('target')):tensor_schema(row,'MISSING_DATA_CONTRACT')
    if any(row['dtype']!='float32' or row['encoding']!='numeric-tensor' for row in (m['input'],m['output'],d['input'],d['target'])):
        blocked('MISSING_DATA_CONTRACT','Regression tensors require explicit float32 numeric encoding')
    if d['input']['shape']!=m['input']['shape'] or d['input']['name']!=m['input']['name'] or d['target']['shape']!=m['output']['shape']:
        blocked('MISSING_DATA_CONTRACT','Feature/target/output tensor shapes must match without broadcasting')
    if d['target'].get('semantic')!='continuous' or 'classes' in d['target'] or t.get('loss')!='MSELoss' or t.get('lossReduction')!='mean':
        blocked('MISSING_DATA_CONTRACT','Explicit continuous target / mean MSELoss required; no categorical labels')
    if d.get('inputStage')!='source-preprocessed-tensor' or d.get('decoder')!='tensor-npz-v1' or d.get('preprocessing')!=[]:
        blocked('MISSING_DATA_CONTRACT','This Source contract accepts preprocessed tensors only, not raw records')
    proof=d.get('sourcePreprocessing',{})
    if proof.get('path')!='federated_task/local_training/data_preparation.py' or not re.fullmatch('[a-f0-9]{64}',proof.get('sha256','')):
        blocked('MISSING_DATA_CONTRACT','Source preprocessing binding required')
    nodes=m.get('nodes')
    if not isinstance(nodes,list) or not 1<=len(nodes)<=128:blocked('UNSUPPORTED_OPERATOR','Bounded sequential graph required')
    seen={};budget=0
    for n in nodes:
        if set(n)!={'path','operator','attributes'} or n['operator'] not in OPERATORS or not re.fullmatch(r'[A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)*',n['path']):blocked('UNSUPPORTED_OPERATOR','Untrusted graph node')
        if n['path'] in seen and seen[n['path']]!=n:blocked('UNSUPPORTED_OPERATOR','Conflicting module definitions')
        seen[n['path']]=n
        if not isinstance(n['attributes'],dict):blocked('UNSUPPORTED_OPERATOR','Invalid attributes')
        for v in n['attributes'].values():
            values=v if isinstance(v,list) else [v]
            if len(values)>6 or any(type(a) not in (int,float,str,bool,type(None)) or isinstance(a,(int,float)) and (not math.isfinite(a) or abs(a)>16384) for a in values):blocked('UNSUPPORTED_OPERATOR','Unbounded attributes')
        for key in ('in_features','out_features','in_channels','out_channels','num_groups','num_channels','groups'):
            if key in n['attributes'] and (type(n['attributes'][key]) is not int or n['attributes'][key]<=0):blocked('UNSUPPORTED_OPERATOR','Invalid module dimensions')
        kernel=n['attributes'].get('kernel_size',1);kernel=kernel if isinstance(kernel,list) else [kernel]
        if any(type(v) is not int or v<=0 for v in kernel):blocked('UNSUPPORTED_OPERATOR','Invalid kernel dimensions')
        budget+=math.prod(kernel)*int(n['attributes'].get('in_features',n['attributes'].get('in_channels',1)))*int(n['attributes'].get('out_features',n['attributes'].get('out_channels',1)))
    if budget>MAX_ELEMENTS or m.get('bufferPolicy')!='reject-for-training':blocked('PARAMETER_CONTRACT_MISMATCH','Unsupported parameter scope')
    p=t.get('optimizerParameters',{})
    if t.get('optimizer') not in ('Adam','AdamW') or set(p)!={'weightDecay','epsilon','betas','maxGradientNorm'} or p['betas']!=[.9,.999]:blocked('UNSUPPORTED_OPTIMIZER')
    if t['optimizer']=='Adam' and p['weightDecay']!=0:blocked('UNSUPPORTED_OPTIMIZER','Adam coupled decay requires a supported lowering')
    if not all(isinstance(p[k],(int,float)) and math.isfinite(p[k]) and p[k]>=0 for k in ('weightDecay','epsilon')) or p['epsilon']<=0:blocked('UNSUPPORTED_OPTIMIZER')
    if p['maxGradientNorm'] is not None and (not isinstance(p['maxGradientNorm'],(int,float)) or not math.isfinite(p['maxGradientNorm']) or p['maxGradientNorm']<=0):blocked('UNSUPPORTED_OPTIMIZER')
    if not isinstance(t.get('learningRate'),(int,float)) or not math.isfinite(t['learningRate']) or not 0<t['learningRate']<=1:blocked('UNSUPPORTED_OPTIMIZER')
    if any(type(t.get(k)) is not int or not 0<t[k]<=limit for k,limit in [('epochs',100),('batchSize',1024)]):blocked('RUNTIME_CAPABILITY_MISMATCH')
    split=d.get('split',{});batching=d.get('batching',{})
    if (split.get('policy')!='torch-random-split-v1' or batching.get('order')!='torch-dataloader-v1' or type(split.get('seed')) is not int or split.get('seed')!=batching.get('seed') or not 0<=split['seed']<2**63 or split.get('generatorSharing')!='split-and-training' or split.get('evalPartition')!='validation' or batching.get('dropLast') is not False):blocked('MISSING_DATA_CONTRACT','Unattested sampling/split')
    if any(not isinstance(split.get(k),(int,float)) or not 0<split[k]<1 for k in ('validationFraction','testFraction')) or split['validationFraction']+split['testFraction']>=1:blocked('MISSING_DATA_CONTRACT','Invalid split fractions')
    v=d.get('verificationData',{});part=d.get('verificationSplit',{})
    if v.get('stage')!='model-input' or not isinstance(v.get('path'),str) or not re.fullmatch('[a-f0-9]{64}',v.get('sha256','')):blocked('MISSING_DATA_CONTRACT','Versioned non-private verification tensors required')
    a,b=part.get('trainIndices'),part.get('evalIndices')
    if not isinstance(a,list) or not isinstance(b,list) or not a or not b or any(type(n) is not int or not 0<=n<1024 for n in a+b) or len(set(a+b))!=len(a+b):blocked('MISSING_DATA_CONTRACT','Disjoint bounded verification partitions required')
    if CAPABILITY not in r.get('requiredCapabilities',[]) or r.get('ortVersion')!='1.19.2':blocked('RUNTIME_CAPABILITY_MISMATCH','Regression runtime capability must be explicit')


def build_model(c):
    import torch
    validate(c)
    class Graph(torch.nn.Module):
        def __init__(self):
            super().__init__()
            for n in c['model']['nodes']:
                parent=self;parts=n['path'].split('.')
                for name in parts[:-1]:
                    if name not in parent._modules:parent.add_module(name,torch.nn.Module())
                    parent=parent._modules[name]
                if parts[-1] not in parent._modules:
                    try:parent.add_module(parts[-1],getattr(torch.nn,n['operator'])(**n['attributes']))
                    except (TypeError,ValueError,RuntimeError):blocked('UNSUPPORTED_OPERATOR','Invalid source module attributes')
        def forward(self,x):
            for n in c['model']['nodes']:x=self.get_submodule(n['path'])(x)
            return x
    return Graph()


def target_tensor(y, output_shape, training_path):
    import torch
    if y.dtype!=torch.float32 or not torch.isfinite(y).all():blocked('MISSING_DATA_CONTRACT','Regression targets must already be finite float32; no integer casts')
    if list(y.shape[1:])==output_shape:return y
    # Honor only an explicit Source training reshape, never MSE broadcasting.
    tree=ast.parse(Path(training_path).read_text());expected=[-1,*output_shape]
    fn=next((n for n in tree.body if isinstance(n,ast.FunctionDef) and n.name=='train_model'),None)
    matches=[]
    constructors={n.targets[0].id for n in ast.walk(fn) if isinstance(n,ast.Assign) and len(n.targets)==1 and isinstance(n.targets[0],ast.Name) and isinstance(n.value,ast.Call) and isinstance(n.value.func,ast.Attribute) and n.value.func.attr=='MSELoss'} if fn else set()
    uses=[n for n in ast.walk(fn) if isinstance(n,ast.Call) and isinstance(n.func,ast.Name) and n.func.id in constructors and len(n.args)==2 and isinstance(n.args[1],ast.Name)] if fn else []
    for use in uses:
        target=use.args[1].id
        for assignment in ast.walk(fn):
            if not isinstance(assignment,ast.Assign) or assignment.lineno>=use.lineno or not any(isinstance(t,ast.Name) and t.id==target for t in assignment.targets):continue
            n=assignment.value
            if isinstance(n,ast.Call) and isinstance(n.func,ast.Attribute) and n.func.attr in ('reshape','view'):
                try:matches.append([ast.literal_eval(a) for a in n.args])
                except (ValueError,TypeError):pass
    if y.ndim!=1 or math.prod(output_shape)!=1 or expected not in matches:blocked('MISSING_DATA_CONTRACT','Target/output mismatch: explicit Source reshape required, broadcasting is forbidden')
    return y.reshape(len(y),*output_shape)


def validate_source(root,manifest,*,verify_checkpoint=True):
    root=Path(root);p=safe_file(root,COMMON_DECLARATION);c=json.loads(p.read_text());validate(c)
    validate_owner_export(root,manifest,c,verify_checkpoint=verify_checkpoint)
    if hashlib.sha256(safe_file(root,c['data']['sourcePreprocessing']['path']).read_bytes()).hexdigest()!=c['data']['sourcePreprocessing']['sha256']:blocked('SOURCE_IDENTITY_MISMATCH','Preprocessing changed')
    if 'evaluationContract' in c['training']:
        from .evaluation_contract import derive_evaluation_contract
        if c['training']['evaluationContract']!=derive_evaluation_contract(root,c['model']['output']['shape']):blocked('SOURCE_IDENTITY_MISMATCH','Evaluation semantics changed')
    row=manifest['androidDefinition'];raw=safe_file(root,'federated_task/parameter-contract.json').read_bytes()
    if hashlib.sha256(raw).hexdigest()!=row['parameterContractSha256'] or any(json.loads(raw)['signature'].get(k)!=manifest['parameterSignature'].get(k) for k in ('tensors','tensorCount','fingerprint')):blocked('PARAMETER_CONTRACT_MISMATCH','Parameter descriptor changed')
    raw=safe_file(root,c['data']['verificationData']['path']).read_bytes()
    if hashlib.sha256(raw).hexdigest()!=c['data']['verificationData']['sha256']:blocked('SOURCE_IDENTITY_MISMATCH','Source probes changed')
    return c


def export_source(root, model, data_module, config, manifest, runtime, before, training, *, write, probe_output=None, evaluation_contract=None):
    import torch,numpy as np
    from .owner_source_export import graph_nodes,sampling_declaration
    root=Path(root);description=data_module.describe_input_features();features=description.get('features',[]);label=description.get('label',{})
    if not features or label.get('dtype')!='float32' or label.get('classes') not in (None,[]):blocked('MISSING_DATA_CONTRACT','Continuous float32 target declaration required')
    if not callable(getattr(data_module,'build_smoke_loaders',None)) or not callable(getattr(data_module,'build_contract_probe',None)):blocked('MISSING_DATA_CONTRACT','Source-authored non-private tensor probes required')
    tr,ev=data_module.build_smoke_loaders(sample_count=12,batch_size=4,seed=int(config.get('random_seed',42)))
    x,y=next(iter(tr));ex,ey=next(iter(ev));x=x[:4].detach().cpu();ex=ex[:2].detach().cpu();y=y[:4].detach().cpu();ey=ey[:2].detach().cpu()
    probe=data_module.build_contract_probe(batch_size=2)
    if x.dtype!=torch.float32 or ex.dtype!=torch.float32 or probe.dtype!=torch.float32 or not torch.isfinite(x).all() or not torch.isfinite(ex).all() or list(x.shape[1:])!=list(ex.shape[1:]) or list(probe.shape)!=[2,*x.shape[1:]]:blocked('MISSING_DATA_CONTRACT','Feature dtype/shape differs from Source tensor probe')
    names=[f.get('name') for f in features]
    if len(set(names))!=len(names) or any(not isinstance(n,str) or not n for n in names):blocked('MISSING_DATA_CONTRACT','Unique feature names required')
    if len(features)==1 and features[0].get('shape'):
        if features[0]['shape']!=list(x.shape[1:]) or features[0]['dtype']!='float32':blocked('MISSING_DATA_CONTRACT','Declared Tensor feature differs from model input')
        name=names[0];axes=features[0].get('axes') or ['feature-axis-'+str(i) for i in range(x.ndim-1)]
    else:
        if x.ndim!=2 or x.shape[1]!=len(features) or any(f.get('shape')!=[] for f in features) or list(getattr(data_module,'FEATURE_ORDER',()))!=names:blocked('MISSING_DATA_CONTRACT','Ordered scalar features must match the explicit Source FEATURE_ORDER and tensor width')
        name='features';axes=['feature']
    model.eval()
    with torch.no_grad():out=model(x);eo=model(ex)
    if out.dtype!=torch.float32 or not torch.isfinite(out).all() or out.ndim<2 or list(out.shape[1:])!=list(eo.shape[1:]) or len(out)!=len(x):blocked('MISSING_MODEL_EXPORT','Regression output tensor mismatch')
    output_shape=list(out.shape[1:]);y=target_tensor(y,output_shape,root/'federated_task/local_training/training.py');ey=target_tensor(ey,output_shape,root/'federated_task/local_training/training.py')
    batching,split=sampling_declaration(root/'federated_task/local_training/data_preparation.py',config)
    packed=io.BytesIO();np.savez(packed,inputs=torch.cat([x,ex]).numpy(),targets=torch.cat([y,ey]).numpy());raw=packed.getvalue()
    c={'schemaVersion':VERSION,'model':{'format':ARCHITECTURE,'frameworkVersion':torch.__version__.split('+')[0],'nodes':graph_nodes(model),'input':{'name':name,'shape':list(x.shape[1:]),'axes':axes,'dtype':'float32','encoding':'numeric-tensor'},'output':{'name':'prediction','shape':output_shape,'axes':['target-axis-'+str(i) for i in range(len(output_shape))],'dtype':'float32','encoding':'numeric-tensor'},'bufferPolicy':'reject-for-training'},
       'data':{'decoder':'tensor-npz-v1','inputStage':'source-preprocessed-tensor','input':{'name':name,'shape':list(x.shape[1:]),'axes':axes,'dtype':'float32','encoding':'numeric-tensor'},'target':{'name':label['name'],'shape':output_shape,'axes':['target-axis-'+str(i) for i in range(len(output_shape))],'dtype':'float32','encoding':'numeric-tensor','semantic':'continuous'},'sourceFeatures':features,'sourcePreprocessing':{'path':'federated_task/local_training/data_preparation.py','sha256':before['federated_task/local_training/data_preparation.py']},'preprocessing':[],'batching':batching,'split':split,'verificationSplit':{'trainIndices':list(range(len(x))),'evalIndices':list(range(len(x),len(x)+len(ex)))},'verificationData':{'path':'federated_task/conversion-probes.npz','sha256':hashlib.sha256(raw).hexdigest(),'stage':'model-input'}},
       'training':training,'runtime':{'provider':'onnxruntime-training-cpu','ortVersion':'1.19.2','artifactSchema':'1.2.0','requiredCapabilities':['local-inference','explicit-parameter-inputs','parameter-roundtrip','full-model-training',CAPABILITY]}}
    from .evaluation_contract import derive_evaluation_contract
    c['training']['evaluationContract'] = (derive_evaluation_contract(root, output_shape)
                                           if evaluation_contract is None else evaluation_contract)
    validate(c);rebuilt=build_model(c);rebuilt.load_state_dict(model.state_dict(),strict=True);rebuilt.eval()
    with torch.no_grad():np.testing.assert_allclose(out.numpy(),rebuilt(x).numpy(),rtol=1e-5,atol=1e-6)
    params=parameter_contract(rebuilt)
    if any(params['signature'].get(k)!=manifest['parameterSignature'].get(k) for k in ('tensors','tensorCount','fingerprint')):blocked('PARAMETER_CONTRACT_MISMATCH','Graph and checkpoint parameter selection differ')
    candidate={**manifest,'architecture':ARCHITECTURE,'frameworkVersion':c['model']['frameworkVersion'],'runtimeProfile':runtime,'androidDefinition':{'schemaVersion':VERSION,'kind':'source-fx-graph','originalSourceHashes':before,'conversionContractSha256':digest(c),'parameterContractSha256':hashlib.sha256(canonical_bytes(params)).hexdigest(),'originalForwardParity':'PASS','verificationSamples':'source-authored-non-private-smoke','semanticsAuthority':'source-static-v1','independentReviewRequired':True}}
    if any(hashlib.sha256((root/p).read_bytes()).hexdigest()!=v for p,v in before.items()):blocked('SOURCE_IDENTITY_MISMATCH','Source edited during export')
    if probe_output is not None:
        probe_output['npz'] = raw
    if write:
        from .android_source import atomic_json
        legacy=root/'federated_task/android-conversion.json'
        if legacy.is_file():
            history=root/'.fedops-studio/android-contract-history';history.mkdir(parents=True,exist_ok=True)
            archived=history/(hashlib.sha256(legacy.read_bytes()).hexdigest()+'.json')
            if not archived.exists():archived.write_bytes(legacy.read_bytes())
            legacy.unlink()
        p=root/'federated_task/conversion-probes.npz';pending=p.with_suffix('.npz.pending');pending.write_bytes(raw);pending.replace(p)
        atomic_json(root/COMMON_DECLARATION,c);atomic_json(root/'federated_task/parameter-contract.json',params);atomic_json(root/'model_release/manifest.json',candidate)
    return {'status':'CANDIDATE_AUTHORED','pythonReleaseStatus':'NOT_EVALUATED_BY_ANDROID_EXPORT','androidSourceStatus':'ANDROID_SOURCE_READY','androidConversionStatus':'BLOCKED','nextStage':{'code':'ANDROID_REGRESSION_ABI_REQUIRED','message':'Server float32 mean-MSE/Adam lowering is available. Installed SBA must add the generic regression Source/Target and Main evaluation ABI (minimum 3.0.0) before Android conversion/delivery; Source export itself is valid.'},'published':False,'approved':False,'written':write,'modelSourceParity':'PASS','parameterFingerprint':params['signature']['fingerprint'],'targetSemantic':'continuous','inputShape':list(x.shape[1:]),'targetShape':output_shape,'parameterCount':params['signature']['tensorCount'],'parameterElements':sum(r['elements'] for r in params['signature']['tensors']),'contract':c,'modelManifest':candidate}
