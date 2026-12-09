"""Independently trusted data evidence. This module grants no Release or runtime rights."""
from datetime import UTC, datetime, timedelta
import json
import re

from .semantic_signing_role import REGISTRY_FIELDS, spki_sha256

from .android_source import canonical_bytes, digest
from .source_declaration_signing import _secure_file
from .source_declaration_signing_service import verify_ed25519


PURPOSE = 'fedops.data-evidence.v1'
SEMANTIC_SCOPE = 'semantic-data-contract'
SNAPSHOT_SCOPE = 'device-snapshot-numerical-parity'


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def sha256(value):
    return isinstance(value, str) and re.fullmatch(r'[a-f0-9]{64}', value) is not None


def utc(value):
    require(isinstance(value, str), 'DATA_EVIDENCE_TIME_INVALID')
    result = datetime.fromisoformat(value)
    require(result.utcoffset() == timedelta(0), 'DATA_EVIDENCE_TIME_INVALID')
    return result


def semantic_data_digest(*, declaration, descriptor, preprocessing, partition, training, evaluation):
    """Release, Owner and installation identity are intentionally excluded."""
    return digest(dict(declaration=declaration, descriptor=descriptor, preprocessing=preprocessing,
                       partition=partition, training=training, evaluation=evaluation))


def select_semantic_anchor(policy, legacy_public_key_file, issuer_id, key_id):
    require(isinstance(issuer_id, str) and re.fullmatch('[a-zA-Z0-9._-]{1,128}', issuer_id)
            and sha256(key_id), 'DATA_EVIDENCE_ISSUER_UNKNOWN')
    entry = policy.get('semanticIssuers', {}).get(issuer_id)
    require(isinstance(entry, dict) and entry.get('keyId') == key_id
            and entry.get('scopes') == [SEMANTIC_SCOPE]
            and isinstance(entry.get('verifierIds'), list), 'DATA_EVIDENCE_ISSUER_UNKNOWN')
    path = legacy_public_key_file.parent / 'semantic-anchors' / (key_id + '.pub')
    key = _secure_file(path, private=False).decode('ascii')
    require(digest(key) == entry.get('keyDigest') and digest(key) != policy.get('keyDigest')
            and spki_sha256(path) == key_id,
            'DATA_EVIDENCE_TRUST_INVALID')
    return key, path


def validate_registry_binding(binding, task):
    require(isinstance(binding, dict) and set(binding) == REGISTRY_FIELDS
            and all(isinstance(v, str) and v for v in binding.values())
            and binding['taskId'] == task and sha256(binding['sourceIdentityDigest']),
            'DATA_EVIDENCE_REGISTRY_BINDING_MISMATCH')


