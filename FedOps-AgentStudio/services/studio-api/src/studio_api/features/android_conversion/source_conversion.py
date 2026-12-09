"""Authenticated exact-release coordination; Runtime owns files and converter processes."""
import json
import os
import re
from pathlib import Path
from ...integrations.fedops_web import fedops_request, quote_segment, download_authenticated_fedops_artifact
from ...server_profiles import session_server
from ..federated_learning.device_artifact_local_verify import _START_LOCK
from studio_runtime.android_conversion_jobs import RUN_MANAGER
from studio_runtime.android_source import describe_source
from studio_runtime.android_source_jobs import prepare_source_job, execute_source_job, complete_source_job, checked_release_bundle
from .release_context import resolve_release_context


def output_root():
    configured = os.environ.get('FEDOPS_DEVICE_CONVERSION_OUTPUT_DIR')
    if not configured:
        raise ValueError('CONVERSION_OUTPUT_STORE_REQUIRED')
    return Path(configured) / 'release-sources'


def source_request(session, path, **kwargs):
    try:
        return fedops_request(session, path, **kwargs)
    except RuntimeError:
        raise ValueError('SOURCE_REMOTE_UNAVAILABLE') from None


def exact_source(project, account, session, project_id, release_id, *, cached_only=False, owner_only=False):
    context = resolve_release_context(project, account, session, project_id, release_id)
    if 'OWNER_PUBLISH_REQUIRED' in context.get('reasonCodes', []):
        raise ValueError('OWNER_PUBLISH_REQUIRED')
    if context['status'] != 'resolved' or not context.get('release'):
        raise ValueError('EXACT_RELEASE_NOT_VERIFIED')
    from .task_authorization import task_developer
    ownership = task_developer(account,session,context['taskId'])
    if owner_only and ownership['permissions'].get('isOwner') is not True:
        raise PermissionError('TASK_OWNER_REQUIRED')
    prefix = 'task-releases/tasks/' + quote_segment(context['taskId'])
    remote = source_request(session, prefix + '/releases/' + quote_segment(release_id))
    remote = remote.get('release', remote)
    model = remote.get('model') or {}
    expected = context['release']
    if (remote.get('releaseId') != release_id or remote.get('revision') != expected['revision']
            or remote.get('status') != 'published' or
            model.get('modelVersionId') != expected['modelIdentity']['modelVersionId'] or
            model.get('sha256') != expected['modelIdentity']['checkpointSha256'] or
            model.get('parameterSignatureFingerprint') != expected['modelIdentity']['parameterSignatureFingerprint']
            or model.get('format') != 'safetensors' or type(model.get('size')) is not int or model['size'] <= 0
            or any(not isinstance(remote.get(k),str) or not re.fullmatch(r'[a-f0-9]{64}',remote[k])
                   for k in ('bundleSha256','manifestSha256'))):
        raise ValueError('SOURCE_RELEASE_CHANGED_OR_UNSUPPORTED')
    authority = source_request(session, prefix + '/context')
    if (not isinstance(authority, dict) or str(authority.get('taskId')) != context['taskId']
            or authority.get('registryStatus') != 'published'
            or authority.get('currentPublishedReleaseId') != release_id
            or ('taskId' in remote and str(remote['taskId']) != context['taskId'])):
        raise ValueError('SOURCE_RELEASE_CHANGED_OR_UNSUPPORTED')
    from .published_source import published_source_project
    if cached_only:
        from studio_runtime.android_source import source_files
        cache = project / '.fedops-studio/android-published' / remote['bundleSha256'] / 'source'
        if not cache.resolve().is_relative_to(project.resolve()) or not cache.is_dir():
            raise ValueError('SOURCE_CACHE_UNAVAILABLE')
        from hashlib import sha256
        for row in source_files(remote):
            path = cache / row['path']
            if (not path.resolve().is_relative_to(cache.resolve()) or path.is_symlink()
                    or path.stat().st_size != row['size'] or sha256(path.read_bytes()).hexdigest() != row['sha256']):
                raise ValueError('SOURCE_FILE_CHANGED')
        project = cache
    else:
        project=published_source_project(project,session,context['taskId'],remote)
    from studio_runtime.android_conversion_contract import ARCHITECTURE,blocked
    model_manifest = json.loads((project/'model_release/manifest.json').read_text()) if any((project/p).is_file() for p in ('federated_task/android-conversion.json','federated_task/task-execution.json')) else {}
    if model_manifest.get('architecture') == ARCHITECTURE and model_manifest.get('runtimeProfile') != authority.get('runtimeContract'):
        blocked('SOURCE_IDENTITY_MISMATCH','Source Runtime Profile differs from authoritative Task')
    source, inventory, runtime_inventory, catalog = describe_source(project, remote,
        {'serverId':session_server(session).id,'accountKey':account.account_key,
         'localProjectId':project_id},expected['modelIdentity'])
    return source, inventory, model, prefix, runtime_inventory, catalog


