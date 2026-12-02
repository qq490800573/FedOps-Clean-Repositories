"""Main Python/1 immutable Source adapter for the existing Generic converter.

No Task imports run in the API. Model construction is AST allow-listed in the
network-disabled conversion worker; Source and checkpoints are never rewritten.
"""
import ast
import hashlib
import json
from pathlib import Path
from types import SimpleNamespace
from .device_contract_snapshot import digest
from .android_conversion_contract import blocked, parameter_contract

PROVIDER='fedops.pytorch.main-python.v1'
VERSION='1.0.0'
ARCHITECTURE='federated_task.local_training.model:build_model'
EVIDENCE=('federated_task/local_training/model.py','federated_task/local_training/data_preparation.py',
          'federated_task/local_training/training.py','federated_task/conf/config.yaml',
          'federated_task/runtime/execution_contract.py','model_release/manifest.json','uv.lock')
def contract_evidence_files(project):
    """Inventory Published Source evidence; defer semantic resolution to declare_contracts.

    Do not conflate an absent *derived* Android contract with a missing
    immutable Source file. The coordinator hashes the returned Source paths.
    """
    root = Path(project).resolve(strict=True)
    optional = 'federated_task/runtime/execution_contract.py'
    names = []
    for name in EVIDENCE:
        candidate = root / name
        if name == optional and not candidate.exists() and not candidate.is_symlink():
            continue
        cursor = root
        for component in Path(name).parts:
            cursor = cursor / component
            if cursor.is_symlink():
                blocked('SOURCE_IDENTITY_MISMATCH', 'Published Source evidence symlink')
        if not candidate.is_file():
            blocked('MISSING_DATA_CONTRACT', 'Required Published Source evidence missing')
        names.append(name)
    return tuple(names)

SAFE_BUILTINS={'int':int,'float':float,'str':str,'len':len,'range':range,'super':super,
 'isinstance':isinstance,'tuple':tuple,'list':list,'dict':dict,'max':max,'min':min,
 'enumerate':enumerate,'zip':zip,'any':any,'all':all,'bool':bool,'ValueError':ValueError,
 'TypeError':TypeError,'RuntimeError':RuntimeError,'object':object,'__build_class__':__build_class__}

def config(root):
    """Resolve execution semantics from Source without writing Published files."""
    import yaml
    from .owner_source_export import training_declaration

    root = Path(root)
    value = yaml.safe_load(
        (root / 'federated_task/conf/config.yaml').read_text()
    )

    if not isinstance(value, dict) or not isinstance(value.get('model'), dict):
        blocked('MISSING_DATA_CONTRACT', 'Published configuration missing')

    width = value['model'].get('output_size')
    if type(width) is not int or not 0 < width <= 65536:
        blocked('MISSING_DATA_CONTRACT', 'Invalid Source output width')

    # Preserve and validate any explicit Source contract.
    # Only a genuinely absent contract enters automatic resolution.
    if 'execution_contract' not in value:
        training_path = root / 'federated_task/local_training/training.py'

        if not training_path.is_file() or training_path.is_symlink():
            blocked('MISSING_DATA_CONTRACT', 'Published training Source unavailable')

        # Existing AST-based Source extractor: no Task imports or training.
        training = training_declaration(training_path, value)
        loss = training.get('loss')

        if loss == 'MSELoss':
            kind = 'regression'
            declared_loss = 'MSE'
            semantic = 'continuous'
        elif loss == 'CrossEntropyLoss':
            kind = 'classification'
            declared_loss = 'CrossEntropy'
            semantic = 'logits'
        else:
            blocked(
                'UNSUPPORTED_OPTIMIZER',
                'Source loss cannot establish supported execution semantics'
            )

        derived = {
            'version': 'maincompat-python/1',
            'training_type': kind,
            'loss': declared_loss,
            'output': {
                'semantic': semantic,
                'dtype': 'float32',
                'width': width
            }
        }

        # Memory-only derivation. Never write config.yaml or Registry bytes.
        value = {**value, 'execution_contract': derived}

    c = value.get('execution_contract')

    if not isinstance(c, dict):
        blocked('MISSING_DATA_CONTRACT', 'Execution contract must be an object')

    regression = c.get('training_type') == 'regression'

    if (
        c.get('version') != 'maincompat-python/1'
        or c.get('training_type') not in (
            'classification', 'sequence-classification', 'regression'
        )
    ):
        blocked('MISSING_DATA_CONTRACT', 'Unsupported Main execution contract')

    if (
        c.get('loss') != ('MSE' if regression else 'CrossEntropy')
        or c.get('output') != {
            'semantic': 'continuous' if regression else 'logits',
            'dtype': 'float32',
            'width': width
        }
    ):
        blocked('MISSING_DATA_CONTRACT', 'Loss and output semantics mismatch')

    return value