def verify_evidence(envelope, *, policy_file, public_key_file, revocation_file, expected, now=None, publication_time=None):
    """Verify only the exact evidence scope requested, against deployment-owned trust."""
    now = now or datetime.now(UTC)
    policy = json.loads(_secure_file(policy_file, private=False))
    revocations = json.loads(_secure_file(revocation_file, private=False))
    key = _secure_file(public_key_file, private=False).decode('ascii')
    require(policy.get('schemaVersion') == '1.0.0' and policy.get('keyDigest') == digest(key)
            and isinstance(policy.get('verifiers'), dict), 'DATA_EVIDENCE_TRUST_INVALID')
    require(revocations.get('schemaVersion') == '1.0.0' and isinstance(revocations.get('revoked'), list)
            and all(sha256(x) for x in revocations['revoked'])
            and utc(revocations['validUntil']) > now, 'DATA_EVIDENCE_REVOCATION_UNAVAILABLE')
    require(isinstance(envelope, dict) and set(envelope) == {'certificate', 'signature'},
            'DATA_EVIDENCE_INVALID')
    certificate = envelope['certificate']
    fields = {'schemaVersion', 'purpose', 'evidenceId', 'semanticDataContractDigest', 'frozenDependencies',
              'dataset', 'verifier', 'scope', 'scopeBinding', 'result', 'evidenceDigest', 'issuedAt', 'expiresAt'}
    require(isinstance(certificate, dict), 'DATA_EVIDENCE_INVALID')
    version = certificate.get('schemaVersion')
    additive = version == '2.0.0'
    if 'semanticAuthorizationDigest' in certificate or 'semanticAuthorizationDigest' in expected:
        require(additive and sha256(expected.get('semanticAuthorizationDigest'))
                and certificate.get('semanticAuthorizationDigest') == expected['semanticAuthorizationDigest'],
                'DATA_EVIDENCE_AUTHORIZATION_BINDING_MISMATCH')
        fields.add('semanticAuthorizationDigest')
    require(version in ('1.0.0', '2.0.0')
            and set(certificate) == (fields | {'issuerId', 'keyId', 'registryBinding'} if additive else fields)
            and certificate['purpose'] == PURPOSE and certificate['result'] == 'PASS', 'DATA_EVIDENCE_INVALID')
    if additive:
        require(certificate['scope'] == SEMANTIC_SCOPE, 'DATA_EVIDENCE_SCOPE_MISMATCH')
        key, _ = select_semantic_anchor(policy, public_key_file, certificate['issuerId'], certificate['keyId'])
    statement = {k: v for k, v in certificate.items() if k != 'evidenceId'}
    require(digest(statement) == certificate['evidenceId'], 'DATA_EVIDENCE_IDENTITY_MISMATCH')
    verifier = certificate['verifier']
    require(isinstance(verifier, dict) and set(verifier) == {'id', 'version', 'codeDigest'}
            and sha256(verifier['codeDigest']) and isinstance(verifier['id'], str), 'DATA_EVIDENCE_VERIFIER_INVALID')
    trusted = policy['verifiers'].get(verifier['id'])
    require(isinstance(trusted, dict) and trusted.get('version') == verifier['version']
            and trusted.get('codeDigest') == verifier['codeDigest']
            and certificate['scope'] in trusted.get('scopes', []), 'DATA_EVIDENCE_VERIFIER_UNTRUSTED')
    require(certificate['scope'] in (SEMANTIC_SCOPE, SNAPSHOT_SCOPE), 'DATA_EVIDENCE_SCOPE_MISMATCH')
    scope = certificate['scopeBinding']
    scope_fields = {'taskId'} if certificate['scope'] == SEMANTIC_SCOPE else {
        'taskId', 'releaseId', 'artifactSetId', 'installationManifestSha256', 'snapshotSha256'}
    require(isinstance(scope, dict) and set(scope) == scope_fields
            and all(isinstance(v, str) and v for v in scope.values()), 'DATA_EVIDENCE_SCOPE_MISMATCH')
    if additive:
        registry = certificate['registryBinding']
        validate_registry_binding(registry, scope['taskId'])
        require(expected.get('registryBinding') == registry, 'DATA_EVIDENCE_REGISTRY_BINDING_MISMATCH')
        require(verifier['id'] in policy['semanticIssuers'][certificate['issuerId']]['verifierIds'],
                'DATA_EVIDENCE_VERIFIER_UNTRUSTED')
        revoked_keys = revocations.get('revokedKeyIds', [])
        require(isinstance(revoked_keys, list) and all(sha256(key_id) for key_id in revoked_keys),
                'DATA_EVIDENCE_REVOCATION_UNAVAILABLE')
        require(certificate['keyId'] not in revoked_keys, 'DATA_EVIDENCE_REVOKED')
    if certificate['scope'] == SNAPSHOT_SCOPE:
        require(all(sha256(scope[k]) for k in ('installationManifestSha256', 'snapshotSha256')),
                'DATA_EVIDENCE_SCOPE_MISMATCH')
    dependencies = certificate['frozenDependencies']
    require(isinstance(dependencies, dict) and dependencies and all(
        isinstance(path, str) and path and not path.startswith('/') and '..' not in path.split('/')
        and '\\' not in path and sha256(value) for path, value in dependencies.items()), 'DATA_EVIDENCE_DEPENDENCIES_INVALID')
    if certificate['scope'] == SEMANTIC_SCOPE:
        require(dependencies in trusted.get('dependencyProfiles', []),
                'DATA_EVIDENCE_DEPENDENCY_PROFILE_UNAPPROVED')
    dataset = certificate['dataset']
    require(isinstance(dataset, dict) and set(dataset) == {'id', 'sha256'} and isinstance(dataset['id'], str)
            and dataset['id'] and sha256(dataset['sha256']), 'DATA_EVIDENCE_DATASET_INVALID')
    require(sha256(certificate['semanticDataContractDigest']) and sha256(certificate['evidenceDigest']),
            'DATA_EVIDENCE_DIGEST_INVALID')
    for field in ('semanticDataContractDigest', 'frozenDependencies', 'dataset', 'scope', 'scopeBinding', 'evidenceDigest'):
        require(field in expected and expected[field] == certificate[field], 'DATA_EVIDENCE_SCOPE_MISMATCH')
    issued, expires = utc(certificate['issuedAt']), utc(certificate['expiresAt'])
    max_age = trusted.get('maxAgeSeconds')
    if publication_time is not None:
        require(certificate['scope'] == SEMANTIC_SCOPE and publication_time <= now,
                'DATA_EVIDENCE_PUBLICATION_TIME_INVALID')
    validity_time = publication_time if publication_time is not None else now
    require(type(max_age) is int and max_age > 0 and (not additive or max_age <= 900)
            and issued <= validity_time < expires
            and expires - issued <= timedelta(seconds=max_age), 'DATA_EVIDENCE_EXPIRED')
    require(certificate['evidenceId'] not in revocations['revoked'], 'DATA_EVIDENCE_REVOKED')
    signature = envelope['signature']
    require(isinstance(signature, str) and re.fullmatch(r'[a-f0-9]{128}', signature)
            and verify_ed25519(key, canonical_bytes(certificate), signature), 'DATA_EVIDENCE_SIGNATURE_INVALID')
    return certificate


