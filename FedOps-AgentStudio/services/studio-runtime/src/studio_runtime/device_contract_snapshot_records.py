"""Snapshot approval record storage primitives; no authentication or approval policy.

The API's existing device_contract_approval owns authorization and audit writes.
D4.3 can consume these strict readers without importing the API layer.
"""
from __future__ import annotations

import json
import os
import re
import tempfile
from datetime import datetime
from pathlib import Path

from .device_contract_snapshot import digest, load_snapshot, save_snapshot, verify_snapshot, require_sha256

OID = re.compile(r"[0-9a-f]{24}\Z")
APPROVAL_SCOPE = "reviewed-artifact-conversion-only"


def checked_path(path: Path, *, create: bool = False) -> Path:
    path = Path(path)
    if not path.is_absolute():
        raise ValueError("SNAPSHOT_STORE_MUST_BE_ABSOLUTE")
    if any(part in (".", "..") for part in path.parts):
        raise ValueError("UNSAFE_SNAPSHOT_STORE_PATH")
    current = Path(path.anchor)
    for part in path.parts[1:]:
        current = current / part
        if current.is_symlink():
            raise ValueError("SNAPSHOT_STORE_SYMLINK_FORBIDDEN")
        if create:
            current.mkdir(mode=0o700, exist_ok=True)
        if current.exists() and not current.is_dir():
            raise ValueError("SNAPSHOT_STORE_NOT_DIRECTORY")
    return path


def record_paths(store_root: Path, task_id: str, model_version_id: str, snapshot_digest: str) -> dict[str, Path]:
    if not all(isinstance(v, str) and OID.fullmatch(v) for v in (task_id, model_version_id)):
        raise ValueError("INVALID_SNAPSHOT_RECORD_IDENTITY")
    require_sha256(snapshot_digest, "snapshotDigest")
    base = checked_path(Path(store_root)) / "snapshot-v2" / task_id / model_version_id
    checked_path(base)
    return {kind: base / kind / (snapshot_digest + ".json")
            for kind in ("snapshots", "pending", "approved")}


def revocation_path(store_root: Path, task_id: str, model_version_id: str, snapshot_digest: str) -> Path:
    approved = record_paths(store_root,task_id,model_version_id,snapshot_digest)['approved']
    return approved.parent.parent / 'revoked' / approved.name


def publish_snapshot(path: Path, snapshot: dict) -> None:
    """Publish a complete canonical Snapshot atomically, reusing only exact bytes."""
    verify_snapshot(snapshot)
    checked_path(path.parent, create=True)
    with tempfile.TemporaryDirectory(prefix=".snapshot-", dir=path.parent) as directory:
        staged = save_snapshot(Path(directory), snapshot)
        try:
            os.link(staged, path)
        except FileExistsError:
            if load_snapshot(path) != snapshot:
                raise ValueError("STORED_SNAPSHOT_CONFLICT") from None


def _read_record(path: Path) -> dict:
    checked_path(path.parent)
    if path.is_symlink():
        raise ValueError("SNAPSHOT_RECORD_SYMLINK_FORBIDDEN")
    raw = path.read_bytes()
    record = json.loads(raw)
    if not isinstance(record, dict):
        raise ValueError("INVALID_SNAPSHOT_RECORD")
    # Same encoding as the existing approval audit writer.
    expected = json.dumps(record, sort_keys=True, ensure_ascii=False, allow_nan=False, indent=2).encode() + b"\n"
    if raw != expected:
        raise ValueError("SNAPSHOT_RECORD_NOT_CANONICAL")
    return record


def _timestamp(value: object) -> None:
    if not isinstance(value, str):
        raise ValueError("INVALID_SNAPSHOT_AUDIT_TIME")
    parsed = datetime.fromisoformat(value)
    if parsed.utcoffset() is None:
        raise ValueError("INVALID_SNAPSHOT_AUDIT_TIME")


def validate_pending_record(record: dict, snapshot: dict) -> None:
    if set(record) != {"schemaVersion", "recordType", "approval", "snapshotDigest", "snapshot", "submissionAudit"}:
        raise ValueError("INVALID_PENDING_SNAPSHOT_RECORD")
    if (record["schemaVersion"] != "2.0.0" or record["recordType"] != "pending-snapshot-review" or
            record["approval"] != "pending-review" or record["snapshotDigest"] != snapshot["snapshotDigest"] or
            record["snapshot"] != snapshot):
        raise ValueError("PENDING_SNAPSHOT_IDENTITY_MISMATCH")
    audit = record["submissionAudit"]
    if not isinstance(audit, dict) or set(audit) != {"submittedByFedOpsUserId", "submittedAt"}:
        raise ValueError("INVALID_SUBMISSION_AUDIT")
    if not isinstance(audit["submittedByFedOpsUserId"], str) or not OID.fullmatch(audit["submittedByFedOpsUserId"]):
        raise ValueError("INVALID_SUBMITTER_IDENTITY")
    _timestamp(audit["submittedAt"])


