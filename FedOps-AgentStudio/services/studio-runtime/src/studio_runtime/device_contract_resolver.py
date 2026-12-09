"""PR05 G4: server-controlled, provenance-aware conversion contract resolver.

Inspect a verified Studio release, refuse implicit Android compatibility claims,
then resolve a server-operator-approved policy. This module does not write files,
contact FedOps, or assert that Android has loaded the exported ONNX graph.
"""
from __future__ import annotations

import hashlib
import json
import os
import re
from pathlib import Path
from typing import Any

from .federated_task import release_inputs

_HEX = re.compile(r"[0-9a-f]{64}\Z")
_OID = re.compile(r"[0-9a-f]{24}\Z")
_ALLOWED_CAPABILITIES = {"explicit-parameter-inputs", "full-model-training", "parameter-roundtrip", "local-inference"}


class ContractBlocked(ValueError):
    """A missing or mismatched policy must never become an ArtifactSet."""


def _digest_bytes(value: bytes) -> str:
    return hashlib.sha256(value).hexdigest()


def _canonical(value: Any) -> bytes:
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"), allow_nan=False).encode("utf-8")


def digest_json(value: Any) -> str:
    return _digest_bytes(_canonical(value))


def _digest_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def _must_hash(value: Any, field: str) -> str:
    if not isinstance(value, str) or not _HEX.fullmatch(value):
        raise ContractBlocked(f"INVALID_{field.upper()}")
    return value


def _must_text(value: Any, field: str) -> str:
    if not isinstance(value, str) or not value.strip() or len(value) > 256:
        raise ContractBlocked(f"MISSING_{field.upper()}")
    return value


def _dict(value: Any, field: str) -> dict:
    if not isinstance(value, dict):
        raise ContractBlocked(f"INVALID_{field.upper()}")
    return value


def evidence(project: Path, *, release: dict[str, Any] | None = None) -> dict[str, Any]:
    """Collect independently checkable evidence from release_inputs; no approval implied."""
    project = project.resolve(strict=True)
    r = release if release is not None else release_inputs(project)
    b = _dict(r.get("binding"), "binding")
    catalog = _dict(r.get("catalog"), "catalog")
    manifest = _dict(r.get("modelManifest"), "model_manifest")
    readiness = _dict(r.get("readiness"), "readiness")
    if readiness.get("ok") is not True:
        raise ContractBlocked("RELEASE_READINESS_NOT_READY")
    task_id = _must_text(b.get("taskId"), "task_id")
    model_id = _must_text(b.get("modelVersionId"), "model_version_id")
    if not _OID.fullmatch(task_id) or not _OID.fullmatch(model_id):
        raise ContractBlocked("INVALID_TASK_OR_MODEL_VERSION_ID")
    if b.get("workspaceRole") != "owner":
        raise ContractBlocked("TASK_OWNER_REQUIRED")
    sha = _must_hash(manifest.get("sha256"), "model_sha256")
    fp = _must_hash(r.get("sourceFingerprint"), "source_fingerprint")
    sig = _must_hash(_dict(manifest.get("parameterSignature"), "parameter_signature").get("fingerprint"), "parameter_signature")
    if readiness.get("parameterSignatureFingerprint") != sig:
        raise ContractBlocked("READINESS_PARAMETER_SIGNATURE_MISMATCH")
    recorded_version = readiness.get("modelVersionId")
    if recorded_version not in (None, "", model_id):
        raise ContractBlocked("READINESS_MODEL_VERSION_CONFLICT")
    model_path = Path(r["modelPath"]).resolve(strict=True)
    if model_path != (project / "model_release" / "model.safetensors").resolve(strict=True):
        raise ContractBlocked("NONCANONICAL_RELEASE_MODEL_PATH")
    if _digest_file(model_path) != sha:
        raise ContractBlocked("MODEL_CHECKSUM_MISMATCH")
    architecture = "federated_task.local_training.model:build_model"
    model_source = project / "federated_task/local_training/model.py"
    training_source = project / "federated_task/local_training/training.py"
    preprocess_source = project / "federated_task/local_training/data_preparation.py"
    for path in (model_source, training_source, preprocess_source):
        if not path.is_file() or path.is_symlink():
            raise ContractBlocked(f"SOURCE_MISSING_{path.name.upper().replace('.', '_')}")
    cat_model = _dict(catalog.get("primaryModel"), "primary_model")
    if cat_model.get("parameterSignatureFingerprint") != sig:
        raise ContractBlocked("CATALOG_PARAMETER_SIGNATURE_MISMATCH")
    catalog_data = _dict(catalog.get("dataContract"), "catalog_data_contract")
    return {
        "taskId": task_id, "modelVersionId": model_id, "modelSha256": sha,
        "sourceFingerprint": fp, "architectureId": architecture,
        "parameterSignatureFingerprint": sig, "catalogDataSha256": digest_json(catalog_data),
        "sourceHashes": {"model": _digest_file(model_source),
                         "training": _digest_file(training_source),
                         "preprocessing": _digest_file(preprocess_source)},
        "dataSummary": {"features": catalog_data.get("features"), "label": catalog_data.get("label"),
                        "raw_data_upload": catalog_data.get("raw_data_upload")},
        "readiness": "ready",
    }


