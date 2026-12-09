"""Versioned declarative model/data backend. Never imports Task Python code."""
from __future__ import annotations
import hashlib
import json
import math
import re
from pathlib import Path
from .device_contract_snapshot import digest

VERSION = '1.1.0'
SUPPORTED_VERSIONS = ('1.0.0','1.1.0','1.2.0')
COMMON_DECLARATION = 'federated_task/task-execution.json'
DECLARATION = 'federated_task/android-conversion.json'
ARCHITECTURE = 'fedops.declarative-torch-graph:v1'
PROVIDER = 'fedops.pytorch.declarative.v1'
MAX_ELEMENTS = 16_000_000
OPERATORS = frozenset({'Conv1d','Conv2d','Linear','ReLU','LeakyReLU','Flatten','MaxPool1d','MaxPool2d',
    'AvgPool1d','AvgPool2d','AdaptiveAvgPool1d','AdaptiveAvgPool2d','Dropout','Identity','InstanceNorm1d',
    'GroupNorm','GELU','BatchNorm1d','BatchNorm2d'})
ERRORS = frozenset({'UNSUPPORTED_OPERATOR','UNSUPPORTED_OPTIMIZER','MISSING_DATA_CONTRACT',
    'EVALUATION_CAPABILITY_UNPROVEN','MISSING_MODEL_EXPORT','SOURCE_IDENTITY_MISMATCH','PARAMETER_CONTRACT_MISMATCH','RUNTIME_CAPABILITY_MISMATCH'})

class ConversionBlocked(ValueError):
    def __init__(self, code, detail=''):
        if code not in ERRORS: raise ValueError('INVALID_CONVERSION_ERROR')
        self.code, self.detail = code, detail
        super().__init__(code)


def blocked(code, detail=''): raise ConversionBlocked(code, detail)


def safe_file(root, name):
    if not isinstance(name,str) or not name or '\\' in name or Path(name).is_absolute() or '..' in name.split('/'):
        blocked('SOURCE_IDENTITY_MISMATCH','Noncanonical source path')
    root=Path(root).resolve(strict=True);p=root
    for part in name.split('/'):
        p=p/part
        if p.is_symlink(): blocked('SOURCE_IDENTITY_MISMATCH','Symlink source')
    if not p.is_file() or p.stat().st_size>64*1024*1024: blocked('MISSING_MODEL_EXPORT','Missing or oversized source')
    return p


def declaration_name(root):
    common=Path(root)/COMMON_DECLARATION;legacy=Path(root)/DECLARATION
    if common.exists() and legacy.exists() and json.loads(common.read_text())!=json.loads(legacy.read_text()):
        blocked('SOURCE_IDENTITY_MISMATCH','Conflicting common and legacy declarations')
    return COMMON_DECLARATION if common.exists() else DECLARATION


def load_declaration(root, inventory=None):
    name = declaration_name(root)
    path=Path(root)/name
    if not path.exists(): return None
    path=safe_file(root,name)
    if path.stat().st_size>131072: blocked('MISSING_MODEL_EXPORT','Oversized declaration')
    raw=path.read_bytes()
    if inventory is not None:
        row=next((r for r in inventory if r.get('path')==name),None)
        if not row or row.get('sha256')!=hashlib.sha256(raw).hexdigest() or row.get('size')!=len(raw):
            blocked('SOURCE_IDENTITY_MISMATCH','Declaration not bound to Published inventory')
    try: value=json.loads(raw)
    except (ValueError,UnicodeError): blocked('MISSING_MODEL_EXPORT','Invalid declaration JSON')
    validate(value)
    return value