def load_pending_snapshot_record(store_root: Path, *, task_id: str, model_version_id: str, snapshot_digest: str) -> dict:
    paths = record_paths(store_root, task_id, model_version_id, snapshot_digest)
    checked_path(paths["snapshots"].parent)
    snapshot = load_snapshot(paths["snapshots"])
    verify_snapshot(snapshot)
    if (snapshot["modelIdentity"]["taskId"] != task_id or
            snapshot["modelIdentity"]["modelVersionId"] != model_version_id):
        raise ValueError("SNAPSHOT_RECORD_CROSS_IDENTITY_REJECTED")
    pending = _read_record(paths["pending"])
    validate_pending_record(pending, snapshot)
    return {"snapshot": snapshot, "pendingRecord": pending}


def load_approved_snapshot_record(store_root: Path, *, task_id: str, model_version_id: str, snapshot_digest: str) -> dict:
    """D4.3 reader: explicit digest required; never selects latest or v1 policy.

    Store must be operator controlled. Hashes establish integrity, not signatures.
    Resolver must additionally revalidate current project evidence before use.
    """
    pending = load_pending_snapshot_record(store_root, task_id=task_id,
                                          model_version_id=model_version_id, snapshot_digest=snapshot_digest)
    snapshot, submission = pending["snapshot"], pending["pendingRecord"]
    path = record_paths(store_root, task_id, model_version_id, snapshot_digest)["approved"]
    revoked = revocation_path(store_root, task_id, model_version_id, snapshot_digest)
    checked_path(revoked.parent)
    if revoked.exists() or revoked.is_symlink():
        raise ValueError('SNAPSHOT_APPROVAL_REVOKED')
    record = _read_record(path)
    validate_approved_snapshot_record(record, snapshot, submission)
    return {"snapshot": snapshot, "approvalRecord": record}


def validate_approved_snapshot_record(record: dict, snapshot: dict, submission: dict) -> None:
    """Check generated audit before publication, and stored audit on every read."""
    if set(record) != {"schemaVersion", "recordType", "approval", "snapshotDigest", "modelIdentity",
                       "targetRuntimeRequirements", "deviceInferenceVerified", "deviceTrainingVerified",
                       "approvalAudit", "approvalRecordDigest"}:
        raise ValueError("INVALID_APPROVED_SNAPSHOT_RECORD")
    if (record["schemaVersion"] != "2.0.0" or record["recordType"] != "approved-snapshot" or
            record["approval"] != "server-operator-reviewed" or
            record["snapshotDigest"] != snapshot["snapshotDigest"] or record["modelIdentity"] != snapshot["modelIdentity"] or
            record["targetRuntimeRequirements"] != snapshot["contracts"]["runtimeRequirements"] or
            record["deviceInferenceVerified"] is not False or record["deviceTrainingVerified"] is not False):
        raise ValueError("APPROVED_SNAPSHOT_IDENTITY_OR_SCOPE_MISMATCH")
    audit = record["approvalAudit"]
    if not isinstance(audit, dict) or set(audit) != {"submittedByFedOpsUserId", "submittedAt", "approvedByFedOpsUserId",
                "approvedAt", "snapshotDigest", "submissionRecordDigest", "approvalScope",
                "deviceInferenceVerified", "deviceTrainingVerified"}:
        raise ValueError("INVALID_SNAPSHOT_APPROVAL_AUDIT")
    if (any(audit[k] != v for k, v in submission["submissionAudit"].items()) or
            audit["snapshotDigest"] != snapshot["snapshotDigest"] or audit["submissionRecordDigest"] != digest(submission) or
            audit["approvalScope"] != APPROVAL_SCOPE or audit["deviceInferenceVerified"] is not False or
            audit["deviceTrainingVerified"] is not False or not isinstance(audit["approvedByFedOpsUserId"], str) or
            not OID.fullmatch(audit["approvedByFedOpsUserId"])):
        raise ValueError("SNAPSHOT_APPROVAL_AUDIT_MISMATCH")
    _timestamp(audit["approvedAt"])
    if datetime.fromisoformat(audit["approvedAt"]) < datetime.fromisoformat(audit["submittedAt"]):
        raise ValueError("SNAPSHOT_APPROVAL_TIME_PRECEDES_SUBMISSION")
    require_sha256(record["approvalRecordDigest"], "approvalRecordDigest")
    if digest({k: v for k, v in record.items() if k != "approvalRecordDigest"}) != record["approvalRecordDigest"]:
        raise ValueError("APPROVAL_RECORD_DIGEST_MISMATCH")