def conversion_identity(project, source, catalog, builder_profile):
    from studio_runtime.device_contract_snapshot import digest
    from studio_runtime.device_conversion_orchestrator import trusted_registry
    frozen=project/'.fedops-studio/android-published'/source['sourceReleaseBundleSha256']/'source'
    manifest=json.loads((frozen/'model_release/manifest.json').read_text())
    provider=trusted_registry().select(framework=manifest['framework'],architecture_id=manifest['architecture'],
        model_manifest=manifest,required_capabilities={'local-inference','explicit-parameter-inputs'})
    contracts=provider.declare_contracts(frozen,dict(modelManifest=manifest,catalog=catalog,
        binding=dict(taskId=source['taskId'],modelVersionId=source['modelVersionId'])))
    release_manifest=json.loads((frozen/'release-manifest.json').read_text())
    return dict(schemaVersion=1,orchestrationVersion=1,serverId=source['serverId'],accountKey=source['accountKey'],
        sourceFingerprint=release_manifest['sourceFingerprint'],revision=source['revision'],
        checkpointSha256=source['checkpointSha256'],parameterFingerprint=source['parameterSignatureFingerprint'],
        localProjectId=source['localProjectId'],taskId=source['taskId'],releaseId=source['releaseId'],
        modelVersionId=source['modelVersionId'],sourceIdentityDigest=source['sourceIdentityDigest'],
        builderProfile=builder_profile,runtimeRequirements=contracts['runtimeRequirements'],
        configurationDigest=source['configurationDigest'])


def conversion_runs(project_id, account_key):
    """Merge persistent command state read-only, including across API processes."""
    from studio_runtime.android_source_jobs import conversion_command_records
    rows={r['runId']:r for r in RUN_MANAGER.list_for(project_id,namespace=account_key) if r['kind']!='artifactset-publication'}
    if not os.environ.get('FEDOPS_DEVICE_CONVERSION_OUTPUT_DIR'): return list(rows.values())
    for claim, record in conversion_command_records(output_root(),account_key,project_id):
        run=record['run'];local=rows.get(run['runId'])
        # The ledger's terminal commit survives a crash before history flush.
        if run['status'] not in ('queued','running'):
            rows[run['runId']]=run;continue
        if local and local['status'] in ('queued','running') and claim.active(record):
            rows[run['runId']]=local;continue
        if not claim.active(record):
            run={**run,'status':'failed','exitCode':1,'output':str(run.get('output',''))+'\nSOURCE_CONVERSION_INTERRUPTED_RETRY_VERIFY\n',
                'result':{**(run.get('result') or {}),'conversionFailure':dict(code='SOURCE_CONVERSION_INTERRUPTED_RETRY_VERIFY',stage='recovery',retryable=True)}}
        rows[run['runId']]=run
    return sorted(rows.values(),key=lambda r:r.get('createdAt',''),reverse=True)


def conversion_run(project_id, account_key, run_id):
    if not os.environ.get('FEDOPS_DEVICE_CONVERSION_OUTPUT_DIR'):
        run=RUN_MANAGER.get(run_id,account_key)
        if run.get('localProjectId')!=project_id:raise KeyError(run_id)
        return run
    for run in conversion_runs(project_id,account_key):
        if run['runId']==run_id:return run
    raise KeyError(run_id)