def model_namespace(path):
 """Compile a bounded model construction language, never import arbitrary Task code."""
 from .android_conversion_contract import OPERATORS
 tree=ast.parse(Path(path).read_text());tree.body=[n for n in tree.body if not(isinstance(n,ast.FunctionDef) and n.name in ('run_model','validate_model_output'))];defined={n.name for n in ast.walk(tree) if isinstance(n,(ast.ClassDef,ast.FunctionDef))}
 imports={'torch','torch.nn','torch.nn.functional','typing','collections.abc','__future__'}
 allowed_torch={'flatten','relu','mean','squeeze','unsqueeze','cat','reshape','zeros','ones','Tensor'}
 def name(n):return n.id if isinstance(n,ast.Name) else name(n.value)+'.'+n.attr if isinstance(n,ast.Attribute) else ''
 for n in ast.walk(tree):
  if isinstance(n,(ast.Import,ast.ImportFrom)):
   modules=[a.name for a in n.names] if isinstance(n,ast.Import) else [n.module]
   if any(m not in imports for m in modules):blocked('UNSUPPORTED_OPERATOR','Model import outside allow-list')
  if isinstance(n,ast.Attribute) and n.attr.startswith('__') and not(n.attr=='__init__' and isinstance(n.value,ast.Call) and name(n.value.func)=='super'):
   blocked('UNSUPPORTED_OPERATOR','Model introspection is not permitted')
  if isinstance(n,(ast.Global,ast.Nonlocal,ast.With,ast.AsyncFunctionDef,ast.Lambda)):
   blocked('UNSUPPORTED_OPERATOR','Unsupported model construction statement')
  if isinstance(n,ast.Call):
   target=name(n.func);last=n.func.attr if isinstance(n.func,ast.Attribute) else ''
   safe=target in defined or target in SAFE_BUILTINS or target.startswith('self.') or target in {'functional.relu','functional.gelu','functional.adaptive_avg_pool1d'}
   safe|=target.startswith('nn.') and target.split('.')[1] in {*OPERATORS,'Sequential','Module','init'}
   safe|=target.startswith('torch.') and target.split('.')[1] in allowed_torch
   safe|=last in {'get','items','values','keys','removeprefix','flatten','squeeze','unsqueeze','reshape','view','size','mean','contiguous','float','to','__init__'}
   if not safe:blocked('UNSUPPORTED_OPERATOR','Unsupported model call '+target)
 def importer(module,globals=None,locals=None,fromlist=(),level=0):
  if level or module not in imports | {'torch.jit'}:raise ImportError('MODEL_IMPORT_REJECTED:'+str(module))
  return __import__(module,globals,locals,fromlist,level)
 scope={'__name__':'fedops_device_model','__builtins__':{**SAFE_BUILTINS,'__import__':importer}}
 exec(compile(tree,str(path),'exec'),scope);return scope