def _policy_path(info: dict[str, Any], root: str | Path | None) -> Path | None:
    if root is None:
        root = os.environ.get("FEDOPS_DEVICE_CONTRACT_POLICY_DIR")
    if not root:
        return None
    base = Path(root)
    if not base.is_absolute():
        raise ContractBlocked("POLICY_DIR_MUST_BE_ABSOLUTE")
    path = base / info["taskId"] / (info["modelVersionId"] + ".json")
    if path.is_symlink():
        raise ContractBlocked("POLICY_SYMLINK_FORBIDDEN")
    return path


def resolve(project: Path, *, policy_root: str | Path | None = None,
            release: dict[str, Any] | None = None) -> dict[str, Any]:
    """Resolve only server-approved policy; never hash unknown values into fake contracts."""
    info = evidence(project, release=release)
    policy_path = _policy_path(info, policy_root)
    if policy_path is None or not policy_path.is_file():
        raise ContractBlocked("APPROVED_DEVICE_CONTRACT_POLICY_MISSING")
    profile = _dict(json.loads(policy_path.read_text(encoding="utf-8")), "policy")
    if profile.get("schemaVersion") != "1.0.0":
        raise ContractBlocked("UNSUPPORTED_DEVICE_POLICY_VERSION")
    if profile.get("approval") != "server-operator-reviewed":
        raise ContractBlocked("DEVICE_POLICY_NOT_APPROVED")
    pinned = _dict(profile.get("identity"), "policy_identity")
    for key in ("taskId", "modelVersionId", "modelSha256", "sourceFingerprint",
                "architectureId", "parameterSignatureFingerprint", "catalogDataSha256"):
        if pinned.get(key) != info[key]:
            raise ContractBlocked(f"POLICY_IDENTITY_MISMATCH_{key.upper()}")
    data = _dict(profile.get("data"), "data_policy")
    training = _dict(profile.get("training"), "training_policy")
    runtime = _dict(profile.get("runtime"), "runtime_policy")
    declared_hashes = _dict(profile.get("sourceHashes"), "policy_source_hashes")
    for field in ("preprocessing", "training"):
        if declared_hashes.get(field) != info["sourceHashes"][field]:
            raise ContractBlocked(f"POLICY_SOURCE_CHANGED_{field.upper()}")
    pre = _dict(data.get("preprocessingProtocol"), "preprocessing_protocol")
    _must_text(pre.get("protocolId"), "preprocessing_protocol_id")
    _must_text(pre.get("version"), "preprocessing_version")
    pre_steps = pre.get("steps")
    if not isinstance(pre_steps, list) or not pre_steps or not all(isinstance(x, dict) and x for x in pre_steps):
        raise ContractBlocked("PREPROCESSING_STEPS_NOT_APPROVED")
    data_id = _must_text(data.get("contractId"), "data_contract_id")
    pre_fp = digest_json({"schemaVersion": "1.0.0", "protocol": pre,
                          "sourceSha256": info["sourceHashes"]["preprocessing"]})
    data_fp = digest_json({"schemaVersion": "1.0.0", "contractId": data_id,
                           "catalogDataSha256": info["catalogDataSha256"],
                           "preprocessingFingerprint": pre_fp})
    train_id = _must_text(training.get("contractId"), "training_contract_id")
    optimizer = _must_text(training.get("optimizer"), "training_optimizer")
    loss = _must_text(training.get("loss"), "training_loss")
    fitins = _dict(training.get("fitInsProtocol"), "fit_ins_protocol")
    if fitins.get("origin") != "server-campaign-fit-ins" or not isinstance(fitins.get("fields"), dict) or not fitins["fields"]:
        raise ContractBlocked("FIT_INS_PROTOCOL_NOT_DECLARED")
    # Protocol content must be explicitly approved, not inferred from suggestedCampaign.
    train_fp = digest_json({"schemaVersion": "1.0.0", "contractId": train_id,
                            "optimizer": optimizer, "loss": loss,
                            "fitInsProtocol": fitins,
                            "trainingSourceSha256": info["sourceHashes"]["training"]})
    runtime_id = _must_text(runtime.get("id"), "runtime_provider_id")
    runtime_range = _must_text(runtime.get("versionRange"), "runtime_version_range")
    caps = runtime.get("requiredCapabilities")
    if (not isinstance(caps, list)
            or not all(isinstance(x, str) and x in _ALLOWED_CAPABILITIES for x in caps)
            or len(set(caps)) != len(caps)
            or "explicit-parameter-inputs" not in caps):
        raise ContractBlocked("EXPLICIT_PARAMETER_CAPABILITY_REQUIRED")
    # Important: requiredCapabilities describe *artifact requirements*; never
    # claim that an actual device provider implements them.
    return {**info, "dataContract": {"contractId": data_id, "fingerprint": data_fp,
            "preprocessingFingerprint": pre_fp},
            "trainingContract": {"contractId": train_id, "fingerprint": train_fp,
            "optimizer": optimizer, "loss": loss, "configSource": "campaign-fit-ins"},
            "runtime": {"id": runtime_id, "versionRange": runtime_range,
                        "requiredCapabilities": caps},
            "approvalSource": "server-controlled-policy", "androidDeviceLoadPassed": False}


