from .source_identity import canonical_session_server_id
"""Owner readiness aggregation; published-only write paths remain independent."""
from datetime import datetime, timezone
import re
from urllib.error import HTTPError, URLError
import socket
from studio_runtime.android_source_snapshot import source_snapshot_root
from studio_runtime.device_contract_snapshot_records import record_paths, load_pending_snapshot_record
from ..federated_learning.device_artifact_local_verify import snapshot_store_root
from ...integrations.fedops_web import fedops_request, quote_segment
from ...server_profiles import session_server
from studio_runtime.federated_task import read_task_binding
from studio_runtime.android_conversion_jobs import RUN_MANAGER
from studio_runtime.android_source import describe_source
from studio_runtime.android_source_snapshot import build_source_snapshot
from studio_runtime.device_contract_snapshot import digest
from .source_conversion import output_root, conversion_run, conversion_runs
from .source_registry import projection_for_source, verify_readback, registry_prefix
from .release_context import validate_release_id
from studio_runtime.android_source_jobs import verified_conversion_artifact


class ReadinessFailure(Exception):
    def __init__(self, status, code, stage):
        self.status, self.code, self.stage = status, code, stage
        super().__init__(code)


def readiness_request(session, path, **kwargs):
    """Keep selected profile/credentials and return bounded, credential-free diagnostics."""
    stage = ('registry-receipt' if path.endswith('/readiness') else
             'registry-status' if path.endswith('/platform-artifact-status') else
             'registry-readback' if '/platform-artifacts/' in path else
             'delivery-read' if '/device-delivery/' in path else 'release-read')
    if stage == 'registry-receipt': kwargs['timeout'] = 120
    try:
        response = fedops_request(session, path, **kwargs)
        if not isinstance(response, dict):
            raise ReadinessFailure(502, 'READINESS_RESPONSE_INVALID', stage)
        return response
    except (PermissionError, RuntimeError, OSError) as exc:
        public_code = getattr(exc, 'public_code', None)
        if public_code in ('ARTIFACT_SOURCE_CALLBACK_AUTH_REJECTED', 'ARTIFACT_REGISTRY_AUTH_REJECTED'):
            failure_stage = 'source-callback' if public_code.startswith('ARTIFACT_SOURCE') else 'registry-authorization'
            raise ReadinessFailure(exc.http_status, public_code, failure_stage) from None
        cause = exc.__cause__ or exc
        if isinstance(cause, HTTPError):
            status = cause.code if cause.code in (400,401,403,404,409,412,422,429,500,502,503,504) else 503
            code = {400:'READINESS_BAD_REQUEST',412:'READINESS_PRECONDITION_FAILED',429:'READINESS_RATE_LIMITED',500:'READINESS_UPSTREAM_ERROR',502:'READINESS_UPSTREAM_BAD_GATEWAY',401:'READINESS_SESSION_EXPIRED',403:'READINESS_ACCESS_DENIED',
                404:'READINESS_UPSTREAM_NOT_FOUND',409:'READINESS_UPSTREAM_CONFLICT',
                422:'READINESS_CONTRACT_REJECTED',503:'READINESS_UPSTREAM_UNAVAILABLE',
                504:'READINESS_UPSTREAM_TIMEOUT'}[status]
            match = re.search(r'"code"\s*:\s*"(READINESS_[A-Z_]+)"', str(exc))
            # Preserve known receipt integrity codes, never upstream body text.
            known = {'READINESS_PUBLISHED_ARTIFACT_REQUIRED','READINESS_ARTIFACT_IDENTITY_MISMATCH',
                'READINESS_SOURCE_IDENTITY_MISMATCH','READINESS_RELEASE_IDENTITY_MISMATCH',
                'READINESS_APPROVAL_REJECTED','READINESS_INVENTORY_MISMATCH',
                'READINESS_STORED_FILE_MISMATCH','READINESS_STORED_FILE_MISSING','READINESS_AUTHORITY_CHANGED'}
            if match and match.group(1) in known: code = match.group(1)
            if status == 404 and stage == 'registry-receipt': code = 'READINESS_RECEIPT_API_UNSUPPORTED'
            raise ReadinessFailure(status, code, stage) from None
        if isinstance(cause, (TimeoutError, socket.timeout)) or isinstance(getattr(cause, 'reason', None), (TimeoutError, socket.timeout)):
            raise ReadinessFailure(504, 'READINESS_UPSTREAM_TIMEOUT', stage) from None
        if isinstance(cause, URLError):
            raise ReadinessFailure(503, 'READINESS_NETWORK_UNAVAILABLE', stage) from None
        code = ('READINESS_RESPONSE_INVALID' if 'not valid JSON' in str(exc) else
                'READINESS_REDIRECT_REJECTED' if 'redirected' in str(exc) else
                'READINESS_SOURCE_ORIGIN_REJECTED' if 'another server' in str(exc) else
                'READINESS_TRANSPORT_REJECTED')
        raise ReadinessFailure(503, code, stage) from None


