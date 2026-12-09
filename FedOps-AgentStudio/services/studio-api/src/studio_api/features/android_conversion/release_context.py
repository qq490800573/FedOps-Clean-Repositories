"""Session-scoped read-only Release resolver, independent of Main submission."""
import os
import re
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.parse import unquote
from ...integrations.fedops_web import fedops_request, quote_segment
from ...server_profiles import session_server
from studio_runtime.federated_task import read_task_binding
from studio_runtime.android_conversion_jobs import RUN_MANAGER
from studio_runtime.android_release_evidence import stored_snapshots, conversion_evidence

OID = re.compile(r'[a-f0-9]{24}\Z')
SHA = re.compile(r'[a-f0-9]{64}\Z')


def validate_release_id(value: str) -> str:
    """Inspect transport safety without defining or normalizing ID format."""
    if not isinstance(value, str):
        raise ValueError('INVALID_RELEASE_ID')
    try:
        value.encode('utf-8')
    except UnicodeEncodeError as error:
        raise ValueError('INVALID_RELEASE_ID') from error
    inspected = value
    # Inspect encoded traversal as well; the original string remains the identity.
    while True:
        if (not inspected.strip() or inspected.strip() in ('.', '..') or
            any(char in '/\\' or ord(char) < 32 or ord(char) == 127 for char in inspected)):
            raise ValueError('UNSAFE_RELEASE_ID_PATH')
        decoded = unquote(inspected)
        if decoded == inspected:
            return value
        inspected = decoded


def is_safe_release_id(value) -> bool:
    try:
        validate_release_id(value)
        return True
    except ValueError:
        return False


