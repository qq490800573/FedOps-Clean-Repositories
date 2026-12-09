"""ORT Training CPU artifact builder. No HTTP, approval, Registry or device claims.

Only float32 models with a complete trainable state and the attested AdamW /
CrossEntropy protocol are supported. Unsupported exports fail before promotion.
"""
from pathlib import Path
import copy
import hashlib
import io
import json
import math
from .device_contract_snapshot import canonical_bytes, digest

PROFILE = 'ort-training-v1'
TARGET_ID = 'onnxruntime-training-cpu'
ORT_VERSION = '1.19.2'
TARGET_VERSION = ORT_VERSION + '+fedops.1'
CAPABILITIES = frozenset({'local-inference', 'explicit-parameter-inputs', 'parameter-roundtrip', 'full-model-training'})
SERVER_CAPABILITIES = CAPABILITIES | {'tensor-regression-mse-v1'}
POLICY = {'schemaVersion': '1.0.0', 'stage': 'server-artifact-publication', 'deviceCertification': 'not-certified'}
CHECKS = ('onnxNumerics', 'parameterIdentity', 'checkpointImportExport', 'forwardBackward',
          'backwardGradientParity', 'optimizerStep', 'optimizerCheckpointResume', 'updatedParameterRoundtrip', 'fitInsFitResProtocol', 'optimizerParity')


def inventory(files):
    return [{'path':n, 'size':len(b), 'sha256':hashlib.sha256(b).hexdigest()} for n,b in sorted(files.items())]


def codec_roundtrip(arrays, specs):
    """Flower numpy.ndarray tensor wire format, in Source ParameterSignature order."""
    import numpy as np
    if len(arrays) != len(specs): raise ValueError('FIT_PARAMETER_COUNT_MISMATCH')
    wire=[]
    for array,spec in zip(arrays,specs):
        if array.dtype != np.dtype(spec['dtype']) or list(array.shape) != spec['shape'] or not np.isfinite(array).all():
            raise ValueError('FIT_PARAMETER_CONTRACT_MISMATCH')
        stream=io.BytesIO(); np.save(stream,array,allow_pickle=False);wire.append(stream.getvalue())
    decoded=[np.load(io.BytesIO(b),allow_pickle=False) for b in wire]
    for a,b in zip(arrays,decoded): np.testing.assert_array_equal(a,b)
    return decoded


def lower_instance_norm(graph):
    """Exact InstanceNormalization decomposition; ORT 1.19 has no gradient builder.

    Preserve the exporter-provided affine terms and epsilon. Shapes must be
    inferred; no ECG names/shapes are used in the graph transformation.
    """
    import numpy as np
    import onnx
    graph=onnx.shape_inference.infer_shapes(graph)
    ranks={v.name:len(v.type.tensor_type.shape.dim) for v in
           [*graph.graph.input,*graph.graph.value_info,*graph.graph.output]}
    nodes=[]
    for index,node in enumerate(graph.graph.node):
        if node.op_type != 'InstanceNormalization': nodes.append(node);continue
        rank=ranks.get(node.input[0],0)
        if rank < 3: raise ValueError('TRAINING_NORMALIZATION_RANK_UNSUPPORTED')
        x,scale,bias=node.input;pre=f'fedops_norm_{index}_'
        eps=next(a.f for a in node.attribute if a.name=='epsilon')
        graph.graph.initializer.extend([
            onnx.numpy_helper.from_array(np.asarray(eps,dtype=np.float32),pre+'eps'),
            onnx.numpy_helper.from_array(np.asarray([1,-1]+[1]*(rank-2),dtype=np.int64),pre+'shape')])
        def n(op,inputs,out,**kw): return onnx.helper.make_node(op,inputs,[pre+out],**kw)
        nodes.extend([n('ReduceMean',[x],'mean',axes=list(range(2,rank)),keepdims=1),
            n('Sub',[x,pre+'mean'],'center'),n('Mul',[pre+'center',pre+'center'],'square'),
            n('ReduceMean',[pre+'square'],'variance',axes=list(range(2,rank)),keepdims=1),
            n('Add',[pre+'variance',pre+'eps'],'variance_eps'),n('Sqrt',[pre+'variance_eps'],'std'),
            n('Div',[pre+'center',pre+'std'],'norm'),n('Reshape',[scale,pre+'shape'],'scale'),
            n('Reshape',[bias,pre+'shape'],'bias'),n('Mul',[pre+'norm',pre+'scale'],'scaled'),
            onnx.helper.make_node('Add',[pre+'scaled',pre+'bias'],list(node.output))])
    del graph.graph.node[:];graph.graph.node.extend(nodes)
    onnx.checker.check_model(graph)
    return graph


