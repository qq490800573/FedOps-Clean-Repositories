"""PR06.3: operator-gated, persistent, immutable Device Contract approval.

Drafts are not approvals. A reviewer is explicitly configured by the server
operator (FedOps user ID allowlist), not by the project or browser.
Files live in a Docker volume outside all account workspaces. Policy is
revalidated by the G4 resolver before becoming usable for managed conversion.
"""
from __future__ import annotations

import copy
import hashlib
import json
import os
import re
import tempfile
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

from studio_runtime.device_contract_resolver import digest_json, resolve, evidence, ContractBlocked
from .device_artifact_review import build_review_draft

OID = re.compile(r"[0-9a-f]{24}\Z")
PROVIDER = re.compile(r"[a-z][a-z0-9_.-]{3,95}\Z")
VERSION_RANGE = re.compile(r"[a-zA-Z0-9^~<>=.* ,|-]{1,80}\Z")


class ApprovalError(ValueError):
    pass


def _store_root() -> Path:
    raw = os.environ.get("FEDOPS_DEVICE_CONTRACT_POLICY_DIR", "")
    if not raw or not Path(raw).is_absolute():
        raise ApprovalError("POLICY_STORE_NOT_CONFIGURED")
    root = Path(raw).resolve()
    if not root.is_dir() or root.is_symlink():
        raise ApprovalError("POLICY_STORE_NOT_AVAILABLE")
    workspace = Path(os.environ.get("WORKSPACE_DIR", "/workspace")).resolve()
    if root == workspace or root.is_relative_to(workspace):
        raise ApprovalError("POLICY_STORE_MUST_BE_OUTSIDE_WORKSPACE")
    return root


def is_reviewer(user_id: str) -> bool:
    allowed = {x.strip() for x in os.environ.get("FEDOPS_DEVICE_CONTRACT_REVIEWERS", "").split(",") if x.strip()}
    return bool(user_id and OID.fullmatch(user_id) and user_id in allowed)


def _paths(task_id: str, model_id: str) -> tuple[Path, Path]:
    if not OID.fullmatch(task_id) or not OID.fullmatch(model_id):
        raise ApprovalError("INVALID_POLICY_IDENTITY")
    root = _store_root()
    pending = root / "pending" / task_id / f"{model_id}.json"
    approved = root / task_id / f"{model_id}.json"
    return pending, approved


def _read(path: Path) -> dict[str, Any] | None:
    if path.is_symlink():
        raise ApprovalError("POLICY_SYMLINK_FORBIDDEN")
    if not path.exists():
        return None
    with path.open("r", encoding="utf-8") as handle:
        data = json.load(handle)
    if not isinstance(data, dict):
        raise ApprovalError("INVALID_POLICY_RECORD")
    return data


def _immutable_create(path: Path, data: dict[str, Any]) -> None:
    """Write then hard-link atomically; never replace an existing approval."""
    path.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
    if path.parent.is_symlink():
        raise ApprovalError("POLICY_PARENT_SYMLINK_FORBIDDEN")
    raw = json.dumps(data, sort_keys=True, ensure_ascii=False, allow_nan=False, indent=2).encode() + b"\n"
    fd, temp = tempfile.mkstemp(prefix=".new-", dir=str(path.parent))
    try:
        with os.fdopen(fd, "wb") as stream:
            os.fchmod(stream.fileno(), 0o600)
            stream.write(raw)
            stream.flush()
            os.fsync(stream.fileno())
        os.link(temp, path)  # EEXIST -> never overwrite
    finally:
        Path(temp).unlink(missing_ok=True)


def _identity(project: Path) -> dict[str, Any]:
    return evidence(project)


def approval_status(project: Path, user_id: str) -> dict[str, Any]:
    info = _identity(project)
    pending_path, approved_path = _paths(info["taskId"], info["modelVersionId"])
    approved = _read(approved_path)
    pending = _read(pending_path)
    if approved:
        try:
            resolve(project)
            state = "approved"
        except (ContractBlocked, KeyError, ValueError) as error:
            state = "stale"
            reason = str(error)
        else:
            reason = None
    elif pending:
        state, reason = "pending", None
    else:
        state, reason = "not-submitted", None
    return {
        "status": state, "reasonCode": reason,
        "reviewerEligible": is_reviewer(user_id),
        "signedInFedOpsUserId": user_id,
        "reviewerConfigured": bool(os.environ.get("FEDOPS_DEVICE_CONTRACT_REVIEWERS", "").strip()),
        "taskId": info["taskId"], "modelVersionId": info["modelVersionId"],
        "submittedAt": (pending or {}).get("submittedAt"),
        "pendingDraftSha256": (pending or {}).get("draftSha256"),
        "approvedAt": (approved or {}).get("approvalAudit", {}).get("approvedAt"),
        "providerTarget": (approved or {}).get("runtime", {}).get("id"),
        "deviceVerified": False,
    }


