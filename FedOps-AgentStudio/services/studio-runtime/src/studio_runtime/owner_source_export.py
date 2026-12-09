"""Owner-local Source extension after Main Local Train; never a Published-script runner.

Executed only in the selected Owner environment after the user requested Local Train.
It emits one common candidate contract; Main readiness/submission/publication stay authoritative.
"""
import ast,copy,hashlib,importlib,json,os,sys
from pathlib import Path
from .android_conversion_contract import ARCHITECTURE,COMMON_DECLARATION,OPERATORS,blocked,build_model,parameter_contract,validate
from .device_contract_snapshot import canonical_bytes,digest
from .federated_task import read_task_binding

ATTRS={'Linear':['in_features','out_features','bias'],'Conv1d':['in_channels','out_channels','kernel_size','stride','padding','dilation','groups','bias','padding_mode'],
 'Conv2d':['in_channels','out_channels','kernel_size','stride','padding','dilation','groups','bias','padding_mode'],
 'ReLU':['inplace'],'GELU':['approximate'],'LeakyReLU':['negative_slope','inplace'],'Flatten':['start_dim','end_dim'],
 'MaxPool1d':['kernel_size','stride','padding','dilation','ceil_mode'],'MaxPool2d':['kernel_size','stride','padding','dilation','ceil_mode'],
 'AvgPool1d':['kernel_size','stride','padding','ceil_mode','count_include_pad'],'AvgPool2d':['kernel_size','stride','padding','ceil_mode','count_include_pad'],
 'AdaptiveAvgPool1d':['output_size'],'AdaptiveAvgPool2d':['output_size'],'Dropout':['p','inplace'],
 'GroupNorm':['num_groups','num_channels','eps','affine'],'InstanceNorm1d':['num_features','eps','momentum','affine','track_running_stats'],'Identity':[]}

def graph_nodes(model):
    import torch
    trace=torch.fx.symbolic_trace(model);nodes=[];previous=None;seen={}
    for n in trace.graph.nodes:
        if n.op=='placeholder':
            if previous is not None:blocked('UNSUPPORTED_OPERATOR','Multiple model inputs require a new graph backend')
            previous=n;continue
        if n.op=='output':
            if n.args!=(previous,):blocked('UNSUPPORTED_OPERATOR','Nonlinear/multiple outputs')
            continue
        if not n.args or n.args[0] is not previous:blocked('UNSUPPORTED_OPERATOR','Branching graph requires a versioned backend')
        if n.op=='call_module':
            module=trace.get_submodule(n.target);op=type(module).__name__
            if op not in ATTRS or op not in OPERATORS:blocked('UNSUPPORTED_OPERATOR',op)
            attrs={k:(getattr(module,k) is not None if k=='bias' else getattr(module,k)) for k in ATTRS[op]}
            attrs={k:list(v) if isinstance(v,tuple) else v for k,v in attrs.items()};path=str(n.target)
        elif n.op=='call_function':
            functions={torch.relu:('ReLU',{}),torch.nn.functional.relu:('ReLU',{}),torch.flatten:('Flatten',{'start_dim':1}),torch.nn.functional.gelu:('GELU',{'approximate':'none'})}
            if n.target not in functions:blocked('UNSUPPORTED_OPERATOR',str(n.target))
            op,attrs=copy.deepcopy(functions[n.target]);path='_operation_'+n.name
            if op=='Flatten':attrs={'start_dim':n.kwargs.get('start_dim',n.args[1] if len(n.args)>1 else 0),'end_dim':n.kwargs.get('end_dim',n.args[2] if len(n.args)>2 else -1)}
            elif n.kwargs:attrs.update(n.kwargs)
        else:blocked('UNSUPPORTED_OPERATOR',str(n.target))
        row={'path':path,'operator':op,'attributes':attrs}
        if path in seen and seen[path]!=row:blocked('UNSUPPORTED_OPERATOR','Module call changes attributes')
        seen[path]=row;nodes.append(row);previous=n
    return nodes


def _name(node):
    if isinstance(node,ast.Name):return node.id
    if isinstance(node,ast.Attribute):return _name(node.value)+'.'+node.attr
    return ''