def owner_declaration_proposal(project, source, catalog, reviewer, builder_profile):
    if not os.environ.get('FEDOPS_SOURCE_DECLARATION_CANDIDATE_DIR'):
        return None
    from studio_runtime.device_conversion_orchestrator import trusted_registry
    from studio_runtime.main_python_device_provider import device_declaration
    from studio_runtime.source_declaration_signing import proposed_statement

    frozen = project / '.fedops-studio/android-published' / source['sourceReleaseBundleSha256'] / 'source'
    model = json.loads((frozen / 'model_release/manifest.json').read_bytes())
    if model.get('architecture') != 'federated_task.local_training.model:build_model':
        return None
    provider = trusted_registry().select(framework=model['framework'], architecture_id=model['architecture'],
        model_manifest=model, required_capabilities={'local-inference', 'explicit-parameter-inputs'})
    release = dict(modelManifest=model, catalog=catalog,
                   binding=dict(taskId=source['taskId'], modelVersionId=source['modelVersionId']))
    contracts = provider.declare_contracts(frozen, release)
    provider.validate_contracts(frozen, release, contracts)
    derived = device_declaration(frozen, contracts, require_evaluation=builder_profile == 'ort-training-v1')
    candidate = proposed_statement(source, frozen, reviewer, derived, contracts)
    if candidate is not None:
        return candidate, None
    if os.environ.get('FEDOPS_SOURCE_ASSERTION_REGISTRATION') != '1':
        return None
    from copy import deepcopy
    from studio_runtime.authorized_source_declaration import configured_declaration_verifier
    from studio_runtime.public_source_declaration_candidate import derive_public_candidate
    for run in conversion_runs(source['localProjectId'], source['accountKey']):
        result = run.get('result') or {}
        prior = result.get('sourceProvenance') or {}
        identity = prior.get('sourceIdentityDigest', '')
        run_id = run.get('runId', '')
        if (run.get('status') != 'succeeded' or prior.get('taskId') != source['taskId']
                or identity == source['sourceIdentityDigest']
                or not re.fullmatch('[a-f0-9]{64}', identity)
                or not re.fullmatch('[a-f0-9-]{36}', run_id)):
            continue
        job = output_root() / identity / run_id
        parent = job / 'authorized-declaration.json'
        if not parent.is_file():
            continue
        try:
            candidate = derive_public_candidate(
                current_source=source, current_inputs=frozen, owner=reviewer,
                previous_source=prior, previous_inputs=job/'input', previous_envelope_path=parent,
                verify_previous=configured_declaration_verifier(prior), derived=deepcopy(derived),
                contracts=contracts)
        except (KeyError, ValueError, OSError, PermissionError):
            continue
        return candidate, json.loads(parent.read_bytes())
    return None


def published_conversion_confirmation(project, account, session, project_id, receipt, builder_profile):
    """Return the current authorized conversion identity without writing a claim."""
    from studio_runtime.android_source import canonical_bytes, digest
    from studio_runtime.authorized_source_declaration import configured_declaration_verifier, configured_external_declaration

    artifact = receipt.get('artifact') or {}
    if (receipt.get('authorizationSource') != 'TASK_OWNER' or receipt.get('status') != 'PASS'
            or not receipt.get('readinessVerified') or not receipt.get('alreadyOwnerPublished')
            or artifact.get('status') != 'published' or not receipt.get('snapshotDigest')):
        return None
    target = receipt['target']
    source, _, _, _, _, catalog = exact_source(
        project, account, session, project_id, target['releaseId'], cached_only=True, owner_only=True)
    if source['taskId'] != receipt['taskId'] or source['modelVersionId'] != target['modelVersionId']:
        return None
    authorized = configured_external_declaration(source)
    if authorized is None:
        proposal = owner_declaration_proposal(project, source, catalog, account.user_id, builder_profile)
        if proposal is None:
            return None
        statement, _ = proposal
    else:
        from studio_runtime.authorized_source_declaration import validate_authorized_statement
        statement = authorized['statement']
        frozen = project / '.fedops-studio/android-published' / source['sourceReleaseBundleSha256'] / 'source'
        verify = configured_declaration_verifier(source)
        if statement['reviewer'] != account.user_id or not verify(account.user_id, canonical_bytes(statement), authorized['signature']):
            return None
        validate_authorized_statement(statement, frozen, source)
    authorization_digest = digest(authorized) if authorized is not None else None
    if receipt['sourceIdentityDigest'] == source['sourceIdentityDigest']:
        if not receipt.get('conversionRunId'):
            return None
        old = conversion_run(project_id, account.account_key, receipt['conversionRunId'])['result']
        if (old.get('builderProfile') == builder_profile
                and authorization_digest is not None
                and old.get('externalDeclarationAuthorizationDigest') == authorization_digest):
            return None
    identity = conversion_identity(project, source, catalog, builder_profile)
    identity['externalDeclarationStatementDigest'] = digest(statement)
    return digest({'conversion': identity, 'artifactSetId': artifact['artifactSetId'],
                   'manifestSha256': artifact['manifestSha256'], 'publishedSnapshotDigest': receipt['snapshotDigest']}), identity


