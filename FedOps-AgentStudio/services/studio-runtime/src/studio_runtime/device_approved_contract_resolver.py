"""Explicit v2 approval resolution. No v1 fallback, conversion, publication or device attestation."""
from __future__ import annotations

import json
import os
import re
from dataclasses import dataclass
from pathlib import Path

from .device_contract_snapshot import canonical_bytes, require_sha256, verify_snapshot
from .device_contract_snapshot_records import checked_path, load_approved_snapshot_record
from .device_contract_review import read_review_release, revalidate_snapshot_review

CAPABILITIES = frozenset({"local-inference", "explicit-parameter-inputs", "parameter-roundtrip", "full-model-training"})
_CONTEXT_SEAL = object()


class SnapshotResolutionBlocked(ValueError):
    def __init__(self, code: str, *, cause: str | None = None):
        self.code = code
        self.cause_code = cause
        super().__init__(code)


@dataclass(frozen=True, init=False)
class ApprovedConversionContext:
    """Immutable resolution result; JSON accessors return detached copies.

    This is an in-process result, not a browser token or persisted permission.
    Future conversion entry points must re-resolve at execution time.
    """
    project: Path
    snapshot_digest: str
    approval_record_digest: str
    requested_capabilities: frozenset[str]
    _payload: bytes
    _seal: object

    def __init__(self, *, project: Path, snapshot: dict, record: dict, provider: dict,
                 runtime_target: dict, requested_capabilities: frozenset[str], _seal: object):
        if _seal is not _CONTEXT_SEAL:
            raise TypeError("APPROVED_CONTEXT_REQUIRES_RESOLVER")
        object.__setattr__(self, 'project', project)
        object.__setattr__(self, 'snapshot_digest', snapshot['snapshotDigest'])
        object.__setattr__(self, 'approval_record_digest', record['approvalRecordDigest'])
        object.__setattr__(self, 'requested_capabilities', requested_capabilities)
        object.__setattr__(self, '_seal', _seal)
        object.__setattr__(self, '_payload', canonical_bytes({
            'modelIdentity': snapshot['modelIdentity'], 'contracts': snapshot['contracts'],
            'executionEvidence': snapshot['executionEvidence'], 'provider': provider,
            'runtimeTarget': runtime_target, 'approvalAudit': record['approvalAudit'],
            'approvalScope': record['approvalAudit']['approvalScope'],
            'deviceInferenceVerified': False, 'deviceTrainingVerified': False,
            'purpose': 'artifact-conversion', 'artifactSetCreated': False,
        }))

    def to_dict(self) -> dict:
        return {**json.loads(self._payload), 'snapshotDigest': self.snapshot_digest,
                'approvalRecordDigest': self.approval_record_digest,
                'requestedCapabilities': sorted(self.requested_capabilities)}


def _block(code: str, exc: Exception) -> SnapshotResolutionBlocked:
    cause = str(exc).split(':', 1)[0]
    if not re.fullmatch(r'[A-Z][A-Z0-9_]*', cause):
        cause = type(exc).__name__
    return SnapshotResolutionBlocked(code, cause=cause)


def _identity(release: dict) -> dict:
    b, m = release['binding'], release['modelManifest']
    return {'taskId': b['taskId'], 'modelVersionId': b['modelVersionId'],
            'checkpointSha256': m['sha256'],
            'parameterSignatureFingerprint': m['parameterSignature']['fingerprint']}