def training_declaration(path,config):
    tree=ast.parse(path.read_text());fn=next((n for n in tree.body if isinstance(n,ast.FunctionDef) and n.name=='train_model'),None)
    if fn is None:blocked('UNSUPPORTED_OPTIMIZER','Main train_model contract missing')
    optimizers=[n for n in ast.walk(fn) if isinstance(n,ast.Call) and _name(n.func).startswith('torch.optim.')]
    losses=[n for n in ast.walk(fn) if isinstance(n,ast.Call) and _name(n.func) in ('nn.CrossEntropyLoss','torch.nn.CrossEntropyLoss','nn.MSELoss','torch.nn.MSELoss')]
    if len(optimizers)!=1:blocked('UNSUPPORTED_OPTIMIZER','Explicit single optimizer required')
    if len(losses)!=1 or losses[0].args or any(k.arg!='reduction' or not isinstance(k.value,ast.Constant) or k.value.value!='mean' for k in losses[0].keywords):blocked('UNSUPPORTED_OPERATOR','Explicit mean CrossEntropyLoss or MSELoss required')
    loss=_name(losses[0].func).split('.')[-1]
    call=optimizers[0];kind=_name(call.func).split('.')[-1]
    if len(call.args)!=1 or not isinstance(call.args[0],ast.Call) or _name(call.args[0].func)!='model.parameters' or call.args[0].args or call.args[0].keywords:blocked('UNSUPPORTED_OPTIMIZER','Explicit complete model.parameters() scope required')
    if kind not in ('Adam','AdamW'):blocked('UNSUPPORTED_OPTIMIZER',kind)
    params={'weightDecay':0. if kind=='Adam' else .01,'epsilon':1e-8,'betas':[.9,.999],'maxGradientNorm':None}
    constants={}
    for statement in tree.body:
        if isinstance(statement,(ast.Assign,ast.AnnAssign)):
            try: value=ast.literal_eval(statement.value)
            except (ValueError,TypeError): continue
            for target in (statement.targets if isinstance(statement,ast.Assign) else [statement.target]):
                if isinstance(target,ast.Name): constants[target.id]=value
    def literal(node):
        return constants[node.id] if isinstance(node,ast.Name) and node.id in constants else ast.literal_eval(node)
    aliases={'weight_decay':'weightDecay','eps':'epsilon','betas':'betas'}
    for kw in call.keywords:
        if kw.arg=='lr':
            lr=kw.value
            if isinstance(lr,ast.Call) and _name(lr.func)=='float' and len(lr.args)==1 and not lr.keywords: lr=lr.args[0]
            if not isinstance(lr,ast.Name) or lr.id!='learning_rate':blocked('UNSUPPORTED_OPTIMIZER','LR must follow Main function contract')
            continue
        if kw.arg not in aliases:blocked('UNSUPPORTED_OPTIMIZER','Unattested optimizer option '+str(kw.arg))
        try:value=literal(kw.value)
        except (ValueError,TypeError):blocked('UNSUPPORTED_OPTIMIZER','Optimizer option must be declarative')
        params[aliases[kw.arg]]=list(value) if isinstance(value,tuple) else value
    for n in ast.walk(fn):
        if isinstance(n,ast.Call) and 'clip_grad' in _name(n.func):
            if _name(n.func) not in ('torch.nn.utils.clip_grad_norm_','nn.utils.clip_grad_norm_'):blocked('UNSUPPORTED_OPTIMIZER','Unsupported gradient operation')
            try:params['maxGradientNorm']=float(literal(n.args[1] if len(n.args)>1 else next(k.value for k in n.keywords if k.arg=='max_norm')))
            except (ValueError,TypeError,IndexError):blocked('UNSUPPORTED_OPTIMIZER','Explicit gradient norm required')
        if isinstance(n,ast.Call) and any(k in _name(n.func) for k in ('lr_scheduler','GradScaler','autocast')):blocked('UNSUPPORTED_OPTIMIZER','Unattested training transformation')
    settings=config['local_training']
    return {'optimizer':kind,'loss':loss,**({'lossReduction':'mean'} if loss=='MSELoss' else {}),'learningRate':float(settings['learning_rate']),'epochs':int(settings['epochs']),'batchSize':int(settings['batch_size']),'optimizerParameters':params,'metricReduction':'mean-of-batch-means','fitEvaluationPolicy':'main-python-v1','federatedEvaluationPartition':'test'}


