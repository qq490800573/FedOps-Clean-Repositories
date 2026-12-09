"""The protected authorization joining independently signed lineage and semantic evidence."""
from .android_source import digest
from .trusted_data_evidence import sha256, validate_registry_binding


def binding_digest(record, identity, dataset, declaration):
    if not isinstance(record, dict) or set(record) != {
        'sourceAuthorizationDigest', 'sourceLineageEvidenceDigest', 'sourceFingerprint',
        'semanticEvidenceDigest', 'semanticDataContractDigest', 'frozenDependencies',
        'verifier', 'imageId',
    }:
        raise ValueError('SOURCE_SEMANTIC_AUTHORIZATION_INVALID')
    if (declaration is None or declaration['statement']['identity'] != identity
            or record['sourceAuthorizationDigest'] != digest(declaration)
            or record['sourceLineageEvidenceDigest'] != declaration['statement']['evidenceDigest']):
        raise ValueError('SOURCE_SEMANTIC_LINEAGE_MISMATCH')
    for field in ('sourceFingerprint', 'semanticEvidenceDigest', 'semanticDataContractDigest'):
        if not sha256(record[field]):
            raise ValueError('SOURCE_SEMANTIC_AUTHORIZATION_INVALID')
    verifier = record['verifier']
    if (not isinstance(verifier, dict) or set(verifier) != {'id', 'version', 'codeDigest'}
            or not all(isinstance(verifier[k], str) and verifier[k] for k in verifier)
            or not sha256(verifier['codeDigest'])):
        raise ValueError('SOURCE_SEMANTIC_AUTHORIZATION_INVALID')
    image = record['imageId']
    if not isinstance(image, str) or not image.startswith('sha256:') or not sha256(image[7:]):
        raise ValueError('SOURCE_SEMANTIC_AUTHORIZATION_INVALID')
    dependencies = record['frozenDependencies']
    if (not isinstance(dependencies, dict) or not dependencies
            or any(not sha256(value) for value in dependencies.values())
            or any(dependencies.get(k) != v for k,v in declaration['statement']['sourceFiles'].items())):
        raise ValueError('SOURCE_SEMANTIC_DEPENDENCIES_MISMATCH')
    validate_registry_binding(identity, identity['taskId'])
    return digest({'identity': identity, 'dataset': dataset, 'authorization': record})


def formal_job_fields(job, image, verifier_hash):
    """Legacy protected jobs keep their original contract."""
    if job.get('schemaVersion') == '1.0.0':
        return {}
    if (job.get('schemaVersion') != '2.0.0'
            or not sha256(job.get('semanticAuthorizationDigest'))
            or not image or job.get('imageId') != image
            or not sha256(verifier_hash) or job.get('verifierCodeSha256') != verifier_hash):
        raise ValueError('SEMANTIC_JOB_AUTHORIZATION_MISMATCH')
    return {'semanticAuthorizationDigest': job['semanticAuthorizationDigest']}
