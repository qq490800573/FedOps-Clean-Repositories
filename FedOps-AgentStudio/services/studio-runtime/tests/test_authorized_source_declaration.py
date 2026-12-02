import hashlib
import hmac
import json

import pytest

from studio_runtime.android_source import canonical_bytes, digest
from studio_runtime.authorized_source_declaration import apply_authorized_declaration, read_authorized_declaration


def test_declaration_authority_and_scope(tmp_path):
    paths = ('federated_task/local_training/data_preparation.py',
             'federated_task/local_training/training.py', 'federated_task/conf/config.yaml')
    for name in paths:
        item = tmp_path / name
        item.parent.mkdir(parents=True, exist_ok=True)
        item.write_bytes(name.encode())
    source = {key: key for key in ('taskId', 'releaseId', 'modelVersionId', 'sourceIdentityDigest')}
    statement = dict(schemaVersion='1.0.0', identity=dict(source), reviewer='reviewer',
                     sourceFiles={key: hashlib.sha256(key.encode()).hexdigest() for key in paths},
                     declaration={}, declarationDigest=digest({}), evidenceDigest='a'*64, evaluationDigest='b'*64)
    path = tmp_path/'authorized-declaration.json'

    def sign(body):
        return hmac.new(b'fixture-key', body, hashlib.sha256).hexdigest()

    def verify(reviewer, body, signature):
        return reviewer == 'reviewer' and hmac.compare_digest(sign(body), signature)

    def write(signature=None):
        path.write_text(json.dumps({'statement': statement, 'signature': signature or sign(canonical_bytes(statement))}))

    write()
    accepted = read_authorized_declaration(path, tmp_path, source, verify)
    assert accepted['statement']['identity'] == source
    with pytest.raises(ValueError, match='CONFLICT'):
        apply_authorized_declaration({'data': {'rawSourceDeclaration': {}}}, {}, accepted)
    with pytest.raises(ValueError, match='EVALUATION_MISMATCH'):
        apply_authorized_declaration({'data': {}, 'training': {'sourceEvaluation': {}}}, {}, accepted)
    with pytest.raises(ValueError, match='UNAUTHORIZED'):
        read_authorized_declaration(path, tmp_path, source, None)
    write('forged')
    with pytest.raises(ValueError, match='UNAUTHORIZED'):
        read_authorized_declaration(path, tmp_path, source, verify)
    write()
    with pytest.raises(ValueError, match='SOURCE_MISMATCH'):
        read_authorized_declaration(path, tmp_path, {**source, 'releaseId': 'other'}, verify)
    statement['declaration'] = {'changed': True}
    write()
    with pytest.raises(ValueError, match='DIGEST_MISMATCH'):
        read_authorized_declaration(path, tmp_path, source, verify)