def submit_review(project: Path, user_id: str) -> dict[str, Any]:
    info = _identity(project)
    pending_path, approved_path = _paths(info["taskId"], info["modelVersionId"])
    if _read(approved_path):
        raise ApprovalError("POLICY_ALREADY_APPROVED")
    draft = build_review_draft(project)
    # Server-generated and explicitly unapproved. No client JSON is accepted.
    if draft.get("approval") != "pending-review" or draft.get("identity", {}).get("modelSha256") != info["modelSha256"]:
        raise ApprovalError("DRAFT_IDENTITY_INVALID")
    draft_hash = digest_json(draft)
    existing = _read(pending_path)
    if existing:
        if existing.get("draftSha256") != draft_hash:
            raise ApprovalError("PENDING_DRAFT_CHANGED_REVIEW_REQUIRED")
        return approval_status(project, user_id)
    record = {"draft": draft, "draftSha256": draft_hash,
              "submittedBy": user_id, "submittedAt": datetime.now(timezone.utc).isoformat()}
    try:
        _immutable_create(pending_path, record)
    except FileExistsError:
        raise ApprovalError("PENDING_SUBMISSION_ALREADY_EXISTS") from None
    return approval_status(project, user_id)


def approve_review(project: Path, reviewer_id: str, *, target_id: str,
                   version_range: str, acknowledge: bool, reviewed_digest: str) -> dict[str, Any]:
    if not is_reviewer(reviewer_id):
        raise PermissionError("CONTRACT_REVIEWER_PERMISSION_REQUIRED")
    if acknowledge is not True:
        raise ApprovalError("DEVICE_UNVERIFIED_ACKNOWLEDGEMENT_REQUIRED")
    if not PROVIDER.fullmatch(target_id):
        raise ApprovalError("INVALID_TARGET_RUNTIME_CONTRACT_ID")
    if not VERSION_RANGE.fullmatch(version_range):
        raise ApprovalError("INVALID_TARGET_RUNTIME_VERSION_RANGE")
    info = _identity(project)
    pending_path, approved_path = _paths(info["taskId"], info["modelVersionId"])
    if _read(approved_path):
        raise ApprovalError("POLICY_ALREADY_APPROVED")
    submission = _read(pending_path)
    if not submission:
        raise ApprovalError("CONTRACT_REVIEW_SUBMISSION_MISSING")
    if not isinstance(reviewed_digest, str) or reviewed_digest != submission.get("draftSha256"):
        raise ApprovalError("REVIEWED_DRAFT_DIGEST_MISMATCH")
    draft = submission.get("draft")
    if not isinstance(draft, dict) or digest_json(draft) != submission.get("draftSha256"):
        raise ApprovalError("PENDING_DRAFT_INTEGRITY_FAILED")
    current = build_review_draft(project)
    if digest_json(current) != submission["draftSha256"]:
        raise ApprovalError("RELEASE_OR_CONTRACT_EVIDENCE_CHANGED")
    approved = copy.deepcopy(current)
    approved["approval"] = "server-operator-reviewed"
    # Forward-looking *artifact requirement*, NOT Android capability attestation.
    approved["runtime"] = {"id": target_id, "versionRange": version_range,
                            "requiredCapabilities": ["local-inference", "explicit-parameter-inputs"]}
    approved.pop("reviewRequired", None)
    approved["approvalAudit"] = {
        "approvedByFedOpsUserId": reviewer_id,
        "approvedAt": datetime.now(timezone.utc).isoformat(),
        "submittedByFedOpsUserId": submission["submittedBy"],
        "sourceDraftSha256": submission["draftSha256"],
        "deviceTrainingVerified": False,
        "deviceInferenceVerified": False,
        "approvalScope": "artifact-conversion-not-device-support",
    }
    # Validate schema, fingerprints and policy evidence BEFORE publishing into store.
    # Use a private isolated temporary policy directory to exercise exact G4 resolution.
    with tempfile.TemporaryDirectory(prefix="pr06-approval-") as directory:
        isolated = Path(directory) / info["taskId"]
        isolated.mkdir()
        (isolated / f'{info["modelVersionId"]}.json').write_text(json.dumps(approved), encoding="utf-8")
        resolved = resolve(project, policy_root=directory)
        if resolved["androidDeviceLoadPassed"] is not False:
            raise ApprovalError("DEVICE_COMPATIBILITY_MUST_REMAIN_UNVERIFIED")
    try:
        _immutable_create(approved_path, approved)
    except FileExistsError:
        raise ApprovalError("POLICY_APPROVED_CONCURRENTLY") from None
    return approval_status(project, reviewer_id)


