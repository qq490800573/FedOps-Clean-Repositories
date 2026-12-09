"""Lower verified Main-derived datasets to the declared Android training ABI."""
from copy import deepcopy
import hashlib
from .formal_training_profile import resolve_source_evaluation
from .main_python_device_provider import config, contract_evidence_files
from .tensor_regression_source import export_source
from .android_conversion_contract import validate


def _prepared_classification(manifest, prepared, derived, mapping, evaluation):
    import io
    import numpy as np
    import torch
    from .android_conversion_contract import ARCHITECTURE, build_model, parameter_contract
    from .owner_source_export import graph_nodes
    from .server_training import CAPABILITIES

    data = derived['data']
    raw = data['rawSourceDeclaration']
    target = data['target']
    if (raw['declaration']['decoder'] != 'idx-pair' or raw['declarationDigest'] != mapping['sourceDeclarationDigest']
            or data['preprocessing'] != [{'op': 'identity'}] or target['semantic'] != 'class-index'
            or target['dtype'] != 'int64' or target['shape'] != [] or prepared.parameter_specs != manifest['parameterSignature']['tensors']
            or prepared.parameter_fingerprint != manifest['parameterSignature']['fingerprint']):
        raise ValueError('FORMAL_PREPARED_CLASSIFICATION_MISMATCH')
    shape = data['input']['shape']
    classes = target['classes']
    if (len(shape) != 3 or raw['declaration']['mapping']['layout'] != 'prepend-single-channel'
            or evaluation['classes'] != len(classes) or derived['model']['output']['shape'] != [len(classes)]):
        raise ValueError('FORMAL_PREPARED_CLASSIFICATION_MISMATCH')
    model_input = dict(name=prepared.model_input_name, shape=shape, axes=['channel', 'height', 'width'],
                       dtype='float32', encoding='numeric-tensor')
    # prepare() supplies bounded synthetic model-input probes; no user dataset is read here.
    x = prepared.probe.detach().cpu()
    labels = np.asarray(prepared.verification_targets)
    if (x.dtype != torch.float32 or list(x.shape[1:]) != shape or not 2 <= len(x) <= 1024
            or not torch.isfinite(x).all() or labels.dtype != np.int64 or labels.shape != (len(x),)
            or (labels < 0).any() or (labels >= len(classes)).any()):
        raise ValueError('FORMAL_PREPARED_PROBE_MISMATCH')
    stream = io.BytesIO()
    np.savez(stream, inputs=x.numpy(), targets=labels)
    probes = stream.getvalue()
    c = {
        'schemaVersion': '1.1.0',
        'model': {'format': ARCHITECTURE, 'frameworkVersion': torch.__version__.split('+')[0],
                  'nodes': graph_nodes(prepared.model), 'bufferPolicy': 'reject-for-training',
                  'input': model_input, 'output': dict(name=prepared.model_output_name, shape=[len(classes)],
                                                       axes=['class'], dtype='float32', encoding='numeric-tensor')},
        'data': {'decoder': 'tensor-npz-v1', 'input': dict(model_input),
                 'target': {**target, 'shape': [1], 'axes': ['target'], 'encoding': 'class-index'},
                 'preprocessing': data['preprocessing'], 'sourceMapping': mapping['sourceMapping'],
                 'rawSourceDeclaration': raw, 'split': mapping['split'], 'batching': mapping['batching'],
                 'verificationSplit': {'trainIndices': list(range(len(x)-1)), 'evalIndices': [len(x)-1]},
                 'verificationData': {'path': 'contracts/conversion-probes.npz', 'stage': 'model-input',
                                      'sha256': hashlib.sha256(probes).hexdigest()}},
        'training': deepcopy(derived['training']),
        'runtime': {k: derived['runtime'][k] for k in ('ortVersion', 'artifactSchema')}
                   | {'provider': 'onnxruntime-training-cpu', 'requiredCapabilities': sorted(CAPABILITIES)},
    }
    validate(c)
    rebuilt = build_model(c)
    signature = parameter_contract(rebuilt)['signature']
    if any(signature[k] != manifest['parameterSignature'][k] for k in ('fingerprint', 'tensorCount', 'tensors')):
        raise ValueError('FORMAL_PREPARED_PARAMETER_MISMATCH')
    rebuilt.load_state_dict(prepared.model.state_dict(), strict=True)
    rebuilt.eval()
    with torch.no_grad():
        result = rebuilt(x)
        expected = prepared.reference_forward(prepared.model, x)
        if (list(result.shape) != [len(x), len(classes)] or not torch.isfinite(result).all()
                or not torch.allclose(result, expected, rtol=1e-5, atol=1e-6)):
            raise ValueError('FORMAL_PREPARED_MODEL_MISMATCH')
    return c, probes


