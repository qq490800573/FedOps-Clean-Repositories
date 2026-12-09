"""Task-independent device contract snapshots (not approvals)."""

from __future__ import annotations

import hashlib
import json
import math
import os
import re
from pathlib import Path

SCHEMA_VERSION = "2.0.0"
CONTRACT_FIELDS = {"parameter", "data", "preprocessing", "training", "runtimeRequirements"}
SHA256_PATTERN = re.compile(r"[0-9a-f]{64}\Z")


def canonical_bytes(value: dict) -> bytes:
    return json.dumps(
        value,
        sort_keys=True,
        separators=(",", ":"),
        ensure_ascii=False,
        allow_nan=False,
    ).encode("utf-8")


def digest(value: dict) -> str:
    return hashlib.sha256(canonical_bytes(value)).hexdigest()


def require_sha256(value: object, field: str) -> None:
    if not isinstance(value, str) or not SHA256_PATTERN.fullmatch(value):
        raise ValueError(f"INVALID_SHA256: {field}")


def require_text(value: object, field: str) -> None:
    if not isinstance(value, str) or not value.strip():
        raise ValueError(f"INVALID_TEXT: {field}")


def validate_contracts(contracts: dict, identity: dict) -> None:
    if not isinstance(contracts, dict) or set(contracts) != CONTRACT_FIELDS:
        raise ValueError("CONTRACT_FIELDS_MISMATCH")
    required = {
        "parameter": {"contractId", "signatureFingerprint", "tensors", "transport"},
        "data": {"contractId", "catalog"},
        "preprocessing": {"protocolId", "version", "steps"},
        "training": {"contractId", "optimizer", "loss", "fitInsProtocol"},
        "runtimeRequirements": {"requiredCapabilities", "deviceVerification"},
    }
    for name, fields in required.items():
        value = contracts[name]
        if not isinstance(value, dict) or not fields.issubset(value):
            raise ValueError("INCOMPLETE_CONTRACT: " + name)
        for key in fields:
            if value[key] is None or value[key] == "" or value[key] == [] or value[key] == {}:
                raise ValueError("EMPTY_CONTRACT_FIELD: " + name + "." + key)
    for name, keys in {
        "parameter": ("contractId", "transport", "framework", "architectureId"),
        "data": ("contractId",),
        "preprocessing": ("protocolId", "version"),
        "training": ("contractId", "optimizer", "loss"),
    }.items():
        for key in keys:
            require_text(contracts[name].get(key), name + "." + key)
    parameter = contracts["parameter"]
    if parameter["signatureFingerprint"] != identity["parameterSignatureFingerprint"]:
        raise ValueError("PARAMETER_IDENTITY_MISMATCH")
    tensors = parameter["tensors"]
    if not isinstance(tensors, list) or not tensors:
        raise ValueError("INVALID_PARAMETER_TENSORS")
    names = []
    for tensor in tensors:
        if not isinstance(tensor, dict) or not {"name", "shape", "dtype", "elements"}.issubset(tensor):
            raise ValueError("INCOMPLETE_PARAMETER_TENSOR")
        require_text(tensor["name"], "tensor.name")
        require_text(tensor["dtype"], "tensor.dtype")
        shape = tensor["shape"]
        if not isinstance(shape, list) or not all(type(n) is int and n >= 0 for n in shape):
            raise ValueError("INVALID_PARAMETER_SHAPE")
        if type(tensor["elements"]) is not int or tensor["elements"] != math.prod(shape):
            raise ValueError("INVALID_PARAMETER_ELEMENTS")
        names.append(tensor["name"])
    if len(set(names)) != len(names) or digest(tensors) != parameter["signatureFingerprint"]:
        raise ValueError("PARAMETER_SIGNATURE_MISMATCH")
    if not isinstance(contracts["data"]["catalog"], dict):
        raise ValueError("INVALID_DATA_CATALOG")
    steps = contracts["preprocessing"]["steps"]
    if not isinstance(steps, list) or not all(isinstance(step, dict) for step in steps):
        raise ValueError("INVALID_PREPROCESSING_STEPS")
    for step in steps:
        require_text(step.get("operation"), "preprocessing.operation")
    fitins = contracts["training"]["fitInsProtocol"]
    if (not isinstance(fitins, dict) or fitins.get("origin") != "server-campaign-fit-ins"
            or not isinstance(fitins.get("fields"), dict) or not fitins["fields"]):
        raise ValueError("INVALID_FIT_INS_PROTOCOL")
    caps = contracts["runtimeRequirements"]["requiredCapabilities"]
    if not isinstance(caps, list) or not all(isinstance(c, str) and c.strip() for c in caps) or len(set(caps)) != len(caps):
        raise ValueError("INVALID_RUNTIME_CAPABILITIES")
    if contracts["runtimeRequirements"]["deviceVerification"] != "unverified":
        raise ValueError("DEVICE_VERIFICATION_NOT_ATTESTED")
    canonical_bytes(contracts)


