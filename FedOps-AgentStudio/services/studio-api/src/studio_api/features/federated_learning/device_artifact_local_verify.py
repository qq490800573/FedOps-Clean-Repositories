"""Authenticated coordination of the existing generic verification-only converter."""
from __future__ import annotations
import threading
from pathlib import Path
from studio_runtime.android_conversion_jobs import RUN_MANAGER
from studio_runtime.device_conversion_worker import model_identity, run_verification

_START_LOCK = threading.RLock()


def start_local_verification(account_key: str, local_project_id: str, project: Path,
                             idempotency_key: str | None = None, *, session: dict | None = None) -> dict:
    expected = model_identity(project)
    if session is not None:
        validate_remote_model(session, expected)
    with _START_LOCK:
        active = RUN_MANAGER.active_for(local_project_id, namespace=account_key)
        if active:
            if active["kind"] == "generic-device-artifact-verify":
                return active
            raise RuntimeError("PROJECT_JOB_ALREADY_ACTIVE")
        if idempotency_key:
            for old in RUN_MANAGER.list_for(local_project_id, namespace=account_key):
                result = old.get("result") or {}
                if result.get("idempotencyKey") == idempotency_key:
                    if result.get("modelIdentity") != expected:
                        raise RuntimeError("IDEMPOTENCY_IDENTITY_CONFLICT")
                    return old

        def operation(run):
            RUN_MANAGER.update_progress(run, stage="exporting", percent=10,
                message="Generic ONNX export, parameter contract and numerical verification")
            if session is not None:
                validate_remote_model(session, expected)
            RUN_MANAGER.append(run, "Exporting ONNX and comparing PyTorch/ONNX outputs.\n")
            result = run_verification(project, expected)
            if session is not None:
                validate_remote_model(session, expected)
            RUN_MANAGER.update_progress(run, stage="completed", percent=100,
                message="Verified Local Bundle ready; Registry and Android execution remain separate")
            RUN_MANAGER.append(run, f"ONNX {result['onnxNumerics']}; parameters={result['parameterCount']}; maxAbsError={result['maxAbsError']}; Bundle SHA-256={result['archiveSha256']}\n")
            return {**result, "idempotencyKey": idempotency_key}

        return RUN_MANAGER.start_operation(kind="generic-device-artifact-verify",
            local_project_id=local_project_id, namespace=account_key,
            command="Generic Inference Convert & Verify", operation=operation,
            initial_output="Verification Only: no ArtifactSet creation or Device Release publication.\n")


def snapshot_store_root() -> Path:
    import os
    from .device_contract_approval import _snapshot_store
    configured = os.environ.get("FEDOPS_DEVICE_SNAPSHOT_STORE_DIR", "")
    if not configured:
        raise ValueError("SNAPSHOT_STORE_NOT_CONFIGURED")
    return Path(configured)


def conversion_readiness(project: Path, user_id: str) -> dict:
    from studio_runtime.device_contract_review import build_snapshot_review
    from studio_runtime.device_contract_snapshot_records import (load_pending_snapshot_record,
        load_approved_snapshot_record, record_paths)
    from studio_runtime.device_runtime_capabilities import runtime_capability_gap
    from .device_contract_approval import is_reviewer, _snapshot_store
    snapshot = build_snapshot_review(project)["snapshot"]
    identity = snapshot["modelIdentity"]
    root = _snapshot_store(snapshot_store_root(), project)
    keys = dict(task_id=identity["taskId"], model_version_id=identity["modelVersionId"],
                snapshot_digest=snapshot["snapshotDigest"])
    paths = record_paths(root, **keys)
    state = "not-submitted"
    if paths["approved"].exists():
        load_approved_snapshot_record(root, **keys)
        state = "approved"
    elif paths["pending"].exists():
        load_pending_snapshot_record(root, **keys)
        state = "pending-review"
    runtime = runtime_capability_gap(snapshot["contracts"]["runtimeRequirements"])
    reasons = []
    if state != "approved":
        reasons.append("APPROVED_SNAPSHOT_REQUIRED")
    if not runtime["approvedTargetSelected"]:
        reasons.append("RUNTIME_TARGET_REQUIRED")
    if runtime["capabilityCheckCode"]:
        reasons.append(runtime["capabilityCheckCode"])
    # Existing v1 Registry cannot preserve the complete v2 approval provenance.
    # Never turn an approved local candidate into a legacy Policy ArtifactSet.
    import os
    if os.environ.get("FEDOPS_REGISTRY_SNAPSHOT_CONTRACT") != "1.1.0":
        reasons.append("REGISTRY_SNAPSHOT_V2_PROVENANCE_CONTRACT_REQUIRED")
    return {"model": identity, "provider": snapshot["executionEvidence"]["provider"],
        "snapshot": {"schemaVersion": "2.0.0", "snapshotDigest": snapshot["snapshotDigest"],
                     "status": state, "reviewerEligible": is_reviewer(user_id)},
        "runtime": runtime, "verification": {"ready": True, "mode": "verification-only"},
        "publication": {"ready": not reasons, "reasonCodes": reasons, "status": "blocked" if reasons else "ready-to-register"},
        "deviceInferenceVerified": False, "deviceTrainingVerified": False}


def check_publication(project: Path, run: dict, snapshot_digest: str) -> dict:
    from studio_runtime.device_contract_review import read_review_release
    from studio_runtime.device_conversion_orchestrator import resolve_conversion_context
    from studio_runtime.device_conversion_worker import checked_bundle
    if run.get("kind") != "generic-device-artifact-verify" or run.get("status") != "succeeded":
        raise ValueError("VERIFIED_LOCAL_BUNDLE_REQUIRED")
    result = run.get("result") or {}
    checked_bundle(project, result)
    if result.get("modelIdentity") != model_identity(project):
        raise ValueError("CONVERSION_MODEL_IDENTITY_CHANGED")
    context = resolve_conversion_context(project, snapshot_store_root=snapshot_store_root(),
        snapshot_digest=snapshot_digest, release_context=read_review_release(project),
        requested_capabilities=frozenset({"explicit-parameter-inputs"}))
    import os
    if os.environ.get("FEDOPS_REGISTRY_SNAPSHOT_CONTRACT") != "1.1.0":
        raise ValueError("REGISTRY_SNAPSHOT_V2_PROVENANCE_CONTRACT_REQUIRED")
    return context.to_dict()


def validate_remote_model(session: dict, identity: dict) -> None:
    """Re-read the Owner-only Release API; model identity is never client supplied."""
    from ...integrations.fedops_web import fedops_request
    response = fedops_request(session, f'task-releases/tasks/{identity["taskId"]}/releases')
    items = response.get("items", []) if isinstance(response, dict) else []
    matches = [row.get("model") for row in items if isinstance(row, dict)
               and isinstance(row.get("model"), dict)
               and row["model"].get("modelVersionId") == identity["modelVersionId"]]
    if not matches:
        raise ValueError("REMOTE_MODEL_VERSION_NOT_FOUND")
    if any(model.get("sha256") != identity["checkpointSha256"] or
           model.get("parameterSignatureFingerprint") != identity["parameterSignatureFingerprint"] for model in matches):
        raise ValueError("REMOTE_MODEL_IDENTITY_MISMATCH")