def validate_owner_export(root, manifest, declaration=None, *, checkpoint=None, verify_checkpoint=True):
    """Bind an Owner FX export to its actual source, checkpoint and declaration.

    Historical exports and other backends keep their existing validation path.
    This is candidate integrity, never Published Source or Approval authority.
    """
    evidence = manifest.get('androidDefinition') or {}
    if evidence.get('kind') != 'source-fx-graph':
        if declaration is not None and declaration.get('training', {}).get('sourceEvaluation') is not None:
            blocked('SOURCE_IDENTITY_MISMATCH', 'Classification evaluation requires frozen Owner graph evidence')
        return
    hashes = evidence.get('originalSourceHashes')
    if not isinstance(hashes, dict) or not hashes:
        blocked('SOURCE_IDENTITY_MISMATCH', 'Owner model export lacks source bindings; rerun Release Readiness')
    for name, expected in hashes.items():
        if hashlib.sha256(safe_file(root, name).read_bytes()).hexdigest() != expected:
            blocked('SOURCE_IDENTITY_MISMATCH', 'Owner model export is stale: ' + name + '; rerun Release Readiness')
    declaration = declaration if declaration is not None else load_declaration(root)
    if declaration is None:
        blocked('MISSING_MODEL_EXPORT', 'Owner model export declaration is absent')
    expected = evidence.get('conversionContractSha256')
    if expected is not None and digest(declaration) != expected:
        blocked('SOURCE_IDENTITY_MISMATCH', 'Owner conversion contract changed after graph export')
    recipe = declaration['training'].get('sourceEvaluation')
    if recipe is not None:
        from .formal_training_profile import resolve_source_evaluation
        evaluation_path = 'federated_task/local_training/training.py'
        training_source = safe_file(root, evaluation_path).read_bytes()
        if (declaration['schemaVersion'] != '1.1.0'
                or hashes.get(evaluation_path) != hashlib.sha256(training_source).hexdigest()
                or recipe != resolve_source_evaluation(
                    training_source, declaration['model']['output']['shape'],
                    declaration['training']['loss'])):
            blocked('SOURCE_IDENTITY_MISMATCH', 'Classification evaluation differs from frozen Source')
    if verify_checkpoint:
        checkpoint = Path(checkpoint) if checkpoint is not None else safe_file(root, 'model_release/model.safetensors')
        if hashlib.sha256(checkpoint.read_bytes()).hexdigest() != manifest.get('sha256'):
            blocked('SOURCE_IDENTITY_MISMATCH', 'Owner checkpoint differs from exported graph binding')


def tensor_schema(row, code):
    if not isinstance(row,dict) or not isinstance(row.get('name'),str) or not row['name']:
        blocked(code,'Tensor name required')
    shape=row.get('shape')
    if not isinstance(shape,list) or not shape or len(shape)>6 or any(type(n) is not int or n<=0 for n in shape) or math.prod(shape)>MAX_ELEMENTS:
        blocked(code,'Bounded fixed sample shape required; dynamic batch only')
    axes=row.get('axes')
    if not isinstance(axes,list) or len(axes)!=len(shape) or any(not isinstance(a,str) or not a for a in axes) or len(set(axes))!=len(axes): blocked(code,'Explicit axis order required')
    if row.get('encoding') not in ('numeric-tensor','class-index'): blocked(code,'Explicit tensor encoding required')
    if row.get('dtype') not in ('float32','int64','int32','uint8'): blocked(code,'Unsupported tensor dtype')


