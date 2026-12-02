"""Trusted provider review of a device contract; never grants approval."""
from __future__ import annotations

import hashlib
import json
from pathlib import Path

from .device_contract_snapshot import build_snapshot, canonical_bytes, digest, verify_snapshot
from .device_execution_evidence import collect_execution_evidence
from .federated_task import read_task_binding


def read_review_release(project: Path) -> dict:
    """Validate model identity independently of mutable Main source fingerprint.

    Main release readiness and its source fingerprint remain owned by Main. This
    entry point only binds the released model and the device execution contract.
    """
    binding = read_task_binding(project)
    if not binding or binding.get("workspaceRole") != "owner":
        raise ValueError("TASK_OWNER_REQUIRED")
    manifest = json.loads((project / "model_release/manifest.json").read_text())
    checkpoint = project / "model_release/model.safetensors"
    if checkpoint.is_symlink() or not checkpoint.is_file():
        raise ValueError("INVALID_RELEASE_CHECKPOINT")
    if (manifest.get("status") != "ready" or
        manifest.get("sha256") != hashlib.sha256(checkpoint.read_bytes()).hexdigest() or
        manifest.get("size") != checkpoint.stat().st_size):
        raise ValueError("RELEASE_MODEL_IDENTITY_MISMATCH")
    readiness = json.loads((project / ".fedops-studio/readiness-release.json").read_text())
    signature = manifest["parameterSignature"]
    if (readiness.get("ok") is not True or
        readiness.get("parameterSignatureFingerprint") != signature.get("fingerprint") or
        readiness.get("modelVersionId") not in (None, "", binding.get("modelVersionId"))):
        raise ValueError("RELEASE_READINESS_IDENTITY_MISMATCH")
    if (signature.get("tensorCount") != len(signature.get("tensors", [])) or
        digest(signature["tensors"]) != signature["fingerprint"]):
        raise ValueError("PARAMETER_SIGNATURE_MISMATCH")
    catalog = readiness["registryCatalog"]
    if catalog["primaryModel"]["parameterSignatureFingerprint"] != signature["fingerprint"]:
        raise ValueError("CATALOG_PARAMETER_SIGNATURE_MISMATCH")
    return {"binding": binding, "modelManifest": manifest, "catalog": catalog}


def _provider(release: dict, registry):
    manifest = release["modelManifest"]
    provider = registry.select(framework=manifest["framework"],
                               architecture_id=manifest["architecture"],
                               model_manifest=manifest,
                               required_capabilities={"local-inference", "explicit-parameter-inputs"})
    if not all(callable(f) for f in (provider.declare_contracts, provider.validate_contracts,
                                     provider.contract_evidence_files)):
        raise ValueError("TRUSTED_PROVIDER_CONTRACT_INTERFACE_REQUIRED")
    return provider


def build_snapshot_review(project: Path) -> dict:
    """Public entry point: only server-owned registry and on-disk evidence."""
    from .device_conversion_orchestrator import trusted_registry
    return _build_snapshot_review(Path(project).resolve(strict=True), trusted_registry())


def _build_snapshot_review(project: Path, registry) -> dict:
    release = read_review_release(project)
    provider = _provider(release, registry)
    paths = provider.contract_evidence_files(project)
    before = collect_execution_evidence(project, list(paths), provider_id=provider.provider_id,
                                        provider_version=provider.version)
    contracts = provider.declare_contracts(project, release)
    provider.validate_contracts(project, release, contracts)
    manifest, binding = release["modelManifest"], release["binding"]
    snapshot = build_snapshot(model_identity={
        "taskId": binding["taskId"], "modelVersionId": binding["modelVersionId"],
        "checkpointSha256": manifest["sha256"],
        "parameterSignatureFingerprint": manifest["parameterSignature"]["fingerprint"],
    }, execution_evidence=before, contracts=contracts)
    after = collect_execution_evidence(project, list(provider.contract_evidence_files(project)),
                                       provider_id=provider.provider_id, provider_version=provider.version)
    if before != after or canonical_bytes(read_review_release(project)) != canonical_bytes(release):
        raise ValueError("CONTRACT_EVIDENCE_CHANGED_DURING_REVIEW")
    return {"approval": "pending-review", "snapshot": snapshot,
            "deviceVerified": False}


def revalidate_snapshot_review(project: Path, snapshot: dict) -> dict:
    """P0-D4.2 must revalidate trusted declarations, not just a self-hash."""
    verify_snapshot(snapshot)
    current = build_snapshot_review(project)
    if current["snapshot"] != snapshot:
        raise ValueError("SNAPSHOT_REVIEW_EVIDENCE_CHANGED")
    return current
