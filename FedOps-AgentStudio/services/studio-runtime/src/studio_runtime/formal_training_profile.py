"""Read-only formal-training candidate checks; not a builder or an authorization.

The existing diagnostic conversion remains unchanged. No training equivalence is
inferred from a model signature, static source hints or a compatibility probe.
"""
from __future__ import annotations
import hashlib
import math
from pathlib import Path
from .device_contract_snapshot import digest, validate_contracts

PROFILE = 'fedops.formal-float32-numpy-candidate.v1'
UNRESOLVED = ('PYTHON_PARAMETER_WIRE_ORDER', 'PYTHON_FIT_AND_EVALUATION_SEMANTICS',
              'DATA_PARTITION_AND_PROVIDER_PARITY', 'ORT_TRAINING_BUILDER_AND_PARITY',
              'ANDROID_RUNTIME_AND_TRANSPORT_PARITY')

def reject(code):
    raise ValueError(code)

def positive(value):
    return type(value) in (int, float) and math.isfinite(value) and value > 0

def shape_ok(shape, *, empty=True):
    return (isinstance(shape,list) and (empty or bool(shape)) and len(shape)<=32
            and all(type(x) is int and x>0 for x in shape)
            and math.prod(shape)<=16_000_000)

def inspect_profile(contracts, manifest, source_hashes):
    """Check initial capabilities against the actual Snapshot and ModelManifest.

    A passing static profile is explicitly BLOCKED for formal generation until
    actual source/client, builder and native parity gates are implemented.
    """
    sig=manifest['parameterSignature']
    validate_contracts(contracts, {'parameterSignatureFingerprint':sig['fingerprint']})
    p=contracts['parameter']; tensors=p['tensors']
    if (manifest.get('framework')!='pytorch' or p.get('framework')!='pytorch'
            or manifest.get('architecture')!=p.get('architectureId')
            or manifest.get('status')!='ready' or manifest.get('format')!='safetensors'
            or tensors!=sig.get('tensors') or type(sig.get('tensorCount')) is not int
            or sig['tensorCount']!=len(tensors) or p.get('bufferPolicy')!='reject-for-training'):
        reject('FORMAL_PARAMETER_IDENTITY_UNSUPPORTED')
    if any(t['dtype'] not in ('float32','torch.float32') or not shape_ok(t['shape']) for t in tensors):
        reject('FORMAL_PARAMETER_LAYOUT_UNSUPPORTED')
    d=contracts['data']; pre=contracts['preprocessing']; tr=contracts['training']
    desc=d['descriptor']; inp=desc['input']; target=desc['target']
    if (inp.get('dtype')!='float32' or not shape_ok(inp.get('shape'),empty=False)
            or pre.get('inputDtype')!='float32' or pre.get('inputShape')!=inp['shape']
            or pre.get('providerRequirement')!='source-compatible-preprocessed-tensor-batch'
            or pre.get('steps')!=[{'operation':'identity'}]):
        reject('FORMAL_MODEL_INPUT_UNSUPPORTED')
    if tr.get('loss')=='MSELoss':
        if (target.get('dtype')!='float32' or target.get('semantic')!='continuous'
                or not shape_ok(target.get('shape'),empty=False) or len(target['shape'])!=1
                or tr.get('lossReduction')!='mean' or d['catalog']['label']['classes']!=[]):
            reject('FORMAL_REGRESSION_TARGET_UNSUPPORTED')
    elif tr.get('loss')=='CrossEntropyLoss':
        classes=d['catalog']['label']['classes']
        if (target.get('dtype')!='int64' or target.get('semantic')!='class-index' or target.get('shape')!=[]
                or not isinstance(classes,list) or not 2<=len(classes)<=65536
                or any(type(x) is not int or x!=i for i,x in enumerate(classes))):
            reject('FORMAL_CLASSIFICATION_TARGET_UNSUPPORTED')
    else: reject('FORMAL_LOSS_UNSUPPORTED')
    if (type(tr.get('epochs')) is not int or not 1<=tr['epochs']<=100
            or type(tr.get('batchSize')) is not int or not 1<=tr['batchSize']<=1024
            or not positive(tr.get('learningRate'))
            or tr.get('metricReduction')!='mean-of-batch-means'
            or tr.get('fitEvaluationPolicy')!='main-python-v1'
            or tr.get('federatedEvaluationPartition')!='test'):
        reject('FORMAL_TRAINING_PROFILE_UNSUPPORTED')
    op=tr['optimizerParameters']; kind=tr.get('optimizer'); betas=op.get('betas'); wd=op.get('weightDecay')
    if (kind not in ('Adam','AdamW') or type(wd) not in (int,float) or not math.isfinite(wd) or wd<0
            or (kind=='Adam' and wd!=0) or not positive(op.get('epsilon'))
            or not isinstance(betas,list) or len(betas)!=2
            or any(type(v) not in (float,int) or not math.isfinite(v) or not 0<=v<1 for v in betas)
            or (op.get('maxGradientNorm') is not None and not positive(op['maxGradientNorm']))):
        reject('FORMAL_OPTIMIZER_PROFILE_UNSUPPORTED')
    fit=tr['fitInsProtocol']
    if (fit.get('origin')!='server-campaign-fit-ins' or fit.get('fields')!=dict.fromkeys(['batch_size','local_epochs','num_rounds'],'int')
            or fit.get('taskOptimizerParameters')!={'weight_decay':wd}):
        reject('FORMAL_FIT_INS_PROFILE_UNSUPPORTED')
    data_path='federated_task/local_training/data_preparation.py'
    if (source_hashes.get(data_path)!=d.get('sourceContractSha256') or
            d.get('sourceContractSha256')!=pre.get('sourceDataContractSha256')):
        reject('FORMAL_DATA_SOURCE_CHANGED')
    caps=contracts['runtimeRequirements']; required={'local-inference','explicit-parameter-inputs','parameter-roundtrip','full-model-training'}
    if not required.issubset(caps['requiredCapabilities']): reject('FORMAL_RUNTIME_CAPABILITY_MISSING')
    body={'profile':PROFILE,'sourceHashes':source_hashes,'contractDigest':digest(contracts),
          'parameterSignatureFingerprint':sig['fingerprint'],'parameterCount':len(tensors),
          'modelSha256':manifest['sha256'],'requestedTransport':'numpy.ndarray',
          'requestedOptimizerStatePolicy':'reset-per-fit-ins','dataInputStage':'preprocessed-model-tensor',
          'status':'blocked','staticProfile':'PASS','blockers':list(UNRESOLVED),
          'formalArtifactGenerated':False,'executionAuthorized':False,'deviceTrainingVerified':False}
    return {**body,'profileDigest':digest(body)}