def input_shape(root):
 """Read the formal Task probe with a shape-only Torch proxy; no data files/Task imports."""
 tree=ast.parse((Path(root)/'federated_task/local_training/data_preparation.py').read_text())
 fn=next((n for n in tree.body if isinstance(n,ast.FunctionDef) and n.name=='build_contract_probe'),None)
 if fn is None:blocked('MISSING_DATA_CONTRACT','build_contract_probe is required')
 if sum(1 for _ in ast.walk(fn))>1000:blocked('MISSING_DATA_CONTRACT','Probe exceeds static bound')
 for n in ast.walk(fn):
  if isinstance(n,(ast.For,ast.While,ast.With,ast.Try,ast.Import,ast.ImportFrom,ast.ListComp,ast.SetComp,ast.DictComp,ast.GeneratorExp,ast.Lambda,ast.Pow)):
   blocked('MISSING_DATA_CONTRACT','Input probe must be a bounded shape declaration')
  if isinstance(n,ast.Call):
   if not(isinstance(n.func,ast.Attribute) and isinstance(n.func.value,ast.Name) and n.func.value.id=='torch' and n.func.attr in {'zeros','ones','empty'}) and not(isinstance(n.func,ast.Name) and n.func.id in {'int','ValueError'}):
    blocked('MISSING_DATA_CONTRACT','Input probe requires unsupported source evaluation')
  if isinstance(n,ast.Attribute) and n.attr.startswith('__'):blocked('MISSING_DATA_CONTRACT')
 def tensor(*shape,**kw):
  if len(shape)==1 and isinstance(shape[0],(list,tuple)):shape=tuple(shape[0])
  if not 1<=len(shape)<=6 or any(type(x)is not int or x<=0 for x in shape) or __import__('math').prod(shape)>16_000_000:blocked('MISSING_DATA_CONTRACT','Bounded model input required')
  return tuple(shape)
 scope={'torch':SimpleNamespace(zeros=tensor,ones=tensor,empty=tensor,float32='float32'),'__builtins__':{'int':int,'ValueError':ValueError}}
 for n in tree.body:
  if isinstance(n,ast.Assign):
   try:v=ast.literal_eval(n.value)
   except (ValueError,TypeError):continue
   for key in n.targets:
    if isinstance(key,ast.Name):scope[key.id]=v
 fn=__import__('copy').deepcopy(fn);fn.returns=None
 for a in [*fn.args.args,*fn.args.kwonlyargs]:a.annotation=None
 exec(compile(ast.fix_missing_locations(ast.Module(body=[fn],type_ignores=[])),'<source-input-contract>','exec'),scope)
 shape=scope['build_contract_probe'](batch_size=2)
 if not isinstance(shape,tuple) or shape[0]!=2:blocked('MISSING_DATA_CONTRACT','Probe must preserve explicit batch')
 return list(shape[1:])

def validate_model_identity(m):
 if m.get('architecture')!=ARCHITECTURE or m.get('framework')!='pytorch' or m.get('format')!='safetensors' or m.get('status')!='ready':blocked('MISSING_MODEL_EXPORT','Unsupported Main model descriptor')

