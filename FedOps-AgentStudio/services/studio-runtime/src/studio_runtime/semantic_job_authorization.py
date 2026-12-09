"""Prepare V2 jobs inside the existing operator-protected job directory."""
import base64
from datetime import UTC, datetime, timedelta
import hashlib
import json
import os
from pathlib import Path
import stat

from .android_source import atomic_json, digest, verify_provenance
from .authorized_source_declaration import configured_declaration_verifier, read_authorized_declaration
from .formal_training_profile import source_hashes
from .main_python_device_provider import contract_evidence_files
from .semantic_signing_role import MAX_INPUT
from .source_declaration_signing_service import persist_once
from .source_semantic_binding import binding_digest
from .trusted_data_evidence import SEMANTIC_SCOPE, utc


def prepare_formal_job(*, source, frozen, source_envelope, binding, inputs, policy, jobs, deadline):
    """Validate a protected operator selection and bind it to the next real verifier run."""
    info = jobs.lstat()
    if (not jobs.is_absolute() or jobs.resolve() != jobs or not stat.S_ISDIR(info.st_mode)
            or info.st_uid != os.getuid() or info.st_mode & 0o077):
        raise ValueError('SEMANTIC_JOB_DIRECTORY_UNTRUSTED')
    verify_provenance(source)
    identity = {field: source[field] for field in ('taskId', 'releaseId', 'modelVersionId', 'sourceIdentityDigest')}
    if set(binding) != {'identity', 'dataset', 'authorization'} or binding['identity'] != identity:
        raise ValueError('SOURCE_SEMANTIC_LINEAGE_MISMATCH')
    authorization = binding['authorization']
    authorized = read_authorized_declaration(
        source_envelope, frozen, source, configured_declaration_verifier(source))
    auth_digest = binding_digest(authorization, identity, binding['dataset'], authorized)
    verifier = authorization['verifier']
    approved = policy['verifiers'].get(verifier['id'])
    if not isinstance(approved, dict):
        raise ValueError('SOURCE_SEMANTIC_JOB_PROFILE_MISMATCH')
    dependencies = source_hashes(frozen, contract_evidence_files(frozen))
    manifest = (frozen / 'release-manifest.json').read_bytes()
    if (hashlib.sha256(manifest).hexdigest() != source['sourceReleaseManifestSha256']
            or json.loads(manifest)['sourceFingerprint'] != authorization['sourceFingerprint']
            or approved['codeDigest'] != verifier['codeDigest'] or approved['version'] != verifier['version']
            or SEMANTIC_SCOPE not in approved['scopes'] or dependencies not in approved['dependencyProfiles']
            or dependencies != authorization['frozenDependencies']):
        raise ValueError('SOURCE_SEMANTIC_JOB_PROFILE_MISMATCH')
    if len(inputs) > MAX_INPUT:
        raise ValueError('DATA_EVIDENCE_INPUT_INVALID')
    payload = json.loads(inputs)
    dataset = binding['dataset']
    if (payload.get('dataset') != dataset
            or hashlib.sha256(base64.b64decode(payload['datasetBytes'], validate=True)).hexdigest() != dataset['sha256']
            or payload['scope'] != SEMANTIC_SCOPE or payload['scopeBinding'] != {'taskId': identity['taskId']}
            or payload['frozenDependencies'] != dependencies
            or {k: hashlib.sha256(base64.b64decode(v, validate=True)).hexdigest()
                for k,v in payload['dependencyBytes'].items()} != dependencies):
        raise ValueError('SOURCE_SEMANTIC_JOB_INPUT_MISMATCH')
    projection = {}
    if authorized['statement']['declaration'].get('decoder') == 'idx-pair':
        from .prepared_source_mapping import image_partition_projection
        contract = payload.get('semanticContract')
        if digest(contract) != authorization['semanticDataContractDigest']:
            raise ValueError('SOURCE_SEMANTIC_IMAGE_CONTRACT_MISMATCH')
        projection['imagePartition'] = image_partition_projection(contract)
    now = datetime.now(UTC)
    if not now < deadline <= min(now + timedelta(seconds=900), utc(authorized['statement']['expiresAt'])):
        raise ValueError('SEMANTIC_JOB_UNAUTHORIZED')
    expected = {
        'scope': SEMANTIC_SCOPE, 'scopeBinding': payload['scopeBinding'], 'dataset': dataset,
        'frozenDependencies': dependencies, 'semanticDataContractDigest': authorization['semanticDataContractDigest'],
        'evidenceDigest': authorization['semanticEvidenceDigest'],
    }
    job = dict(schemaVersion='2.0.0', verifierId=verifier['id'], expected=expected, registryBinding=identity,
               inputSha256=hashlib.sha256(inputs).hexdigest(), expiresAt=deadline.isoformat(),
               semanticAuthorizationDigest=auth_digest, imageId=authorization['imageId'],
               verifierCodeSha256=verifier['codeDigest'])
    job_id = digest(job)
    persist_once(jobs / (job_id + '.input'), inputs, allow_repeat=True)
    atomic_json(jobs / (job_id + '.json'), job)
    return {**binding, **projection, 'semanticJobId': job_id}


def main():
    import argparse
    from .semantic_signing_role import protected_job_input
    from .source_declaration_signing import _secure_file

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('source_provenance', type=Path)
    parser.add_argument('frozen_source', type=Path)
    parser.add_argument('signed_source_declaration', type=Path)
    parser.add_argument('operator_selection', type=Path)
    parser.add_argument('protected_verifier_input', type=Path)
    parser.add_argument('public_policy', type=Path)
    parser.add_argument('protected_jobs', type=Path)
    parser.add_argument('protected_binding_output', type=Path,
                        help='staging directory for the existing public trust projection workflow')
    parser.add_argument('--deadline', required=True)
    args = parser.parse_args()
    output = args.protected_binding_output
    info = output.lstat()
    if (not output.is_absolute() or output.resolve() != output or not stat.S_ISDIR(info.st_mode)
            or info.st_uid != os.getuid() or info.st_mode & 0o077):
        raise ValueError('SOURCE_SEMANTIC_BINDING_OUTPUT_UNTRUSTED')
    os.umask(0o077)
    result = prepare_formal_job(
        source=json.loads(_secure_file(args.source_provenance, private=True)),
        frozen=args.frozen_source, source_envelope=args.signed_source_declaration,
        binding=json.loads(_secure_file(args.operator_selection, private=True)),
        inputs=protected_job_input(args.protected_verifier_input),
        policy=json.loads(_secure_file(args.public_policy, private=False)),
        jobs=args.protected_jobs, deadline=utc(args.deadline),
    )
    atomic_json(output / (result['identity']['sourceIdentityDigest'] + '.json'), result)
    print(result['semanticJobId'])


if __name__ == '__main__':
    main()
