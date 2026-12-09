"""Pure source-bound Registry projection from immutable verified conversion inputs."""
import hashlib
import json
from .android_source import open_source_archive, source_archive_bytes
from .android_source_jobs import checked_release_bundle
from .device_contract_snapshot import canonical_bytes, digest, require_sha256
from .device_conversion_orchestrator import trusted_registry
from .device_conversion_registry import RuntimeCapabilityEvidence

ROLES = {'inference_dynamic.onnx':'inference-model','initial_parameters.npz':'initial-parameters',
    'parameter_mapping.json':'parameter-mapping','preprocessing.json':'preprocessing-contract',
    'data.json':'data-contract','training.json':'training-contract','runtime_requirements.json':'runtime-target',
    'source-provenance.json':'source-provenance','source_provenance.json':'source-provenance',
    'source-bundle.zip':'source-bundle','verification-manifest.json':'bundle-manifest',
    'class_mapping.json':'class-mapping','runtime_requirements.json':'runtime-target',
    'training_model.onnx':'training-runtime','eval_model.onnx':'evaluation-model',
    'optimizer_model.onnx':'optimizer-model','checkpoint':'training-checkpoint',
    'training_parameter_mapping.json':'parameter-mapping','model_contract.json':'parameter-contract','optimizer_contract.json':'optimizer-contract',
    'server_verification.json':'server-verification',
    'initial_parameters.safetensors':'source-checkpoint','manifest.json':'bundle-manifest'}


def registry_runtime(snapshot):
    requirements = snapshot['contracts']['runtimeRequirements']
    target = requirements.get('target')
    if requirements.get('targetSelection') != 'selected' or not isinstance(target, dict):
        raise ValueError('RUNTIME_TARGET_REQUIRED')
    runtime = trusted_registry().runtime_target(target['id'],target['version'])
    if requirements.get('publicationPolicy') is not None:
        from .server_training import POLICY, TARGET_ID, TARGET_VERSION, CAPABILITIES, runtime_evidence
        required = set(requirements['requiredCapabilities'])
        from .tensor_regression_source import CAPABILITY
        if required == CAPABILITIES | {CAPABILITY}:
            # Snapshot reconstruction already verifies the bound conversion contract.
            # Server proof covers the portable training artifacts. The formal device
            # requirement remains intact in the Snapshot and the runtime contract file.
            require_sha256(requirements.get('conversionContractDigest'), 'conversionContractDigest')
            abi = requirements.get('androidApplicationAbi') or {}
            if abi.get('id') != 'fedops.android.manifest-ort-training':
                raise ValueError('SERVER_PUBLICATION_POLICY_INVALID')
            required -= {CAPABILITY}
        if (requirements['publicationPolicy'] != POLICY or target != {'id':TARGET_ID,'version':TARGET_VERSION} or
                required != CAPABILITIES):
            raise ValueError('SERVER_PUBLICATION_POLICY_INVALID')
        evidence = runtime_evidence(snapshot)
        proof = requirements['serverVerification']
        if requirements.get('capabilityEvidenceDigest') != evidence['evidenceDigest']:
            raise ValueError('SERVER_RUNTIME_EVIDENCE_MISMATCH')
        if (proof['sourceIdentityDigest'] != snapshot['sourceBinding']['sourceIdentityDigest'] or
                proof['conversionRunId'] != snapshot['sourceBinding']['conversionRunId'] or
                proof['modelVersionId'] != snapshot['modelIdentity']['modelVersionId'] or
                proof['parameterSignatureFingerprint'] != snapshot['modelIdentity']['parameterSignatureFingerprint']):
            raise ValueError('SERVER_RUNTIME_SOURCE_MISMATCH')
        return {'id':runtime.target_id,'version':runtime.version,'versionRange':'='+runtime.version,
            'requiredCapabilities':sorted(CAPABILITIES)}, evidence, 'fl-training'

    if not callable(runtime.verify_capabilities): raise ValueError('RUNTIME_CAPABILITY_EVIDENCE_MISSING')
    evidence = runtime.verify_capabilities()
    required = set(requirements['requiredCapabilities'])
    if (not isinstance(evidence,RuntimeCapabilityEvidence) or evidence.target_id != runtime.target_id or
            evidence.target_version != runtime.version or not required.issubset(runtime.capabilities) or
            not required.issubset(evidence.capabilities)):
        raise ValueError('RUNTIME_CAPABILITIES_INSUFFICIENT')
    require_sha256(evidence.evidence_digest,'runtimeEvidenceDigest')
    # Artifact/source audits cannot certify a compiled Android ABI/ORT/device execution.
    if evidence.scope != 'device-runtime': raise ValueError('ANDROID_ABI_ORT_DEVICE_EVIDENCE_REQUIRED')
    binding = snapshot['sourceBinding']
    expected_binding = digest({'sourceIdentityDigest':binding['sourceIdentityDigest'],
        'bundleSha256':binding['bundleSha256'],'target':target,'modelIdentity':snapshot['modelIdentity'],
        'requiredCapabilities':sorted(required)})
    if (evidence.source_binding_digest != expected_binding or not isinstance(evidence.android_abis,frozenset) or
            not evidence.android_abis or not all(isinstance(abi,str) and abi.strip() for abi in evidence.android_abis) or
            not isinstance(evidence.ort_version,str) or not evidence.ort_version.strip() or
            requirements.get('capabilityEvidenceDigest') != evidence.evidence_digest):
        raise ValueError('SOURCE_BOUND_ANDROID_RUNTIME_EVIDENCE_REQUIRED')
    profile = 'fl-training' if 'full-model-training' in required else 'inference-only'
    from .device_runtime_capabilities import GENERATABLE_ARTIFACT_KINDS
    if profile == 'fl-training' and 'full-model-training' not in GENERATABLE_ARTIFACT_KINDS:
        raise ValueError('FULL_MODEL_TRAINING_ARTIFACTS_NOT_GENERATED')
    return {'id':runtime.target_id,'version':runtime.version,'versionRange':'='+runtime.version,
        'requiredCapabilities':sorted(required)}, {'evidenceDigest':evidence.evidence_digest,
        'scope':evidence.scope,'capabilities':sorted(evidence.capabilities),
        'artifactProtocols':sorted(evidence.artifact_protocols),'sourceBindingDigest':expected_binding,
        'androidAbis':sorted(evidence.android_abis),'ortVersion':evidence.ort_version}, profile