def lower_maxpool1d(graph):
    """Exact non-overlapping pair pooling without ORT 1.19 MaxPoolGrad.

    The pinned CPU gradient kernel mishandles rank-3 pooling. Slice/Where
    preserves first-index tie selection and differentiates the selected value.
    Other 1D pooling configurations fail closed until independently verified.
    """
    import numpy as np
    import onnx
    graph = onnx.shape_inference.infer_shapes(graph)
    shapes = {v.name: [d.dim_value for d in v.type.tensor_type.shape.dim] for v in
              [*graph.graph.input, *graph.graph.value_info, *graph.graph.output]}
    nodes = []
    for index, node in enumerate(graph.graph.node):
        shape = shapes.get(node.input[0], []) if node.input else []
        if node.op_type != 'MaxPool' or len(shape) != 3:
            nodes.append(node); continue
        attrs = {a.name: onnx.helper.get_attribute_value(a) for a in node.attribute}
        if (len(node.output) != 1 or attrs.get('kernel_shape') != [2] or
            attrs.get('strides', [1]) != [2] or attrs.get('pads', [0,0]) != [0,0] or
            attrs.get('dilations', [1]) != [1] or attrs.get('ceil_mode', 0) != 0 or
            attrs.get('auto_pad', b'NOTSET') != b'NOTSET' or shape[2] % 2):
            raise ValueError('TRAINING_POOL_SHAPE_UNSUPPORTED')
        prefix = f'fedops_pool_{index}_'
        for name, value in [('even', [0]), ('odd', [1]), ('end', [9223372036854775807]), ('axis', [2]), ('step', [2])]:
            graph.graph.initializer.append(onnx.numpy_helper.from_array(np.array(value,dtype=np.int64),prefix+name))
        nodes.extend([
            onnx.helper.make_node('Slice', [node.input[0], prefix+'even', prefix+'end', prefix+'axis', prefix+'step'], [prefix+'a']),
            onnx.helper.make_node('Slice', [node.input[0], prefix+'odd', prefix+'end', prefix+'axis', prefix+'step'], [prefix+'b']),
            onnx.helper.make_node('GreaterOrEqual', [prefix+'a',prefix+'b'], [prefix+'mask']),
            onnx.helper.make_node('Where', [prefix+'mask',prefix+'a',prefix+'b'], list(node.output))])
    del graph.graph.node[:]; graph.graph.node.extend(nodes)
    onnx.checker.check_model(graph)
    return graph


def training_semantics(contracts):
    t=contracts['training'];cfg=t.get('taskConfiguration',{}).get('local_training',{})
    if t.get('conversionSchemaVersion') in ('1.0.0','1.1.0','1.2.0'):
        from .android_conversion_contract import blocked
        p=t['optimizerParameters']
        if (t['optimizer']=='Adam' and (t['conversionSchemaVersion'] not in ('1.1.0','1.2.0') or p['weightDecay']!=0)):blocked('UNSUPPORTED_OPTIMIZER')
        if t['optimizer'] not in ('Adam','AdamW') or t['loss'] not in ('CrossEntropyLoss','MSELoss') or p['betas']!=[0.9,0.999]:
            blocked('UNSUPPORTED_OPTIMIZER')
        # Legacy Main-derived contracts already attest mean reduction in the
        # source AST and omit this field. Preserve that existing server-owned ABI.
        native_mean=(t.get('fitInsProtocol',{}).get('origin')=='server-campaign-fit-ins' and contracts.get('runtimeRequirements',{}).get('pythonExecutionContract',{}).get('loss')=='MSE')
        reduction=t.get('lossReduction','mean' if native_mean else None)
        if t['loss']=='MSELoss' and (t['conversionSchemaVersion']!='1.2.0' or reduction!='mean'):blocked('RUNTIME_CAPABILITY_MISMATCH','Only attested float32 mean MSE is supported')
        return {'loss':t['loss'],'reduction':'mean','optimizer':t['optimizer'],'betas':p['betas'],
            'epsilon':p['epsilon'],'weightDecay':p['weightDecay'],'maxGradientNorm':p['maxGradientNorm'],
            'learningRate':t['learningRate'],'optimizerStatePolicy':'reset-per-fit-ins',
            'parameterScope':'all-trainable','adamMode':'pytorch','stochasticTraining':'source-dropout-preserved',
            'configSource':'campaign-fit-ins',**({'optimizerKernel':'AdamWOptimizer:adam_mode=0,weight_decay=0','lowering':'Adam-zero-decay-exact'} if t['optimizer']=='Adam' else {})}

    if (t['optimizer'] != 'AdamW' or t['loss'] != 'CrossEntropyLoss' or
            t['fitInsProtocol']['taskOptimizerParameters'].get('weight_decay') != 1e-4 or
            set(t['fitInsProtocol']['fields']) != {'batch_size','local_epochs','num_rounds'}):
        raise ValueError('TRAINING_PROTOCOL_UNSUPPORTED')
    lr=cfg.get('learning_rate')
    if not isinstance(lr,(int,float)) or not math.isfinite(lr) or lr <= 0:
        raise ValueError('TRAINING_LEARNING_RATE_INVALID')
    return {'loss':'CrossEntropyLoss','reduction':'mean','optimizer':'AdamW','betas':[0.9,0.999],
            'epsilon':1e-8,'weightDecay':1e-4,'maxGradientNorm':5.0,'learningRate':lr,
            'optimizerStatePolicy':'reset-per-fit-ins','parameterScope':'all-trainable',
            'adamMode':'pytorch','stochasticTraining':'source-dropout-preserved','configSource':'campaign-fit-ins'}