def build_snapshot(
    *,
    model_identity: dict,
    execution_evidence: dict,
    contracts: dict,
    source_binding: dict | None = None,
) -> dict:
    """Build a deterministic, unapproved snapshot."""

    if not isinstance(model_identity, dict):
        raise ValueError("INVALID_MODEL_IDENTITY")
    if set(model_identity) != {
        "taskId",
        "modelVersionId",
        "checkpointSha256",
        "parameterSignatureFingerprint",
    }:
        raise ValueError("MODEL_IDENTITY_FIELDS_MISMATCH")

    for key in ("taskId", "modelVersionId"):
        require_text(model_identity[key], key)

    for key in ("checkpointSha256", "parameterSignatureFingerprint"):
        require_sha256(model_identity[key], key)

    evidence = execution_evidence
    if not isinstance(evidence, dict) or set(evidence) != {
        "schemaVersion", "provider", "files", "deviceEvidenceDigest"
    }:
        raise ValueError("INVALID_EXECUTION_EVIDENCE")

    if evidence["schemaVersion"] != "1.0.0":
        raise ValueError("UNSUPPORTED_EVIDENCE_SCHEMA")

    provider = evidence["provider"]
    if not isinstance(provider, dict) or set(provider) != {"id", "version"}:
        raise ValueError("INVALID_PROVIDER")

    for key in ("id", "version"):
        require_text(provider[key], key)

    files = evidence["files"]
    if not isinstance(files, list) or not files:
        raise ValueError("INVALID_EVIDENCE_FILES")

    paths = []
    for entry in files:
        if not isinstance(entry, dict) or set(entry) != {
            "path", "size", "sha256"
        }:
            raise ValueError("INVALID_EVIDENCE_ENTRY")

        relative = entry["path"]
        require_text(relative, "path")
        if (
            "\\" in relative
            or relative.startswith("/")
            or any(part in ("", ".", "..") for part in relative.split("/"))
        ):
            raise ValueError("UNSAFE_EVIDENCE_PATH")

        if type(entry["size"]) is not int or entry["size"] < 0:
            raise ValueError("INVALID_EVIDENCE_SIZE")
        require_sha256(entry["sha256"], "file.sha256")
        paths.append(relative)

    if paths != sorted(set(paths)):
        raise ValueError("EVIDENCE_FILES_NOT_CANONICAL")

    require_sha256(evidence["deviceEvidenceDigest"], "deviceEvidenceDigest")
    unsigned_evidence = {
        key: value for key, value in evidence.items()
        if key != "deviceEvidenceDigest"
    }
    if digest(unsigned_evidence) != evidence["deviceEvidenceDigest"]:
        raise ValueError("DEVICE_EVIDENCE_DIGEST_MISMATCH")

    validate_contracts(contracts, model_identity)
    body = {
        "schemaVersion": SCHEMA_VERSION,
        "modelIdentity": model_identity,
        "executionEvidence": evidence,
        "contracts": contracts,
    }
    if source_binding is not None:
        from .android_source import verify_provenance
        import re
        fields = {'schemaVersion','sourceProvenance','sourceIdentityDigest','conversionRunId',
                  'bundleSha256','executionEvidenceDigest'}
        if not isinstance(source_binding, dict) or set(source_binding) != fields or source_binding['schemaVersion'] != '1.0.0':
            raise ValueError('INVALID_SNAPSHOT_SOURCE_BINDING')
        source = source_binding['sourceProvenance']
        verify_provenance(source)
        if (source_binding['sourceIdentityDigest'] != source['sourceIdentityDigest'] or
                any(source[k] != v for k,v in model_identity.items()) or
                source_binding['executionEvidenceDigest'] != evidence['deviceEvidenceDigest'] or
                not isinstance(source_binding['conversionRunId'],str) or
                not re.fullmatch(r'[a-f0-9-]{36}',source_binding['conversionRunId'])):
            raise ValueError('SNAPSHOT_SOURCE_IDENTITY_MISMATCH')
        require_sha256(source_binding['bundleSha256'], 'bundleSha256')
        body['sourceBinding'] = source_binding
    return json.loads(canonical_bytes({**body, "snapshotDigest": digest(body)}))