def validate_raw_mapping(value, descriptor):
    """The bounded P1 consumer grammar; validates declarations, not source parity."""
    import math
    def require(ok, message):
        if not ok: blocked('MISSING_DATA_CONTRACT', 'RAW_MAPPING:'+message)
    def fields(obj, names):
        require(type(obj) is dict and set(obj)==set(names.split()), 'FIELDS')
    def text(v):
        require(type(v) is str and 0<len(v)<=1024 and v.strip() and all(32<=ord(c)<65536 and not 0xd800<=ord(c)<=0xdfff and ord(c) not in (0x2028,0x2029) for c in v), 'TEXT')
    def number(v):
        require(type(v) in (int,float) and abs(v)<=1e9 and math.isfinite(v), 'NUMBER')
        # Stable decimal spelling across Python, JS and Gson for the v1 digest.
        if v==int(v): return int(v)
        require(abs(v)>=0.0001 and round(v,9)==v, 'WIRE_DECIMAL_UNSUPPORTED')
        return v
    def steps(items):
        require(type(items) is list and len(items)<=32, 'OPERATORS')
        for step in items:
            require(type(step) is dict and step.get('operation') in ('identity','float32','add','subtract','multiply','divide','require-min','require-max'), 'OPERATOR')
            op=step['operation']; fields(step,'operation' if op in ('identity','float32') else 'operation argument')
            if 'argument' in step:
                step['argument']=number(step['argument']); require(op!='divide' or step['argument']!=0,'DIVIDE_ZERO')
    def column(c):
        fields(c,'column trim lowercase categories operators aliases strictMinimum' if extended else 'column trim lowercase categories operators');text(c['column'])
        if extended:
            a=c['aliases'];require(type(a) is list and 1<=len(a)<=32,'ALIASES')
            for n in a:text(n)
            require(a[0]==c['column'] and len(set(a))==len(a),'ALIAS_ORDER')
            if c['strictMinimum'] is not None:c['strictMinimum']=number(c['strictMinimum'])
        require(type(c['trim']) is bool and type(c['lowercase']) is bool,'COLUMN_FLAGS')
        if c['categories'] is not None:
            require(type(c['categories']) is dict and 0<len(c['categories'])<=1024,'CATEGORIES')
            for k,v in c['categories'].items():
                text(k);require(not c['trim'] or k==k.strip(),'CATEGORY_TRIM');require(not c['lowercase'] or k==k.lower(),'CATEGORY_CASE');c['categories'][k]=number(v)
        steps(c['operators'])
    fields(value,'protocol decoder modelInput target mapping')
    require(value['protocol']=='fedops.raw-source-declaration.v1' and value['decoder'] in ('csv','idx-pair'),'PROTOCOL_DECODER')
    require(value['modelInput']==descriptor['input'] and value['target']==descriptor['target'],'TENSOR_BINDING')
    fields(value['modelInput'],'shape dtype'); fields(value['target'],'shape dtype semantic')
    shape=value['modelInput']['shape']; target=value['target']; regression=target['semantic']=='continuous'
    require(type(shape) is list and 1<=len(shape)<=6 and all(type(x)is int and x>0 for x in shape) and math.prod(shape)<=65536 and value['modelInput']['dtype']=='float32','INPUT_SHAPE')
    require((regression and target=={'shape':[1],'dtype':'float32','semantic':'continuous'}) or target=={'shape':[],'dtype':'int64','semantic':'class-index'},'TARGET')
    mapping=value['mapping']; require(type(mapping)is dict and mapping.get('profile') in ('fedops.raw-local-diagnostic.v1','fedops.raw-local-diagnostic.v2'),'PROFILE')
    extended=mapping['profile']=='fedops.raw-local-diagnostic.v2'
    require(not extended or value['decoder']=='csv','V2_CSV_ONLY')
    split=mapping.get('split')
    if type(split) is dict and 'epochOrder' in split:
        fields(split,'policy seed validationFraction testFraction epochOrder')
        require(split['epochOrder']=='torch-dataloader-shared-generator-v1','EPOCH_ORDER')
    else: fields(split,'policy seed validationFraction testFraction')
    require(split['policy']=='torch-random-split-v1' and type(split['seed'])is int and -(2**31)<=split['seed']<2**31,'SPLIT_POLICY_SEED')
    for k in ('validationFraction','testFraction'): split[k]=number(split[k])
    require(0<split['validationFraction'] and 0<split['testFraction'] and split['validationFraction']+split['testFraction']<1,'SPLIT_FRACTIONS')
    if value['decoder']=='csv':
        fields(mapping,'profile split features targetColumn minimumRows' if extended else 'profile split features targetColumn')
        if extended:require(type(mapping['minimumRows']) is int and 3<=mapping['minimumRows']<=100000,'MINIMUM_ROWS')
        features=mapping['features'];require(type(features)is list and len(features)==math.prod(shape),'FEATURE_WIDTH')
        for c in features+[mapping['targetColumn']]:column(c)
        names=[n for c in features+[mapping['targetColumn']] for n in (c['aliases'] if extended else [c['column']])];require(len(set(names))==len(names),'DUPLICATE_COLUMNS')
    else:
        fields(mapping,'profile split idxInputEntry idxTargetEntry pixelOperators layout');require(not regression,'IDX_CLASSIFICATION_ONLY')
        for k in ('idxInputEntry','idxTargetEntry'):
            s=mapping[k];text(s);require(not s.startswith('/') and '\\' not in s and all(p not in ('','.','..') for p in s.split('/')),'IDX_ENTRY')
        require(mapping['idxInputEntry']!=mapping['idxTargetEntry'],'IDX_PAIR')
        require(mapping['layout'] in ('identity','prepend-single-channel'),'IDX_LAYOUT')
        require(mapping['layout']!='prepend-single-channel' or shape[0]==1,'IDX_CHANNEL');steps(mapping['pixelOperators'])
    return value