def has_approved_snapshot(source, snapshot):
    from .source_registry import publication_review
    from .source_conversion import conversion_run
    root=source_snapshot_root(snapshot_store_root(),source)
    publication_review(root,snapshot,conversion_run(source['localProjectId'],source['accountKey'],snapshot['sourceBinding']['conversionRunId']))
    return True


def owner_context(project, account, session):
    binding = read_task_binding(project) or {}
    task_id = str(binding.get('taskId') or '')
    from .task_authorization import task_developer
    task_developer(account,session,task_id)
    return task_id, 'task-releases/tasks/' + quote_segment(task_id)


def resolve_delivery_readiness(session, prefix, task_id, release_id, revision,
                               source, snapshot, artifact, published, can_publish):
    """Independent downstream capability/read; never infer execution authorization."""
    result = dict(canCreateDraft=False, deliveryAuthorized=False,
                  delivery=dict(status='UNKNOWN', capability='UNKNOWN', reasonCode='DELIVERY_CAPABILITY_UNKNOWN'))
    def unavailable(status, code, http=None):
        result['delivery'].update(status=status, reasonCode=code)
        if http is not None:
            result['delivery']['httpStatus'] = http
        return result
    def rejected(exc):
        # Authentication, authorization and source/registry integrity errors
        # retain their original error semantics. Do not turn them into PASS.
        if exc.stage in ('source-callback', 'registry-authorization') or exc.status in (401, 403):
            raise exc
        if exc.code == 'READINESS_UPSTREAM_NOT_FOUND' and exc.status == 404:
            return unavailable('NOT_FOUND', exc.code, exc.status)
        if exc.code in ('READINESS_UPSTREAM_UNAVAILABLE', 'READINESS_UPSTREAM_TIMEOUT',
                        'READINESS_NETWORK_UNAVAILABLE', 'READINESS_UPSTREAM_BAD_GATEWAY',
                        'READINESS_RATE_LIMITED', 'READINESS_UPSTREAM_ERROR'):
            return unavailable('UNAVAILABLE', exc.code, exc.status)
        raise exc
    if not published or not can_publish:
        return unavailable('BLOCKED', 'DELIVERY_CURRENT_OWNER_PUBLISH_REQUIRED')
    try:
        capabilities = readiness_request(session, prefix + '/platform-artifact-capabilities')
    except ReadinessFailure as exc:
        return rejected(exc)
    supported = capabilities.get('deviceReleasePublication')
    if supported is False:
        result['delivery']['capability'] = 'UNSUPPORTED'
        return unavailable('UNSUPPORTED', 'DELIVERY_CAPABILITY_UNSUPPORTED')
    if supported is not True:
        return result
    result['delivery']['capability'] = 'DECLARED_SUPPORTED'
    try:
        delivery = readiness_request(session, prefix + '/device-delivery/v2/releases')
    except ReadinessFailure as exc:
        return rejected(exc)
    server_id = canonical_session_server_id(session)
    if delivery.get('serverId') != server_id or delivery.get('taskId') != task_id:
        raise ValueError('READINESS_DELIVERY_SCOPE_MISMATCH')
    items = delivery.get('items')
    if not isinstance(items, list) or any(not isinstance(row, dict) or not isinstance(row.get('binding'), dict) for row in items):
        raise ValueError('READINESS_DELIVERY_RESPONSE_INVALID')
    manifest = artifact['manifest']
    expected = dict(serverId=server_id, taskId=task_id, releaseId=release_id,
                    revision=revision, sourceAccountKey=source['accountKey'],
                    artifactSetId=artifact['artifactSetId'], artifactSetManifestSha256=artifact['manifestSha256'],
                    sourceIdentityDigest=source['sourceIdentityDigest'], snapshotDigest=snapshot['snapshotDigest'],
                    runtimeProfile={k: manifest['runtime'][k] for k in ('id', 'version')})
    matching = [row for row in items if row['binding'] == expected]
    if len(matching) > 1:
        raise ValueError('READINESS_DELIVERY_BINDING_AMBIGUOUS')
    if matching:
        row = matching[0]
        binding_sha = digest(expected)
        if (row.get('bindingSha256') != binding_sha or row.get('deliveryReleaseId') != 'device-' + binding_sha
                or row.get('deviceCertification') != 'not-certified' or row.get('executionAuthorized') is not False):
            raise ValueError('READINESS_DELIVERY_BINDING_INVALID')
        result['deliveryAuthorized'] = row.get('status') == 'download-authorized'
    result['canCreateDraft'] = True
    result['delivery'].update(status='AUTHORIZED' if result['deliveryAuthorized'] else 'AVAILABLE', reasonCode='')
    return result


