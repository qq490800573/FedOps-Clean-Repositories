"""Read-only Snapshot v2 construction from a verified immutable source Bundle."""
import json
import copy
import hashlib
from pathlib import Path
from .android_source import verify_inputs, verify_runtime_protocol, digest, open_source_archive
from .android_source_jobs import checked_release_bundle
from .device_contract_snapshot import build_snapshot
from .device_conversion_orchestrator import trusted_registry
from .device_execution_evidence import collect_execution_evidence


def source_snapshot_root(root: Path, source: dict) -> Path:
    scope = {k:source[k] for k in ('serverId','accountKey','localProjectId')}
    return root / 'source-scopes' / digest(scope)


def snapshot_contracts(contracts):
    """Project the trusted declarative DSL into Snapshot's existing review schema.

    Bundle contracts stay byte-identical. These are spelling/protocol metadata
    aliases, never a replacement of preprocessing, optimizer or FIT semantics.
    """
    if contracts['preprocessing'].get('protocolId') != 'declarative-tensor-v1':
        return contracts
    projected = copy.deepcopy(contracts)
    for step in projected['preprocessing']['steps']:
        if not isinstance(step.get('op'), str) or not step['op']:
            raise ValueError('SOURCE_PREPROCESSING_OPERATION_REQUIRED')
        if 'operation' in step and step['operation'] != step['op']:
            raise ValueError('SOURCE_PREPROCESSING_OPERATION_CONFLICT')
        step['operation'] = step['op']
    protocol = projected['training']['fitInsProtocol']
    if protocol.get('fields') != {'batch_size':'int','local_epochs':'int','num_rounds':'int'}:
        raise ValueError('SOURCE_FIT_INS_PROTOCOL_UNSUPPORTED')
    if protocol.get('origin', 'server-campaign-fit-ins') != 'server-campaign-fit-ins':
        raise ValueError('SOURCE_FIT_INS_ORIGIN_MISMATCH')
    protocol['origin'] = 'server-campaign-fit-ins'
    return projected


def build_source_snapshot(root: Path, run: dict, *, publication_time=None) -> dict:
    if (run.get('kind') != 'generic-device-artifact-verify' or run.get('status') != 'succeeded'):
        raise ValueError('VERIFIED_RELEASE_BUNDLE_REQUIRED')
    result = run.get('result') or {}
    if (result.get('runId') != run.get('runId') or result.get('onnxNumerics') != 'PASS' or
            result.get('parameterVerification') != 'PASS' or result.get('parameterArchiveVerification') != 'PASS'):
        raise ValueError('VERIFIED_RELEASE_BUNDLE_REQUIRED')
    archive = checked_release_bundle(root, result)
    source = result['sourceProvenance']
    directory = archive.parents[2]
    inputs = directory / 'input'
    inventory = json.loads((directory / 'source-inventory.json').read_text())
    runtime_inventory = json.loads((directory / 'runtime-inventory.json').read_text())
    catalog = json.loads((directory / 'source-catalog.json').read_text())
    if digest(catalog) != source['sourceCatalogDigest']:
        raise ValueError('SOURCE_CATALOG_MISMATCH')
    manifest = verify_inputs(inputs, source, inventory)
    verify_runtime_protocol(inputs, runtime_inventory, source)
    provider = trusted_registry().select(framework=manifest['framework'],
        architecture_id=manifest['architecture'], model_manifest=manifest,
        required_capabilities={'local-inference','explicit-parameter-inputs'})
    if not all(callable(f) for f in (provider.declare_contracts,provider.validate_contracts)):
        raise ValueError('SOURCE_PROVIDER_CONTRACT_REQUIRED')
    paths = [row['path'] for row in inventory + runtime_inventory]
    evidence = collect_execution_evidence(inputs, paths,
        provider_id=provider.provider_id,provider_version=provider.version)
    release = {'modelManifest':manifest,'binding':{'taskId':source['taskId'],
        'modelVersionId':source['modelVersionId']},'catalog':catalog}
    contracts = provider.declare_contracts(inputs,release)
    provider.validate_contracts(inputs,release,contracts)
    training_proof = None
    with open_source_archive(archive) as bundle:
        if result.get('preparedSourceEvidenceDigest') is not None:
            from .prepared_runtime_contract import verify_prepared_runtime_bundle
            verify_prepared_runtime_bundle(inputs, source, contracts, result, bundle, publication_time=publication_time)
        if result.get('builderProfile') == 'ort-training-v1':
            from .server_training import verify_training_proof, runtime_requirements, training_semantics
            training_proof = json.loads(bundle.read('contracts/server_verification.json'))
            payloads = {n:bundle.read(n) for n in bundle.namelist()}
            verify_training_proof(training_proof,payloads,source,run['runId'])
            contracts['training']['executionSemantics'] = training_semantics(contracts)
            if training_proof['semantics'] != training_semantics(contracts):
                raise ValueError('SERVER_TRAINING_SOURCE_SEMANTICS_MISMATCH')
            contracts['runtimeRequirements'] = runtime_requirements(contracts['runtimeRequirements'],training_proof)
            artifact_inventory = [{'path':n,'size':len(b),'sha256':hashlib.sha256(b).hexdigest()} for n,b in sorted(payloads.items())]
        for name, value in (('preprocessing',contracts['preprocessing']),('data',contracts['data']),
                ('training',{k:v for k,v in contracts['training'].items() if k != 'taskConfiguration'}),
                ('runtime_requirements',contracts['runtimeRequirements'])):
            if json.loads(bundle.read('contracts/'+name+'.json')) != value:
                raise ValueError('BUNDLE_PROVIDER_CONTRACT_CHANGED')
        mapping = json.loads(bundle.read('contracts/parameter_mapping.json'))
        if (mapping['parameterSignatureFingerprint'] != source['parameterSignatureFingerprint'] or
                [row['pytorchName'] for row in mapping['parameters']] !=
                [row['name'] for row in manifest['parameterSignature']['tensors']]):
            raise ValueError('BUNDLE_PARAMETER_MAPPING_CHANGED')
    if collect_execution_evidence(inputs,paths,provider_id=provider.provider_id,
            provider_version=provider.version) != evidence:
        raise ValueError('SOURCE_SNAPSHOT_EVIDENCE_CHANGED')
    model = {k:source[k] for k in ('taskId','modelVersionId','checkpointSha256','parameterSignatureFingerprint')}
    binding = {'schemaVersion':'1.0.0','sourceProvenance':source,
        'sourceIdentityDigest':source['sourceIdentityDigest'],'conversionRunId':run['runId'],
        'bundleSha256':result['archiveSha256'],'executionEvidenceDigest':evidence['deviceEvidenceDigest']}
    if training_proof is not None:
        contracts['runtimeRequirements']['artifactInventory'] = artifact_inventory
        from .server_training import runtime_evidence
        contracts['runtimeRequirements']['capabilityEvidenceDigest'] = runtime_evidence(
            {'contracts':contracts,'sourceBinding':binding,'modelIdentity':model})['evidenceDigest']
    snapshot = build_snapshot(model_identity=model,execution_evidence=evidence,contracts=snapshot_contracts(contracts),
        source_binding=binding)
    return snapshot