def reference_loss(predictions, targets, contracts):
    import torch
    if contracts['training']['loss']=='MSELoss':
        if predictions.shape!=targets.shape or targets.dtype!=torch.float32:
            raise ValueError('REGRESSION_TARGET_CONTRACT_MISMATCH')
        return torch.nn.functional.mse_loss(predictions,targets,reduction='mean')
    return torch.nn.functional.cross_entropy(predictions,targets)


def diagnostic_targets(batch, contracts):
    import numpy as np
    if contracts['training']['loss']=='MSELoss':
        shape=contracts['data']['descriptor']['target']['shape']
        return np.full((batch,*shape),0.25,dtype=np.float32)
    classes=len(contracts['data']['catalog']['label']['classes'])
    if classes<2:raise ValueError('CLASS_MAPPING_REQUIRED')
    return np.arange(batch,dtype=np.int64)%classes


def checkpoint_optimizer_state(path, specs, step):
    """Read pinned ORT 1.19.2 checkpoint state, including both Adam moments.

    ORT's Python API exposes parameters but not optimizer slots. Use its bundled
    checkpoint schema, fail closed on missing/unknown slots or malformed bytes.
    Parameter storage order is canonicalized by ORT; identity is checked by name.
    """
    import numpy as np
    import onnxruntime.tools.ort_format_model  # registers bundled flatbuffer namespace
    from ort_flatbuffers_py.fbs.Checkpoint import Checkpoint
    try:
        data=Path(path).read_bytes()
        if not Checkpoint.CheckpointBufferHasIdentifier(data,0): raise ValueError()
        checkpoint=Checkpoint.GetRootAs(data,0)
        if checkpoint.Version()!=2 or checkpoint.OptimizerGroupsLength()!=1: raise ValueError()
        group=checkpoint.OptimizerGroups(0)
        if group.Step()!=step or group.OptimizerStatesLength()!=len(specs): raise ValueError()
        expected={s['name']:s for s in specs};actual={}
        for i in range(group.OptimizerStatesLength()):
            parameter=group.OptimizerStates(i);name=parameter.ParamName().decode()
            if name not in expected or name in actual or parameter.MomentumsLength()!=2: raise ValueError()
            moments={}
            for j in range(parameter.MomentumsLength()):
                tensor=parameter.Momentums(j);slot=tensor.Name().decode()
                shape=list(tensor.DimsAsNumpy())
                if slot not in ('momentum0','momentum1') or slot in moments or tensor.DataType()!=1 or shape!=expected[name]['shape']: raise ValueError()
                value=np.frombuffer(tensor.RawDataAsNumpy().tobytes(),dtype='<f4').reshape(shape).copy()
                if not np.isfinite(value).all(): raise ValueError()
                moments[slot]=value
            actual[name]=moments
        if set(actual)!=set(expected): raise ValueError()
        return actual
    except Exception as exc:
        raise ValueError('TRAINING_OPTIMIZER_CHECKPOINT_INVALID') from exc