def issue_evidence(*, verifier_id, verifier_file, input_bytes, private_key_file, policy_file,
                   public_key_file, revocation_file, expected, certificate_directory=None, now=None,
                   semantic_identity=None, verifier_runner=None, authorization_expires_at=None):
    """Operator-only issuance. Execute the pinned verifier; never accept a supplied PASS."""
    import hashlib
    import subprocess
    import sys
    import tempfile
    from pathlib import Path

    now = now or datetime.now(UTC)
    policy = json.loads(_secure_file(policy_file, private=False))
    trusted = policy.get('verifiers', {}).get(verifier_id, {})
    if semantic_identity is not None:
        require(verifier_runner is not None and expected.get('scope') == SEMANTIC_SCOPE
                and authorization_expires_at is not None and now < authorization_expires_at,
                'DATA_EVIDENCE_ROLE_SCOPE_INVALID')
        validate_registry_binding(semantic_identity['registryBinding'], expected['scopeBinding']['taskId'])
        select_semantic_anchor(policy, public_key_file, semantic_identity['issuerId'], semantic_identity['keyId'])
        require(verifier_id in policy['semanticIssuers'][semantic_identity['issuerId']]['verifierIds']
                and type(trusted.get('maxAgeSeconds')) is int and 0 < trusted['maxAgeSeconds'] <= 900,
                'DATA_EVIDENCE_VERIFIER_UNTRUSTED')
    source = _secure_file(verifier_file, private=False)
    require(hashlib.sha256(source).hexdigest() == trusted.get('codeDigest')
            and expected.get('scope') in trusted.get('scopes', []), 'DATA_EVIDENCE_VERIFIER_UNTRUSTED')
    require(isinstance(input_bytes, bytes) and len(input_bytes) <= 64 * 1024 * 1024,
            'DATA_EVIDENCE_INPUT_INVALID')
    if expected['scope'] == SEMANTIC_SCOPE:
        # A reviewed verifier can run frozen model code only for independently
        # approved dependency sets. Bind the subprocess input to that same set.
        profiles = trusted.get('dependencyProfiles', [])
        payload = json.loads(input_bytes)
        require(expected.get('frozenDependencies') in profiles
                and payload.get('frozenDependencies') == expected['frozenDependencies'],
                'DATA_EVIDENCE_DEPENDENCY_PROFILE_UNAPPROVED')
    _secure_file(private_key_file, private=True)
    with tempfile.TemporaryDirectory() as folder:
        directory = Path(folder)
        program = directory / 'verifier.py'
        program.write_bytes(source)
        if verifier_runner is None:
            verified = subprocess.run([sys.executable, '-I', '-B', str(program)], input=input_bytes,
                                      cwd=folder, env={}, capture_output=True, timeout=60, check=True)
            receipt = json.loads(verified.stdout)
        else:
            receipt = verifier_runner(program, input_bytes)
        require(receipt == {**expected, 'result': 'PASS'}, 'DATA_EVIDENCE_VERIFICATION_FAILED')
        expires = now + timedelta(seconds=trusted['maxAgeSeconds'])
        if semantic_identity is not None:
            expires = min(expires, authorization_expires_at)
            require(datetime.now(UTC) < expires, 'DATA_EVIDENCE_EXPIRED')
        statement = dict(**receipt, schemaVersion='1.0.0', purpose=PURPOSE, issuedAt=now.isoformat(),
                         expiresAt=expires.isoformat(),
                         verifier=dict(id=verifier_id, version=trusted['version'], codeDigest=trusted['codeDigest']))
        if semantic_identity is not None:
            statement.update(semantic_identity, schemaVersion='2.0.0')
        certificate = {**statement, 'evidenceId': digest(statement)}
        message = directory / 'statement'
        message.write_bytes(canonical_bytes(certificate))
        signature = subprocess.run(['/usr/bin/openssl', 'pkeyutl', '-sign', '-rawin',
                                    '-inkey', str(private_key_file), '-in', str(message)],
                                   capture_output=True, timeout=5, check=True).stdout.hex()
    envelope = dict(certificate=certificate, signature=signature)
    verification_expected = (expected if semantic_identity is None else
                             {**expected, **{k: semantic_identity[k] for k in ('registryBinding', 'semanticAuthorizationDigest')
                                             if k in semantic_identity}})
    verify_evidence(envelope, policy_file=policy_file, public_key_file=public_key_file,
                    revocation_file=revocation_file, expected=verification_expected,
                    now=datetime.now(UTC) if semantic_identity is not None else now)
    if certificate_directory is not None:
        persist_certificate(certificate_directory, envelope)
    return envelope


def persist_certificate(directory, envelope):
    import os
    import stat
    import tempfile
    from pathlib import Path

    root = Path(directory)
    mode = root.lstat()
    require(root.is_absolute() and stat.S_ISDIR(mode.st_mode)
            and mode.st_uid == os.getuid() and not mode.st_mode & 0o077,
            'DATA_EVIDENCE_STORE_UNTRUSTED')
    certificate_id = envelope['certificate']['evidenceId']
    require(sha256(certificate_id), 'DATA_EVIDENCE_IDENTITY_MISMATCH')
    target = root / (certificate_id + '.json')
    payload = canonical_bytes(envelope)
    with tempfile.NamedTemporaryFile(dir=root) as pending:
        pending.write(payload)
        pending.flush()
        os.fsync(pending.fileno())
        try:
            os.link(pending.name, target)
        except FileExistsError:
            require(_secure_file(target, private=True) == payload, 'DATA_EVIDENCE_RECORD_CONFLICT')
        fd = os.open(root, os.O_RDONLY | os.O_DIRECTORY)
        try:
            os.fsync(fd)
        finally:
            os.close(fd)
