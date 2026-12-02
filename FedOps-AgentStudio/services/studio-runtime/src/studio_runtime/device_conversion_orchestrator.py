"""Trusted generic conversion orchestration; local verification only."""

import json
import uuid
from pathlib import Path

from .device_artifact_converter import digest_file
from .device_conversion_bundle import build_verification_bundle
from .device_conversion_generic import export_and_verify
from .device_execution_evidence import collect_execution_evidence
from .device_conversion_registry import (
    ConversionProvider,
    DeviceConversionRegistry,
)
from .federated_task import release_inputs, source_fingerprint


def trusted_registry():
    registry = DeviceConversionRegistry()
    from . import android_conversion_contract as generic
    registry.register(ConversionProvider(
        provider_id=generic.PROVIDER, version=generic.VERSION, framework='pytorch',
        architecture_ids=frozenset({generic.ARCHITECTURE}),
        capabilities=frozenset({'local-inference','explicit-parameter-inputs','parameter-roundtrip','full-model-training','tensor-regression-mse-v1'}),
        prepare=generic.prepare, validate_model_identity=generic.validate_model_identity,
        declare_contracts=generic.contracts_for, validate_contracts=generic.validate_contracts,
        evidence_files=(generic.DECLARATION,),
        contract_evidence_files=lambda project: (generic.declaration_name(project),),
    ))
    from . import main_python_device_provider as native
    registry.register(ConversionProvider(provider_id=native.PROVIDER, version=native.VERSION,
        framework='pytorch',architecture_ids=frozenset({native.ARCHITECTURE}),
        capabilities=frozenset({'local-inference','explicit-parameter-inputs','parameter-roundtrip','full-model-training'}),
        prepare=native.prepare,validate_model_identity=native.validate_model_identity,
        declare_contracts=native.contracts_for,validate_contracts=native.validate_contracts,
        evidence_files=native.EVIDENCE,contract_evidence_files=native.contract_evidence_files))
    from .device_runtime_capabilities import register_sba_runtime
    register_sba_runtime(registry)
    from .server_training import TARGET_ID, TARGET_VERSION, SERVER_CAPABILITIES
    from .device_conversion_registry import RuntimeTarget
    registry.register_runtime_target(RuntimeTarget(TARGET_ID,TARGET_VERSION,SERVER_CAPABILITIES))
    return registry