def verify_optimizer_resume(root, state, module, optimizer, reference, reference_optimizer,
                            specs, gradients, probe, labels, options, semantics):
    """Compare uninterrupted/resumed AdamW with identical injected real gradients.

    Dropout RNG is deliberately excluded from this optimizer continuity test;
    backward numerical parity is a separate test. Fresh FIT_INS state still comes
    from the original optimizer-free checkpoint, never this resume checkpoint.
    """
    import numpy as np
    import torch
    from onnxruntime.training.api import CheckpointState, Module, Optimizer
    names=[s['name'] for s in specs]
    path=root/'optimizer_roundtrip_checkpoint'
    CheckpointState.save_checkpoint(state,path,include_optimizer_state=True)
    before=checkpoint_optimizer_state(path,specs,1)
    for name,param in reference.named_parameters():
        for slot,key in [('momentum0','exp_avg'),('momentum1','exp_avg_sq')]:
            np.testing.assert_allclose(before[name][slot],reference_optimizer.state[param][key].numpy(),rtol=1e-4,atol=1e-8)
    resumed=CheckpointState.load_checkpoint(path)
    resumed_module=Module(root/'training_model.onnx',resumed,root/'eval_model.onnx',session_options=options)
    resumed_optimizer=Optimizer(root/'optimizer_model.onnx',resumed_module)
    resumed_optimizer.set_learning_rate(semantics['learningRate'])
    for name in names: np.testing.assert_array_equal(resumed.parameters[name].data,state.parameters[name].data)
    # Allocate gradient buffers, then supply the exact same next-step gradients
    # to both branches. Check readback to ensure ORT exposes writable buffers.
    next_gradients=[np.ascontiguousarray(g * -.375 + .002,dtype=np.float32) for g in gradients]
    for current_module,current_state,current_optimizer in [(module,state,optimizer),(resumed_module,resumed,resumed_optimizer)]:
        current_module.train();current_module.lazy_reset_grad();current_module(probe.numpy(),labels)
        for name,gradient in zip(names,next_gradients):
            current_state.parameters[name].grad[:]=gradient
            np.testing.assert_array_equal(current_state.parameters[name].grad,gradient)
        current_optimizer.step()
    reference_optimizer.zero_grad()
    for parameter,gradient in zip(reference.parameters(),next_gradients):parameter.grad=torch.from_numpy(gradient.copy())
    if semantics['maxGradientNorm'] is not None:torch.nn.utils.clip_grad_norm_(reference.parameters(),semantics['maxGradientNorm'])
    reference_optimizer.step()
    for name,parameter in reference.named_parameters():
        np.testing.assert_array_equal(state.parameters[name].data,resumed.parameters[name].data)
        np.testing.assert_allclose(state.parameters[name].data,parameter.detach().numpy(),rtol=1e-4,atol=2e-6)
    for current,label in [(state,'continuous'),(resumed,'resumed')]:
        CheckpointState.save_checkpoint(current,root/f'{label}_step2_checkpoint',include_optimizer_state=True)
    continuous=checkpoint_optimizer_state(root/'continuous_step2_checkpoint',specs,2)
    restored=checkpoint_optimizer_state(root/'resumed_step2_checkpoint',specs,2)
    for name,parameter in reference.named_parameters():
        if int(reference_optimizer.state[parameter]['step'])!=2: raise ValueError('TRAINING_OPTIMIZER_STEP_INVALID')
        for slot,key in [('momentum0','exp_avg'),('momentum1','exp_avg_sq')]:
            np.testing.assert_array_equal(continuous[name][slot],restored[name][slot])
            np.testing.assert_allclose(continuous[name][slot],reference_optimizer.state[parameter][key].numpy(),rtol=1e-4,atol=1e-8)