def published_registry_fallback(session, prefix, task, permissions, remote, source, result):
    """Read-only published status, independent of the current local Run namespace.

    Backend revalidates publisher authorization, source approval, manifest and stored
    bytes. Never turn this receipt into conversion reuse or device delivery authority.
    """
    task_id = result['taskId']
    release_id = remote['releaseId']
    if (task.get('registryStatus') != 'published' or task.get('currentPublishedReleaseId') != release_id
            or remote.get('status') != 'published' or permissions.get('canManage') is not True
            or not (permissions.get('isOwner') is True or permissions.get('isAdmin') is True)):
        return None
    proof = readiness_request(session, prefix + '/platform-artifact-status',
        query={'platform': 'android', 'releaseId': release_id}, timeout=120)
    def require(ok, code='READINESS_PUBLISHED_REGISTRY_IDENTITY_MISMATCH'):
        if not ok: raise ValueError(code)
    require(proof.get('schemaVersion') == '1.0.0' and proof.get('taskId') == task_id
        and proof.get('releaseId') == release_id and proof.get('revision') == remote['revision']
        and proof.get('modelVersionId') == result['target']['modelVersionId']
        and proof.get('targetPlatform') == 'android' and proof.get('executionAuthorized') is False
        and proof.get('deviceCertification') == 'not-certified'
        and proof.get('delivery') == {'status': 'NOT_EVALUATED'})
    publication = proof.get('publication')
    require(isinstance(publication, dict))
    rows = publication.get('artifactSets')
    require(isinstance(rows, list) and len(rows) <= 16 and all(isinstance(row, dict) for row in rows))
    if publication.get('status') == 'not-published' and not rows:
        return None
    require(publication.get('status') == 'published' and bool(rows))
    candidates = [row for row in rows if row.get('capabilityProfile') == 'fl-training']
    if not candidates:
        return None
    require(len(candidates) == 1, 'READINESS_PUBLISHED_REGISTRY_AMBIGUOUS')
    item = candidates[0]
    artifact_id = item.get('artifactSetId')
    require(isinstance(artifact_id, str) and re.fullmatch(r'source-[a-f0-9]{64}', artifact_id)
        and item.get('integrityStatus') == 'VERIFIED' and item.get('verificationLevel') == 'server-verified'
        and item.get('manifestStatus') == 'ready')
    raw = readiness_request(session, prefix + '/platform-artifacts/' + quote_segment(artifact_id))
    manifest = raw.get('manifest')
    require(isinstance(manifest, dict))
    artifact = verify_readback(raw, manifest)
    provenance = manifest['provenance']; historical = provenance['source']
    require(artifact['status'] == 'published' and artifact['artifactSetId'] == artifact_id
        and artifact.get('targetPlatform') == 'android' and manifest.get('targetPlatform') == 'android'
        and manifest.get('capabilityProfile') == 'fl-training' and bool(manifest.get('publicationPolicy'))
        and artifact['manifestSha256'] == item.get('manifestSha256')
        and digest(manifest) == item.get('manifestSha256')
        and manifest['taskId'] == task_id and manifest['modelVersionId'] == result['target']['modelVersionId']
        and provenance['conversionRunId'] == item.get('conversionRunId')
        and provenance['snapshotDigest'] == item.get('snapshotDigest')
        and historical['sourceIdentityDigest'] == item.get('sourceIdentityDigest')
        and manifest.get('runtime', {}).get('id') == item.get('runtimeProviderId')
        and manifest.get('runtime', {}).get('version') == item.get('runtimeVersion')
        and item.get('schemaVersion') == manifest.get('schemaVersion')
        and type(item.get('fileCount')) is int and item['fileCount'] == len(manifest['files']) > 0)
    # Published integrity and current conversion reuse have different contracts.
    # The authority has checked the historical manifest, approval and stored bytes;
    # verify each Source on its own terms, never rewrite either identity or its digest.
    from studio_runtime.android_source import verify_provenance
    verify_provenance(historical)
    verify_provenance(source)
    for value in (historical.get('configurationDigest'), source.get('configurationDigest')):
        require(isinstance(value, str) and re.fullmatch(r'[a-f0-9]{64}', value) is not None,
            'READINESS_PUBLISHED_CONFIGURATION_INVALID')
    same_configuration = historical['configurationDigest'] == source['configurationDigest']
    # Only this read-only Registry receipt tolerates recognized historical converter
    # configuration drift. All release/model/inventory/runtime/catalog fields, and
    # any future fields not explicitly classified here, still require exact equality.
    scope_fields = {'serverId', 'accountKey', 'localProjectId', 'sourceIdentityDigest',
        'verifiedAt', 'releaseStatusAtVerification', 'configurationDigest'}
    require({k:v for k,v in historical.items() if k not in scope_fields} ==
        {k:v for k,v in source.items() if k not in scope_fields},
        'READINESS_PUBLISHED_IMMUTABLE_SOURCE_MISMATCH')
    require(historical.get('taskId') == task_id and historical.get('releaseId') == release_id
        and historical.get('revision') == remote['revision']
        and historical.get('sourceReleaseBundleSha256') == remote.get('bundleSha256')
        and historical.get('sourceReleaseManifestSha256') == remote.get('manifestSha256'))
    # A local Run is only exposed after the original same-account/project lookup
    # and deterministic technical projection succeed. Otherwise show Registry-only.
    same_scope = (same_configuration and historical.get('accountKey') == result['accountKey'] and
                  historical.get('localProjectId') == result['localProjectId'])
    local_run = None
    if same_scope:
        try:
            projected, _ = projection_for_source(historical, provenance['conversionRunId'], provenance['snapshotDigest'])
        except ValueError as error:
            if str(error) != 'DATA_EVIDENCE_EXPIRED':
                raise
            history = conversion_run(result['localProjectId'], result['accountKey'], provenance['conversionRunId'])
            historical_result = history.get('result') or {}
            if (history.get('status') != 'succeeded'
                    or historical_result.get('sourceProvenance') != historical
                    or not historical_result.get('semanticCertificateId')):
                raise
            # Return the already verified Registry receipt. It supplies no
            # local draft, new publication capability, or execution grant.
        else:
            require(projected == manifest, 'READINESS_PUBLISHED_LOCAL_PROJECTION_MISMATCH')
            local_run = provenance['conversionRunId']
    after = readiness_request(session, prefix + '/context')
    latest = readiness_request(session, prefix + '/releases/' + quote_segment(release_id))
    latest = latest.get('release', latest)
    after_permissions = after.get('permissions')
    require(all(after.get(k) == task.get(k) for k in ('taskId', 'currentPublishedReleaseId', 'registryStatus'))
        and latest == remote and isinstance(after_permissions, dict)
        and all(after_permissions.get(k) == permissions.get(k) for k in ('canManage', 'isOwner', 'isAdmin', 'subjectUserId', 'serverId')),
        'READINESS_AUTHORITY_CHANGED')
    checked_at = item.get('checkedAt')
    require(isinstance(checked_at, str) and bool(checked_at))
    files = [{k:f[k] for k in ('path', 'size', 'sha256')} | {'status':'verified'} for f in manifest['files']]
    return dict(result, status='PASS', readinessVerified=True, artifactStage='PUBLISHED',
        artifact=artifact, files=files, checkedAt=checked_at, alreadyOwnerPublished=True,
        conversionStatus='VERIFIED_LOCAL' if local_run else 'NOT_GENERATED', conversionRunId=local_run,
        sourceIdentityDigest=historical['sourceIdentityDigest'], snapshotDigest=provenance['snapshotDigest'],
        approval=dict(status='technically-verified', reviewType='TASK_AUTHORIZED', approvalRecordDigest=provenance['approvalRecordDigest']),
        reasonCodes=[], canPrepare=False, canCreateDraft=False, deliveryAuthorized=False,
        executionAuthorized=False, delivery=dict(status='NOT_EVALUATED', capability='UNKNOWN',
            reasonCode='DELIVERY_NOT_EVALUATED_BY_PUBLISHED_CHECK'))


