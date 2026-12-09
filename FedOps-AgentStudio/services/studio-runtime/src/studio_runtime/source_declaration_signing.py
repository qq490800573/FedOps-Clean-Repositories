"""Trusted declaration input and local production signer client."""
import json
import os
import re
import socket
import stat
import tempfile
from datetime import UTC, datetime
from pathlib import Path

from .android_source import canonical_bytes, digest

MAX_BYTES = 131072


def _secure_file(path, *, private):
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    with os.fdopen(fd, 'rb') as stream:
        meta = os.fstat(stream.fileno())
        mask = 0o077 if private else 0o022
        if not stat.S_ISREG(meta.st_mode) or meta.st_uid not in (0, os.getuid()) or meta.st_mode & mask:
            raise ValueError('SOURCE_SIGNING_FILE_UNTRUSTED')
        value = stream.read(MAX_BYTES + 1)
    if len(value) > MAX_BYTES:
        raise ValueError('SOURCE_SIGNING_FILE_TOO_LARGE')
    return value


def trusted_public_key():
    path = os.environ.get('FEDOPS_SOURCE_DECLARATION_TRUST_ANCHOR')
    if not path:
        return None
    if not Path(path).is_absolute():
        raise ValueError('SOURCE_SIGNING_TRUST_ANCHOR_INVALID')
    key = _secure_file(path, private=False).decode('ascii')
    if not key.startswith('-----BEGIN PUBLIC KEY-----\n') or len(key) > 1024:
        raise ValueError('SOURCE_SIGNING_TRUST_ANCHOR_INVALID')
    return key


def proposed_statement(source, inputs, reviewer, derived, contracts):
    from .authorized_source_declaration import apply_authorized_declaration, validate_authorized_statement

    configured = os.environ.get('FEDOPS_SOURCE_DECLARATION_CANDIDATE_DIR')
    socket_path = os.environ.get('FEDOPS_SOURCE_DECLARATION_SIGNER_SOCKET')
    if not configured or not socket_path or not trusted_public_key():
        return None
    root = Path(configured)
    identity = source['sourceIdentityDigest']
    if not root.is_absolute() or not re.fullmatch('[a-f0-9]{64}', identity):
        raise ValueError('SOURCE_SIGNING_CANDIDATE_INVALID')
    try:
        candidate = json.loads(_secure_file(root / (identity + '.json'), private=True))
    except FileNotFoundError:
        return None
    if set(candidate) != {'schemaVersion', 'identity', 'sourceFiles', 'declaration',
                         'declarationDigest', 'evaluationDigest', 'evidenceDigest', 'expiresAt', 'reviewer'}:
        raise ValueError('SOURCE_SIGNING_CANDIDATE_INVALID')
    if candidate['schemaVersion'] != '1.0.0' or datetime.fromisoformat(candidate['expiresAt']) <= datetime.now(UTC):
        raise ValueError('SOURCE_SIGNING_CANDIDATE_INVALID')
    if candidate['reviewer'] != reviewer:
        raise PermissionError('SOURCE_SIGNING_OWNER_MISMATCH')
    statement = candidate
    validate_authorized_statement(statement, inputs, source)
    apply_authorized_declaration(derived, contracts, {'statement': statement})
    return statement


def issue_declaration(source, statement, *, assertion=None, parent=None):
    """Persist a deterministic, independently verified envelope without replacement."""
    from .authorized_source_declaration import configured_declaration_verifier, configured_external_declaration

    body = canonical_bytes(statement)
    request = body if assertion is None else canonical_bytes(dict(
        operation='register-and-sign-v1', statement=statement, assertion=assertion, parent=parent))
    if len(request) > MAX_BYTES:
        raise ValueError('SOURCE_SIGNING_CANDIDATE_INVALID')
    root = Path(os.environ['FEDOPS_SOURCE_DECLARATION_AUTHORITY_DIR'])
    if not root.is_absolute() or not re.fullmatch('[a-f0-9]{64}', source['sourceIdentityDigest']):
        raise ValueError('SOURCE_SIGNING_AUTHORITY_INVALID')
    destination = root / (source['sourceIdentityDigest'] + '.json')
    existing = configured_external_declaration(source)
    if existing is None:
        with socket.socket(socket.AF_UNIX) as channel:
            channel.settimeout(5)
            channel.connect(os.environ['FEDOPS_SOURCE_DECLARATION_SIGNER_SOCKET'])
            channel.sendall(request)
            channel.shutdown(socket.SHUT_WR)
            with channel.makefile('rb') as stream:
                signature = stream.read(129).decode('ascii')
        if not re.fullmatch('[a-f0-9]{128}', signature):
            raise ValueError('SOURCE_SIGNING_REJECTED')
        envelope = dict(statement=statement, signature=signature)
        record = dict(schemaVersion='1.0.0', expiresAt=statement['expiresAt'], envelope=envelope,
                      publicKey=trusted_public_key())
        from .source_declaration_signing_service import verify_ed25519
        if not verify_ed25519(record['publicKey'], body, signature):
            raise ValueError('SOURCE_SIGNING_REJECTED')
        with tempfile.NamedTemporaryFile(dir=root) as pending:
            pending.write(canonical_bytes(record))
            pending.flush()
            os.fsync(pending.fileno())
            try:
                os.link(pending.name, destination)
            except FileExistsError:
                pass
            fd = os.open(root, os.O_RDONLY | os.O_DIRECTORY)
            try:
                os.fsync(fd)
            finally:
                os.close(fd)
        existing = configured_external_declaration(source)
    if (existing is None or digest(existing['statement']) != digest(statement)
            or not configured_declaration_verifier(source)(statement['reviewer'], body, existing['signature'])):
        raise ValueError('SOURCE_SIGNING_RECORD_CONFLICT')
    return existing
