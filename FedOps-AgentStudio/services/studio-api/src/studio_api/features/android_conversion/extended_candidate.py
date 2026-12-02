"""Explicit extended candidate submission; never publishes the release."""
import re


def submit_extended_candidate(*, artifact, confirm, request, quote_segment):
    if confirm is not True:
        raise ValueError('EXTENDED_CONFIRMATION_REQUIRED')
    if not isinstance(artifact, dict) or artifact.get('status') != 'published':
        raise ValueError('EXTENDED_ARTIFACT_NOT_PUBLISHED')
    manifest = artifact.get('manifest') or {}
    source = (manifest.get('provenance') or {}).get('source') or {}
    task, parent, aid = source.get('taskId'), source.get('releaseId'), artifact.get('artifactSetId')
    rid = lambda x: isinstance(x, str) and re.fullmatch(r'[A-Za-z0-9_-]{1,128}', x)
    sha = lambda x: isinstance(x, str) and re.fullmatch(r'[a-f0-9]{64}', x)
    if not all(map(rid, (task, parent, aid))) or not re.fullmatch(r'[a-f0-9]{24}', task):
        raise ValueError('EXTENDED_SOURCE_IDENTITY_INVALID')
    if manifest.get('artifactSetId') != aid or manifest.get('taskId') != task or artifact.get('taskId') != task or not sha(artifact.get('manifestSha256')) or not sha(source.get('sourceIdentityDigest')) or type(source.get('revision')) is not int or source['revision'] < 1:
        raise ValueError('EXTENDED_SOURCE_IDENTITY_INVALID')
    result = request(f'task-releases/tasks/{quote_segment(task)}/releases/extended', method='POST', payload={'parentReleaseId':parent,'artifactSetId':aid})
    if not isinstance(result, dict) or result.get('status') != 'ready' or result.get('parentReleaseId') != parent or not rid(result.get('releaseId')) or result['releaseId'] == parent or type(result.get('revision')) is not int or result['revision'] <= source['revision'] or not sha(result.get('extensionKey')):
        raise ValueError('EXTENDED_CANDIDATE_READBACK_INVALID')
    refs=result.get('androidArtifactRefs')
    expected={'artifactSetId':aid,'manifestSha256':artifact['manifestSha256'],'sourceReleaseId':parent,'sourceRevision':source['revision'],'sourceIdentityDigest':source['sourceIdentityDigest']}
    if not isinstance(refs,list) or len(refs)!=1 or not isinstance(refs[0],dict) or any(refs[0].get(k)!=v for k,v in expected.items()):
        raise ValueError('EXTENDED_CANDIDATE_READBACK_INVALID')
    if result.get('bundleSha256') != source.get('sourceReleaseBundleSha256') or result.get('manifestSha256') != source.get('sourceReleaseManifestSha256') or (result.get('model') or {}).get('modelVersionId') != source.get('modelVersionId'):
        raise ValueError('EXTENDED_CANDIDATE_READBACK_INVALID')
    return result