def pending_authorized_conversion(published_runs, unpublished_runs, authorization_digest):
    """Select only an unpublished conversion for the current signed declaration."""
    def matches(row):
        return (row[0].get('result') or {}).get('externalDeclarationAuthorizationDigest') == authorization_digest
    if authorization_digest is None or any(matches(row) for row in published_runs):
        return None
    pending = [row for row in unpublished_runs if matches(row)]
    if len(pending) > 1:
        raise ValueError('READINESS_AUTHORIZED_CONVERSION_AMBIGUOUS')
    return pending[0] if pending else None


def release_readiness(project, account, session, project_id, release_id=None, run_id=None):
    task_id, prefix = owner_context(project, account, session)
    task = readiness_request(session, prefix + '/context')
    if not isinstance(task, dict) or str(task.get('taskId')) != task_id:
        raise ValueError('READINESS_TASK_IDENTITY_MISMATCH')
    listed = readiness_request(session, prefix + '/releases')
    rows = listed.get('items', []) if isinstance(listed, dict) else []
    if not isinstance(rows, list): raise ValueError('READINESS_RELEASES_INVALID')
    current_id = task.get('currentPublishedReleaseId')
    current = next((r for r in rows if r.get('releaseId') == current_id), None)
    ready = [r for r in rows if r.get('status') == 'ready']
    if release_id is None:
        release_id = current_id
        if release_id is None:
            # Draft is a normal Python lifecycle state, not corrupt Android evidence.
            # Keep all conversion/publication writes blocked until Owner Publish.
            raise ValueError('READINESS_OWNER_PUBLISH_REQUIRED')
    validate_release_id(release_id)
    remote = readiness_request(session, prefix + '/releases/' + quote_segment(release_id))
    remote = remote.get('release', remote)
    if remote.get('releaseId') != release_id or remote.get('status') not in ('ready', 'published'):
        raise ValueError('READINESS_RELEASE_INELIGIBLE')
    model = remote.get('model') or {}
    identity = dict(taskId=task_id, modelVersionId=model.get('modelVersionId'), checkpointSha256=model.get('sha256'), parameterSignatureFingerprint=model.get('parameterSignatureFingerprint'))
    scope = dict(serverId=session_server(session).id, accountKey=account.account_key, localProjectId=project_id)
    from .published_source import published_source_project
    frozen=published_source_project(project,session,task_id,remote)
    permissions = task.get('permissions') or {}
    if not isinstance(permissions, dict):
        raise ValueError('READINESS_TASK_PERMISSIONS_INVALID')
    can_publish = (
        permissions.get('canManage') is True
        and (
            permissions.get('isOwner') is True
            or permissions.get('isAdmin') is True
        )
    )
    authorization_source = 'TASK_OWNER' if can_publish else 'NOT_AUTHORIZED'
    result = dict(schemaVersion='1.0.0', checkedAt=datetime.now(timezone.utc).isoformat(),
        **scope, taskId=task_id, authorizationSource=authorization_source, reviewPolicy='TASK_AUTHORIZED', sourceAuthority='main-fedops-task-release',
        currentPublishedReleaseId=current_id, currentPublished=current if task.get('registryStatus') == 'published' else None,
        target=dict(releaseId=release_id, revision=remote['revision'], status=remote['status'], modelVersionId=identity['modelVersionId']),
        sourceIdentityDigest=None, status='BLOCKED', reasonCodes=[],
        artifact=None, approval=None, files=[], conversionRunId=None, readinessVerified=False,
        conversionStatus='NOT_GENERATED', conversionArtifact=None,
        alreadyOwnerPublished=False, deliveryAuthorized=False, deviceInstalled=None,
        deviceCertification='not-certified', executionAuthorized=False,
        canPrepare=False, canCreateDraft=False,
        delivery=dict(status='BLOCKED', capability='UNKNOWN', reasonCode='DELIVERY_REGISTRY_VERIFICATION_REQUIRED'),
        registryReleaseUrl=session_server(session).web_url + '/console/task/' + quote_segment(task.get('runtimeKey') or task.get('title') or task_id) + '/registry-release')
    try:
        source, *_ = describe_source(frozen, remote, scope, identity)
    except Exception as error:
        from studio_runtime.android_conversion_contract import ConversionBlocked
        from studio_runtime.android_source import model_export_diagnostic
        if not isinstance(error,ConversionBlocked):raise
        diagnostic=model_export_diagnostic(frozen,remote.get('files',[]),error,model_identity=identity)
        result.update(modelExport=diagnostic,reasonCodes=[diagnostic['errorCode']],
            alreadyOwnerPublished=task.get('registryStatus')=='published' and current_id==release_id and remote['status']=='published')
        return result
    result['sourceIdentityDigest']=source['sourceIdentityDigest']
    candidates = []
    local_verified = []
    approved_local = []
    matched_run = False
    from .source_identity import reconciled_run_matches, session_authority
    for run in conversion_runs(project_id, account.account_key):
        if run_id is not None and run['runId'] != run_id: continue
        r = run.get('result') or {}; frozen = r.get('sourceProvenance') or {}
        if (run.get('kind') != 'generic-device-artifact-verify'
                or not reconciled_run_matches(run,source,session_authority(session))): continue
        if run.get('status') != 'succeeded':
            matched_run = True
            if result['conversionStatus'] == 'NOT_GENERATED':
                result.update(conversionStatus='IN_PROGRESS' if run.get('status') in ('queued','running') else 'FAILED', conversionRunId=run['runId'])
            continue
        if frozen.get('serverId')==source.get('serverId') and any(frozen.get(k) != source.get(k) for k in source if k not in ('verifiedAt', 'releaseStatusAtVerification')):
            raise ValueError('READINESS_RUN_IDENTITY_MISMATCH')
        try:
            snapshot = build_source_snapshot(output_root(), run)
        except ValueError as error:
            if run_id is not None or not r.get('semanticCertificateId') or str(error) != 'DATA_EVIDENCE_EXPIRED':
                raise
            # An expired attempt remains immutable and addressable. The current
            # release may use the ordinary Verify flow for a renewed attempt.
            continue
        matched_run = True
        if r.get('builderProfile') != 'ort-training-v1' or not has_approved_snapshot(frozen, snapshot):
            local_verified.append((run, snapshot, verified_conversion_artifact(output_root(), run)))
            continue
        # Approval projection validates the independent record before exposing its status.
        manifest, _ = projection_for_source(frozen, run['runId'], snapshot['snapshotDigest'])
        approved_local.append((run, snapshot, verified_conversion_artifact(output_root(), run), manifest, None))
        try:
            artifact = verify_readback(readiness_request(session, registry_prefix(manifest)), manifest)
        except ReadinessFailure as exc:
            if exc.status == 404: continue
            raise
        approved_local[-1] = (*approved_local[-1][:4], artifact)
        if artifact['status'] == 'published': candidates.append((run, snapshot, manifest, artifact))
    if run_id is not None and not matched_run:raise ValueError('READINESS_RUN_SOURCE_CHANGED')
    published = task.get('registryStatus') == 'published' and current_id == release_id and remote['status'] == 'published'
    result['alreadyOwnerPublished'] = published
    result['canPrepare'] = published and not candidates
    if published and can_publish and run_id is None and not matched_run and not candidates:
        registry_result = published_registry_fallback(session, prefix, task, permissions, remote, source, result)
        if registry_result is not None:
            return registry_result
    if run_id is None and published and can_publish and candidates:
        from studio_runtime.authorized_source_declaration import configured_external_declaration
        authorized = configured_external_declaration(source)
        if authorized is not None:
            approval_digest = digest(authorized)
            completed = [row for row in approved_local if not row[-1] or row[-1]['status'] != 'published']
            pending = pending_authorized_conversion(candidates, completed + local_verified, approval_digest)
            if pending is not None:
                candidates = []
                if len(pending) == 5:
                    approved_local = [pending]
                else:
                    approved_local = []
                    local_verified = [pending]
    if len(candidates) > 1 and run_id is None and published and can_publish:
        authoritative = published_registry_fallback(session, prefix, task, permissions, remote, source, result)
        if authoritative is not None:
            return authoritative
    if len(candidates) != 1:
        if not candidates and approved_local:
            run, snapshot, local, manifest, registered = approved_local[0]
            result['artifact'] = registered
            result['canPrepare'] = published and registered is None
            result.update(sourceIdentityDigest=manifest['provenance']['source']['sourceIdentityDigest'],conversionStatus='VERIFIED_LOCAL', conversionArtifact=local,
                conversionRunId=run['runId'], snapshotDigest=snapshot['snapshotDigest'], files=local['files'],
                artifactStage='REGISTRY_READY' if registered and registered['status'] == 'ready' else 'TASK_AUTHORIZED',
                approval=dict(status='technically-verified', reviewType='TASK_AUTHORIZED', approvalRecordDigest=manifest['provenance']['approvalRecordDigest']))
            result['reasonCodes'] = ['REGISTRY_ARTIFACT_NOT_PUBLISHED']
        elif not candidates and local_verified:
            run, snapshot, artifact = local_verified[0]
            result.update(conversionStatus='VERIFIED_LOCAL', conversionArtifact=artifact,
                conversionRunId=run['runId'], snapshotDigest=snapshot['snapshotDigest'], files=artifact['files'])
            result['artifactStage'] = 'VERIFIED_LOCAL'
            # Conversion remains usable without an operator-configured Review Store.
            import os
            if os.environ.get('FEDOPS_DEVICE_SNAPSHOT_STORE_DIR'):
                root = source_snapshot_root(snapshot_store_root(), source)
                pending = record_paths(root, source['taskId'], source['modelVersionId'], snapshot['snapshotDigest'])['pending']
                if pending.exists() or pending.is_symlink():
                    load_pending_snapshot_record(root, task_id=source['taskId'], model_version_id=source['modelVersionId'], snapshot_digest=snapshot['snapshotDigest'])
                    result['artifactStage'] = 'REVIEW_PENDING'
            result['reasonCodes'] = ['TECHNICAL_SNAPSHOT_REQUIRED', 'REGISTRY_ARTIFACT_NOT_REGISTERED']
            if (run.get('result') or {}).get('builderProfile') != 'ort-training-v1':result['reasonCodes'].append('TRAINING_ARTIFACT_REQUIRED_FOR_DELIVERY')
        else:
            result['reasonCodes'] = ['READINESS_ARTIFACT_AMBIGUOUS' if candidates else
                'CONVERSION_NOT_GENERATED' if result['conversionStatus'] == 'NOT_GENERATED' else
                'CONVERSION_IN_PROGRESS' if result['conversionStatus'] == 'IN_PROGRESS' else 'CONVERSION_FAILED']
        return result
    run, snapshot, manifest, artifact = candidates[0]
    source=manifest['provenance']['source']
    result['sourceIdentityDigest']=source['sourceIdentityDigest']
    result.update(conversionStatus='VERIFIED_LOCAL', artifact=artifact, conversionRunId=run['runId'], snapshotDigest=snapshot['snapshotDigest'],
        approval=dict(status='technically-verified', reviewType='TASK_AUTHORIZED', approvalRecordDigest=manifest['provenance']['approvalRecordDigest']))
    receipt = readiness_request(session, registry_prefix(manifest) + '/readiness')
    expected = dict(artifactSetId=artifact['artifactSetId'], manifestSha256=artifact['manifestSha256'],
        sourceIdentityDigest=source['sourceIdentityDigest'], snapshotDigest=snapshot['snapshotDigest'], conversionRunId=run['runId'])
    declared = [{k: f[k] for k in ('path', 'size', 'sha256')} | {'status': 'verified'} for f in manifest['files']]
    if (receipt.get('status') != 'PASS' or any(receipt.get(k) != v for k, v in expected.items())
            or receipt.get('files') != declared or receipt.get('currentPublishedReleaseId') != current_id
            or receipt.get('releaseStatus') != remote['status']):
        raise ValueError('READINESS_RECEIPT_IDENTITY_MISMATCH')
    # Downstream discovery follows receipt integrity verification, but precedes
    # the final authority recheck so a slow delivery read cannot stale the grant.
    delivery_result = resolve_delivery_readiness(session, prefix, task_id, release_id,
        remote['revision'], source, snapshot, artifact, published, can_publish)
    after = readiness_request(session, prefix + '/context')
    latest = readiness_request(session, prefix + '/releases/' + quote_segment(release_id))
    latest = latest.get('release', latest)
    if (any(after.get(k) != task.get(k) for k in ('taskId', 'currentPublishedReleaseId', 'registryStatus'))
            or latest != remote): raise ValueError('READINESS_AUTHORITY_CHANGED')
    after_permissions = after.get('permissions')
    if not isinstance(after_permissions, dict) or any(after_permissions.get(k) != permissions.get(k)
            for k in ('canManage', 'isOwner', 'isAdmin')):
        raise ValueError('READINESS_AUTHORITY_CHANGED')
    result['artifactStage'] = 'PUBLISHED'
    result.update(status='PASS', readinessVerified=True, files=receipt['files'], checkedAt=receipt['checkedAt'])
    result['reasonCodes'] = [] if published else ['OWNER_PUBLISH_REQUIRED']
    result.update(delivery_result)
    return result