def sampling_declaration(path,config):
    tree=ast.parse(path.read_text());fn=next((n for n in tree.body if isinstance(n,ast.FunctionDef) and n.name=='load_partition'),None)
    if fn is None:blocked('MISSING_DATA_CONTRACT','Main load_partition missing')
    text=ast.unparse(fn)
    if 'random_split(' not in text or 'shuffle=True' not in text or '.manual_seed(seed)' not in text:blocked('MISSING_DATA_CONTRACT','Declare a supported data sampling contract explicitly')
    # Extract the Source's test fraction instead of assuming a dataset/window split.
    test_fraction=None
    for n in ast.walk(fn):
        if isinstance(n,ast.Assign) and any(isinstance(t,ast.Name) and t.id=='test_size' for t in n.targets):
            values=[x.value for x in ast.walk(n.value) if isinstance(x,ast.Constant) and isinstance(x.value,float)]
            if len(values)==1:test_fraction=values[0]
    validation=float(config['dataset']['validation_split'])
    if test_fraction is None or not 0<test_fraction<1 or not 0<validation<1 or validation+test_fraction>=1:blocked('MISSING_DATA_CONTRACT','Explicit supported train/validation/test split required')
    seed=int(config.get('random_seed',42))
    return ({'order':'torch-dataloader-v1','seed':seed,'dropLast':False},
            {'policy':'torch-random-split-v1','seed':seed,'validationFraction':validation,'testFraction':test_fraction,'minimumPartitionSize':1,'evalPartition':'validation','generatorSharing':'split-and-training'})


def verify_tensor_preprocessing(path,feature):
    tree=ast.parse(path.read_text());fn=next((n for n in tree.body if isinstance(n,ast.FunctionDef) and n.name=='preprocess'),None)
    body=[n for n in (fn.body if fn else []) if not isinstance(n,ast.Expr) or not isinstance(n.value,ast.Constant) or not isinstance(n.value.value,str)]
    if len(body)!=2 or not isinstance(body[0],ast.Assign) or not isinstance(body[1],ast.Return):blocked('MISSING_DATA_CONTRACT','Preprocessing requires explicit supported DSL')
    tensor=body[0].value;normal=body[1].value
    try:
        assert isinstance(tensor.func,ast.Call) and _name(tensor.func.func)=='transforms.ToTensor' and not tensor.func.args and not tensor.func.keywords
        array=tensor.args[0];assert _name(array.func)=='np.array' and len(array.args)==1
        assert any(k.arg=='dtype' and _name(k.value)=='np.uint8' for k in array.keywords)
        assert all(k.arg in ('dtype','copy') for k in array.keywords)
        assert isinstance(normal.func,ast.Call) and _name(normal.func.func)=='transforms.Normalize'
        mean,scale=[list(ast.literal_eval(x)) for x in normal.func.args]
        assert mean==feature['normalization']['mean'] and scale==feature['normalization']['std']
        assert len(mean)==1 and len(scale)==1 and scale[0]>0
        assert len(body[0].targets)==1 and isinstance(body[0].targets[0],ast.Name) and isinstance(normal.args[0],ast.Name) and normal.args[0].id==body[0].targets[0].id
    except (AssertionError,AttributeError,IndexError,ValueError,TypeError):blocked('MISSING_DATA_CONTRACT','Preprocessing implementation and declaration differ')


def owner_declared_semantics(root):
    """Explicit owner declaration is source-bound and reviewable, never inferred equivalence."""
    root=Path(root);path=root/'federated_task/source-authoring.json'
    if not path.is_file() or path.is_symlink():return None
    record=json.loads(path.read_text())
    if record.get('schemaVersion')!='1.0.0' or record.get('semanticsAuthority')!='owner-declared-v1' or record.get('reviewRequired')is not True:
        blocked('MISSING_DATA_CONTRACT','Explicit owner-declared-v1 semantics and independent review are required')
    names=['federated_task/local_training/model.py','federated_task/local_training/training.py','federated_task/local_training/data_preparation.py','federated_task/conf/config.yaml','uv.lock','federated_task/task-execution.json']
    if any(record.get('sourceFiles',{}).get(name)!=hashlib.sha256((root/name).read_bytes()).hexdigest() for name in names):
        blocked('SOURCE_IDENTITY_MISMATCH','Owner semantic declaration changed; update exact Source hashes')
    declaration=json.loads((root/'federated_task/task-execution.json').read_text());validate(declaration)
    return declaration