def verify_local(project: Path) -> dict:
    project = Path(project).resolve(strict=True)
    release = release_inputs(project)
    binding = release["binding"]
    manifest = release["modelManifest"]
    signature = manifest["parameterSignature"]

    checkpoint = Path(release["modelPath"]).resolve(strict=True)
    source = (project / "federated_task").resolve(strict=True)
    if not source.is_relative_to(project):
        raise ValueError("SOURCE_OUTSIDE_WORKSPACE")
    if checkpoint != (project / "model_release/model.safetensors").resolve():
        raise ValueError("NONCANONICAL_MODEL_CHECKPOINT")

    source_before = source_fingerprint(project)
    sha_before = digest_file(checkpoint)
    if sha_before != manifest["sha256"]:
        raise ValueError("RELEASE_MODEL_SHA256_MISMATCH")

    if not binding.get("taskId") or not binding.get("modelVersionId"):
        raise ValueError("TASK_MODEL_IDENTITY_MISSING")

    framework = manifest["framework"]
    architecture = manifest["architecture"]

    provider = trusted_registry().select(
        framework=framework,
        architecture_id=architecture,
        model_manifest=manifest,
        required_capabilities={
            "local-inference",
            "explicit-parameter-inputs",
        },
    )

    if architecture in ('fedops.declarative-torch-graph:v1','federated_task.local_training.model:build_model'):
        from .android_conversion_sandbox import restrict_worker
        restrict_worker()
    if not callable(provider.validate_model_identity):
        raise ValueError("PROVIDER_MODEL_VALIDATION_REQUIRED")
    provider.validate_model_identity(manifest)

    if not provider.evidence_files:
        raise ValueError("PROVIDER_EVIDENCE_SCOPE_REQUIRED")

    execution_evidence = collect_execution_evidence(
        project,
        list(provider.contract_evidence_files(project) if provider.provider_id=='fedops.pytorch.declarative.v1' else provider.evidence_files),
        provider_id=provider.provider_id,
        provider_version=provider.version,
    )

    prepared = provider.prepare(
        source_dir=source,
        checkpoint=checkpoint,
    )

    if (
        prepared.parameter_fingerprint != signature["fingerprint"]
        or prepared.parameter_specs != signature["tensors"]
        or len(prepared.parameter_specs) != signature["tensorCount"]
    ):
        raise ValueError("RELEASE_PARAMETER_CONTRACT_MISMATCH")

    base = project / ".fedops-studio/device-artifacts"
    base.mkdir(parents=True, exist_ok=True)
    work = base / ("generic-pipeline-" + uuid.uuid4().hex)
    work.mkdir(mode=0o700)

    result = export_and_verify(prepared, work / "graph")

    if (
        source_fingerprint(project) != source_before
        or digest_file(checkpoint) != sha_before
    ):
        raise RuntimeError("SOURCE_OR_CHECKPOINT_CHANGED_DURING_CONVERSION")

    evidence_after = collect_execution_evidence(
        project,
        list(provider.contract_evidence_files(project) if provider.provider_id=='fedops.pytorch.declarative.v1' else provider.evidence_files),
        provider_id=provider.provider_id,
        provider_version=provider.version,
    )

    if (
        evidence_after["deviceEvidenceDigest"]
        != execution_evidence["deviceEvidenceDigest"]
    ):
        raise RuntimeError("DEVICE_EXECUTION_EVIDENCE_CHANGED")

    # Do not overwrite a mismatching identity returned by the converter.
    expected_identity = {
        "taskId": binding["taskId"],
        "modelVersionId": binding["modelVersionId"],
        "modelSha256": sha_before,
        "sourceFingerprint": source_before,
        "parameterSignatureFingerprint": signature["fingerprint"],
        "parameterCount": signature["tensorCount"],
    }
    for key, expected in expected_identity.items():
        if key in result and result[key] != expected:
            raise ValueError("CONVERTER_IDENTITY_MISMATCH_" + key)

    report = {
        **result,
        **expected_identity,
        "verificationOnly": True,
        "deviceEvidenceDigest": execution_evidence["deviceEvidenceDigest"],
        "provider": {
            "id": provider.provider_id,
            "version": provider.version,
        },
    }
    report_path = work / "conversion_report.json"
    report_path.write_text(
        json.dumps(report, indent=2, ensure_ascii=False),
        encoding="utf-8",
    )

    bundle = build_verification_bundle(
        onnx_path=Path(result["onnxPath"]),
        report_path=report_path,
        release=release,
        destination=work / "bundle",
    )

    return {
        "provider": report["provider"],
        "taskId": binding["taskId"],
        "modelVersionId": binding["modelVersionId"],
        "parameterCount": result["parameterCount"],
        "maxAbsError": result["maxAbsError"],
        "onnxNumerics": result["gates"]["onnxNumerics"],
        **bundle,
    }


def resolve_conversion_context(project: Path, *, snapshot_store_root: Path, snapshot_digest: str,
                               release_context: dict, requested_capabilities: frozenset[str]):
    """V2 formal conversion prerequisite. Does not export, create or publish an ArtifactSet.

    verify_local remains the independent verification-only entry point. Future
    v2 publication must resolve here at execution time, never accept context JSON
    from a browser or reuse a previously returned context as authorization.
    """
    from .device_approved_contract_resolver import resolve_approved_conversion
    return resolve_approved_conversion(project, snapshot_store_root=snapshot_store_root,
            snapshot_digest=snapshot_digest, release_context=release_context,
            requested_capabilities=requested_capabilities)