def resolve_approved_conversion(project: Path, *, snapshot_store_root: Path, snapshot_digest: str,
                                release_context: dict, requested_capabilities: frozenset[str],
                                purpose: str = 'artifact-conversion') -> ApprovedConversionContext:
    """Server-only inputs; no caller registry, Snapshot JSON or runtime override.

    release_context comes from server read_review_release(project) (or an
    authenticated model-release service); its identity is rechecked against disk.
    This function never uses Main sourceFingerprint as device approval identity.
    """
    try:
        require_sha256(snapshot_digest, 'snapshotDigest')
    except ValueError as exc:
        raise _block('INVALID_SNAPSHOT_DIGEST', exc) from exc
    try:
        project = Path(project).resolve(strict=True)
        root = checked_path(Path(snapshot_store_root))
        workspace = Path(os.environ.get('WORKSPACE_DIR', '/workspace')).resolve()
        resolved = root.resolve()
        if any(resolved == p or resolved.is_relative_to(p) or p.is_relative_to(resolved) for p in (project, workspace)):
            raise ValueError('SNAPSHOT_STORE_MUST_BE_OUTSIDE_WORKSPACE')
    except (ValueError, OSError, TypeError) as exc:
        raise _block('INVALID_SNAPSHOT_STORE_OR_PROJECT', exc) from exc
    try:
        expected = _identity(release_context)
        keys = dict(task_id=expected['taskId'], model_version_id=expected['modelVersionId'], snapshot_digest=snapshot_digest)
    except (KeyError, TypeError) as exc:
        raise _block('INVALID_RELEASE_CONTEXT', exc) from exc
    try:
        loaded = load_approved_snapshot_record(root, **keys)
        snapshot, record = loaded['snapshot'], loaded['approvalRecord']
        verify_snapshot(snapshot)
    except FileNotFoundError as exc:
        raise _block('APPROVED_SNAPSHOT_MISSING', exc) from exc
    except (ValueError, OSError, KeyError, TypeError) as exc:
        raise _block('APPROVED_SNAPSHOT_INVALID', exc) from exc
    try:
        current = read_review_release(project)
        actual = _identity(current)
    except (ValueError, OSError, KeyError, TypeError) as exc:
        raise _block('CURRENT_RELEASE_INVALID', exc) from exc
    if actual != expected:
        raise SnapshotResolutionBlocked('RELEASE_CONTEXT_STALE')
    if actual != snapshot['modelIdentity']:
        raise SnapshotResolutionBlocked('MODEL_IDENTITY_MISMATCH')
    try:
        revalidate_snapshot_review(project, snapshot)
    except (ValueError, RuntimeError, OSError, KeyError, TypeError) as exc:
        raise _block('SNAPSHOT_REVALIDATION_FAILED', exc) from exc
    requirements = snapshot['contracts']['runtimeRequirements']
    if record['targetRuntimeRequirements'] != requirements:
        raise SnapshotResolutionBlocked('RUNTIME_REQUIREMENTS_MISMATCH')
    if purpose == 'local-verification':
        raise SnapshotResolutionBlocked('LOCAL_VERIFICATION_USES_VERIFY_LOCAL')
    if purpose in ('android-inference', 'android-training'):
        raise SnapshotResolutionBlocked('DEVICE_EXECUTION_NOT_APPROVED')
    if purpose != 'artifact-conversion':
        raise SnapshotResolutionBlocked('UNSUPPORTED_RESOLUTION_PURPOSE')
    if (not isinstance(requested_capabilities, frozenset) or not requested_capabilities
            or not requested_capabilities.issubset(CAPABILITIES)):
        raise SnapshotResolutionBlocked('INVALID_REQUESTED_CAPABILITIES')
    required = frozenset(requirements['requiredCapabilities'])
    if not required.issubset(CAPABILITIES):
        raise SnapshotResolutionBlocked('UNSUPPORTED_RUNTIME_REQUIREMENTS')
    if not requested_capabilities.issubset(required):
        raise SnapshotResolutionBlocked('REQUESTED_CAPABILITIES_NOT_APPROVED')
    target = requirements.get('target')
    if (requirements.get('targetSelection') != 'selected' or not isinstance(target, dict)
            or set(target) != {'id', 'version'} or not all(isinstance(v, str) and v.strip() for v in target.values())):
        raise SnapshotResolutionBlocked('RUNTIME_TARGET_REQUIRED')
    from .device_conversion_orchestrator import trusted_registry
    registry = trusted_registry()
    try:
        runtime = registry.runtime_target(target['id'], target['version'])
    except ValueError as exc:
        raise _block('RUNTIME_TARGET_UNTRUSTED', exc) from exc
    if not required.issubset(runtime.capabilities):
        raise SnapshotResolutionBlocked('RUNTIME_CAPABILITIES_INSUFFICIENT')
    if not callable(runtime.verify_capabilities):
        raise SnapshotResolutionBlocked('RUNTIME_CAPABILITY_EVIDENCE_MISSING')
    try:
        from .device_conversion_registry import RuntimeCapabilityEvidence
        evidence = runtime.verify_capabilities()
        if (not isinstance(evidence, RuntimeCapabilityEvidence) or evidence.scope != 'artifact-compatibility'
                or evidence.target_id != runtime.target_id or evidence.target_version != runtime.version
                or not isinstance(evidence.capabilities, frozenset) or not evidence.capabilities.issubset(runtime.capabilities)
                or not isinstance(evidence.artifact_protocols, frozenset)
                or not all(isinstance(p, str) and p.strip() for p in evidence.artifact_protocols)):
            raise ValueError('INVALID_TRUSTED_RUNTIME_EVIDENCE')
        require_sha256(evidence.evidence_digest, 'runtimeCapabilityEvidenceDigest')
    except (ValueError, RuntimeError, OSError, TypeError, KeyError) as exc:
        raise _block('RUNTIME_CAPABILITY_EVIDENCE_INVALID', exc) from exc
    if not required.issubset(evidence.capabilities):
        raise SnapshotResolutionBlocked('RUNTIME_CAPABILITY_EVIDENCE_INSUFFICIENT')
    try:
        manifest = current['modelManifest']
        provider = registry.select(framework=manifest['framework'], architecture_id=manifest['architecture'],
                                   model_manifest=manifest,
                                   required_capabilities={'local-inference', 'explicit-parameter-inputs'})
    except ValueError as exc:
        raise _block('CONVERSION_PROVIDER_UNAVAILABLE', exc) from exc
    identity = {'id': provider.provider_id, 'version': provider.version}
    if identity != snapshot['executionEvidence']['provider']:
        raise SnapshotResolutionBlocked('CONVERSION_PROVIDER_CHANGED')
    if not required.issubset(provider.capabilities):
        raise SnapshotResolutionBlocked('CONVERSION_PROVIDER_CAPABILITIES_INSUFFICIENT')
    try:
        revalidate_snapshot_review(project, snapshot)
        if load_approved_snapshot_record(root, **keys) != loaded or _identity(read_review_release(project)) != actual:
            raise ValueError('CONTEXT_CHANGED_DURING_RESOLUTION')
    except (ValueError, RuntimeError, OSError, KeyError, TypeError) as exc:
        raise _block('APPROVAL_OR_RELEASE_CHANGED_DURING_RESOLUTION', exc) from exc
    return ApprovedConversionContext(project=project, snapshot=snapshot, record=record, provider=identity,
            runtime_target={'id': runtime.target_id, 'version': runtime.version, 'capabilities': sorted(evidence.capabilities),
                            'capabilityEvidenceDigest': evidence.evidence_digest, 'evidenceScope': evidence.scope,
                            'artifactProtocols': sorted(evidence.artifact_protocols)},
            requested_capabilities=requested_capabilities, _seal=_CONTEXT_SEAL)