def raw_source_declaration(raw, expected_sha, descriptor):
    """Read an optional literal Source declaration, never execute Task code.

    Evidence only: an explicit declaration is not proof of preprocessing parity.
    The caller must obtain expected_sha from verified Published Source evidence.
    """
    if len(raw)>1024*1024 or hashlib.sha256(raw).hexdigest()!=expected_sha:
        blocked('SOURCE_IDENTITY_MISMATCH','Raw mapping Source bytes differ')
    try: tree=ast.parse(raw.decode('utf-8'))
    except (SyntaxError,UnicodeError): blocked('MISSING_DATA_CONTRACT','Invalid data Source')
    name='FEDOPS_RAW_DATA_CONTRACT'
    values=[]
    for node in tree.body:
        if isinstance(node,ast.Assign) and any(isinstance(t,ast.Name) and t.id==name for t in node.targets):
            if len(node.targets)!=1:blocked('MISSING_DATA_CONTRACT','Ambiguous raw declaration')
            values.append(node.value)
        elif isinstance(node,ast.AnnAssign) and isinstance(node.target,ast.Name) and node.target.id==name:
            values.append(node.value)
    if not values:return None
    if len(values)!=1 or values[0] is None:blocked('MISSING_DATA_CONTRACT','Ambiguous raw declaration')
    for node in ast.walk(values[0]):
        if isinstance(node,ast.Dict):
            keys=[k.value for k in node.keys if isinstance(k,ast.Constant) and type(k.value) is str]
            if len(keys)!=len(node.keys) or len(keys)!=len(set(keys)):
                blocked('MISSING_DATA_CONTRACT','Duplicate or non-string raw declaration keys')
    try: value=ast.literal_eval(values[0])
    except (ValueError,TypeError,SyntaxError,RecursionError):blocked('MISSING_DATA_CONTRACT','Raw declaration must be literal')
    value=validate_raw_mapping(value, descriptor)
    try: encoded=json.dumps(value,allow_nan=False,sort_keys=True,separators=(',',':')).encode('utf-8')
    except (ValueError,TypeError):blocked('MISSING_DATA_CONTRACT','Non-JSON raw declaration')
    if len(encoded)>65536:blocked('MISSING_DATA_CONTRACT','Oversized raw declaration')
    return {'sourceDataContractSha256':expected_sha,'declaration':value,
            'declarationDigest':digest(value),'status':'PARITY_UNVERIFIED'}


def contracts_for(project,release):
 from .owner_source_export import training_declaration
 cfg=config(project);shape=input_shape(project);m=json.loads((Path(project)/'model_release/manifest.json').read_text());validate_model_identity(m)
 training=training_declaration(Path(project)/'federated_task/local_training/training.py',cfg)
 expected='MSELoss' if cfg['execution_contract']['loss']=='MSE' else 'CrossEntropyLoss'
 if training['loss']!=expected:blocked('MISSING_DATA_CONTRACT','Python execution loss differs from source train_model')
 regression=expected=='MSELoss';width=cfg['execution_contract']['output']['width'];sig=m['parameterSignature']
 if regression:
  tree=ast.parse((Path(project)/EVIDENCE[2]).read_text())
  fn=next(n for n in tree.body if isinstance(n,ast.FunctionDef) and n.name=='train_model')
  # Mean MSE must not silently change Python broadcasting semantics.
  reshapes=[n for n in ast.walk(fn) if isinstance(n,ast.Call) and isinstance(n.func,ast.Attribute) and n.func.attr in ('reshape','view')]
  explicit=False
  for n in reshapes:
   try:explicit |= [ast.literal_eval(a) for a in n.args]==[-1,width]
   except (ValueError,TypeError):pass
  if not explicit:blocked('MISSING_DATA_CONTRACT','MSE target shape must explicitly match output; broadcasting is unsupported')
 result = {'parameter':{'contractId':'generic-ordered-parameters-v1','signatureFingerprint':sig['fingerprint'],'tensors':sig['tensors'],'transport':'explicit','framework':'pytorch','architectureId':ARCHITECTURE,'bufferPolicy':'reject-for-training'},
 'data':{'contractId':'main-python-model-tensor-v1','catalog':{'label':{'classes':[] if regression else list(range(width))}},'descriptor':{'input':{'shape':shape,'dtype':'float32'},'target':{'shape':[width] if regression else [],'dtype':'float32' if regression else 'int64','semantic':'continuous' if regression else 'class-index'}},'sourceContractSha256':hashlib.sha256((Path(project)/EVIDENCE[1]).read_bytes()).hexdigest()},
 'preprocessing':{'protocolId':'main-python-model-tensor-v1','steps':[{'operation':'identity'}],'contractId':'model-input-tensor-v1','version':'1.0.0','inputShape':shape,'inputDtype':'float32','sourceDataContractSha256':hashlib.sha256((Path(project)/EVIDENCE[1]).read_bytes()).hexdigest(),'providerRequirement':'source-compatible-preprocessed-tensor-batch'},
 'training':{'contractId':'declarative-training-v1','conversionSchemaVersion':'1.2.0',**training,'taskConfiguration':{'local_training':cfg['local_training']},'fitInsProtocol':{'origin':'server-campaign-fit-ins','fields':dict.fromkeys(['batch_size','local_epochs','num_rounds'],'int'),'taskOptimizerParameters':{'weight_decay':training['optimizerParameters']['weightDecay']}}},
 'runtimeRequirements':{'requiredCapabilities':['local-inference','explicit-parameter-inputs','parameter-roundtrip','full-model-training'],'deviceVerification':'unverified','targetSelection':'pending-review','pythonExecutionContract':cfg['execution_contract'],'androidApplicationAbi':{'id':'fedops.android.manifest-ort-training','minimumVersion':'2.2.0' if regression else '2.1.0','verification':'requires-device-evidence'}}}
 raw=(Path(project)/EVIDENCE[1]).read_bytes()
 evidence=raw_source_declaration(raw,result['data']['sourceContractSha256'],result['data']['descriptor'])
 if evidence is not None:result['data']['rawSourceDeclaration']=evidence
 return result