def validate(c):
    if isinstance(c,dict) and c.get('schemaVersion')=='1.2.0':
        from .tensor_regression_source import validate as validate_regression
        return validate_regression(c)
    if not isinstance(c,dict) or set(c)!={'schemaVersion','model','data','training','runtime'} or c['schemaVersion'] not in SUPPORTED_VERSIONS:
        blocked('MISSING_MODEL_EXPORT','Contract schema mismatch')
    newer = c['schemaVersion']=='1.1.0'
    m,d,t,r=(c[k] for k in ('model','data','training','runtime'))
    if not all(isinstance(x,dict) for x in (m,d,t,r)): blocked('MISSING_DATA_CONTRACT')
    if m.get('format')!=ARCHITECTURE or m.get('frameworkVersion') not in (('2.5.1','2.8.0') if newer else ('2.5.1',)): blocked('MISSING_MODEL_EXPORT','Trusted declarative graph and exact framework required')
    tensor_schema(m.get('input'),'MISSING_MODEL_EXPORT');tensor_schema(m.get('output'),'MISSING_MODEL_EXPORT')
    if m['input']['name']==m['output']['name'] or any(row['name'].startswith('param_') for row in [m['input'],m['output']]): blocked('MISSING_MODEL_EXPORT','Reserved or duplicate graph names')
    if m['input']['dtype']!='float32' or m['output']['dtype']!='float32': blocked('RUNTIME_CAPABILITY_MISMATCH','float32 model backend')
    if m.get('bufferPolicy')!='reject-for-training': blocked('PARAMETER_CONTRACT_MISMATCH','An explicit supported buffer policy is required')
    nodes=m.get('nodes')
    if not isinstance(nodes,list) or not 1<=len(nodes)<=128: blocked('MISSING_MODEL_EXPORT','Bounded graph required')
    paths={}; budget=0
    for node in nodes:
        if not isinstance(node,dict) or set(node)!={'path','operator','attributes'}: blocked('MISSING_MODEL_EXPORT','Graph node schema')
        if not isinstance(node['operator'],str) or node['operator'] not in OPERATORS: blocked('UNSUPPORTED_OPERATOR',str(node['operator']))
        if not isinstance(node['path'],str) or not re.fullmatch(r'[A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)*',node['path']):
            blocked('MISSING_MODEL_EXPORT','Duplicate/noncanonical module path')
        if node['path'] in paths and (not newer or paths[node['path']]!=node):blocked('MISSING_MODEL_EXPORT','Conflicting/repeated module path')
        paths[node['path']]=node
        if not isinstance(node['attributes'],dict): blocked('MISSING_MODEL_EXPORT','Module attributes')
        attrs=node['attributes']
        for value in attrs.values():
            values=value if isinstance(value,list) else [value]
            if len(values)>6 or any(isinstance(v,(int,float)) and (not math.isfinite(v) or abs(v)>16384) for v in values):
                blocked('RUNTIME_CAPABILITY_MISMATCH','Operator attribute limit')
        size=attrs.get('kernel_size',1);size=size if isinstance(size,list) else [size]
        for key in ('in_features','out_features','in_channels','out_channels','num_groups','num_channels','groups'):
            if key in attrs and (type(attrs[key]) is not int or attrs[key]<=0): blocked('MISSING_MODEL_EXPORT','Invalid module dimension')
        if any(type(n) is not int or n<=0 for n in size): blocked('MISSING_MODEL_EXPORT','Invalid kernel dimensions')
        budget+=int(attrs.get('in_features',attrs.get('in_channels',1)))*int(attrs.get('out_features',attrs.get('out_channels',1)))*math.prod(size)
        if budget>MAX_ELEMENTS:blocked('RUNTIME_CAPABILITY_MISMATCH','Model allocation limit')
        # No serialized objects, callable/class paths, expressions or imports.
        if any(not isinstance(v,(int,float,bool,str,list,type(None))) for v in node['attributes'].values()): blocked('MISSING_MODEL_EXPORT')
    recipe = t.get('sourceEvaluation')
    if recipe is not None and (not newer or not isinstance(recipe, dict)
            or recipe.get('recipe') != 'classification-weighted-f1-v1'
            or t.get('fitEvaluationPolicy') != 'main-python-v1'
            or t.get('federatedEvaluationPartition') != 'test'):
        blocked('MISSING_DATA_CONTRACT', 'Unsupported formal classification evaluation')
    if d.get('decoder')!='tensor-npz-v1': blocked('MISSING_DATA_CONTRACT','Only explicit numeric tensor archives supported')
    tensor_schema(d.get('input'),'MISSING_DATA_CONTRACT');tensor_schema(d.get('target'),'MISSING_DATA_CONTRACT')
    if d['target'].get('semantic')!='class-index' or d['target']['dtype']!='int64' or d['target']['shape']!=[1]:
        blocked('MISSING_DATA_CONTRACT','Explicit scalar categorical target required')
    classes=d['target'].get('classes')
    if not isinstance(classes,list) or any(type(x) not in (str,int) for x in classes) or len(classes)<2 or len(set(map(str,classes)))!=len(classes): blocked('MISSING_DATA_CONTRACT','Explicit distinct classes required')
    if d['input']['name']!=m['input']['name']: blocked('MISSING_DATA_CONTRACT','Input binding name mismatch')
    if m['output']['shape']!=[len(classes)]: blocked('MISSING_DATA_CONTRACT','Input/output semantics differ')
    if recipe is not None and (classes != list(range(len(classes))) or recipe.get('classes') != len(classes)):
        blocked('MISSING_DATA_CONTRACT', 'Classification evaluation requires exact ordered class indices')
    sequential=d.get('batching')=={'order':'sequential','dropLast':False} and d.get('split',{}).get('policy')=='explicit-provider-indices'
    source_sampling=newer and d.get('batching',{}).get('order')=='torch-dataloader-v1' and type(d['batching'].get('seed')) is int and d.get('split',{}).get('policy')=='torch-random-split-v1'
    if not sequential and not source_sampling:blocked('MISSING_DATA_CONTRACT','Explicit supported source batching/split required')
    steps=d.get('preprocessing')
    if not isinstance(steps,list): blocked('MISSING_DATA_CONTRACT','Preprocessing declaration required')
    for step in steps:
        if not isinstance(step,dict) or step.get('op') not in ('identity','cast-float32','normalize','standardize','reshape','transpose'):
            blocked('MISSING_DATA_CONTRACT','Unsupported preprocessing')
    if t.get('optimizer') not in (('Adam','AdamW') if newer else ('AdamW',)) or t.get('loss')!='CrossEntropyLoss': blocked('UNSUPPORTED_OPTIMIZER','Backend supports AdamW / mean CrossEntropy')
    for k,limit in [('epochs',100),('batchSize',1024)]:
        if type(t.get(k)) is not int or not 0<t[k]<=limit: blocked('RUNTIME_CAPABILITY_MISMATCH','Training limit')
    lr=t.get('learningRate');p=t.get('optimizerParameters',{})
    if not isinstance(lr,(int,float)) or not math.isfinite(lr) or not 0<lr<=1: blocked('UNSUPPORTED_OPTIMIZER','Learning rate')
    if set(p)!={'weightDecay','epsilon','betas','maxGradientNorm'} or p['betas']!=[0.9,0.999]: blocked('UNSUPPORTED_OPTIMIZER','Explicit optimizer parameters required')
    if any(not isinstance(p[k],(int,float)) or not math.isfinite(p[k]) or p[k]<=0 for k in (('epsilon',) if newer and p.get('maxGradientNorm') is None else ('epsilon','maxGradientNorm'))) or not isinstance(p['weightDecay'],(int,float)) or not math.isfinite(p['weightDecay']) or p['weightDecay']<0:
        blocked('UNSUPPORTED_OPTIMIZER')
    if t.get('optimizer')=='Adam' and p.get('weightDecay')!=0:blocked('UNSUPPORTED_OPTIMIZER','Adam coupled weight decay requires a separate lowering')
    if r.get('provider')!='onnxruntime-training-cpu' or r.get('ortVersion')!='1.19.2' or r.get('artifactSchema')!='1.2.0': blocked('RUNTIME_CAPABILITY_MISMATCH')
    if not isinstance(r.get('requiredCapabilities'),list) or any(not isinstance(x,str) for x in r['requiredCapabilities']): blocked('RUNTIME_CAPABILITY_MISMATCH')
    if set(r.get('requiredCapabilities',[]))!={'local-inference','explicit-parameter-inputs','parameter-roundtrip','full-model-training'}: blocked('RUNTIME_CAPABILITY_MISMATCH')
    if not isinstance(d.get('verificationData'),dict):blocked('MISSING_DATA_CONTRACT','Source-bound verification samples required')
    keys=set(d['verificationData'])
    if keys!={'path','sha256'} and not (newer and keys=={'path','sha256','stage'} and d['verificationData']['stage']=='model-input'):blocked('MISSING_DATA_CONTRACT','Unsupported verification stage')
    if source_sampling:
        split=d['split']
        if ('fitEvaluationPolicy' in t or 'federatedEvaluationPartition' in t) and (t.get('fitEvaluationPolicy')!='main-python-v1' or t.get('federatedEvaluationPartition')!='test'):blocked('MISSING_DATA_CONTRACT','Unattested Main fit/evaluate sampling policy')
        if (split.get('generatorSharing')!='split-and-training' or split.get('evalPartition')!='validation'
            or split.get('seed')!=d['batching']['seed'] or not 0<=split['seed']<2**63
            or any(not isinstance(split.get(k),(int,float)) or not 0<split[k]<1 for k in ('validationFraction','testFraction'))
            or split['validationFraction']+split['testFraction']>=1 or split.get('minimumPartitionSize')!=1):blocked('MISSING_DATA_CONTRACT','Unattested Source sampling semantics')