def export_owner_source(project,*,write=True,allow_manual=True):
    import torch,numpy as np,yaml
    from safetensors.torch import load_file
    root=Path(project).resolve(strict=True);binding=read_task_binding(root) or {}
    if binding.get('workspaceRole')!='owner':blocked('SOURCE_IDENTITY_MISMATCH','Owner local Workspace required')
    runtime=binding.get('runtimeContract',{})
    if runtime.get('name')!='federated-task-v3':blocked('SOURCE_IDENTITY_MISMATCH','Main v3 Workspace required')
    manifest_path=root/'model_release/manifest.json';checkpoint=root/'model_release/model.safetensors';manifest=json.loads(manifest_path.read_text())
    if hashlib.sha256(checkpoint.read_bytes()).hexdigest()!=manifest['sha256']:blocked('SOURCE_IDENTITY_MISMATCH','Checkpoint changed')
    code_paths=['federated_task/local_training/model.py','federated_task/local_training/data_preparation.py','federated_task/local_training/training.py','federated_task/conf/config.yaml','uv.lock']
    before={p:hashlib.sha256((root/p).read_bytes()).hexdigest() for p in code_paths}
    sys.path.insert(0,str(root));importlib.invalidate_caches()
    for name in list(sys.modules):
        if name=='federated_task' or name.startswith('federated_task.'):sys.modules.pop(name)
    modules={kind:importlib.import_module('federated_task.local_training.'+name) for kind,name in [('model','model'),('data','data_preparation')]}
    config=yaml.safe_load((root/'federated_task/conf/config.yaml').read_text());model=modules['model'].build_model(config['model']);model.load_state_dict(load_file(str(checkpoint)),strict=True);model.eval()
    signature=parameter_contract(model)['signature']
    if signature['fingerprint']!=manifest['parameterSignature']['fingerprint']:blocked('PARAMETER_CONTRACT_MISMATCH')
    training_path=root/'federated_task/local_training/training.py'
    train_fn=next((n for n in ast.parse(training_path.read_text()).body if isinstance(n,ast.FunctionDef) and n.name=='train_model'),None)
    regression=train_fn is not None and any(isinstance(n,ast.Call) and _name(n.func) in ('nn.MSELoss','torch.nn.MSELoss') for n in ast.walk(train_fn))
    if regression:
        regression_training=training_declaration(training_path,config)
        from .tensor_regression_source import export_source
        return export_source(root,model,modules['data'],config,manifest,runtime,before,regression_training,write=write)
    manual=owner_declared_semantics(root) if allow_manual else None
    description=modules['data'].describe_input_features();features=description.get('features',[]);label=description.get('label',{})
    if len(features)!=1 or not isinstance(label.get('classes'),list):blocked('MISSING_DATA_CONTRACT','Explicit single Tensor feature and class-index targets required')
    feature=features[0];shape=feature['shape'];name=feature['name'];classes=label['classes']
    # Non-private Source-authored probes, never harvest account-local training data into a Release.
    if not callable(getattr(modules['data'],'build_smoke_loaders',None)):blocked('MISSING_DATA_CONTRACT','Owner must declare non-sensitive conversion samples')
    train,ev=modules['data'].build_smoke_loaders(sample_count=12,batch_size=4,seed=int(config.get('random_seed',42)))
    x,y=next(iter(train));ex,ey=next(iter(ev));x=x[:4].detach().cpu();y=y[:4].long().cpu();ex=ex[:2].detach().cpu();ey=ey[:2].long().cpu()
    if list(x.shape[1:])!=shape:blocked('MISSING_DATA_CONTRACT','Declared features differ from Source data')
    axes=feature.get('axes');steps=[];rawshape=shape;rawdtype=feature['dtype']
    data_text=(root/'federated_task/local_training/data_preparation.py').read_text()
    if 'transforms.ToTensor()' in data_text:
        verify_tensor_preprocessing(root/'federated_task/local_training/data_preparation.py',feature)
        if len(shape)!=3 or shape[0]!=1:blocked('MISSING_DATA_CONTRACT','ToTensor multi-channel mapping needs an explicit data declaration')
        axes=['channel','height','width'];rawshape=shape[1:];rawdtype='uint8';normal=feature.get('normalization',{})
        if len(normal.get('mean',[]))!=1 or len(normal.get('std',[]))!=1:blocked('MISSING_DATA_CONTRACT','Explicit scalar normalization required')
        steps=[{'op':'cast-float32'},{'op':'normalize','offset':0.,'scale':255.},{'op':'reshape','shape':shape},{'op':'normalize','offset':normal['mean'][0],'scale':normal['std'][0]}]
    elif not isinstance(axes,list):
        if manual is None:blocked('MISSING_DATA_CONTRACT','Owner must declare axis order/preprocessing')
        axes=manual['model']['input']['axes']
    manual=owner_declared_semantics(root) if allow_manual else None
    try:batching,split=sampling_declaration(root/'federated_task/local_training/data_preparation.py',config)
    except Exception:
        if manual is None:raise
        batching,split=manual['data']['batching'],manual['data']['split']
    try:training=training_declaration(root/'federated_task/local_training/training.py',config)
    except Exception:
        if manual is None:raise
        training=manual['training']
    if manual is not None and training!=manual['training']:blocked('UNSUPPORTED_OPTIMIZER','Declared training differs from statically established Source semantics')
    if (manual is None and split.get('policy') == 'torch-random-split-v1'
            and training.get('fitEvaluationPolicy') == 'main-python-v1'
            and training.get('federatedEvaluationPartition') == 'test'
            and classes == list(range(len(classes)))):
        from .formal_training_profile import resolve_source_evaluation
        try:
            recipe = resolve_source_evaluation(training_path.read_bytes(), [len(classes)], training['loss'])
        except ValueError as error:
            if not str(error).startswith('FORMAL_EVALUATION_'):
                raise
        else:
            if recipe['recipe'] == 'classification-weighted-f1-v1':
                training = {**training, 'sourceEvaluation': recipe}
    declaration={'schemaVersion':'1.1.0','model':{'format':ARCHITECTURE,'frameworkVersion':torch.__version__.split('+')[0],'nodes':graph_nodes(model),'input':{'name':name,'shape':shape,'axes':axes,'dtype':'float32','encoding':'numeric-tensor'},'output':{'name':'logits','shape':[len(classes)],'axes':['class'],'dtype':'float32','encoding':'numeric-tensor'},'bufferPolicy':'reject-for-training'},
      'data':{'decoder':'tensor-npz-v1','input':{'name':name,'shape':rawshape,'axes':axes[-len(rawshape):],'dtype':rawdtype,'encoding':'numeric-tensor'},'target':{'name':label['name'],'shape':[1],'axes':['target'],'dtype':'int64','encoding':'class-index','semantic':'class-index','classes':classes},'preprocessing':steps,'batching':batching,'split':split,'verificationSplit':{'trainIndices':list(range(len(x))),'evalIndices':list(range(len(x),len(x)+len(ex)))},'verificationData':{'path':'federated_task/conversion-probes.npz','sha256':'pending','stage':'model-input'}},
      'training':training,
      'runtime':{'provider':'onnxruntime-training-cpu','ortVersion':'1.19.2','artifactSchema':'1.2.0','requiredCapabilities':['local-inference','explicit-parameter-inputs','parameter-roundtrip','full-model-training']}}
    if manual is not None:
        if manual['model']!=declaration['model']:blocked('MISSING_MODEL_EXPORT','Declared graph differs from actual Source FX graph')
        if 'transforms.ToTensor()' in data_text and manual['data']['preprocessing']!=steps:blocked('MISSING_DATA_CONTRACT','Declared preprocessing differs from statically established Source semantics')
        declaration['data']=manual['data']
    import io
    samples=io.BytesIO();np.savez(samples,inputs=torch.cat((x,ex)).numpy(),targets=torch.cat((y,ey)).numpy());data=samples.getvalue();
    if manual is None:declaration['data']['verificationData']['sha256']=hashlib.sha256(data).hexdigest()
    validate(declaration)
    rebuilt=build_model(declaration);rebuilt.load_state_dict(model.state_dict(),strict=True);rebuilt.eval()
    with torch.no_grad():
        actual=model(x);replayed=rebuilt(x)
        if list(actual.shape)!=[len(x),len(classes)] or not torch.isfinite(actual).all():
            blocked('MISSING_MODEL_EXPORT','Actual output differs from declared class tensor')
        np.testing.assert_allclose(actual.numpy(),replayed.numpy(),rtol=1e-5,atol=1e-6)
    candidate={**manifest,'architecture':ARCHITECTURE,'frameworkVersion':declaration['model']['frameworkVersion'],'runtimeProfile':runtime,'androidDefinition':{'schemaVersion':'1.1.0','kind':'source-fx-graph','originalSourceHashes':before,'conversionContractSha256':digest(declaration),'originalForwardParity':'PASS','verificationSamples':'source-authored-non-private-smoke','semanticsAuthority':'owner-declared-v1' if manual else 'source-static-v1','independentReviewRequired':True}}
    if any(hashlib.sha256((root/p).read_bytes()).hexdigest()!=h for p,h in before.items()):blocked('SOURCE_IDENTITY_MISMATCH','Source edited during export')
    if write:
        legacy=root/'federated_task/android-conversion.json'
        if legacy.is_file():
            history=root/'.fedops-studio/android-contract-history';history.mkdir(parents=True,exist_ok=True)
            archived=history/(hashlib.sha256(legacy.read_bytes()).hexdigest()+'.json')
            if not archived.exists():archived.write_bytes(legacy.read_bytes())
            legacy.unlink()
        for path,raw in [*([(root/declaration['data']['verificationData']['path'],data)] if manual is None else []),*([(root/COMMON_DECLARATION,canonical_bytes(declaration))] if manual is None else []),(manifest_path,canonical_bytes(candidate))]:
            pending=path.with_suffix(path.suffix+'.pending');pending.write_bytes(raw);pending.replace(path)
        # Android authoring never creates a Python execution declaration.
        # Only the independently validated native exporter below may do that.
    return {'status':'CANDIDATE_AUTHORED','published':False,'approved':False,'written':write,'modelSourceParity':'PASS','parameterFingerprint':signature['fingerprint'],'verificationSamples':'non-private-source-smoke','contract':declaration,'modelManifest':candidate}