def validate_contracts(project,release,contracts):
 if contracts!=contracts_for(project,release):blocked('SOURCE_IDENTITY_MISMATCH','Derived contract changed')

def prepare(source_dir,checkpoint):
 import torch,numpy as np
 from safetensors.torch import load_file
 from .device_model_adapter import PreparedDeviceModel
 root=Path(source_dir).parent;cfg=config(root);m=json.loads((root/'model_release/manifest.json').read_text());validate_model_identity(m)
 if hashlib.sha256(Path(checkpoint).read_bytes()).hexdigest()!=m['sha256']:blocked('SOURCE_IDENTITY_MISMATCH','Checkpoint digest differs')
 namespace=model_namespace(root/EVIDENCE[0]);model=namespace['build_model'](cfg['model']).cpu().eval();contract=parameter_contract(model);signature=contract['signature']
 if any(signature[k]!=m['parameterSignature'].get(k) for k in ('tensors','tensorCount','fingerprint')):blocked('PARAMETER_CONTRACT_MISMATCH','Source model parameter names/order/shape differ')
 weights=load_file(str(checkpoint),device='cpu');model.load_state_dict(weights,strict=True)
 if any(not torch.isfinite(x).all() for x in weights.values()):blocked('PARAMETER_CONTRACT_MISMATCH','Nonfinite checkpoint')
 shape=input_shape(root);g=torch.Generator().manual_seed(1701);probe=torch.randn(2,*shape,generator=g)*0.25
 with torch.no_grad():out=model(probe)
 width=cfg['execution_contract']['output']['width']
 if list(out.shape)!=[2,width] or not torch.isfinite(out).all():blocked('MISSING_MODEL_EXPORT','Declared output differs from real Source model')
 result=PreparedDeviceModel(model,probe,weights,signature['tensors'],signature['fingerprint'],'input','output',lambda net,x:net(x))
 result.verification_targets=np.full((2,width),0.25,dtype=np.float32) if cfg['execution_contract']['loss']=='MSE' else np.arange(2,dtype=np.int64)%width
 result.conversion_contract={'schemaVersion':'1.2.0','modelInputShape':shape,'probeProvenance':'synthetic-compatibility-only-not-training-data'}
 return result


def raw_source_evidence_for_conversion(project, contracts):
    """Carry immutable Source evidence, never promote it to verified capability."""
    data = contracts['data']
    root = Path(project).resolve(strict=True)
    source = (root / EVIDENCE[1]).resolve(strict=True)
    if not source.is_relative_to(root) or not source.is_file():
        blocked('SOURCE_IDENTITY_MISMATCH', 'Raw declaration Source outside snapshot')
    raw = source.read_bytes()
    evidence = raw_source_declaration(raw, data['sourceContractSha256'], data['descriptor'])
    if evidence != data.get('rawSourceDeclaration'):
        blocked('SOURCE_IDENTITY_MISMATCH', 'Raw declaration evidence changed')
    return evidence


