"""Derive an unsigned proposal from a verified, public Source declaration.

This function is read-only. Its caller must resolve the current Owner and
Published Release through Platform before requesting candidate registration.
"""

from datetime import UTC, datetime

from .android_source import digest
from .authorized_source_declaration import (
    apply_authorized_declaration,
    read_authorized_declaration,
    validate_authorized_statement,
)


def derive_public_candidate(*, current_source, current_inputs, owner, previous_source,
                            previous_inputs, previous_envelope_path, verify_previous,
                            derived, contracts, now=None):
    """Rebind an unchanged public contract, leaving historical authorization intact."""
    now = now or datetime.now(UTC)
    previous = read_authorized_declaration(previous_envelope_path, previous_inputs,
                                           previous_source, verify_previous)
    parent = previous['statement']
    if (owner != parent['reviewer'] or current_source['taskId'] != previous_source['taskId']
            or current_source['serverId'] != previous_source['serverId']):
        raise PermissionError('PUBLIC_DECLARATION_SCOPE_MISMATCH')
    if current_source['sourceIdentityDigest'] == previous_source['sourceIdentityDigest']:
        raise ValueError('PUBLIC_DECLARATION_ALREADY_BOUND')
    valid_until = datetime.fromisoformat(parent['expiresAt'])
    if valid_until <= now:
        raise ValueError('PUBLIC_DECLARATION_EXPIRED')
    identity = {k: current_source[k] for k in ('taskId', 'releaseId', 'modelVersionId', 'sourceIdentityDigest')}
    evidence = {
        'scope': 'frozen-source-public-data-contract-v1',
        'sourceIdentity': identity['sourceIdentityDigest'],
        'parentSignedDeclaration': digest(previous),
        'dependencies': parent['sourceFiles'],
        'declarationDigest': parent['declarationDigest'],
        'evaluationDigest': parent['evaluationDigest'],
    }
    statement = {**parent, 'identity': identity, 'evidenceDigest': digest(evidence),
                 'expiresAt': valid_until.isoformat()}
    validate_authorized_statement(statement, current_inputs, current_source)
    apply_authorized_declaration(derived, contracts, {'statement': statement})
    return statement
