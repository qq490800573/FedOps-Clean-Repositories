"""Verification for Platform proofs presented on the existing signer socket."""
import base64
import json
import re
from datetime import UTC, datetime

from .android_source import canonical_bytes, digest


def require(condition):
    if not condition:
        raise ValueError('SOURCE_REGISTRATION_REJECTED')


def authorize_registration(request, *, platform_key, declaration_key, verify, now=None):
    statement, proof, parent = (request[k] for k in ('statement', 'assertion', 'parent'))
    now = now or datetime.now(UTC)
    raw = base64.b64decode(proof['body'], validate=True)
    require(len(raw) <= 8192 and re.fullmatch('[0-9a-f]{128}', proof['signature']))
    require(verify(platform_key, raw, proof['signature']))
    claims = json.loads(raw)
    require(claims['issuer'] == 'fedops-platform' and claims['audience'] == 'fedops-isolated-source-signer'
            and claims['purpose'] == 'register-source-declaration-v1' and claims['ownerConfirmation'] is True)
    issued, expiry = claims['issuedAt'], claims['expiresAt']
    require(type(issued) is int and type(expiry) is int and issued <= now.timestamp() < expiry <= issued + 45)
    require(re.fullmatch('[a-f0-9-]{36}', claims['assertionId']))
    identity = statement['identity']
    require(set(identity) == {'taskId','releaseId','modelVersionId','sourceIdentityDigest'}
            and all(value == claims[k] for k, value in identity.items()))
    require(re.fullmatch('[0-9a-f]{64}', identity['sourceIdentityDigest'])
            and re.fullmatch('[0-9a-f]{64}', claims['converterDigest']))
    require(claims['owner'] == statement['reviewer'] and claims['candidateDigest'] == digest(statement)
            and claims['evidenceDigest'] == statement['evidenceDigest']
            and digest(statement['declaration']) == statement['declarationDigest'])
    require(re.fullmatch('[0-9a-f]{128}', parent['signature'])
            and verify(declaration_key, canonical_bytes(parent['statement']), parent['signature']))
    previous = parent['statement']
    require(previous['identity']['taskId'] == identity['taskId']
            and previous['identity']['sourceIdentityDigest'] != identity['sourceIdentityDigest'])
    require(all(statement[k] == previous[k] for k in (
        'schemaVersion','sourceFiles','declaration','declarationDigest','evaluationDigest','reviewer')))
    end = datetime.fromisoformat(statement['expiresAt'])
    require(now < end <= datetime.fromisoformat(previous['expiresAt']))
    require(statement['evidenceDigest'] == digest(dict(
        scope='frozen-source-public-data-contract-v1',sourceIdentity=identity['sourceIdentityDigest'],
        parentSignedDeclaration=digest(parent),dependencies=previous['sourceFiles'],
        declarationDigest=previous['declarationDigest'],evaluationDigest=previous['evaluationDigest'])))
    return claims