def verify_snapshot(snapshot: dict) -> None:
    if isinstance(snapshot, dict) and snapshot.get("schemaVersion") != SCHEMA_VERSION:
        raise ValueError("UNSUPPORTED_SNAPSHOT_SCHEMA: rebuild v2 from trusted evidence; migration forbidden")
    if not isinstance(snapshot, dict) or set(snapshot) not in ({
        "schemaVersion", "modelIdentity",
        "executionEvidence", "contracts", "snapshotDigest"
    }, {"schemaVersion", "modelIdentity", "executionEvidence", "contracts", "snapshotDigest", "sourceBinding"}):
        raise ValueError("INVALID_SNAPSHOT")

    if snapshot["schemaVersion"] != SCHEMA_VERSION:
        raise ValueError("UNSUPPORTED_SNAPSHOT_SCHEMA")

    require_sha256(snapshot["snapshotDigest"], "snapshotDigest")

    expected = build_snapshot(
        model_identity=snapshot["modelIdentity"],
        execution_evidence=snapshot["executionEvidence"],
        contracts=snapshot["contracts"],
        source_binding=snapshot.get('sourceBinding'),
    )
    if snapshot != expected:
        raise ValueError("SNAPSHOT_DIGEST_MISMATCH")


def save_snapshot(directory: Path, snapshot: dict) -> Path:
    """Create a content-addressed file, refusing any overwrite."""

    verify_snapshot(snapshot)
    directory = Path(directory)
    directory.mkdir(parents=True, exist_ok=True)

    if directory.is_symlink():
        raise ValueError("SNAPSHOT_DIRECTORY_SYMLINK")

    destination = directory / (snapshot["snapshotDigest"] + ".json")
    contents = canonical_bytes(snapshot) + b"\n"

    flags = os.O_WRONLY | os.O_CREAT | os.O_EXCL
    if hasattr(os, "O_NOFOLLOW"):
        flags |= os.O_NOFOLLOW

    fd = os.open(destination, flags, 0o600)
    try:
        with os.fdopen(fd, "wb") as output:
            output.write(contents)
            output.flush()
            os.fsync(output.fileno())
    except BaseException:
        destination.unlink(missing_ok=True)
        raise

    return destination


def load_snapshot(path: Path) -> dict:
    path = Path(path)
    if path.is_symlink():
        raise ValueError("SNAPSHOT_SYMLINK_FORBIDDEN")

    raw = path.read_bytes()
    snapshot = json.loads(raw)
    verify_snapshot(snapshot)

    if path.name != snapshot["snapshotDigest"] + ".json":
        raise ValueError("SNAPSHOT_FILENAME_MISMATCH")

    if raw != canonical_bytes(snapshot) + b"\n":
        raise ValueError("SNAPSHOT_NOT_CANONICAL")

    return snapshot