def delivery_action(project, account, session, project_id, body, authorize=False):
    current = release_readiness(project, account, session, project_id, body.releaseId)
    if not current['canCreateDraft'] or not current['artifact']:
        raise ValueError('DELIVERY_NOT_AVAILABLE' if current.get('readinessVerified') else 'OWNER_PUBLISH_REQUIRED')
    artifact = current['artifact']; m = artifact['manifest']
    if artifact['artifactSetId'] != body.artifactSetId or artifact['manifestSha256'] != body.manifestSha256:
        raise ValueError('DELIVERY_SOURCE_BINDING_MISMATCH')
    payload = dict(artifactSetId=artifact['artifactSetId'], artifactSetManifestSha256=artifact['manifestSha256'],
        releaseId=current['target']['releaseId'], snapshotDigest=current['snapshotDigest'],
        sourceIdentityDigest=current['sourceIdentityDigest'], runtimeProfile={k:m['runtime'][k] for k in ('id','version')})
    binding = dict(**payload, serverId=canonical_session_server_id(session), taskId=current['taskId'],
        sourceAccountKey=m['provenance']['source']['accountKey'], revision=current['target']['revision'])
    binding_sha = digest(binding)
    prefix = 'task-releases/tasks/' + quote_segment(current['taskId']) + '/device-delivery/v2/releases'
    if authorize:
        if not body.acknowledgeDeviceNotCertified or body.bindingSha256 != binding_sha:
            raise ValueError('DELIVERY_REVIEW_REQUIRED')
        remote = fedops_request(session, prefix + '/device-' + binding_sha + '/authorize-download', method='POST',
            payload=dict(bindingSha256=binding_sha, acknowledgeDeviceNotCertified=True))
    else:
        remote = fedops_request(session, prefix, method='POST', payload=payload)
    if remote.get('binding') != binding or remote.get('bindingSha256') != binding_sha or remote.get('deliveryReleaseId') != 'device-' + binding_sha or remote.get('deviceCertification') != 'not-certified' or remote.get('executionAuthorized') is not False:
        raise ValueError('DELIVERY_RESPONSE_IDENTITY_MISMATCH')
    return remote
