"""Bind an operator-selected semantic certificate to verified conversion inputs."""

from contextlib import contextmanager
import hashlib
import json
import os
from pathlib import Path

from .android_source import digest
from .formal_training_profile import source_hashes
from .main_python_device_provider import contract_evidence_files
from .prepared_source_mapping import prepared_mapping_and_digest
from .source_declaration_signing import _secure_file
from .source_semantic_binding import binding_digest
from .trusted_data_evidence import SEMANTIC_SCOPE, sha256, verify_evidence


@contextmanager
def evidence_root():
    root = os.environ.get('FEDOPS_SEMANTIC_DATA_EVIDENCE_DIR')
    authority = os.environ.get('FEDOPS_SEMANTIC_DATA_AUTHORITY_DIR')
    if authority:
        from .public_trust_projection import current_generation
        if not root:
            raise ValueError('PUBLIC_TRUST_PROJECTION_INVALID')
        with current_generation(root, authority, int(os.environ['FEDOPS_SEMANTIC_DATA_AUTHORITY_UID'])) as generation:
            yield generation
    else:
        yield root


def configured_evidence_binding(source, root):
    if not root:
        return None
    root = Path(root)
    identity_digest = source['sourceIdentityDigest']
    if not root.is_absolute() or root.is_symlink() or not sha256(identity_digest):
        raise ValueError('DATA_EVIDENCE_AUTHORITY_INVALID')
    try:
        raw = _secure_file(root / 'bindings' / (identity_digest + '.json'), private=True)
    except FileNotFoundError:
        return None
    binding = json.loads(raw)
    keys = set(binding) - {'identity', 'dataset'}
    if keys == {'semanticJobId', 'authorization', 'imagePartition'}:
        keys -= {'imagePartition'}
    if keys == {'semanticJobId', 'authorization'}:
        keys -= {'authorization'}
    if (not {'identity', 'dataset'} <= set(binding) or keys not in ({'certificateId'}, {'semanticJobId'})
            or not sha256(binding[next(iter(keys))])):
        raise ValueError('DATA_EVIDENCE_BINDING_INVALID')
    identity = {key: source[key] for key in ('taskId', 'releaseId', 'modelVersionId', 'sourceIdentityDigest')}
    if binding['identity'] != identity:
        raise ValueError('DATA_EVIDENCE_SOURCE_MISMATCH')
    dataset = binding['dataset']
    if (not isinstance(dataset, dict) or set(dataset) != {'id', 'sha256'}
            or not isinstance(dataset['id'], str) or not dataset['id'].strip() or not sha256(dataset['sha256'])):
        raise ValueError('DATA_EVIDENCE_BINDING_INVALID')

    return root, binding


def request_configured_evidence(source, authorized):
    with evidence_root() as root:
        return _request_configured_evidence(source, authorized, root)


def _request_configured_evidence(source, authorized, root):
    configured = configured_evidence_binding(source, root)
    if configured is None or 'semanticJobId' not in configured[1]:
        return None
    root, binding = configured
    if authorized is None or authorized['statement']['identity'] != binding['identity']:
        raise ValueError('DATA_EVIDENCE_AUTHORIZED_DECLARATION_REQUIRED')
    authorization = binding.get('authorization')
    if 'authorization' in binding:
        authorization_digest = binding_digest(authorization, binding['identity'], binding['dataset'], authorized)
    path = os.environ.get('FEDOPS_SOURCE_DECLARATION_SIGNER_SOCKET')
    if not path or not Path(path).is_absolute():
        raise ValueError('DATA_EVIDENCE_SIGNER_UNAVAILABLE')
    from .semantic_signing_role import request_semantic_evidence
    envelope = request_semantic_evidence(path, binding['semanticJobId'])
    certificate = envelope['certificate']
    if (certificate.get('schemaVersion') != '2.0.0' or not sha256(certificate.get('evidenceId'))
            or certificate.get('registryBinding') != binding['identity']
            or certificate.get('dataset') != binding['dataset']
            or certificate.get('evidenceDigest') != (authorization['semanticEvidenceDigest']
                                                       if authorization is not None else authorized['statement']['evidenceDigest'])):
        raise ValueError('DATA_EVIDENCE_CERTIFICATE_MISMATCH')
    if authorization is not None:
        verify_evidence(
            envelope, policy_file=root / 'policy.json', public_key_file=root / 'authority.pub',
            revocation_file=root / 'revocations.json',
            expected=formal_expectations(binding, authorization, authorization_digest))
        if certificate['verifier'] != authorization['verifier']:
            raise ValueError('SOURCE_SEMANTIC_VERIFIER_MISMATCH')
    return envelope