def build_model(c):
    import torch
    validate(c)
    class Graph(torch.nn.Module):
        def __init__(self):
            super().__init__()
            for node in c['model']['nodes']:
                parent=self;parts=node['path'].split('.')
                for name in parts[:-1]:
                    if name not in parent._modules: parent.add_module(name,torch.nn.Module())
                    parent=parent._modules[name]
                try: module=getattr(torch.nn,node['operator'])(**node['attributes'])
                except (TypeError,ValueError,RuntimeError): blocked('UNSUPPORTED_OPERATOR','Invalid module attributes')
                if parts[-1] not in parent._modules:parent.add_module(parts[-1],module)
        def forward(self,x):
            for node in c['model']['nodes']: x=self.get_submodule(node['path'])(x)
            return x
    return Graph()


def parameter_contract(model):
    rows=[];parameters=dict(model.named_parameters());buffers=dict(model.named_buffers())
    for name,value in model.state_dict().items():
        rows.append({'name':name,'shape':list(value.shape),'dtype':str(value.dtype).removeprefix('torch.'),
            'elements':value.numel(),'kind':'parameter' if name in parameters else 'buffer',
            'trainable':name in parameters and parameters[name].requires_grad,'aggregate':name in parameters and value.dtype.is_floating_point})
    # No buffers or frozen entries can disappear into the float Flower codec.
    if buffers or not rows or any(not r['trainable'] or r['dtype']!='float32' for r in rows):
        blocked('PARAMETER_CONTRACT_MISMATCH','ORT backend requires all-trainable float32 state; buffers/frozen state rejected explicitly')
    specs=[{k:r[k] for k in ('name','shape','dtype','elements')} for r in rows]
    return {'schemaVersion':VERSION,'parameters':rows,'signature':{'tensors':specs,'tensorCount':len(specs),'fingerprint':digest(specs)},'buffers':[], 'codec':'numpy.ndarray','bufferPolicy':'reject-for-training'}