def verify_backward_parity(root, model, prepared, contracts, options):
    """Compare actual Source and ORT gradients with dropout disabled in both.

    Packaged training still retains dropout. This separate scratch graph removes
    independent RNG streams from a numerical derivative comparison.
    """
    import numpy as np
    import torch
    import onnx
    from onnxruntime.training.api import CheckpointState, Module
    graph = onnx.load(root/'training_model.onnx')
    for index, node in enumerate(graph.graph.node):
        if node.op_type in ('Dropout', 'DropoutGrad'):
            name = f'fedops_parity_dropout_{index}'
            graph.graph.initializer.append(onnx.numpy_helper.from_array(np.array(0., dtype=np.float32), name))
            node.input[1 if node.op_type == 'Dropout' else 2] = name
    path = root/'deterministic_backward.onnx'
    onnx.save(graph, path)
    reference = copy.deepcopy(model).train()
    for layer in reference.modules():
        if isinstance(layer, torch.nn.modules.dropout._DropoutNd): layer.p = 0.
    state = CheckpointState.load_checkpoint(root/'checkpoint')
    module = Module(path, state, root/'eval_model.onnx', session_options=options)
    shape = tuple(prepared.probe.shape[1:])
    if hasattr(prepared,'conversion_contract'):
        generator=torch.Generator().manual_seed(1701)
        probes=[(prepared.probe,getattr(prepared,'verification_targets'))]
        # Random probes avoid artificially repeated pooling maxima from a linear
        # spatial ramp. The actual source data/targets are always checked first;
        # tolerances and every gradient comparison remain unchanged.
        probes.extend((torch.randn(batch,*shape,generator=generator)*scale,
            diagnostic_targets(batch,contracts)) for batch,scale in [(1,0.),(2,1.),(4,100.),(3,1e-6)])
    else:
        probes=[(torch.linspace(-scale,scale,batch*math.prod(shape),dtype=torch.float32).reshape(batch,*shape),
            diagnostic_targets(batch,contracts)) for batch,scale in [(1,0.),(2,1.),(4,100.),(3,1e-6)]]
    for probe,labels in probes:
        reference.zero_grad()
        expected = prepared.reference_forward(reference, probe)
        expected_loss = reference_loss(expected, torch.from_numpy(labels), contracts)
        expected_loss.backward()
        module.train(); module.lazy_reset_grad()
        loss, logits = module(probe.numpy(), labels)
        np.testing.assert_allclose(logits, expected.detach().numpy(), rtol=1e-4, atol=1e-5)
        np.testing.assert_allclose(loss, expected_loss.detach().numpy(), rtol=1e-5, atol=1e-6)
        for name, parameter in reference.named_parameters():
            np.testing.assert_allclose(state.parameters[name].grad, parameter.grad.numpy(), rtol=1e-3, atol=2e-5,
                err_msg='TRAINING_BACKWARD_PARITY_FAILED: '+name)