# P0-D4.2 internal Snapshot-native workflow. No HTTP route calls these functions.
# Explicit local store roots prevent accidental use of the production v1 store.
def _snapshot_account(user_id: str, session: dict, *, reviewer: bool = False) -> None:
    if not isinstance(user_id, str) or not OID.fullmatch(user_id):
        raise PermissionError("AUTHENTICATED_FEDOPS_ACCOUNT_REQUIRED")
    if reviewer and not is_reviewer(user_id):
        raise PermissionError("CONTRACT_REVIEWER_PERMISSION_REQUIRED")
    from ...integrations.fedops_web import fedops_request
    try:
        profile = fedops_request(session, "auth/check")
    except (PermissionError, RuntimeError) as exc:
        raise PermissionError("FEDOPS_REVIEWER_SESSION_NOT_VERIFIED" if reviewer else
                              "FEDOPS_ACCOUNT_SESSION_NOT_VERIFIED") from exc
    remote_id = str(profile.get("_id") or profile.get("id") or "") if isinstance(profile, dict) else ""
    if remote_id != user_id:
        raise PermissionError("FEDOPS_REVIEWER_IDENTITY_MISMATCH" if reviewer else
                              "FEDOPS_ACCOUNT_IDENTITY_MISMATCH")


def _snapshot_store(store_root: Path, project: Path) -> Path:
    from studio_runtime.device_contract_snapshot_records import checked_path
    root = checked_path(Path(store_root))
    resolved = root.resolve()
    workspace = Path(os.environ.get("WORKSPACE_DIR", "/workspace")).resolve()
    project = Path(project).resolve(strict=True)
    for forbidden in (workspace, project):
        if resolved == forbidden or resolved.is_relative_to(forbidden) or forbidden.is_relative_to(resolved):
            raise ApprovalError("SNAPSHOT_STORE_MUST_BE_OUTSIDE_WORKSPACE")
    production = os.environ.get("FEDOPS_DEVICE_CONTRACT_POLICY_DIR")
    if production:
        policy = Path(production).resolve()
        if resolved == policy or resolved.is_relative_to(policy) or policy.is_relative_to(resolved):
            raise ApprovalError("SNAPSHOT_LOCAL_STORE_MUST_BE_ISOLATED_FROM_POLICY_STORE")
    return checked_path(root, create=True)


def submit_snapshot_review(project: Path, user_id: str, *, session: dict, store_root: Path,
                           source_snapshot: dict | None = None, source_revalidator=None) -> dict[str, Any]:
    """Internal service call from authenticated account/project context, no client Snapshot."""
    _snapshot_account(user_id, session)
    from studio_runtime.device_contract_review import build_snapshot_review
    from studio_runtime.device_contract_snapshot import verify_snapshot
    from studio_runtime.device_contract_snapshot_records import record_paths, checked_path, publish_snapshot
    root = _snapshot_store(store_root, project)
    if source_snapshot is not None:
        if (not callable(source_revalidator) or source_revalidator() != source_snapshot
                or 'sourceBinding' not in source_snapshot):
            raise ApprovalError('SOURCE_SNAPSHOT_REVALIDATION_REQUIRED')
        review = {'approval':'pending-review','deviceVerified':False,'snapshot':source_snapshot}
    else:
        review = build_snapshot_review(project)
    if review.get("approval") != "pending-review" or review.get("deviceVerified") is not False:
        raise ApprovalError("SNAPSHOT_DRAFT_MUST_BE_UNAPPROVED")
    snapshot = review["snapshot"]
    verify_snapshot(snapshot)
    identity = snapshot["modelIdentity"]
    paths = record_paths(root, identity["taskId"], identity["modelVersionId"], snapshot["snapshotDigest"])
    if source_snapshot is not None and paths['pending'].exists():
        from studio_runtime.device_contract_snapshot_records import load_pending_snapshot_record
        loaded = load_pending_snapshot_record(root,task_id=identity['taskId'],
            model_version_id=identity['modelVersionId'],snapshot_digest=snapshot['snapshotDigest'])
        if loaded['snapshot'] != snapshot:
            raise ApprovalError('SOURCE_SNAPSHOT_CONFLICT')
        return {'status':'pending-review','snapshotDigest':snapshot['snapshotDigest']}
    publish_snapshot(paths["snapshots"], snapshot)
    pending = {"schemaVersion": "2.0.0", "recordType": "pending-snapshot-review", "approval": "pending-review",
               "snapshotDigest": snapshot["snapshotDigest"], "snapshot": snapshot,
               "submissionAudit": {"submittedByFedOpsUserId": user_id,
                                   "submittedAt": datetime.now(timezone.utc).isoformat()}}
    checked_path(paths["pending"].parent, create=True)
    try:
        _immutable_create(paths["pending"], pending)
    except FileExistsError:
        raise ApprovalError("SNAPSHOT_REVIEW_ALREADY_SUBMITTED") from None
    return {"status": "pending-review", "snapshotDigest": snapshot["snapshotDigest"],
            "taskId": identity["taskId"], "modelVersionId": identity["modelVersionId"],
            "deviceInferenceVerified": False, "deviceTrainingVerified": False}