def build_prepared_runtime_contract(inputs, source, manifest, prepared, derived, evidence):
    training = deepcopy(derived['training'])
    evaluation = training.pop('sourceEvaluation')
    path = evaluation['sourcePath']
    actual = resolve_source_evaluation(
        (inputs / path).read_bytes(), derived['model']['output']['shape'], training['loss'])
    if actual != evaluation or evidence['source']['sourceIdentityDigest'] != source['sourceIdentityDigest']:
        raise ValueError('FORMAL_PREPARED_SOURCE_MISMATCH')
    if evaluation['recipe'] == 'classification-weighted-f1-v1':
        mapping = evidence['preparedMapping']
        loader = inputs / 'federated_task/local_training/data_preparation.py'
        if hashlib.sha256(loader.read_bytes()).hexdigest() != mapping['sourceDataContractSha256']:
            raise ValueError('FORMAL_PREPARED_SOURCE_MISMATCH')
        contract, probes = _prepared_classification(manifest, prepared, derived, mapping, evaluation)
        return contract, _runtime_input(contract, source), probes
    if evaluation['recipe'] != 'scalar-regression-tolerance-v1' or evaluation['outputShape'] != [1]:
        raise ValueError('FORMAL_PREPARED_RUNTIME_UNSUPPORTED')
    parameters = training['optimizerParameters']
    if training['optimizer'] != 'Adam' or parameters['weightDecay'] != 0:
        raise ValueError('FORMAL_PREPARED_OPTIMIZER_UNSUPPORTED')
    mapping = evidence['preparedMapping']
    captured = {name: hashlib.sha256((inputs / name).read_bytes()).hexdigest()
                for name in contract_evidence_files(inputs)}
    csv_path = 'federated_task/local_training/data_preparation.py'
    if captured[csv_path] != mapping['sourceDataContractSha256']:
        raise ValueError('FORMAL_PREPARED_SOURCE_MISMATCH')
    # These exact model data loader bytes were independently verified and pinned
    # in the operator evidence policy. The conversion worker has no network.
    raw = (inputs / csv_path).read_bytes()
    if hashlib.sha256(raw).hexdigest() != captured[csv_path]:
        raise ValueError('FORMAL_PREPARED_SOURCE_MISMATCH')
    from types import SimpleNamespace
    namespace = {'__name__': 'approved_prepared_runtime_source'}
    exec(compile(raw, csv_path, 'exec'), namespace)
    training.update(
        fitEvaluationPolicy='main-python-v1', federatedEvaluationPartition='test',
        evaluationContract=dict(
            schemaVersion='1.0.0', sourcePath=path, sourceSha256=evaluation['sourceSha256'],
            functionSha256=evaluation['functionAstSha256'], policy='tensor-error-tolerance-v1',
            denominator='examples', primaryMetric=evaluation['primaryMetric'],
            additionalMetrics=evaluation['additionalMetrics'], absoluteTolerance=evaluation['absoluteTolerance'],
            relativeTolerance=evaluation['relativeTolerance']),
    )
    probes = {}
    exported = export_source(
        inputs, prepared.model, SimpleNamespace(**namespace), config(inputs), manifest,
        manifest.get('runtimeProfile'), captured, training, write=False, probe_output=probes,
        evaluation_contract=training['evaluationContract'])
    contract = exported['contract']
    data = contract['data']
    if (data['split'] != mapping['split'] or data['batching'] != mapping['batching']
            or [feature['name'] for feature in data['sourceFeatures']] != mapping['sourceMapping']['featureColumns']):
        raise ValueError('FORMAL_PREPARED_SAMPLING_MISMATCH')
    data['sourceMapping'] = mapping['sourceMapping']
    data['verificationData']['path'] = 'contracts/conversion-probes.npz'
    data['input']['name'] = contract['model']['input']['name'] = prepared.model_input_name
    contract['model']['output']['name'] = prepared.model_output_name
    validate(contract)
    return contract, _runtime_input(contract, source), probes['npz']


def _runtime_input(contract, source):
    return {
        'schemaVersion': contract['schemaVersion'],
        'source': {key: source[key] for key in (
            'taskId', 'releaseId', 'revision', 'modelVersionId', 'checkpointSha256',
            'sourceIdentityDigest', 'sourceInventoryDigest', 'parameterSignatureFingerprint')},
        **contract,
    }


def bind_runtime_requirements(requirements, declaration):
    from .android_source import digest

    validate(declaration)
    required = set(declaration['runtime']['requiredCapabilities'])
    requirements['requiredCapabilities'] = sorted(set(requirements['requiredCapabilities']) | required)
    requirements['conversionContractDigest'] = digest(declaration)
    requirements['androidApplicationAbi'] = {
        'id': 'fedops.android.manifest-ort-training', 'minimumVersion': '3.0.0',
        'verification': 'requires-independent-review-and-device-evidence',
    }


def verify_prepared_runtime_bundle(inputs, source, contracts, result, bundle, *, publication_time=None):
    import json
    from .android_source import digest
    from .authorized_source_declaration import (
        apply_authorized_declaration, configured_declaration_verifier, read_authorized_declaration)
    from .main_python_device_provider import device_declaration
    from .verified_prepared_source import configured_prepared_source

    stored = json.loads(bundle.read('contracts/prepared-source-evidence.json'))
    if digest(stored) != result['preparedSourceEvidenceDigest']:
        raise ValueError('FORMAL_PREPARED_EVIDENCE_CHANGED')
    authorized = read_authorized_declaration(
        inputs.parent / 'authorized-declaration.json', inputs, source, configured_declaration_verifier(source, publication_time=publication_time))
    if digest(authorized) != result.get('externalDeclarationAuthorizationDigest'):
        raise ValueError('FORMAL_PREPARED_SOURCE_MISMATCH')
    derived = device_declaration(inputs, contracts, require_evaluation=True)
    apply_authorized_declaration(derived, contracts, authorized)
    if configured_prepared_source(source, authorized, derived, inputs=inputs, publication_time=publication_time) != stored:
        raise ValueError('FORMAL_PREPARED_EVIDENCE_CHANGED')
    declaration = json.loads(bundle.read('contracts/conversion.json'))
    bind_runtime_requirements(contracts['runtimeRequirements'], declaration)
    mapping = stored['preparedMapping']
    if any(declaration['data'][key] != mapping[key] for key in ('split', 'batching', 'sourceMapping')):
        raise ValueError('FORMAL_PREPARED_SAMPLING_MISMATCH')
    if hashlib.sha256(bundle.read('contracts/conversion-probes.npz')).hexdigest() != (
            declaration['data']['verificationData']['sha256']):
        raise ValueError('FORMAL_PREPARED_PROBE_MISMATCH')