def formal_expectations(binding, authorization, authorization_digest):
    return {
        'scope': SEMANTIC_SCOPE,
        'scopeBinding': {'taskId': binding['identity']['taskId']},
        'registryBinding': binding['identity'],
        'dataset': binding['dataset'],
        'semanticDataContractDigest': authorization['semanticDataContractDigest'],
        'frozenDependencies': authorization['frozenDependencies'],
        'evidenceDigest': authorization['semanticEvidenceDigest'],
        'semanticAuthorizationDigest': authorization_digest,
    }


def configured_prepared_source(source, authorized, declaration, *, inputs, publication_time=None):
    with evidence_root() as root:
        return _configured_prepared_source(source, authorized, declaration, inputs, root, publication_time)


def _configured_prepared_source(source, authorized, declaration, inputs, root, publication_time):
    configured = configured_evidence_binding(source, root)
    if configured is None:
        return None
    root, binding = configured
    if authorized is None:
        raise ValueError('DATA_EVIDENCE_AUTHORIZED_DECLARATION_REQUIRED')
    statement = authorized['statement']
    identity, dataset = binding['identity'], binding['dataset']
    if statement['identity'] != identity:
        raise ValueError('DATA_EVIDENCE_SOURCE_MISMATCH')

    data = declaration.get('data', {})
    training = declaration.get('training', {})
    evaluation = training.get('sourceEvaluation')
    if not isinstance(evaluation, dict) or not evaluation or 'rawSourceDeclaration' not in data:
        raise ValueError('DATA_EVIDENCE_FORMAL_CONTRACT_REQUIRED')
    mapping, semantic_digest = prepared_mapping_and_digest(declaration, statement, binding)
    try:
        if 'semanticJobId' in binding:
            raw_certificate = _secure_file(inputs.parent / 'semantic-evidence.json', private=True)
        else:
            raw_certificate = _secure_file(root / 'certificates' / (binding['certificateId'] + '.json'), private=True)
    except FileNotFoundError:
        raise ValueError('DATA_EVIDENCE_CERTIFICATE_MISSING') from None
    envelope = json.loads(raw_certificate)
    if 'semanticJobId' in binding and envelope['certificate'].get('schemaVersion') != '2.0.0':
        raise ValueError('DATA_EVIDENCE_CERTIFICATE_MISMATCH')
    frozen_dependencies = source_hashes(inputs, contract_evidence_files(inputs))
    if any(frozen_dependencies.get(name) != value for name, value in statement['sourceFiles'].items()):
        raise ValueError('DATA_EVIDENCE_SOURCE_MISMATCH')
    authorization = binding.get('authorization')
    formal = {}
    evidence_digest = statement['evidenceDigest']
    if 'authorization' in binding:
        authorization_digest = binding_digest(authorization, identity, dataset, authorized)
        manifest_bytes = (inputs.parent / 'published-release-manifest.json').read_bytes()
        if (hashlib.sha256(manifest_bytes).hexdigest() != source['sourceReleaseManifestSha256']
                or json.loads(manifest_bytes).get('sourceFingerprint') != authorization['sourceFingerprint']
                or frozen_dependencies != authorization['frozenDependencies']
                or semantic_digest != authorization['semanticDataContractDigest']):
            raise ValueError('SOURCE_SEMANTIC_FROZEN_SOURCE_MISMATCH')
        if envelope['certificate'].get('verifier') != authorization['verifier']:
            raise ValueError('SOURCE_SEMANTIC_VERIFIER_MISMATCH')
        formal['semanticAuthorizationDigest'] = authorization_digest
        evidence_digest = authorization['semanticEvidenceDigest']
    certificate = verify_evidence(
        envelope, policy_file=root / 'policy.json', public_key_file=root / 'authority.pub',
        revocation_file=root / 'revocations.json', publication_time=publication_time,
        expected={
            'scope': SEMANTIC_SCOPE,
            'scopeBinding': {'taskId': identity['taskId']},
            'registryBinding': identity,
            'dataset': dataset,
            'semanticDataContractDigest': semantic_digest,
            'frozenDependencies': frozen_dependencies,
            'evidenceDigest': evidence_digest,
            **formal,
        },
    )
    if 'certificateId' in binding and certificate['evidenceId'] != binding['certificateId']:
        raise ValueError('DATA_EVIDENCE_IDENTITY_MISMATCH')
    return {
        'source': identity,
        'sourceAuthorizationDigest': digest(authorized),
        **formal,
        'semanticDataContractDigest': semantic_digest,
        'semanticCertificateId': certificate['evidenceId'],
        'semanticCertificateExpiresAt': certificate['expiresAt'],
        'preparedMapping': {key: value for key, value in mapping.items() if key != 'status'},
        'executionAuthorized': False,
    }