def approve_snapshot_review(project: Path, reviewer_id: str, *, session: dict, store_root: Path,
                            reviewed_digest: str, acknowledge: bool,
                            source_snapshot: dict | None = None, source_revalidator=None) -> dict[str, Any]:
    """Authorize only the exact reviewed Snapshot; never amend its runtime contract."""
    _snapshot_account(reviewer_id, session, reviewer=True)
    if acknowledge is not True:
        raise ApprovalError("DEVICE_UNVERIFIED_ACKNOWLEDGEMENT_REQUIRED")
    from studio_runtime.device_contract_review import read_review_release, revalidate_snapshot_review
    from studio_runtime.device_contract_snapshot import digest, verify_snapshot, require_sha256
    from studio_runtime.device_contract_snapshot_records import (
        APPROVAL_SCOPE, record_paths, checked_path, load_pending_snapshot_record, load_approved_snapshot_record,
        validate_approved_snapshot_record,
    )
    require_sha256(reviewed_digest, "reviewedDigest")
    root = _snapshot_store(store_root, project)
    if source_snapshot is not None:
        verify_snapshot(source_snapshot)
        if not callable(source_revalidator) or 'sourceBinding' not in source_snapshot:
            raise ApprovalError('SOURCE_SNAPSHOT_REVALIDATION_REQUIRED')
        binding = source_snapshot['modelIdentity']
    else:
        binding = read_review_release(project)["binding"]
    keys = {"task_id": binding["taskId"], "model_version_id": binding["modelVersionId"],
            "snapshot_digest": reviewed_digest}
    paths = record_paths(root, keys["task_id"], keys["model_version_id"], reviewed_digest)
    try:
        loaded = load_pending_snapshot_record(root, **keys)  # Includes canonical load_snapshot().
    except FileNotFoundError:
        raise ApprovalError("REVIEWED_DIGEST_NOT_PENDING_FOR_CURRENT_MODEL") from None
    snapshot, submission = loaded["snapshot"], loaded["pendingRecord"]
    if submission["submissionAudit"]["submittedByFedOpsUserId"] == reviewer_id:
        raise PermissionError("INDEPENDENT_SNAPSHOT_REVIEW_REQUIRED")
    if snapshot["snapshotDigest"] != reviewed_digest or submission["snapshotDigest"] != reviewed_digest:
        raise ApprovalError("REVIEWED_SNAPSHOT_DIGEST_MISMATCH")
    verify_snapshot(snapshot)
    if source_snapshot is not None:
        if snapshot != source_snapshot or source_revalidator() != snapshot:
            raise ApprovalError('SOURCE_SNAPSHOT_CHANGED_DURING_APPROVAL')
    else:
        revalidate_snapshot_review(project, snapshot)
    # Pending audit must also remain unchanged during evidence revalidation.
    if load_pending_snapshot_record(root, **keys) != loaded:
        raise ApprovalError("PENDING_SNAPSHOT_CHANGED_DURING_APPROVAL")
    record = {"schemaVersion": "2.0.0", "recordType": "approved-snapshot", "approval": "server-operator-reviewed",
              "snapshotDigest": reviewed_digest, "modelIdentity": copy.deepcopy(snapshot["modelIdentity"]),
              "targetRuntimeRequirements": copy.deepcopy(snapshot["contracts"]["runtimeRequirements"]),
              "deviceInferenceVerified": False, "deviceTrainingVerified": False,
              "approvalAudit": {**submission["submissionAudit"], "approvedByFedOpsUserId": reviewer_id,
                                "approvedAt": datetime.now(timezone.utc).isoformat(),
                                "snapshotDigest": reviewed_digest, "submissionRecordDigest": digest(submission),
                                "approvalScope": APPROVAL_SCOPE,
                                "deviceInferenceVerified": False, "deviceTrainingVerified": False}}
    record["approvalRecordDigest"] = digest(record)
    validate_approved_snapshot_record(record, snapshot, submission)
    checked_path(paths["approved"].parent, create=True)
    try:
        _immutable_create(paths["approved"], record)
    except FileExistsError:
        raise ApprovalError("SNAPSHOT_ALREADY_APPROVED") from None
    return load_approved_snapshot_record(root, **keys)["approvalRecord"]