def load_samples(root,c,split="train"):
    import numpy as np
    desc=c['data']['verificationData'];path=safe_file(root,desc['path']);raw=path.read_bytes()
    if hashlib.sha256(raw).hexdigest()!=desc['sha256']: blocked('SOURCE_IDENTITY_MISMATCH','Verification samples hash')
    import zipfile
    with zipfile.ZipFile(path) as z:
        if sum(x.file_size for x in z.infolist())>64*1024*1024: blocked('MISSING_DATA_CONTRACT','Oversized sample archive')
    with np.load(path,allow_pickle=False) as z:
        if set(z.files)!={'inputs','targets'}: blocked('MISSING_DATA_CONTRACT','Tensor archive keys')
        x=z['inputs'].copy();y=z['targets'].copy()
    d=c['data']
    if str(x.dtype)!=('float32' if desc.get('stage')=='model-input' else d['input']['dtype']) or str(y.dtype)!=('float32' if c['schemaVersion']=='1.2.0' else 'int64') or (list(y.shape[1:])!=d['target']['shape'] if c['schemaVersion']=='1.2.0' else y.ndim!=1) or len(x)!=len(y) or not 1<=len(y)<=1024:
        blocked('MISSING_DATA_CONTRACT','Tensor dtype/sample count')
    sample_shape = c['model']['input']['shape'] if desc.get('stage') == 'model-input' else d['input']['shape']
    if list(x.shape[1:]) != sample_shape:
        blocked('MISSING_DATA_CONTRACT', 'Verification sample shape differs from declared input axes')
    for step in ([] if desc.get('stage')=='model-input' else d['preprocessing']):
        op=step['op']
        if op=='cast-float32':x=x.astype(np.float32)
        elif op in ('normalize','standardize'):
            a=np.asarray(step.get('offset',0.),dtype=np.float32);b=np.asarray(step.get('scale',1.),dtype=np.float32)
            if not np.isfinite(a).all() or not np.isfinite(b).all() or (b<=0).any(): blocked('MISSING_DATA_CONTRACT','Normalization constants')
            if step.get('mode')=='per-sample':
                eps=step.get('epsilon')
                if not isinstance(eps,(int,float)) or not math.isfinite(eps) or eps<=0: blocked('MISSING_DATA_CONTRACT','Standardization epsilon')
                axes=tuple(range(1,x.ndim));a=x.mean(axis=axes,keepdims=True);b=np.maximum(x.std(axis=axes,keepdims=True),eps)
            elif a.ndim or b.ndim: blocked('MISSING_DATA_CONTRACT','Version1 supports scalar affine constants')
            x=(x-a)/b
        elif op=='reshape':
            try:x=x.reshape(len(x),*step['shape'])
            except (ValueError,KeyError):blocked('MISSING_DATA_CONTRACT','Reshape')
        elif op=='transpose':
            try:x=x.transpose([0]+[a+1 for a in step['axes']])
            except (ValueError,KeyError,TypeError):blocked('MISSING_DATA_CONTRACT','Transpose')
    if list(x.shape[1:])!=c['model']['input']['shape'] or x.dtype!=np.float32 or not np.isfinite(x).all() or not np.isfinite(y).all() or (c['schemaVersion']!='1.2.0' and ((y<0).any() or (y>=len(d['target'].get('classes',[]))).any())): blocked('MISSING_DATA_CONTRACT','Prepared tensor/label semantics')
    partitions=d.get('verificationSplit',d['split'])
    train,ev=partitions.get('trainIndices'),partitions.get('evalIndices')
    if not isinstance(train,list) or not isinstance(ev,list) or not train or not ev or any(type(i) is not int or not 0<=i<len(y) for i in train+ev) or len(set(train+ev))!=len(train+ev):
        blocked('MISSING_DATA_CONTRACT','Explicit disjoint train/eval indices required')
    selected=train if split=='train' else ev
    return np.ascontiguousarray(x[selected]),np.ascontiguousarray(y[selected])