def export_python_capability(project):
    """Native Python eligibility is independent of ONNX/operator support."""
    policy=json.loads((Path(__file__).parent/'trusted_core/main-execution.json').read_text())
    if hashlib.sha256((Path(project)/'uv.lock').read_bytes()).hexdigest() not in policy['sourceLockSha256']:blocked('RUNTIME_CAPABILITY_MISMATCH','Unsupported Source dependency lock')
    import torch,yaml,zipfile
    from safetensors.torch import load_file
    root=Path(project).resolve(strict=True);binding=read_task_binding(root) or {}
    if binding.get('workspaceRole')!='owner' or binding.get('runtimeContract',{}).get('name')!='federated-task-v3':blocked('SOURCE_IDENTITY_MISMATCH')
    manifest=json.loads((root/'model_release/manifest.json').read_text());checkpoint=root/'model_release/model.safetensors'
    if hashlib.sha256(checkpoint.read_bytes()).hexdigest()!=manifest['sha256']:blocked('SOURCE_IDENTITY_MISMATCH')
    if torch.__version__.split('+')[0]!='2.8.0':blocked('RUNTIME_CAPABILITY_MISMATCH','Main Python execution image requires Source Torch2.8.0')
    assets=Path(__file__).parent/'trusted_core';profile=json.loads((assets/'profile.json').read_text());wheel=assets/profile['wheelFile']
    if hashlib.sha256(wheel.read_bytes()).hexdigest()!=profile['wheelSha256']:blocked('SOURCE_IDENTITY_MISMATCH','Trusted execution Wheel changed')
    with zipfile.ZipFile(wheel) as z:code=z.read('fedops/client/parameter_contract.py')
    namespace={'__name__':'trusted_main_parameter_contract'};exec(compile(code,'trusted-wheel/parameter_contract.py','exec'),namespace)
    sys.path.insert(0,str(root));module=importlib.import_module('federated_task.local_training.model');config=yaml.safe_load((root/'federated_task/conf/config.yaml').read_text())
    if not Path(module.__file__).resolve().is_relative_to(root):blocked('SOURCE_IDENTITY_MISMATCH')
    model=module.build_model(config['model']);model.load_state_dict(load_file(str(checkpoint)),strict=True)
    signature=namespace['parameter_signature'](model,'Pytorch')
    if signature!=manifest['parameterSignature']:blocked('PARAMETER_CONTRACT_MISMATCH','Main and execution parameter selection differ')
    paths=['federated_task/local_training/model.py','federated_task/local_training/data_preparation.py','federated_task/local_training/training.py','federated_task/conf/config.yaml','uv.lock','model_release/manifest.json']
    sources={p:hashlib.sha256((root/p).read_bytes()).hexdigest() for p in paths}
    capability={'schemaVersion':'1.0.0','provider':'fedops.main-pytorch-v1','sourceContract':'federated-task-v3','framework':'pytorch','frameworkVersion':'2.8.0','parameterFingerprint':signature['fingerprint'],'sourceFiles':sources,'generatedBy':'studio-owner-export-v1','parameterPolicy':namespace['SELECTION_POLICY']}
    claim=root/'federated_task/execution-capability.json'
    if claim.exists() or claim.is_symlink():
        if claim.is_symlink() or claim.read_bytes()!=canonical_bytes(capability):
            blocked('SOURCE_IDENTITY_MISMATCH','Existing execution declaration differs from validated native Source; explicit Source correction is required')
    else:
        pending=claim.with_suffix('.json.pending');pending.write_bytes(canonical_bytes(capability));pending.replace(claim)
    return {'status':'PYTHON_EXECUTION_CANDIDATE','parameterPolicy':namespace['SELECTION_POLICY'],'published':False}


