"""Release-source adapter for the existing trusted Generic exporter and bundle builder."""
import json
from pathlib import Path
import sys
from .android_source import verify_inputs, atomic_json, verify_runtime_protocol, digest, canonical_bytes, require_builder_configuration
from .device_conversion_orchestrator import trusted_registry
from .device_conversion_generic import export_and_verify
from .device_conversion_bundle import build_verification_bundle


def convert_source(directory: Path, *, verify_declaration=None) -> dict:
    request = directory / 'builder-request.json'
    profile = json.loads(request.read_text())['builderProfile'] if request.exists() else 'inference'
    if profile not in ('inference','ort-training-v1'): raise ValueError('BUILDER_PROFILE_UNSUPPORTED')
    source = json.loads((directory / 'source-provenance.json').read_text())
    inventory = json.loads((directory / 'source-inventory.json').read_text())
    inputs = directory / 'input'
    manifest = verify_inputs(inputs, source, inventory)
    converter_configuration = require_builder_configuration(inputs, source)
    declaration_path = directory / 'authorized-declaration.json'
    authorized = None
    if declaration_path.exists():
        from .authorized_source_declaration import read_authorized_declaration
        authorized = read_authorized_declaration(declaration_path, inputs, source, verify_declaration)
    if manifest.get('architecture') in ('fedops.declarative-torch-graph:v1','federated_task.local_training.model:build_model'):
        from .android_conversion_sandbox import restrict_worker
        restrict_worker()
    runtime_inventory = json.loads((directory / 'runtime-inventory.json').read_text())
    catalog = json.loads((directory / 'source-catalog.json').read_text())
    verify_runtime_protocol(inputs, runtime_inventory, source)
    if digest(catalog) != source['sourceCatalogDigest']:
        raise ValueError('SOURCE_CATALOG_MISMATCH')
    provider = trusted_registry().select(framework=manifest['framework'],
        architecture_id=manifest['architecture'], model_manifest=manifest,
        required_capabilities={'local-inference', 'explicit-parameter-inputs'})
    if not callable(provider.validate_model_identity):
        raise ValueError('PROVIDER_MODEL_VALIDATION_REQUIRED')
    provider.validate_model_identity(manifest)
    prepared = provider.prepare(source_dir=inputs / 'federated_task',
                                checkpoint=inputs / 'model_release/model.safetensors')
    signature = manifest['parameterSignature']
    if (prepared.parameter_fingerprint != source['parameterSignatureFingerprint'] or
            prepared.parameter_specs != signature['tensors']):
        raise ValueError('SOURCE_PROVIDER_SIGNATURE_MISMATCH')
    release = {'binding':{'taskId':source['taskId'],'modelVersionId':source['modelVersionId']},
               'modelManifest':manifest,'catalog':catalog}
    if not callable(provider.declare_contracts) or not callable(provider.validate_contracts):
        raise ValueError('PROVIDER_CONTRACT_INTERFACE_REQUIRED')
    contracts = provider.declare_contracts(inputs, release)
    provider.validate_contracts(inputs, release, contracts)
    # Validate derived evaluation semantics before expensive graph export.
    verified_prepared = None
    formal_runtime = None
    derived_declaration = None
    if manifest.get('architecture') == 'federated_task.local_training.model:build_model':
        from .main_python_device_provider import device_declaration
        derived_declaration = device_declaration(inputs, contracts, require_evaluation=(profile == 'ort-training-v1'))
        if authorized is not None:
            from .authorized_source_declaration import apply_authorized_declaration
            apply_authorized_declaration(derived_declaration, contracts, authorized)
        if profile == 'ort-training-v1':
            from .verified_prepared_source import configured_prepared_source
            verified_prepared = configured_prepared_source(source, authorized, derived_declaration, inputs=inputs)
            if verified_prepared is not None:
                from .prepared_runtime_contract import build_prepared_runtime_contract
                formal_runtime = build_prepared_runtime_contract(inputs, source, manifest, prepared,
                                                                derived_declaration, verified_prepared)
    elif authorized is not None:
        raise ValueError('EXTERNAL_DECLARATION_ARCHITECTURE_UNSUPPORTED')
    stage = directory / 'output-staging'
    stage.mkdir(mode=0o700)
    report = export_and_verify(prepared, stage / 'graph')
    verify_inputs(inputs, source, inventory)
    verify_runtime_protocol(inputs, runtime_inventory, source)
    # Preserve ordered tensor semantics independently of archive/map iteration order.
    import io
    import numpy as np
    archive = io.BytesIO()
    arrays = {f'param_{index:02d}':prepared.weights[t['name']].detach().cpu().numpy()
              for index,t in enumerate(signature['tensors'])}
    np.savez(archive, **arrays)
    with np.load(io.BytesIO(archive.getvalue()), allow_pickle=False) as decoded:
        if decoded.files != list(arrays) or any(not np.array_equal(decoded[k], v) for k,v in arrays.items()):
            raise ValueError('PARAMETER_ARCHIVE_ROUNDTRIP_FAILED')
    extra_files = {'model/initial_parameters.npz':archive.getvalue(),
        'model/initial_parameters.safetensors':(inputs / 'model_release/model.safetensors').read_bytes(),
        'contracts/preprocessing.json':canonical_bytes(contracts['preprocessing']),
        'contracts/data.json':canonical_bytes(contracts['data']),
        'contracts/class_mapping.json':canonical_bytes({'classMap':contracts['data'].get('classMap')}),
        'contracts/training.json':canonical_bytes({k:v for k,v in contracts['training'].items() if k != 'taskConfiguration'}),
        'contracts/runtime_requirements.json':canonical_bytes(contracts['runtimeRequirements'])}
    from .android_conversion_contract import DECLARATION, ARCHITECTURE
    if converter_configuration.get('bindingPolicy') == 'exact-converter-source-v1':
        extra_files['contracts/conversion_backend.json'] = canonical_bytes(converter_configuration)
    if manifest.get('architecture') == ARCHITECTURE:
        from .android_conversion_contract import declaration_name
        extra_files['contracts/conversion.json'] = (inputs / declaration_name(inputs)).read_bytes()
        from .android_conversion_contract import conversion_input,load_declaration,parameter_contract
        extra_files['contracts/conversion_input.json'] = canonical_bytes(conversion_input(source,manifest,load_declaration(inputs)))
        extra_files['contracts/generic_parameter_contract.json'] = canonical_bytes(parameter_contract(prepared.model))
    if manifest.get('architecture') == 'federated_task.local_training.model:build_model':
        from .main_python_device_provider import VERSION
        from .android_conversion_contract import parameter_contract
        extra_files['contracts/conversion.json'] = canonical_bytes(derived_declaration)
        if formal_runtime is not None:
            declaration, runtime_input, probes = formal_runtime
            extra_files['contracts/conversion.json'] = canonical_bytes(declaration)
            extra_files['contracts/conversion_input.json'] = canonical_bytes(runtime_input)
            extra_files['contracts/conversion-probes.npz'] = probes
            from .prepared_runtime_contract import bind_runtime_requirements
            bind_runtime_requirements(contracts['runtimeRequirements'], declaration)
        if authorized is not None:
            extra_files['contracts/source-declaration-authorization.json'] = canonical_bytes(authorized)
        if verified_prepared is not None:
            extra_files['contracts/prepared-source-evidence.json'] = canonical_bytes(verified_prepared)
        extra_files['contracts/generic_parameter_contract.json'] = canonical_bytes(parameter_contract(prepared.model))
        extra_files['contracts/model_descriptor.json'] = canonical_bytes({
            'schemaVersion':'1.0.0','builder':'fedops.pytorch.main-python.v1','builderVersion':VERSION,
            'sourceIdentityDigest':source['sourceIdentityDigest'],'modelVersionId':source['modelVersionId'],
            'input':contracts['data']['descriptor']['input'],'output':contracts['runtimeRequirements']['pythonExecutionContract']['output'],
            'parameters':prepared.parameter_specs,'verificationProbe':'synthetic-compatibility-only'})
    training_proof = None
    if profile == 'ort-training-v1':
        from .server_training import build_training, runtime_requirements, training_semantics
        contracts['training']['executionSemantics'] = training_semantics(contracts)
        extra_files['contracts/training.json'] = canonical_bytes({k:v for k,v in contracts['training'].items() if k != 'taskConfiguration'})
        training_files, training_proof = build_training(prepared, contracts, source, directory.name, stage / 'training')
        extra_files.update(training_files)
        extra_files['contracts/runtime_requirements.json'] = canonical_bytes(runtime_requirements(contracts['runtimeRequirements'], training_proof))
    report.update(taskId=source['taskId'], modelVersionId=source['modelVersionId'],
        modelSha256=source['checkpointSha256'], sourceFingerprint=source['sourceInventoryDigest'],
        parameterSignatureFingerprint=source['parameterSignatureFingerprint'],
        parameterCount=signature['tensorCount'])
    atomic_json(stage / 'conversion_report.json', report)
    require_builder_configuration(inputs, source)
    bundle = build_verification_bundle(onnx_path=Path(report['onnxPath']),
        report_path=stage / 'conversion_report.json',
        release=release, destination=stage / 'bundle', source_provenance=source, extra_files=extra_files)
    result = {k:v for k,v in bundle.items() if k not in ('archivePath', 'bundlePath')}
    result.update(sourceProvenance=source, sourceIdentityDigest=source['sourceIdentityDigest'],
        runId=directory.name, modelIdentity={k:source[k] for k in ('taskId','modelVersionId',
        'checkpointSha256','parameterSignatureFingerprint')},
        onnxNumerics=report['gates']['onnxNumerics'], parameterVerification=report['gates']['parameterIdentity'],
        parameterCount=signature['tensorCount'], maxAbsError=report['maxAbsError'],
        parameterArchiveVerification='PASS',
        builderProfile=profile, serverTrainingVerification=training_proof,
        downloadable=True, published=False, deviceInferenceVerified=False, deviceTrainingVerified=False)
    if authorized is not None:
        result['externalDeclarationAuthorizationDigest'] = digest(authorized)
    if verified_prepared is not None:
        result['preparedSourceEvidenceDigest'] = digest(verified_prepared)
        if (directory / 'semantic-evidence.json').is_file():
            result['semanticCertificateId'] = verified_prepared['semanticCertificateId']
    atomic_json(stage / 'result.json', result)
    # The coordinator revalidates the remote Release before promoting this directory.
    return result