def preflight(project: Path, *, policy_root: str | Path | None = None,
              release: dict[str, Any] | None = None) -> dict[str, Any]:
    """Read-only Studio UI entry point; no tokens and no invented contracts."""
    info = evidence(project, release=release)
    try:
        resolved = resolve(project, policy_root=policy_root, release=release)
    except (ContractBlocked, FileNotFoundError, json.JSONDecodeError) as exc:
        return {"status": "blocked", "reasonCode": str(exc), "model": info,
                "artifactSetCreated": False, "androidDeviceLoadPassed": False}
    return {"status": "policy-resolved", "model": info,
            "contracts": {"dataContract": resolved["dataContract"],
                          "trainingContract": resolved["trainingContract"],
                          "runtime": resolved["runtime"]},
            "artifactSetCreated": False, "androidDeviceLoadPassed": False}


def conversion_payload(project: Path, *, policy_root: str | Path | None = None) -> dict[str, Any]:
    """Generate the existing PR05 API payload from release + approved policy only."""
    resolved = resolve(project, policy_root=policy_root)
    return {"modelVersionId": resolved["modelVersionId"], "modelSha256": resolved["modelSha256"],
            "checkpointRelativePath": "model_release/model.safetensors",
            "sourceRelativeDir": "federated_task", "architectureId": resolved["architectureId"],
            "runtime": resolved["runtime"], "dataContract": resolved["dataContract"],
            "trainingContract": resolved["trainingContract"]}