def execute_approved_conversion(project: Path, *, snapshot_store_root: Path, snapshot_digest: str,
                                release_context: dict, output_root: Path, artifact_kind: str) -> dict:
    """Execution-time v2 gate, generating local candidates only. No upload or ArtifactSet.

    All roots/context are server-selected. Never accepts caller Snapshot JSON,
    an old ApprovedConversionContext, exporter, Provider or runtime override.
    """
    import os
    import tempfile
    from .device_runtime_capabilities import ARTIFACT_CAPABILITIES, GENERATABLE_ARTIFACT_KINDS
    from .device_contract_review import read_review_release
    from .device_contract_snapshot_records import checked_path
    from .device_conversion_bundle import build_approved_inference_candidate, verify_candidate_files

    if not isinstance(artifact_kind, str) or artifact_kind not in ARTIFACT_CAPABILITIES:
        raise ValueError('UNKNOWN_ARTIFACT_KIND')
    # local-inference is an execution mode, not an implicit extra approved
    # requirement. Preserve and enforce every requirement actually in Snapshot.
    requested = ARTIFACT_CAPABILITIES[artifact_kind] - {'local-inference'}
    project = Path(project).resolve(strict=True)
    context = resolve_conversion_context(project, snapshot_store_root=snapshot_store_root,
                snapshot_digest=snapshot_digest, release_context=release_context, requested_capabilities=requested)
    validated = context.to_dict()
    required = frozenset(validated['contracts']['runtimeRequirements']['requiredCapabilities'])
    if not required.issubset(ARTIFACT_CAPABILITIES[artifact_kind]):
        raise ValueError('ARTIFACT_KIND_REQUIREMENTS_MISMATCH')
    if artifact_kind not in GENERATABLE_ARTIFACT_KINDS:
        raise ValueError('ARTIFACT_GENERATOR_UNAVAILABLE')
    if 'explicit-float32-inputs-v3' not in validated['runtimeTarget']['artifactProtocols']:
        raise ValueError('RUNTIME_ARTIFACT_PROTOCOL_UNSUPPORTED')
    root = checked_path(Path(output_root))
    forbidden = (project, Path(os.environ.get('WORKSPACE_DIR','/workspace')).resolve(), Path(snapshot_store_root).resolve())
    policy_root = os.environ.get('FEDOPS_DEVICE_CONTRACT_POLICY_DIR')
    if policy_root:
        forbidden += (Path(policy_root).resolve(),)
    if any(root.resolve()==p or root.resolve().is_relative_to(p) or p.is_relative_to(root.resolve()) for p in forbidden):
        raise ValueError('CONVERSION_OUTPUT_ROOT_UNSAFE')
    release = read_review_release(project)
    m = release['modelManifest']
    provider = trusted_registry().select(framework=m['framework'], architecture_id=m['architecture'],
             model_manifest=m, required_capabilities={'local-inference','explicit-parameter-inputs'})
    if {'id':provider.provider_id,'version':provider.version} != validated['provider']:
        raise ValueError('CONVERSION_PROVIDER_CHANGED')
    if not callable(provider.validate_model_identity):
        raise ValueError('PROVIDER_MODEL_VALIDATION_REQUIRED')
    provider.validate_model_identity(m)

    def recheck():
        fresh = resolve_conversion_context(project, snapshot_store_root=snapshot_store_root,
            snapshot_digest=snapshot_digest, release_context=read_review_release(project), requested_capabilities=requested)
        if fresh.to_dict() != validated:
            raise ValueError('CONVERSION_CONTEXT_CHANGED')

    # Staging begins only after all authorization and capability gates succeed.
    checked_path(root, create=True)
    with tempfile.TemporaryDirectory(prefix='.conversion-',dir=root) as temporary:
        stage = Path(temporary)
        prepared = provider.prepare(source_dir=project/'federated_task', checkpoint=project/'model_release/model.safetensors')
        if (prepared.parameter_fingerprint != validated['modelIdentity']['parameterSignatureFingerprint'] or
                prepared.parameter_specs != validated['contracts']['parameter']['tensors']):
            raise ValueError('CONVERSION_PARAMETER_IDENTITY_MISMATCH')
        recheck()
        report = export_and_verify(prepared,stage/'graph')
        recheck()
        manifest = build_approved_inference_candidate(prepared=prepared,report=report,context=validated,
                            graph_directory=stage/'graph',destination=stage/'candidate')
        recheck()
        verify_candidate_files(stage/'candidate',manifest)
        destination = root/manifest['candidateDigest']
        if destination.exists() or destination.is_symlink():
            raise FileExistsError('CONVERSION_CANDIDATE_ALREADY_EXISTS')
        os.rename(stage/'candidate', destination)
    return {'status':'converted-local-candidate', 'candidatePath':str(destination),
            'candidateDigest':manifest['candidateDigest'],'snapshotDigest':snapshot_digest,
            'artifactKind':artifact_kind,'artifactSetCreated':False,'published':False,
            'deviceInferenceVerified':False,'deviceTrainingVerified':False}


def _main():
    """Internal worker entry point; arguments are supplied exclusively by Studio."""
    import argparse
    parser = argparse.ArgumentParser()
    parser.add_argument("project", type=Path)
    parser.add_argument("--approved-digest")
    parser.add_argument("--store-root", type=Path)
    parser.add_argument("--output-root", type=Path)
    args = parser.parse_args()
    if args.approved_digest:
        from .device_contract_review import read_review_release
        result = execute_approved_conversion(args.project, snapshot_store_root=args.store_root,
            snapshot_digest=args.approved_digest, release_context=read_review_release(args.project),
            output_root=args.output_root, artifact_kind="inference")
    else:
        result = verify_local(args.project)
    print(json.dumps(result, sort_keys=True))


if __name__ == "__main__":
    _main()
