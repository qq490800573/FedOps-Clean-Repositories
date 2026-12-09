#!/bin/sh
# Run as the actual Studio or signer process UID against its mounted public evidence store.
set -eu
test "$#" -eq 1
python -B - "$1" <<'PY'
import json
import sys
from pathlib import Path

from studio_runtime.source_declaration_signing import _secure_file
from studio_runtime.trusted_data_evidence import SNAPSHOT_SCOPE, verify_evidence

store = Path(sys.argv[1])
policy = store / 'policy.json'
public = store / 'authority.pub'
revocation = store / 'revocations.json'
legacy = 0
for path in (store / 'certificates').glob('*.json'):
    envelope = json.loads(_secure_file(path, private=False))
    certificate = envelope.get('certificate', {})
    if certificate.get('scope') != SNAPSHOT_SCOPE:
        continue
    expected = {key: certificate[key] for key in (
        'semanticDataContractDigest', 'frozenDependencies', 'dataset', 'scope', 'scopeBinding', 'evidenceDigest')}
    verify_evidence(envelope, policy_file=policy, public_key_file=public,
                    revocation_file=revocation, expected=expected)
    legacy += 1
if not legacy:
    raise SystemExit('LEGACY_EVIDENCE_COMPATIBILITY_NOT_VERIFIED')
print('LEGACY_EVIDENCE_COMPATIBILITY_PASS', legacy)
PY
