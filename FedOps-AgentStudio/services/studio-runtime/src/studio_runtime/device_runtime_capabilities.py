"""Server-owned artifact capability contract and pinned SBA source ABI evidence.

Source compatibility is not compiled APK, device execution or training proof.
No Task identity, model shape or parameter count is used for capability matching.
"""
from __future__ import annotations

import os
from pathlib import Path

from .device_contract_snapshot import digest
from .device_conversion_registry import RuntimeTarget, RuntimeCapabilityEvidence
from .device_execution_evidence import collect_execution_evidence

CAPABILITY_CONTRACT_VERSION = "1.0.0"
INFERENCE_CAPABILITIES = frozenset({"local-inference", "explicit-parameter-inputs"})
ARTIFACT_CAPABILITIES = {
    "inference": INFERENCE_CAPABILITIES,
    "parameter-roundtrip": INFERENCE_CAPABILITIES | {"parameter-roundtrip"},
    "full-model-training": INFERENCE_CAPABILITIES | {"parameter-roundtrip", "full-model-training"},
}
# This exporter produces inference graphs/packs, never backward/optimizer artifacts.
GENERATABLE_ARTIFACT_KINDS = frozenset({"inference"})
SBA_RUNTIME_ID = "android-onnx-explicit-parameter-inference"
# Read-only audited source pins. Updating these requires a server code review,
# new content version and a new Snapshot approval, not runtime auto-discovery.
SBA_SOURCE_PINS = {'app/build.gradle.kts': '33b9d3156f46d3fb011c544b280ab7fb150d2e2ff5500fcdbd8adf76de751c95',
 'app/src/main/java/com/example/llamacppondevice/engine/GenericOrtFederatedTrainer.kt': '1dc847f81fe8fa44dfa7c1fe8b93d402c49353dbe7ae0c14917f6e2008cdcf58',
 'app/src/main/java/com/example/llamacppondevice/federated/device/DeviceParameterContract.kt': 'bbbe878e8218ce0a13648972b0ad98c956f8d838da639299ece9feb116e42522',
 'app/src/main/java/com/example/llamacppondevice/federated/device/PublishedDeviceReleaseRepository.kt': 'e77ec11fbd3cd59c6302cb8595fb070e99c74146eed676da66f26711d7883738',
 'app/src/main/java/com/example/llamacppondevice/federated/ecg/EcgFullModelLocalTrainer.kt': 'df7bc854281ab171b5e87af9194e80b4494589ad660ea8e80760f6271e61202f',
 'app/src/main/java/com/example/llamacppondevice/federated/ecg/EcgTrainingRuntime.kt': '16dbd69b4316ef9b60cbd38e76b4a51b0e1233e75c592b6a549d34aa3d3df7c2',
 'app/src/main/java/com/example/llamacppondevice/federated/fedops/FedOpsClientManager.kt': 'b1462c3ac31336daf9cf568a0866b2a34ed98f40ca651bd4a094bec8a67ec5cc',
 'app/src/main/java/com/example/llamacppondevice/federated/flower/FlowerParameterCodec.kt': 'c90300668af60b72b2d1dad5d70a8e8ae0ee4f70731c66c9185636cabdd0b204',
 'app/src/main/java/com/example/llamacppondevice/federated/inference/DeviceInferenceRuntimeRegistry.kt': '37a5526e217ef5f22f8189b6a02a774376bd5cddc7ec315a1b20bade2342ba71',
 'app/src/main/java/com/example/llamacppondevice/federated/inference/ExplicitParameterInputs.kt': 'aacdf656afbd3ac5a16b065c2a49b741dcb83f30e3e0945bcec93702ecd2f0b0',
 'app/src/main/java/com/example/llamacppondevice/federated/inference/InstalledExplicitInference.kt': '72270f8634d329cfa260dd5563c82f0c788ec2e80ab5fc3c3109c96c0bce9891',
 'app/src/main/java/com/example/llamacppondevice/federated/inference/NpzParameterArchive.kt': '4877102b8deb0adc5845ff5a627098b7de4eeaaf837f9480cc677c244d31e414',
 'app/src/main/java/com/example/llamacppondevice/federated/runtime/FederatedTrainingRuntime.kt': 'cf08b9165b953514e691cf41dd6b1f230244ef5894b4867f5abbbcd6da7b2857',
 'app/src/main/java/com/example/llamacppondevice/federated/runtime/FullModelTrainingContract.kt': 'f59c2e8d7ff0fdd3b5e9b527e3a5334c4ea10221e80126b84ccbf442e2173ed5',
 'app/src/test/java/com/example/llamacppondevice/federated/inference/ExplicitParameterInputsTest.kt': '2bb559b64dc9a99e07c1b2f644061b0d4a4223fae3be655cb985a5e7b95108f6',
 'app/src/test/java/com/example/llamacppondevice/federated/runtime/FullModelTrainingContractTest.kt': 'e553d2608028fc4eeab81a4de5b80bcc7516a7e8cc9b86d8bbdc114b741329eb'}