def build_training(prepared, contracts, source, run_id, destination):
    import numpy as np
    import torch
    import onnx
    import onnxruntime as ort
    try:
        from onnxruntime.training import artifacts, onnxblock
        from onnxruntime.training.api import CheckpointState, Module, Optimizer
    except ImportError:
        raise ValueError('ORT_TRAINING_DEPENDENCY_REQUIRED') from None
    if ort.__version__ != ORT_VERSION: raise ValueError('ORT_TRAINING_VERSION_UNSUPPORTED')
    semantics=training_semantics(contracts)
    model=copy.deepcopy(prepared.model).cpu()
    specs=prepared.parameter_specs;names=[s['name'] for s in specs]
    if (list(model.state_dict()) != names or [n for n,p in model.named_parameters() if p.requires_grad] != names):
        raise ValueError('TRAINING_COMPLETE_PARAMETER_SCOPE_REQUIRED')
    if any(spec['dtype'] != 'float32' for spec in specs): raise ValueError('TRAINING_DTYPE_UNSUPPORTED')
    arrays=[prepared.weights[n].detach().cpu().numpy().copy() for n in names]
    arrays=codec_roundtrip(arrays,specs)
    model.load_state_dict({n:torch.from_numpy(a) for n,a in zip(names,arrays)},strict=True)
    root=Path(destination);root.mkdir(parents=True,exist_ok=False)
    probe=prepared.probe.detach().cpu().float()
    # Legacy exporter preserves training Dropout. Never export an eval model as a backward graph.
    with torch.random.fork_rng():
        torch.manual_seed(1701)
        torch.onnx.export(model.train(),probe,root/'forward.onnx',opset_version=17,
            training=torch.onnx.TrainingMode.TRAINING,do_constant_folding=False,
            input_names=[prepared.model_input_name],output_names=[prepared.model_output_name],
            dynamic_axes={prepared.model_input_name:{0:'batch'},prepared.model_output_name:{0:'batch'}})
    graph=lower_maxpool1d(lower_instance_norm(onnx.load(root/'forward.onnx')))
    onnx.save(graph,root/'forward.onnx')
    artifacts.generate_artifacts(graph,requires_grad=names,loss=(artifacts.LossType.MSELoss if semantics['loss']=='MSELoss' else artifacts.LossType.CrossEntropyLoss),
        optimizer=onnxblock.optim.AdamW(eps=semantics['epsilon'],weight_decay=semantics['weightDecay'],
            clip_grad=onnxblock.optim.ClipGradNorm(semantics['maxGradientNorm']) if semantics['maxGradientNorm'] is not None else None),
        artifact_directory=root,additional_output_names=[prepared.model_output_name])
    # ORT's onnxblock defaults to HuggingFace mode (1), whose epsilon and
    # decay ordering differ. Source uses torch.optim.AdamW: select mode 0.
    optimizer_graph=onnx.load(root/'optimizer_model.onnx')
    for node in optimizer_graph.graph.node:
        if node.op_type=='AdamWOptimizer':
            for attribute in node.attribute:
                if attribute.name=='adam_mode':attribute.i=0
    onnx.save(optimizer_graph,root/'optimizer_model.onnx')
    # Keep the packaged checkpoint immutable while testing an independent state.
    state=CheckpointState.load_checkpoint(root/'checkpoint')
    options=ort.SessionOptions();options.intra_op_num_threads=1;options.inter_op_num_threads=1
    module=Module(root/'training_model.onnx',state,root/'eval_model.onnx',session_options=options)
    optimizer=Optimizer(root/'optimizer_model.onnx',module)
    optimizer.set_learning_rate(semantics['learningRate'])
    if {n for n,_ in state.parameters} != set(names): raise ValueError('TRAINING_CHECKPOINT_PARAMETER_SCOPE_MISMATCH')
    for n,a in zip(names,arrays):
        if not state.parameters[n].requires_grad: raise ValueError('TRAINING_FROZEN_PARAMETER')
        np.testing.assert_array_equal(state.parameters[n].data,a)
        state.parameters[n].data=a
    labels=getattr(prepared,'verification_targets',None)
    if labels is None: labels=diagnostic_targets(len(probe),contracts)
    verify_backward_parity(root, model, prepared, contracts, options)
    # Eval graph verifies the lowered forward numerics against the exact Source model.
    module.eval();eval_loss,logits=module(probe.numpy(),labels)
    model.eval()
    with torch.no_grad(): expected=prepared.reference_forward(model,probe).numpy()
    np.testing.assert_allclose(logits,expected,rtol=1e-4,atol=1e-5)
    expected_loss=reference_loss(torch.from_numpy(logits),torch.from_numpy(labels),contracts).item()
    np.testing.assert_allclose(float(eval_loss),expected_loss,rtol=1e-5,atol=1e-6)
    # Real backward. ORT and PyTorch use independent dropout RNG streams; compare
    # optimizer semantics using the SAME measured gradients rather than fake RNG parity.
    module.train();module.lazy_reset_grad();loss,train_logits=module(probe.numpy(),labels)
    if not np.isfinite(loss): raise ValueError('TRAINING_NONFINITE_LOSS')
    np.testing.assert_allclose(float(loss),reference_loss(
        torch.from_numpy(train_logits),torch.from_numpy(labels),contracts).item(),rtol=1e-5,atol=1e-6)
    gradients=[]
    for n,spec in zip(names,specs):
        grad=state.parameters[n].grad
        if grad is None or not np.isfinite(grad).all() or list(grad.shape)!=spec['shape']:
            raise ValueError('TRAINING_GRADIENT_INVALID')
        gradients.append(grad.copy())
    reference=copy.deepcopy(model).train()
    reference_optimizer=getattr(torch.optim,semantics['optimizer'])(reference.parameters(),lr=semantics['learningRate'],
        betas=tuple(semantics['betas']),eps=semantics['epsilon'],weight_decay=semantics['weightDecay'])
    for param,grad in zip(reference.parameters(),gradients):param.grad=torch.from_numpy(grad)
    if semantics['maxGradientNorm'] is not None:torch.nn.utils.clip_grad_norm_(reference.parameters(),semantics['maxGradientNorm'])
    reference_optimizer.step();optimizer.step()
    updated=[state.parameters[n].data.copy() for n in names]
    changed=sum(not np.array_equal(a,b) for a,b in zip(arrays,updated))
    if not changed: raise ValueError('TRAINING_PARAMETERS_NOT_UPDATED')
    for a,p in zip(updated,reference.parameters()):np.testing.assert_allclose(a,p.detach().numpy(),rtol=1e-4,atol=2e-6)
    decoded=codec_roundtrip(updated,specs)
    # Roundtrip updated parameters into a fresh Module/checkpoint, then compare eval.
    fresh=CheckpointState.load_checkpoint(root/'checkpoint')
    fresh_module=Module(root/'training_model.onnx',fresh,root/'eval_model.onnx',session_options=options)
    for n,a in zip(names,decoded):fresh.parameters[n].data=a
    CheckpointState.save_checkpoint(fresh,root/'roundtrip_checkpoint',include_optimizer_state=False)
    reloaded=CheckpointState.load_checkpoint(root/'roundtrip_checkpoint')
    for n,a in zip(names,decoded):np.testing.assert_array_equal(reloaded.parameters[n].data,a)
    module.eval();fresh_module.eval()
    for a,b in zip(module(probe.numpy(),labels),fresh_module(probe.numpy(),labels)):
        np.testing.assert_allclose(a,b,rtol=1e-6,atol=1e-6)
    verify_optimizer_resume(root,state,module,optimizer,reference,reference_optimizer,
        specs,gradients,probe,labels,options,semantics)
    files={f'model/{name}':(root/name).read_bytes() for name in
           ('training_model.onnx','eval_model.onnx','optimizer_model.onnx','checkpoint')}
    files['contracts/model_contract.json']=canonical_bytes(contracts['parameter'])
    files['contracts/optimizer_contract.json']=canonical_bytes(semantics)
    files['contracts/training_parameter_mapping.json']=canonical_bytes({
        'schemaVersion':'1.0.0','tensorType':'numpy.ndarray','order':'source-parameter-signature',
        'optimizerStatePolicy':semantics['optimizerStatePolicy'],
        'modelInput':prepared.model_input_name,
        'targetInput':next(n for n in module.input_names() if n!=prepared.model_input_name),
        'modelOutput':prepared.model_output_name,
        'trainingOutputs':module.output_names(),
        'parameters':[{'index':index,'sourceName':spec['name'],'ortCheckpointName':spec['name'],
            'inferenceInput':f'param_{index:02d}','shape':spec['shape'],'dtype':spec['dtype']}
            for index,spec in enumerate(specs)]})
    proof={'schemaVersion':'1.0.0','scope':'server-training','builderProfile':PROFILE,
        'runtimeTarget':{'id':TARGET_ID,'version':TARGET_VERSION},'ortVersion':ORT_VERSION,
        'sourceIdentityDigest':source['sourceIdentityDigest'],'conversionRunId':run_id,
        'modelVersionId':source['modelVersionId'],'parameterSignatureFingerprint':source['parameterSignatureFingerprint'],
        'parameterCount':len(specs),'changedParameterTensorCount':changed,'loss':float(loss),
        'maxAbsError':float(np.max(np.abs(logits-expected))), 'semantics':semantics,
        'checks':{k:'PASS' for k in CHECKS},'files':inventory(files),
        'capabilities':sorted(CAPABILITIES),'deviceInferenceVerified':False,'deviceTrainingVerified':False}
    proof['verificationDigest']=digest(proof)
    files['contracts/server_verification.json']=canonical_bytes(proof)
    return files,proof