def resolve_release_context(project, account, session, local_project_id, release_id=None, *, publication_only=False):
    binding = read_task_binding(project) or {}
    task = str(binding.get('taskId') or '')
    response = dict(status='unverified', serverId=session_server(session).id,
        accountKey=account.account_key, localProjectId=local_project_id, taskId=task,
        release=None, candidates=[], snapshots=[], evidence=[], reasonCodes=[], writesSupported=False,
        conversionSupported=False, currentPublishedReleaseId=None, publishedStatus='unpublished',
        sourceAuthority='main-fedops-task-release', registryReleaseUrl=None)
    if not OID.fullmatch(task):
        response['reasonCodes'] = ['TASK_IDENTITY_REQUIRED']
        return response
    if release_id is not None and not is_safe_release_id(release_id):
        response['reasonCodes'] = ['INVALID_RELEASE_ID']
        return response
    path = f'task-releases/tasks/{quote_segment(task)}/releases'
    try:
        # The real Release response omits taskId. Prove its scope with the
        # current session's manage-authorized Task endpoint and exact Task URL.
        from .task_authorization import task_developer
        task_context = task_developer(account,session,task)
        if not isinstance(task_context, dict) or str(task_context.get('taskId')) != task:
            response['reasonCodes'] = ['REMOTE_TASK_AUTHORITY_MISSING_OR_INVALID']
            return response
        response['currentPublishedReleaseId'] = task_context.get('currentPublishedReleaseId')
        response['publishedStatus'] = task_context.get('registryStatus') or 'unpublished'
        runtime_key = task_context.get('runtimeKey') or task_context.get('title')
        if isinstance(runtime_key, str) and runtime_key:
            response['registryReleaseUrl'] = (session_server(session).web_url +
                '/console/task/' + quote_segment(runtime_key) + '/registry-release')
        if release_id is None:
            release_id = response['currentPublishedReleaseId']
            if response['publishedStatus'] != 'published' or not is_safe_release_id(release_id):
                response['reasonCodes'] = ['NO_PUBLISHED_RELEASE'] if publication_only else ['OWNER_PUBLISH_REQUIRED']
                return response
        if not is_safe_release_id(release_id):
            response['reasonCodes'] = ['REMOTE_RELEASE_ID_MISSING']
            return response
        remote = fedops_request(session, path + '/' + quote_segment(release_id))
        remote = remote.get('release', remote) if isinstance(remote, dict) else {}
        if not isinstance(remote, dict):
            response['reasonCodes'] = ['REMOTE_RELEASE_AUTHORITY_FIELDS_MISSING_OR_INVALID']
            return response
        model = remote.get('model') or {}
        if not isinstance(model, dict):
            model = {}
        identity = dict(taskId=task, modelVersionId=model.get('modelVersionId'),
            checkpointSha256=model.get('sha256'),
            parameterSignatureFingerprint=model.get('parameterSignatureFingerprint'))
        if (remote.get('releaseId') != release_id or ('taskId' in remote and str(remote['taskId']) != task) or
            type(remote.get('revision')) is not int or remote['revision'] < 1 or
            remote.get('status') not in ('ready', 'published', 'deprecated', 'withdrawn') or
            not isinstance(identity['modelVersionId'], str) or not OID.fullmatch(identity['modelVersionId']) or
            any(not isinstance(identity[k], str) or not SHA.fullmatch(identity[k])
                for k in ('checkpointSha256', 'parameterSignatureFingerprint'))):
            response['reasonCodes'] = ['REMOTE_RELEASE_AUTHORITY_FIELDS_MISSING_OR_INVALID']
            return response
        response.update(status='resolved', release=dict(releaseId=release_id,
            revision=remote['revision'], status=remote['status'], modelIdentity=identity),
            reasonCodes=[])
        # Preserve display identity for blocked candidates; never permit a client
        # hint, revision number or old run to override Main's live publication pointer.
        if (remote['status'] != 'published' or response['publishedStatus'] != 'published'
                or response['currentPublishedReleaseId'] != release_id):
            response.update(status='unverified', reasonCodes=['OWNER_PUBLISH_REQUIRED'])
            return response
        confirmed = fedops_request(session, f'task-releases/tasks/{quote_segment(task)}/context')
        if (not isinstance(confirmed, dict) or str(confirmed.get('taskId')) != task
                or confirmed.get('registryStatus') != 'published'
                or confirmed.get('currentPublishedReleaseId') != release_id):
            response.update(status='unverified', reasonCodes=['OWNER_PUBLISH_REQUIRED'])
            return response
        if publication_only:
            # Main publication is independent of Android source/model capability.
            return response
        # Conversion is a separate capability; review/publication remain unsupported.
        try:
            from studio_runtime.android_source import describe_source
            from .published_source import published_source_project
            frozen=published_source_project(project,session,task,remote)
            source, *_ = describe_source(frozen, remote,
                {k:response[k] for k in ('serverId','accountKey','localProjectId')},identity)
            response['sourceIdentityDigest'] = source['sourceIdentityDigest']
            response['conversionSupported'] = bool(os.environ.get('FEDOPS_DEVICE_CONVERSION_OUTPUT_DIR'))
            if not response['conversionSupported']:
                response['reasonCodes'].append('CONVERSION_OUTPUT_STORE_REQUIRED')
        except (ValueError, OSError, KeyError, RuntimeError) as error:
            response['conversionSupported'] = False
            # Only stable public codes; never leak paths or remote response bodies.
            from studio_runtime.device_conversion_registry import ProviderNotAvailable
            reason = ('CONVERSION_PROVIDER_MISSING' if isinstance(error, ProviderNotAvailable)
                      else 'SOURCE_MODEL_MANIFEST_MISSING' if isinstance(error, FileNotFoundError)
                      else 'SOURCE_EXECUTION_EVIDENCE_UNAVAILABLE')
            from studio_runtime.android_conversion_contract import ConversionBlocked
            if isinstance(error, ConversionBlocked): reason=error.code
            response['reasonCodes'].append(reason)
    except PermissionError:
        raise
    except (RuntimeError, OSError) as error:
        cause = error.__cause__
        reason = 'REMOTE_RELEASE_UNAVAILABLE'
        if isinstance(cause, HTTPError) and cause.code == 404:
            reason = 'REMOTE_RELEASE_NOT_FOUND'
        elif isinstance(error, OSError) or isinstance(cause, URLError):
            reason = 'REMOTE_RELEASE_NETWORK_ERROR'
        response.update(status='unavailable', reasonCodes=[reason])
        return response
    root = os.environ.get('FEDOPS_DEVICE_SNAPSHOT_STORE_DIR')
    try:
        if not root:
            raise ValueError('SNAPSHOT_STORE_NOT_CONFIGURED')
        response['snapshots'] = stored_snapshots(Path(root), identity)
        # Stored snapshots have model identity, not server/account/revision approval scope.
        response['reasonCodes'].append('SNAPSHOT_MODEL_MATCH_ONLY_NOT_RELEASE_APPROVAL')
    except (ValueError, OSError, KeyError):
        response['reasonCodes'].append('STORED_SNAPSHOT_UNVERIFIED')
    scope = {k: response[k] for k in ('serverId', 'accountKey', 'localProjectId', 'taskId')}
    scope.update(releaseId=release_id, revision=remote['revision'])
    from .source_conversion import conversion_runs
    response['evidence'] = conversion_evidence(project,
        conversion_runs(local_project_id, account.account_key), scope, identity, response['snapshots'],
        source_digest=response.get('sourceIdentityDigest'))
    return response