def device_declaration(project, contracts, *, require_evaluation=False):
 """Derived model-input contract: no assertion of raw-data preprocessing equivalence.

 Explicitly pre-FL only. Source sampling/normalisation is not guessed from Task names.
 """
 cfg=config(project);shape=contracts['data']['descriptor']['input']['shape']
 target=contracts['data']['descriptor']['target'];width=cfg['execution_contract']['output']['width']
 declaration = {'schemaVersion':'1.2.0','scope':'pre-fl-compatibility',
  'model':{'format':'fedops.main-python-derived:v1','input':{'name':'input','shape':shape,'dtype':'float32'},
           'output':{'name':'output','shape':[width],'dtype':'float32'}},
  'data':{'input':{'name':'input','shape':shape,'dtype':'float32'},
          'target':{**target,'name':'target','classes':contracts['data']['catalog']['label']['classes']},
          'preprocessing':[{'op':'identity'}],'batching':{'order':'sequential','dropLast':False},
          'providerRequirement':'source-compatible-preprocessed-tensor-batch',
          'sourceDataContractSha256':contracts['data']['sourceContractSha256']},
  'training':{k:v for k,v in contracts['training'].items() if k!='taskConfiguration'},
  'runtime':{'ortVersion':'1.19.2','artifactSchema':'1.2.0','scope':'pre-fl-compatibility'}}
 evidence = raw_source_evidence_for_conversion(project, contracts)
 if evidence is not None:
  declaration['data']['rawSourceDeclaration'] = evidence
 # The worker has verified the immutable Source inventory. Bind supported
 # evaluation semantics into the existing hash-covered declaration. Unknown
 # recipes retain the old inference declaration. Training profiles must
 # not emit regression artifacts that the Android evaluator cannot consume.
 from .formal_training_profile import resolve_source_evaluation, source_hashes
 name=EVIDENCE[2];root=Path(project).resolve(strict=True)
 before=source_hashes(root,(name,))[name];raw=(root/name).read_bytes()
 if hashlib.sha256(raw).hexdigest()!=before:
  blocked('SOURCE_IDENTITY_MISMATCH','Evaluation Source changed')
 try:
  recipe=resolve_source_evaluation(raw,[width],contracts['training']['loss'])
 except ValueError as error:
  if not str(error).startswith('FORMAL_EVALUATION_'):raise
  if require_evaluation and contracts['training']['loss']=='MSELoss':
   blocked('EVALUATION_CAPABILITY_UNPROVEN', str(error))
 else:
  declaration['training']['sourceEvaluation']=recipe
 if require_evaluation and contracts['training']['loss']=='MSELoss':
  recipe=declaration['training'].get('sourceEvaluation')
  if not isinstance(recipe,dict) or recipe.get('recipe')!='scalar-regression-tolerance-v1' or recipe.get('sourceSha256')!=before:
   blocked('EVALUATION_CAPABILITY_UNPROVEN','Source-bound scalar regression evaluation required')
 if source_hashes(root,(name,))[name]!=before:
  blocked('SOURCE_IDENTITY_MISMATCH','Evaluation Source changed')
 return declaration


def formal_profile_for(project, release):
    """Inspect a source-bound candidate without changing the legacy declaration.

    This is not a formal artifact generator or a publication authorization.
    Only server-resolved release metadata may be passed by future callers.
    """
    from .formal_training_profile import inspect_profile, source_hashes, bind_source_evaluation
    root = Path(project).resolve(strict=True)
    names = contract_evidence_files(root)
    before = source_hashes(root, names)
    manifest = json.loads((root / 'model_release/manifest.json').read_text())
    if release.get('modelManifest') != manifest:
        blocked('SOURCE_IDENTITY_MISMATCH', 'Formal candidate requires exact model manifest')
    contracts = contracts_for(root, release)
    result = inspect_profile(contracts, manifest, before)
    result = bind_source_evaluation(result, root, contracts)
    if source_hashes(root, names) != before:
        blocked('SOURCE_IDENTITY_MISMATCH', 'Formal candidate source changed')
    return result