def verify_training_proof(proof, payloads, source, run_id):
    """Revalidate trusted builder output before Snapshot or Registry projection."""
    if (proof.get('verificationDigest') != digest({k:v for k,v in proof.items() if k!='verificationDigest'}) or
        proof.get('scope')!='server-training' or proof.get('builderProfile')!=PROFILE or
        proof.get('runtimeTarget')!={'id':TARGET_ID,'version':TARGET_VERSION} or proof.get('ortVersion')!=ORT_VERSION or
        proof.get('sourceIdentityDigest')!=source['sourceIdentityDigest'] or proof.get('conversionRunId')!=run_id or
        proof.get('modelVersionId')!=source['modelVersionId'] or
        proof.get('parameterSignatureFingerprint')!=source['parameterSignatureFingerprint'] or
        proof.get('capabilities')!=sorted(CAPABILITIES) or proof.get('deviceInferenceVerified') is not False or
        proof.get('deviceTrainingVerified') is not False or proof.get('checks')!={k:'PASS' for k in CHECKS}):
        raise ValueError('SERVER_TRAINING_VERIFICATION_INVALID')
    required={'model/training_model.onnx','model/eval_model.onnx','model/optimizer_model.onnx',
              'model/checkpoint','contracts/model_contract.json','contracts/optimizer_contract.json','contracts/training_parameter_mapping.json'}
    if len(proof['files'])!=len(required) or {f['path'] for f in proof['files']}!=required:raise ValueError('SERVER_TRAINING_INVENTORY_INVALID')
    for row in proof['files']:
        data=payloads[row['path']]
        if len(data)!=row['size'] or hashlib.sha256(data).hexdigest()!=row['sha256']:
            raise ValueError('SERVER_TRAINING_FILE_CHANGED')
    mapping=json.loads(payloads['contracts/training_parameter_mapping.json'])
    specs=json.loads(payloads['contracts/model_contract.json'])['tensors']
    if (proof['parameterCount']!=len(specs) or digest(specs)!=source['parameterSignatureFingerprint'] or
            not 0 < proof['changedParameterTensorCount'] <= len(specs)):
        raise ValueError('SERVER_TRAINING_PARAMETER_SCOPE_INVALID')
    if (mapping.get('order')!='source-parameter-signature' or
            mapping.get('optimizerStatePolicy')!=proof['semantics']['optimizerStatePolicy'] or
            mapping['tensorType']!='numpy.ndarray' or len(mapping['parameters'])!=len(specs) or
            any(row!={'index':index,'sourceName':spec['name'],'ortCheckpointName':spec['name'],
                'inferenceInput':f'param_{index:02d}','shape':spec['shape'],'dtype':spec['dtype']}
                for index,(row,spec) in enumerate(zip(mapping['parameters'],specs)))):
        raise ValueError('SERVER_TRAINING_PARAMETER_MAPPING_INVALID')
    if json.loads(payloads['contracts/optimizer_contract.json'])!=proof['semantics']:
        raise ValueError('SERVER_TRAINING_SEMANTICS_CHANGED')