def prepare(source_dir,checkpoint):
    import torch
    from safetensors.torch import load_file
    from .device_model_adapter import PreparedDeviceModel
    import onnxruntime as ort
    if ort.__version__!='1.19.2':blocked('RUNTIME_CAPABILITY_MISMATCH','Trusted ORT version')
    if torch.__version__.split('+')[0]!='2.5.1':blocked('RUNTIME_CAPABILITY_MISMATCH','Trusted framework version')
    root=Path(source_dir).parent;c=load_declaration(root)
    manifest_path=root/'model_release/manifest.json'
    if manifest_path.is_file():
        manifest=json.loads(manifest_path.read_text())
        validate_owner_export(root,manifest,c,checkpoint=checkpoint)
        if c['schemaVersion']=='1.2.0':
            from .tensor_regression_source import validate_source
            validate_source(root,manifest)
    if c is None:blocked('MISSING_MODEL_EXPORT')
    model=build_model(c);contract=parameter_contract(model)
    try: weights=load_file(str(checkpoint),device='cpu')
    except Exception: blocked('PARAMETER_CONTRACT_MISMATCH','Invalid safetensors checkpoint')
    expected=contract['signature']['tensors']
    if set(weights)!=set(model.state_dict()):blocked('PARAMETER_CONTRACT_MISMATCH','Checkpoint names')
    for row in expected:
        value=weights[row['name']]
        if list(value.shape)!=row['shape'] or str(value.dtype).removeprefix('torch.')!=row['dtype'] or not torch.isfinite(value).all():blocked('PARAMETER_CONTRACT_MISMATCH')
    model.load_state_dict(weights,strict=True);x,y=load_samples(root,c)
    model.eval()
    try:
        with torch.no_grad():out=model(torch.from_numpy(x))
    except (RuntimeError,ValueError,TypeError): blocked('MISSING_MODEL_EXPORT','Declared graph cannot execute input contract')
    if list(out.shape)!=[len(x),*c['model']['output']['shape']] or not torch.isfinite(out).all():blocked('MISSING_MODEL_EXPORT','Graph output differs from declaration')
    x,y=x[:c['training']['batchSize']],y[:c['training']['batchSize']]
    result=PreparedDeviceModel(model,torch.from_numpy(x),weights,expected,contract['signature']['fingerprint'],c['model']['input']['name'],c['model']['output']['name'],lambda m,x:m(x))
    result.verification_targets=y;result.conversion_contract=c
    return result