def start_release_conversion(project, account, session, project_id, release_id, idempotency_key, builder_profile="inference", *, expected_identity=None):
    from studio_runtime.android_source_jobs import ConversionClaim,persist_snapshot_draft,verified_conversion_artifact
    from studio_runtime.device_contract_snapshot import canonical_bytes, digest
    from studio_runtime.jobs import utc_now
    if builder_profile not in ('inference','ort-training-v1'):raise ValueError('BUILDER_PROFILE_UNSUPPORTED')
    root=output_root()
    source,inventory,model,prefix,runtime_inventory,catalog=exact_source(project,account,session,project_id,release_id, owner_only=expected_identity is not None)
    from studio_runtime.authorized_source_declaration import configured_external_declaration
    authorized = configured_external_declaration(source)
    if authorized is not None and authorized['statement']['reviewer'] != account.user_id:
        raise PermissionError('EXTERNAL_DECLARATION_UNAUTHORIZED')
    # Preserve already-approved immutable historical runs when no new declaration is selected.
    from .source_identity import reconciled_run_matches, session_authority
    for previous in conversion_runs(project_id,account.account_key):
        frozen=(previous.get('result') or {}).get('sourceProvenance') or {}
        if (expected_identity is None and authorized is None and previous.get('status')=='succeeded' and (previous.get('result') or {}).get('builderProfile')==builder_profile
                and frozen.get('serverId')!=source['serverId'] and reconciled_run_matches(previous,source,session_authority(session))):
            return previous
    identity=conversion_identity(project,source,catalog,builder_profile)
    if expected_identity is not None:
        proposal = (authorized['statement'], None) if authorized is not None else owner_declaration_proposal(
            project, source, catalog, account.user_id, builder_profile)
        if proposal is None:
            raise ValueError('CONVERSION_CONFIRMATION_STALE')
        statement, parent = proposal
        if {**identity, 'externalDeclarationStatementDigest': digest(statement)} != expected_identity:
            raise ValueError('CONVERSION_CONFIRMATION_STALE')
        from studio_runtime.source_declaration_signing import issue_declaration
        assertion = None
        if parent is not None:
            endpoint = prefix + '/releases/' + quote_segment(release_id) + '/source-declaration-assertion'
            assertion = source_request(session, endpoint, method='POST', payload=dict(
                candidate=canonical_bytes(statement).decode('utf-8'), source=source,
                converterDigest=source['configurationDigest'], confirmation=True))
        authorized = issue_declaration(source, statement, assertion=assertion, parent=parent)
        if parent is not None:
            live, *_ = exact_source(project, account, session, project_id, release_id,
                                    cached_only=True, owner_only=True)
            if live['sourceIdentityDigest'] != source['sourceIdentityDigest']:
                raise ValueError('CONVERSION_CONFIRMATION_STALE')
    if authorized is not None:
        identity['externalDeclarationAuthorizationDigest'] = digest(authorized)
    semantic_evidence = None
    if authorized is not None and builder_profile == 'ort-training-v1':
        from studio_runtime.verified_prepared_source import request_configured_evidence
        semantic_evidence = request_configured_evidence(source, authorized)
        if semantic_evidence is not None:
            identity['semanticCertificateId'] = semantic_evidence['certificate']['evidenceId']
    claim=ConversionClaim(root,identity)

    def validated(run):
        checked_release_bundle(root,run['result'])
        draft=persist_snapshot_draft(root,run)
        return {**run,'result':{**run['result'],'snapshotDraft':draft,'commandIdentityDigest':claim.key}}

    with _START_LOCK,claim.lock():
        record=claim.read()
        if record:
            previous=record['run']
            if previous['status']=='succeeded':
                previous=validated(previous);claim.save(previous,idempotency_key);return previous
            current=next((r for r in conversion_runs(project_id,account.account_key) if r['runId']==previous['runId']),previous)
            if current['status'] in ('queued','running'):
                claim.save(current,idempotency_key);return current
            # A completed immutable Bundle may precede its history commit when a
            # Pod stops. Recover technical metadata, never rerun or overwrite it.
            result_path=root/source['sourceIdentityDigest']/previous['runId']/'complete/result.json'
            if result_path.exists():
                result=json.loads(result_path.read_text())
                if result.get('sourceIdentityDigest')!=source['sourceIdentityDigest']:raise ValueError('SOURCE_COMMAND_IDENTITY_MISMATCH')
                recovered=validated({**previous,'status':'succeeded','exitCode':0,'result':result,'endedAt':utc_now()})
                claim.save(recovered,idempotency_key);return recovered
            failure=(current.get('result') or {}).get('conversionFailure') or {}
            if idempotency_key in record.get('requestKeys',[]) or failure.get('retryable') is False:
                claim.save(current,idempotency_key);return current
        # Migrate valid pre-command history without relabelling another scope or
        # Source. Each adoption still verifies every Artifact and its Draft.
        for old in RUN_MANAGER.list_for(project_id,namespace=account.account_key):
            if old.get('kind') != 'generic-device-artifact-verify': continue
            result=old.get('result') or {}
            same=result.get('sourceIdentityDigest')==source['sourceIdentityDigest'] and result.get('builderProfile','inference')==builder_profile
            if idempotency_key and result.get('idempotencyKey')==idempotency_key and not same:raise ValueError('IDEMPOTENCY_SOURCE_CONFLICT')
            if not same:continue
            if result.get('commandIdentityDigest') not in ((None,claim.key) if authorized is None else (claim.key,)):continue
            if old['status']=='succeeded':
                old=validated(old);claim.save(old,idempotency_key);return old
            if old['status'] in ('queued','running'):
                claim.save(old,idempotency_key);return old
            if idempotency_key and result.get('idempotencyKey')==idempotency_key:return old

        # P2A8_RUN_INIT_COMPAT_V2: conversion-local result bootstrap.
        # The shared Main WorkspaceRunManager has no initial_result or allow_parallel.
        initial_run_result = dict(
            sourceProvenance=source,
            sourceIdentityDigest=source['sourceIdentityDigest'],
            idempotencyKey=idempotency_key,
            builderProfile=builder_profile,
            commandIdentityDigest=claim.key,
        )

        def operation(run):
            # Initialize the actual mutable Run before first progress/worker side effect.
            previous_result = run.result
            if previous_result is not None and not isinstance(previous_result, dict):
                raise RuntimeError('CONVERSION_RUN_RESULT_SCHEMA_MISMATCH')
            for field, expected in initial_run_result.items():
                if field in (previous_result or {}) and previous_result[field] != expected:
                    raise RuntimeError('CONVERSION_RUN_IDENTITY_MISMATCH')
            run.result = {**initial_run_result, **(previous_result or {})}
            phase='source';retryable=True
            with claim.lease():
                def progress(stage,percent,message):
                    RUN_MANAGER.update_progress(run,stage=stage,percent=percent,message=message)
                    with claim.lock():claim.save(run.serialize())
                try:
                    progress('preparing',5,'Verifying current Main Published Source')
                    def recheck():
                        current,*_=exact_source(project,account,session,project_id,release_id)
                        if current['sourceIdentityDigest']!=source['sourceIdentityDigest']:raise ValueError('SOURCE_RELEASE_CHANGED')
                    recheck()
                    frozen=project/'.fedops-studio/android-published'/source['sourceReleaseBundleSha256']/'source'
                    directory=prepare_source_job(root,run.run_id,frozen,source,inventory,runtime_inventory,catalog)
                    from studio_runtime.android_source import atomic_json
                    atomic_json(directory/'builder-request.json',{'builderProfile':builder_profile})
                    if authorized is not None:
                        atomic_json(directory/'authorized-declaration.json',authorized)
                    if semantic_evidence is not None:
                        atomic_json(directory/'semantic-evidence.json',semantic_evidence)
                    phase='checkpoint';progress('preparing',10,'Downloading bound ModelVersion and verifying SHA')
                    download_authenticated_fedops_artifact(session,prefix+'/models/'+quote_segment(model['modelVersionId'])+'/artifact',
                        directory/'input/model_release/model.safetensors.pending',expected_size=model['size'],expected_sha256=source['checkpointSha256'])
                    phase='converter';progress('exporting',30,'Building and verifying Generic ONNX/ORT Artifacts')
                    result=execute_source_job(directory,project)
                    phase='source-recheck';recheck();result['idempotencyKey']=idempotency_key
                    phase='artifact-persistence';progress('exporting',85,'Persisting immutable Bundle and inventory')
                    complete_source_job(directory,result)
                    ready={**run.serialize(),'status':'succeeded','exitCode':0,'result':result,'endedAt':utc_now()}
                    phase='snapshot-draft';ready=validated(ready)
                    artifact=verified_conversion_artifact(root,ready)
                    RUN_MANAGER.append(run,f"VERIFIED_LOCAL: {len(artifact['files'])} files verified; Snapshot Draft persisted. No approval/publication.\n")
                    run.result=ready['result'];progress('completed',100,'VERIFIED_LOCAL; independent approval and Runtime certification still required')
                    ready={**run.serialize(),'status':'succeeded','exitCode':0,'endedAt':utc_now()}
                    with claim.lock():claim.save(ready)
                    return ready['result']
                except Exception as error:
                    if isinstance(error, PermissionError):
                        code = 'SOURCE_ACCESS_DENIED_OR_SESSION_EXPIRED'
                    elif isinstance(error, ModuleNotFoundError):
                        missing = error.name or ''
                        code = (
                            'CONVERTER_RUNTIME_COMPONENT_MISSING'
                            if missing == 'studio_runtime'
                            or missing.startswith('studio_runtime.')
                            else 'SOURCE_DEPENDENCY_MISSING'
                        )
                    else:
                        code = str(error).split(':', 1)[0]
                    if not code.isupper() or not code.replace('_','').isalnum():code='SOURCE_CONVERSION_FAILED'
                    retryable=not code.startswith(('UNSUPPORTED_','MISSING_','PARAMETER_','RUNTIME_CAPABILITY_','SOURCE_IDENTITY_'))
                    run.result={**(run.result or {}),'conversionFailure':dict(code=code,stage=phase,retryable=retryable)}
                    RUN_MANAGER.append(run,f'{phase}: {code}\n')
                    with claim.lock():claim.save({**run.serialize(),'status':'failed','exitCode':1,'endedAt':utc_now()})
                    raise RuntimeError(code) from None

        run=RUN_MANAGER.start_operation(kind='generic-device-artifact-verify',local_project_id=project_id,
            namespace=account.account_key,command='Verify Main Published Release & Convert',operation=operation,
            # No unsupported RunManager keyword arguments; parallel jobs are not forced.
            initial_output='Owner Verify command: Source → Conversion → verified immutable Bundle → Snapshot Draft. No approval or publication.\n')
        # The claim is locked by the enclosing with-block. Persist conversion
        # identity even if the background operation has not started yet.  The
        # worker writes the same identity into its real Run before progress.
        if not isinstance(run, dict):
            raise RuntimeError('CONVERSION_RUN_RECEIPT_SCHEMA_MISMATCH')
        receipt_result = run.get('result')
        if receipt_result is not None and not isinstance(receipt_result, dict):
            raise RuntimeError('CONVERSION_RUN_RESULT_SCHEMA_MISMATCH')
        for field, expected in initial_run_result.items():
            if field in (receipt_result or {}) and receipt_result[field] != expected:
                raise RuntimeError('CONVERSION_RUN_IDENTITY_MISMATCH')
        run = {**run, 'result': {**initial_run_result, **(receipt_result or {})}}
        claim.save(run,idempotency_key)
        return run


def verify_current_release(project,account,session,project_id,idempotency_key,builder_profile='ort-training-v1', *, expected_identity=None):
    # Resolve the current Main authority, never a frontend Release hint.
    context=resolve_release_context(project,account,session,project_id)
    if context.get('status')!='resolved' or not context.get('release') or not context.get('conversionSupported'):
        reasons=context.get('reasonCodes') or ['EXACT_RELEASE_NOT_VERIFIED']
        raise ValueError(reasons[0])
    return start_release_conversion(project,account,session,project_id,context['release']['releaseId'],idempotency_key,builder_profile,expected_identity=expected_identity)