def main():
    import argparse,subprocess
    parser=argparse.ArgumentParser();parser.add_argument('--project',required=True);parser.add_argument('--after-command',nargs=argparse.REMAINDER);parser.add_argument('--before-command',nargs=argparse.REMAINDER);parser.add_argument('--check',action='store_true');parser.add_argument('--python-only',action='store_true');args=parser.parse_args()
    if args.after_command:
        result=subprocess.run([sys.executable,*args.after_command],cwd=args.project)
        if result.returncode:raise SystemExit(result.returncode)
    try:
        result=export_python_capability(args.project) if args.python_only and not args.check else export_owner_source(args.project,write=not args.check)
        state={k:v for k,v in result.items() if k not in ('contract','modelManifest')}
    except Exception as error:
        if isinstance(error, ModuleNotFoundError):
            missing = error.name or "unknown"
            runtime_module = (
                missing == "studio_runtime"
                or missing.startswith("studio_runtime.")
            )
            code = (
                "CONVERTER_RUNTIME_COMPONENT_MISSING"
                if runtime_module else "SOURCE_DEPENDENCY_MISSING"
            )
            detail = missing
        else:
            code = getattr(error, "code", None) or "SOURCE_EXPORT_FAILED"
            detail = getattr(error, "detail", None) or code

        state = {
            "status": "BLOCKED",
            "pythonReleaseStatus": "NOT_EVALUATED_BY_ANDROID_EXPORT",
            "androidSourceStatus": "ANDROID_SOURCE_BLOCKED",
            "code": code,
            "detail": detail,
            "published": False,
        }
    if not args.check and not args.python_only:
        try:state['pythonExecution']=export_python_capability(args.project)
        except Exception as error:state['pythonExecution']={'status':'BLOCKED','code':getattr(error,'code','RUNTIME_CAPABILITY_MISMATCH')}
    if not args.check:
        try:
            from .federated_task import source_fingerprint
            record={**state,'sourceFingerprint':source_fingerprint(Path(args.project))}
            path=Path(args.project)/'.fedops-studio/android-source-export.json'
            path.parent.mkdir(parents=True,exist_ok=True)
            pending=path.with_suffix('.json.pending');pending.write_bytes(canonical_bytes(record));pending.replace(path)
        except (OSError,ValueError):
            pass  # Raw Run Output still retains the optional export diagnostic.
    print('FEDOPS_ANDROID_SOURCE='+json.dumps(state),flush=True)
    if args.before_command:
        raise SystemExit(subprocess.run([sys.executable,*args.before_command],cwd=args.project).returncode)
    if state['status']=='BLOCKED' and not args.after_command:raise SystemExit(2)
if __name__=='__main__':main()