def registry_projection(root, run, snapshot, approval):
    binding = snapshot['sourceBinding']; source = binding['sourceProvenance']
    if (binding['conversionRunId'] != run['runId'] or
            approval['snapshotDigest'] != snapshot['snapshotDigest']):
        raise ValueError('REGISTRY_APPROVAL_SOURCE_MISMATCH')
    runtime, evidence, profile = registry_runtime(snapshot)
    archive = checked_release_bundle(root,run['result'])
    with open_source_archive(archive) as bundle:
        payloads = {n:bundle.read(n) for n in bundle.namelist() if not n.endswith('/')}
    policy = snapshot['contracts']['runtimeRequirements'].get('publicationPolicy')
    if policy is not None:
        from .server_training import verify_training_proof
        verify_training_proof(snapshot['contracts']['runtimeRequirements']['serverVerification'],payloads,source,run['runId'])
    payloads.update({'contracts/snapshot.json':canonical_bytes(snapshot),
        'contracts/approval-record.json':canonical_bytes(approval),
        'contracts/runtime-capability-evidence.json':canonical_bytes(evidence),
        'contracts/runtime-target.json':canonical_bytes(runtime),
        'contracts/source-provenance.json':canonical_bytes(source),
        'source-bundle.zip':source_archive_bytes(archive)})
    # No arbitrary filesystem paths or credentials enter the inventory.
    files=[]
    for name, data in sorted(payloads.items()):
        role = {'contracts/snapshot.json':'snapshot','contracts/approval-record.json':'approval-evidence',
            'contracts/runtime-capability-evidence.json':'runtime-capability-evidence',
            'contracts/runtime-target.json':'runtime-target','contracts/source-provenance.json':'source-provenance'}.get(name,
                ROLES.get(name.rsplit('/',1)[-1], 'conversion-report'))
        files.append({'path':name,'role':role,'size':len(data),'sha256':hashlib.sha256(data).hexdigest(),
            'format':name.rsplit('.',1)[-1],'version':'1.0.0','required':True,
            'runtimeCompatibility':{k:runtime[k] for k in ('id','version')}})
    contracts=snapshot['contracts']; identity=snapshot['modelIdentity']
    provenance={'identityKind':'release-snapshot-v2','source':source,
        'snapshotDigest':snapshot['snapshotDigest'],'approvalRecordDigest':approval['approvalRecordDigest'],
        'runtimeEvidenceDigest':evidence['evidenceDigest'],'executionEvidenceDigest':binding['executionEvidenceDigest'],
        'conversionRunId':run['runId'],'bundleSha256':binding['bundleSha256']}
    key=digest({'provenance':provenance,'runtime':runtime,'files':files,'capabilityProfile':profile, **({'publicationPolicy':policy} if policy else {})})
    artifact_id='source-'+key
    manifest={'schemaVersion':'1.2.0','taskId':source['taskId'],'modelVersionId':source['modelVersionId'],
        'artifactSetId':artifact_id,'targetPlatform':'android','status':'ready','capabilityProfile':profile,
        'runtime':runtime,'modelSha256':source['checkpointSha256'],'sourceFingerprint':source['sourceIdentityDigest'],
        'modelContract':{'parameterSignatureFingerprint':identity['parameterSignatureFingerprint'],
            'architectureId':contracts['parameter']['architectureId'],
            'parameters':[{k:t[k] for k in ('name','shape','dtype')} for t in contracts['parameter']['tensors']]},
        'dataContract':{'contractId':contracts['data']['contractId'],'fingerprint':digest(contracts['data']),
            'preprocessingFingerprint':digest(contracts['preprocessing'])},
        'trainingContract':{'contractId':contracts['training']['contractId'],'fingerprint':digest(contracts['training']),
            'optimizer':contracts['training']['optimizer'],'loss':contracts['training']['loss'],'configSource':'campaign-fit-ins'},
        'files':files,'fileStorage':[{'path':f['path'],'storageKind':'registry-blob','storageReference':artifact_id} for f in files],
        'converter':{'id':'fedops.generic-release-inference','version':'1.0.0','configurationSha256':source['configurationDigest']},
        'provenance':provenance}
    if policy is not None:
        manifest['publicationPolicy'] = policy
        manifest['converter']['id'] = 'fedops.ort-training'
        manifest['converter']['version'] = '1.0.0'
    return manifest,payloads
