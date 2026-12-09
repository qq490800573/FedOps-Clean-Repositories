"""Verify a Source-bound declaration before calling the existing converter."""

import hashlib
import json

from .android_source import canonical_bytes, digest
from .main_python_device_provider import validate_raw_mapping


def read_authorized_declaration(path, inputs, source, verify):
    if not callable(verify):
        raise ValueError('EXTERNAL_DECLARATION_UNAUTHORIZED')
    if not path.is_file() or path.is_symlink() or path.stat().st_size > 131072:
        raise ValueError('EXTERNAL_DECLARATION_INVALID')
    def unique(items):
        result = dict(items)
        if len(result) != len(items):
            raise ValueError('EXTERNAL_DECLARATION_INVALID')
        return result
    envelope = json.loads(path.read_bytes(), object_pairs_hook=unique)
    if not isinstance(envelope, dict) or set(envelope) != {'statement', 'signature'}:
        raise ValueError('EXTERNAL_DECLARATION_INVALID')
    statement = envelope['statement']
    fields = {'schemaVersion', 'identity', 'sourceFiles', 'declaration', 'declarationDigest',
              'evaluationDigest', 'reviewer', 'evidenceDigest'}
    if (not isinstance(statement, dict) or set(statement) not in (fields, fields | {'expiresAt'})
            or statement['schemaVersion'] != '1.0.0'):
        raise ValueError('EXTERNAL_DECLARATION_INVALID')
    if not verify(statement['reviewer'], canonical_bytes(statement), envelope['signature']):
        raise ValueError('EXTERNAL_DECLARATION_UNAUTHORIZED')
    validate_authorized_statement(statement, inputs, source)
    return envelope


def validate_authorized_statement(statement, inputs, source):
    identity = {key: source[key] for key in ('taskId', 'releaseId', 'modelVersionId', 'sourceIdentityDigest')}
    files = ('federated_task/local_training/data_preparation.py',
             'federated_task/local_training/training.py', 'federated_task/conf/config.yaml')
    observed = {name: hashlib.sha256((inputs / name).read_bytes()).hexdigest() for name in files}
    if statement['identity'] != identity or statement['sourceFiles'] != observed:
        raise ValueError('EXTERNAL_DECLARATION_SOURCE_MISMATCH')
    if digest(statement['declaration']) != statement['declarationDigest']:
        raise ValueError('EXTERNAL_DECLARATION_DIGEST_MISMATCH')
    for key in ('evidenceDigest', 'evaluationDigest'):
        value = statement[key]
        if not isinstance(value, str) or len(value) != 64 or any(c not in '0123456789abcdef' for c in value):
            raise ValueError('EXTERNAL_DECLARATION_INVALID')


def apply_authorized_declaration(derived, contracts, envelope):
    statement = envelope['statement']
    existing = derived['data'].get('rawSourceDeclaration')
    if existing is not None and existing.get('declarationDigest') != statement['declarationDigest']:
        raise ValueError('EXTERNAL_DECLARATION_CONFLICT')
    evaluation = derived['training'].get('sourceEvaluation')
    if evaluation is None or digest(evaluation) != statement['evaluationDigest']:
        raise ValueError('EXTERNAL_DECLARATION_EVALUATION_MISMATCH')
    value = validate_raw_mapping(statement['declaration'], contracts['data']['descriptor'])
    if digest(value) != statement['declarationDigest']:
        raise ValueError('EXTERNAL_DECLARATION_DIGEST_MISMATCH')
    authorized = {
        'sourceDataContractSha256': derived['data']['sourceDataContractSha256'],
        'declaration': value,
        'declarationDigest': statement['declarationDigest'],
        'status': 'PARITY_UNVERIFIED',
    }
    if existing is not None and existing != authorized:
        raise ValueError('EXTERNAL_DECLARATION_CONFLICT')
    derived['data']['rawSourceDeclaration'] = authorized


def _configured_authorization(source, *, publication_time=None):
    """Read the operator-maintained authorization record. No request controls this path."""
    import os
    import stat
    import re
    from datetime import datetime, timezone
    from pathlib import Path

    root = os.environ.get('FEDOPS_SOURCE_DECLARATION_AUTHORITY_DIR')
    if not root:
        return None
    root = Path(root)
    if not root.is_absolute() or root.is_symlink():
        raise ValueError('EXTERNAL_DECLARATION_AUTHORITY_INVALID')
    root_stat = root.stat()
    if not stat.S_ISDIR(root_stat.st_mode) or root_stat.st_uid != os.getuid() or root_stat.st_mode & 0o077:
        raise ValueError('EXTERNAL_DECLARATION_AUTHORITY_INVALID')
    identity = source['sourceIdentityDigest']
    if not isinstance(identity, str) or not re.fullmatch('[a-f0-9]{64}', identity):
        raise ValueError('EXTERNAL_DECLARATION_AUTHORITY_INVALID')
    path = root / (identity + '.json')
    try:
        fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    except FileNotFoundError:
        return None
    with os.fdopen(fd, 'rb') as stream:
        meta = os.fstat(stream.fileno())
        if not stat.S_ISREG(meta.st_mode) or meta.st_uid != os.getuid() or meta.st_mode & 0o077 or meta.st_size > 262144:
            raise ValueError('EXTERNAL_DECLARATION_AUTHORITY_INVALID')
        raw = stream.read(262145)
    record = json.loads(raw)
    if set(record) != {'schemaVersion', 'expiresAt', 'envelope', 'publicKey'} or record['schemaVersion'] != '1.0.0':
        raise ValueError('EXTERNAL_DECLARATION_AUTHORITY_INVALID')
    now = datetime.now(timezone.utc)
    if publication_time is not None and (publication_time.tzinfo is None or publication_time > now):
        raise ValueError('REGISTRY_PUBLICATION_TIME_INVALID')
    checked_at = publication_time if publication_time is not None else now
    if (record['envelope']['statement'].get('expiresAt') != record['expiresAt']
            or datetime.fromisoformat(record['expiresAt']) <= checked_at):
        raise ValueError('EXTERNAL_DECLARATION_UNAUTHORIZED')
    return record


def configured_external_declaration(source):
    record = _configured_authorization(source)
    return None if record is None else record['envelope']


def configured_declaration_verifier(source, *, publication_time=None):
    def verify(reviewer, statement, signature):
        import hmac
        import re
        import subprocess
        import tempfile
        from pathlib import Path

        record = _configured_authorization(source, publication_time=publication_time)
        if record is None:
            return False
        envelope = record['envelope']
        if (reviewer != envelope['statement']['reviewer']
                or not isinstance(signature, str) or not re.fullmatch('[a-f0-9]{128}', signature)
                or not hmac.compare_digest(signature, envelope['signature'])
                or not hmac.compare_digest(statement, canonical_bytes(envelope['statement']))):
            return False
        from .source_declaration_signing import trusted_public_key
        key = trusted_public_key()
        if key is None or not hmac.compare_digest(key, record['publicKey']):
            return False
        with tempfile.TemporaryDirectory(prefix='fedops-declaration-') as directory:
            root = Path(directory)
            (root/'key.pem').write_text(key, encoding='ascii')
            (root/'message').write_bytes(statement)
            (root/'signature').write_bytes(bytes.fromhex(signature))
            result = subprocess.run(
                ['/usr/bin/openssl', 'pkeyutl', '-verify', '-rawin', '-pubin',
                 '-inkey', str(root/'key.pem'), '-in', str(root/'message'),
                 '-sigfile', str(root/'signature')], capture_output=True, timeout=5)
            return result.returncode == 0
    return verify