def validate_model_identity(manifest):
    if not isinstance(manifest.get('runtimeProfile'),dict) or not manifest['runtimeProfile'].get('name'): blocked('SOURCE_IDENTITY_MISMATCH','Runtime Profile missing')
    if manifest.get('frameworkVersion') not in ('2.5.1','2.8.0') or (manifest.get('frameworkVersion')=='2.8.0' and manifest.get('androidDefinition',{}).get('schemaVersion') not in ('1.1.0','1.2.0')):blocked('RUNTIME_CAPABILITY_MISMATCH','Source framework version required')
    if manifest.get('framework')!='pytorch' or manifest.get('architecture')!=ARCHITECTURE:
        blocked('MISSING_MODEL_EXPORT','Published manifest must explicitly identify the declarative graph; arbitrary Python entrypoints are not executed')


def contracts_for(project,release):
    c=load_declaration(project)
    if c is None:blocked('MISSING_MODEL_EXPORT')
    identity=release['modelManifest']['parameterSignature'];t=c['training'];d=c['data'];p=t['optimizerParameters']
    return {'parameter':{'contractId':'generic-ordered-parameters-v1','signatureFingerprint':identity['fingerprint'],'tensors':identity['tensors'],'transport':'explicit','framework':'pytorch','architectureId':ARCHITECTURE,'bufferPolicy':c['model']['bufferPolicy']},
        'data':{'contractId':'declarative-tensor-v1','catalog':{'label':{'classes':d['target'].get('classes',[])}},'descriptor':d},
        'preprocessing':{'protocolId':'declarative-tensor-v1','version':VERSION,'steps':d['preprocessing'] or [{'op':'identity'}]},
        'training':{'contractId':'declarative-training-v1','conversionSchemaVersion':c['schemaVersion'],**t,'taskConfiguration':{'local_training':{'learning_rate':t['learningRate']}},'fitInsProtocol':{'fields':dict.fromkeys(['batch_size','local_epochs','num_rounds'],'int'),'taskOptimizerParameters':{'weight_decay':p['weightDecay']}}},
        'runtimeRequirements':{'requiredCapabilities':c['runtime']['requiredCapabilities'],'deviceVerification':'unverified',**({'androidApplicationAbi':{'id':'fedops.android.manifest-ort-training','minimumVersion':'3.0.0' if c['schemaVersion']=='1.2.0' else '2.1.0','verification':'requires-independent-review-and-device-evidence'}} if c['schemaVersion'] in ('1.1.0','1.2.0') else {}),'targetSelection':'pending-review','conversionContractDigest':digest(c)}}


def validate_contracts(project,release,contracts):
    if contracts!=contracts_for(project,release):blocked('SOURCE_IDENTITY_MISMATCH','Contract changed')


def backend_configuration():
    names=['android_conversion_contract.py','device_conversion_generic.py','server_training.py','android_conversion_sandbox.py','android_source_worker.py','android_source_jobs.py','android_source_snapshot.py','authorized_source_declaration.py','verified_prepared_source.py','source_semantic_binding.py','semantic_job_authorization.py','semantic_container_job.py','prepared_source_mapping.py','prepared_runtime_contract.py','trusted_data_evidence.py','semantic_signing_role.py','source_declaration_signing.py','source_declaration_signing_service.py','device_conversion_orchestrator.py','device_onnx_utils.py','main_python_device_provider.py','tensor_regression_source.py','evaluation_contract.py','formal_training_profile.py','android_source.py','device_conversion_bundle.py']
    return {'converter':PROVIDER,'version':VERSION,'bindingPolicy':'exact-converter-source-v1','sourceHashes':{n:hashlib.sha256((Path(__file__).parent/n).read_bytes()).hexdigest() for n in names}}


def conversion_input(source, manifest, declaration):
    validate_model_identity(manifest)
    if not isinstance(manifest.get('runtimeProfile'),dict) or not manifest['runtimeProfile'].get('name'):
        blocked('SOURCE_IDENTITY_MISMATCH','Trusted Source Runtime Profile required')
    return {'schemaVersion':declaration['schemaVersion'],'source':{**{k:source[k] for k in ('taskId','releaseId','revision','modelVersionId','checkpointSha256','sourceIdentityDigest','sourceInventoryDigest','parameterSignatureFingerprint')},
        'runtimeProfile':manifest['runtimeProfile'],'framework':'pytorch','frameworkVersion':declaration['model']['frameworkVersion'],
        'modelDefinition':'declarative-graph','modelDefinitionSha256':digest(declaration['model'])},**declaration}