if __name__ == '__main__':
    try:
        from .authorized_source_declaration import configured_declaration_verifier
        directory = Path(sys.argv[1]).resolve(strict=True)
        source = json.loads((directory / 'source-provenance.json').read_text())
        print(json.dumps(convert_source(directory, verify_declaration=configured_declaration_verifier(source))))
    except Exception as error:
        # Exporter errors may embed source tensors/paths. Expose only trusted codes.
        code = 'RUNTIME_CAPABILITY_MISMATCH' if isinstance(error,MemoryError) or 'out of memory' in str(error).lower() else str(error)
        from studio_runtime.android_conversion_contract import ERRORS
        if code in ERRORS:
            print(json.dumps({'code':code}),file=sys.stderr);sys.exit(1)
        allowed = {'ORT_TRAINING_DEPENDENCY_REQUIRED','ORT_TRAINING_VERSION_UNSUPPORTED',
            'TRAINING_PROTOCOL_UNSUPPORTED','TRAINING_COMPLETE_PARAMETER_SCOPE_REQUIRED',
            'TRAINING_DTYPE_UNSUPPORTED','TRAINING_NORMALIZATION_RANK_UNSUPPORTED',
            'TRAINING_LEARNING_RATE_INVALID','TRAINING_PARAMETERS_NOT_UPDATED',
            'TRAINING_NONFINITE_LOSS','TRAINING_GRADIENT_INVALID','SOURCE_CONVERSION_CONFIGURATION_CHANGED'}
        if code.startswith(('EXTERNAL_DECLARATION_', 'DATA_EVIDENCE_', 'PREPARED_SOURCE_', 'FORMAL_PREPARED_')) and code.isupper(): allowed.add(code)
        print(json.dumps({'code':code if code in allowed else 'SOURCE_ARTIFACT_BUILD_OR_VERIFICATION_FAILED'}),file=sys.stderr)
        raise SystemExit(1)