def source_hashes(root, evidence):
    root=Path(root).resolve(strict=True); result={}
    for name in evidence:
        path=root
        for part in Path(name).parts:
            path=path/part
            if path.is_symlink(): reject('FORMAL_SOURCE_SYMLINK')
        if not path.is_file() or not path.resolve().is_relative_to(root): reject('FORMAL_SOURCE_MISSING')
        result[name]=hashlib.sha256(path.read_bytes()).hexdigest()
    return result


# R11-A5: narrowly recognized Source evaluation recipes; never executes Task code.
# Whole-function AST checks (except docstrings and two explicit tolerance literals)
# intentionally reject unsupported semantics instead of inferring from Loss alone.
def resolve_source_evaluation(raw, output_shape, loss):
    import ast, copy, json
    if not isinstance(raw, bytes) or len(raw)>1024*1024:
        reject('FORMAL_EVALUATION_SOURCE_INVALID')
    try: tree=ast.parse(raw.decode('utf-8'))
    except (SyntaxError, UnicodeError): reject('FORMAL_EVALUATION_SOURCE_INVALID')
    allowed_imports={('math',None),('torch',None),('torch','nn'),('collections.abc','Iterable'),('__future__','annotations'),('..runtime.progress','emit_evaluation_metrics'),('..runtime.progress','emit_training_metrics')}
    functions={}; imports=set()
    for node in tree.body:
        if isinstance(node,ast.Expr) and isinstance(node.value,ast.Constant) and isinstance(node.value.value,str): continue
        if isinstance(node,ast.Import): pairs=[(a.name,None) for a in node.names if a.asname is None]; valid=len(pairs)==len(node.names)
        elif isinstance(node,ast.ImportFrom): pairs=[('.'*node.level+(node.module or ''),a.name) for a in node.names if a.asname is None]; valid=len(pairs)==len(node.names)
        elif isinstance(node,ast.FunctionDef) and node.name in ('train_model','evaluate_model','_weighted_f1') and node.name not in functions and not node.decorator_list:
            functions[node.name]=node; continue
        else: reject('FORMAL_EVALUATION_MODULE_BINDINGS_UNSUPPORTED')
        if not valid or not set(pairs)<=allowed_imports: reject('FORMAL_EVALUATION_MODULE_BINDINGS_UNSUPPORTED')
        imports.update(pairs)
    def norm(name):
        if name not in functions: reject('FORMAL_EVALUATION_FUNCTION_MISSING')
        n=copy.deepcopy(functions[name])
        if n.body and isinstance(n.body[0],ast.Expr) and isinstance(n.body[0].value,ast.Constant) and isinstance(n.body[0].value.value,str): n.body.pop(0)
        return n
    def stable(node):
        if isinstance(node,ast.AST): return [type(node).__name__,{k:stable(v) for k,v in ast.iter_fields(node) if not (k=='type_params' and v==[])}]
        if isinstance(node,list): return [stable(v) for v in node]
        return node
    def fingerprint(node): return hashlib.sha256(json.dumps(stable(node),sort_keys=True,separators=(',',':'),ensure_ascii=False).encode()).hexdigest()
    if not {('torch',None),('..runtime.progress','emit_evaluation_metrics')}<=imports: reject('FORMAL_EVALUATION_IMPORT_MISSING')
    n=norm('evaluate_model'); original=fingerprint(n)
    if loss=='CrossEntropyLoss' and isinstance(output_shape,list) and len(output_shape)==1 and type(output_shape[0]) is int and 2<=output_shape[0]<=65536:
        if ('torch','nn') not in imports or fingerprint(n)!='1733eebe05539ad26bd5e79963dba8138fe36369002d177fa6b696e7c1593578' or fingerprint(norm('_weighted_f1'))!='7e3671f192ae84040b96a3d18f947ad7f66b40b0c52781b13d07b2b44e9c6244': reject('FORMAL_EVALUATION_RECIPE_UNSUPPORTED')
        policy={'recipe':'classification-weighted-f1-v1','lossReduction':'mean-of-batch-means','primaryMetric':'accuracy','additionalMetrics':['f1_score'],'classes':output_shape[0]}
    elif loss=='MSELoss' and output_shape==[1]:
        if ('math',None) not in imports: reject('FORMAL_EVALUATION_IMPORT_MISSING')
        try:
            hit=[x for x in ast.walk(n) if isinstance(x,ast.Assign) and len(x.targets)==1 and isinstance(x.targets[0],ast.Name) and x.targets[0].id=='tolerance']
            if len(hit)!=1: reject('FORMAL_EVALUATION_RECIPE_UNSUPPORTED')
            v=hit[0].value; a=v.args[0].args[1]; b=v.args[1].right
            if not all(isinstance(x,ast.Constant) and type(x.value) in (int,float) and math.isfinite(x.value) and 0<=x.value<=1e12 for x in (a,b)): reject('FORMAL_EVALUATION_TOLERANCE_UNSUPPORTED')
            absolute,relative=float(a.value),float(b.value)
            v.args[0].args[1]=ast.Constant(value=0.0);v.args[1].right=ast.Constant(value=0.0)
        except (AttributeError,IndexError,TypeError): reject('FORMAL_EVALUATION_RECIPE_UNSUPPORTED')
        if fingerprint(n)!='99e80d10b3425f3b3f5faf1f05283327d380bbbf8e78099e0a35dd6a3ccb1eb2': reject('FORMAL_EVALUATION_RECIPE_UNSUPPORTED')
        policy={'recipe':'scalar-regression-tolerance-v1','lossReduction':'sum-squared-error-per-example','primaryMetric':'accuracy','additionalMetrics':['mae','rmse'],'absoluteTolerance':absolute,'relativeTolerance':relative}
    else: reject('FORMAL_EVALUATION_SHAPE_OR_LOSS_UNSUPPORTED')
    return {'schemaVersion':'1.0.0','sourcePath':'federated_task/local_training/training.py','sourceSha256':hashlib.sha256(raw).hexdigest(),'functionAstSha256':original,'outputShape':output_shape,'loss':loss,**policy}