def runtime_requirements(base, proof):
    return {**base,'targetSelection':'selected','target':proof['runtimeTarget'],
            'requiredCapabilities':sorted(set(base.get('requiredCapabilities',[])) | CAPABILITIES),'publicationPolicy':POLICY,'serverVerification':proof}


def runtime_evidence(snapshot):
    requirements=snapshot['contracts']['runtimeRequirements'];proof=requirements['serverVerification']
    binding=snapshot['sourceBinding']
    artifact_inventory=requirements.get('artifactInventory',proof['files'])
    body={'scope':'server-training','schemaVersion':'1.0.0','capabilities':sorted(CAPABILITIES),
        'artifactProtocols':['ordered-npy-fitins-fitres-v1','ort-training-checkpoint-v1'],
        'sourceBindingDigest':digest({'sourceIdentityDigest':binding['sourceIdentityDigest'],
            'conversionRunId':binding['conversionRunId'],'bundleSha256':binding['bundleSha256'],
            'target':proof['runtimeTarget'],'modelIdentity':snapshot['modelIdentity'],
            'artifactInventory':artifact_inventory,'serverVerificationDigest':proof['verificationDigest']}),
        'serverVerificationDigest':proof['verificationDigest'],'artifactInventoryDigest':digest(artifact_inventory),
        'ortVersion':proof['ortVersion'],'androidAbis':[], 'deviceCertification':'not-certified'}
    return {**body,'evidenceDigest':digest(body)}


def capability_manifest():
    """Server proof scope, never a claim about an installed Android application."""
    return {'schemaVersion':'1.0.0','builderProfile':PROFILE,'ortVersion':ORT_VERSION,'sourceSchemas':['1.0.0','1.1.0','1.2.0'],
            'losses':{'CrossEntropyLoss':{'targetDtype':'int64','targetShape':'batch','reduction':'mean'},
                      'MSELoss':{'sourceSchema':'1.2.0','targetDtype':'float32','targetShape':'exact-output-shape-no-broadcast','reduction':'mean','androidMinimumAbi':'3.0.0'}},
            'parameterDtype':'float32','parameterScope':'all-trainable-no-buffers',
            'shapePolicy':'bounded-fixed-sample-shapes-dynamic-batch-only','maximumSampleRank':6,
            'maximumSampleElements':16000000,'sourceBatchSizeRange':[1,1024],
            'graphTopology':'declared-sequential-FX-path; unsupported branching rejected',
            'optimizers':{'Adam':{'betas':[.9,.999],'weightDecay':0.},'AdamW':{'betas':[.9,.999]}},
            'operatorPolicy':'declared-supported-operators-and-successful-ORT-gradient-proof',
            'requiredProofChecks':list(CHECKS),'deviceTrainingVerified':False}