SBA_SOURCE_DIGEST = digest(SBA_SOURCE_PINS)
SBA_RUNTIME_VERSION = "1.0+src." + SBA_SOURCE_DIGEST[:16]


def capability_contract() -> dict:
    return {
        "schemaVersion": CAPABILITY_CONTRACT_VERSION,
        "artifactKinds": {k: sorted(v) for k,v in ARTIFACT_CAPABILITIES.items()},
        "generatableArtifactKinds": sorted(GENERATABLE_ARTIFACT_KINDS),
        "androidInferenceVerified": False, "androidParameterRoundtripVerified": False,
        "androidTrainingVerified": False,
        "trainingEvidenceRequired": ["backward-graph", "optimizer-graph-and-state-policy",
            "checkpoint-import-export", "complete-ordered-trainable-parameter-scope",
            "reviewed-preprocessing-loss-optimizer-fitins-semantics"],
        "roundtripEvidenceRequired": ["ordered-fitins-import", "complete-updated-parameter-export",
            "fitres-wire-codec-equivalence", "shape-dtype-order-finiteness"],
    }


def sba_source_root() -> Path:
    # Operator process config only; never a browser/workspace-supplied path.
    configured = os.environ.get("FEDOPS_SBA_RUNTIME_SOURCE_ROOT")
    if configured:
        if not Path(configured).is_absolute():
            raise ValueError("RUNTIME_SOURCE_ROOT_MUST_BE_ABSOLUTE")
        return Path(configured)
    return Path(__file__).resolve().parents[4].parent / "fedops-cross-device-android/SBA"


def verify_sba_capabilities() -> RuntimeCapabilityEvidence:
    root = sba_source_root()
    if root.is_symlink():
        raise ValueError("RUNTIME_SOURCE_SYMLINK_FORBIDDEN")
    evidence = collect_execution_evidence(root, list(SBA_SOURCE_PINS),
                provider_id=SBA_RUNTIME_ID, provider_version=SBA_RUNTIME_VERSION)
    actual = {entry["path"]: entry["sha256"] for entry in evidence["files"]}
    if actual != SBA_SOURCE_PINS:
        raise ValueError("RUNTIME_SOURCE_EVIDENCE_MISMATCH")
    # The pinned generic adapter opens ONNX via OrtSession and maps float32
    # explicit inputs. It has no generic full-model optimizer/FIT_RES exporter.
    # Kotlin tests were read, not executed here; no device claim is made.
    fingerprint = digest({"contract": capability_contract(), "sourceEvidence": evidence,
                          "evidenceKind": "pinned-source-abi-audit", "abi": "explicit-float32-inputs-v3"})
    return RuntimeCapabilityEvidence(INFERENCE_CAPABILITIES, fingerprint,
                                     artifact_protocols=frozenset({"explicit-float32-inputs-v3"}),
                                     target_id=SBA_RUNTIME_ID, target_version=SBA_RUNTIME_VERSION)


def register_sba_runtime(registry) -> None:
    registry.register_runtime_target(RuntimeTarget(SBA_RUNTIME_ID, SBA_RUNTIME_VERSION,
                        INFERENCE_CAPABILITIES, verify_sba_capabilities))


def runtime_capability_gap(requirements: dict) -> dict:
    """Read-only diagnostic. Never selects a target for an approved Snapshot."""
    from .device_conversion_orchestrator import trusted_registry
    target = trusted_registry().runtime_target(SBA_RUNTIME_ID, SBA_RUNTIME_VERSION)
    evidence = target.verify_capabilities()
    requested = frozenset(requirements["requiredCapabilities"])
    return {"targetId": target.target_id, "targetVersion": target.version,
            "evidenceDigest": evidence.evidence_digest, "evidenceKind": "pinned-source-abi-audit",
            "artifactCapabilities": sorted(evidence.capabilities),
            "missingCapabilities": sorted(requested - evidence.capabilities),
            "capabilityCheckCode": "RUNTIME_CAPABILITIES_INSUFFICIENT" if requested - evidence.capabilities else None,
            "approvedTargetSelected": requirements.get("targetSelection") == "selected",
            "diagnosticOnly": True, "deviceInferenceVerified": False, "deviceTrainingVerified": False}