def bind_source_evaluation(profile, project, contracts):
    """Attach recognized, immutable source semantics; never authorize execution."""
    body=dict(profile); previous=body.pop('profileDigest')
    if previous!=digest(body) or body.get('status')!='blocked': reject('FORMAL_PROFILE_IDENTITY_INVALID')
    root=Path(project).resolve(strict=True); name='federated_task/local_training/training.py'
    raw=(root/name).read_bytes()
    if hashlib.sha256(raw).hexdigest()!=body['sourceHashes'].get(name): reject('FORMAL_EVALUATION_SOURCE_CHANGED')
    tr=contracts['training']; target=contracts['data']['descriptor']['target']
    shape=target['shape'] if tr['loss']=='MSELoss' else [len(contracts['data']['catalog']['label']['classes'])]
    try:
        body['sourceEvaluation']=resolve_source_evaluation(raw,shape,tr['loss'])
        body['evaluationPolicyStatus']='SOURCE_RECOGNIZED_RUNTIME_NOT_VERIFIED'
    except ValueError as error:
        if not str(error).startswith('FORMAL_EVALUATION_'): raise
        body['evaluationPolicyStatus']='BLOCKED';body['evaluationBlocker']=str(error)
    body['evaluationResolverSha256']=hashlib.sha256(Path(__file__).read_bytes()).hexdigest()
    return {**body,'profileDigest':digest(body)}
