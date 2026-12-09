"""Session-authorized source-bound Snapshot review. No implicit Registry writes."""
import re
from .source_conversion import exact_source, output_root, conversion_run
from studio_runtime.android_conversion_jobs import RUN_MANAGER
from studio_runtime.android_source_snapshot import build_source_snapshot, source_snapshot_root
from studio_runtime.device_contract_snapshot_records import record_paths, load_pending_snapshot_record, load_approved_snapshot_record
from studio_runtime.device_runtime_capabilities import runtime_capability_gap
from ..federated_learning.device_artifact_local_verify import snapshot_store_root
from ..federated_learning.device_contract_approval import is_reviewer, submit_snapshot_review, approve_snapshot_review

# Live API capability discovery replaces assumptions about Registry support.


def source_snapshot(project, account, session, project_id, run_id):
    try:
        run = conversion_run(project_id,account.account_key,run_id)
    except KeyError:
        raise ValueError('SOURCE_CONVERSION_RUN_NOT_FOUND') from None
    if run.get('localProjectId') != project_id:
        raise ValueError('SOURCE_CONVERSION_RUN_NOT_FOUND')
    source = (run.get('result') or {}).get('sourceProvenance')
    if not isinstance(source,dict):
        raise ValueError('SOURCE_BOUND_CONVERSION_REQUIRED')
    current, *_ = exact_source(project,account,session,project_id,source['releaseId'])
    from .source_identity import reconciled_run_matches, session_authority
    if not reconciled_run_matches(run,current,session_authority(session)):
        raise ValueError('SOURCE_REVIEW_CONTEXT_CHANGED')
    snapshot = build_source_snapshot(output_root(),run)
    return snapshot, source_snapshot_root(snapshot_store_root(),source)


def source_review_status(project,account,session,project_id,run_id):
    snapshot, root = source_snapshot(project,account,session,project_id,run_id)
    identity = snapshot['modelIdentity']; keys = dict(task_id=identity['taskId'],
        model_version_id=identity['modelVersionId'],snapshot_digest=snapshot['snapshotDigest'])
    paths = record_paths(root,**keys)
    from .owner_review import load_owner_review, review_path
    from .source_conversion import conversion_run
    state='not-submitted';approval_digest=None;owner=None
    if paths['pending'].exists():
        if load_pending_snapshot_record(root,**keys)['snapshot']!=snapshot:raise ValueError('SOURCE_PENDING_SNAPSHOT_CHANGED')
        state='pending-review'
    if review_path(root,snapshot).exists() or review_path(root,snapshot).is_symlink():
        owner=load_owner_review(root,snapshot,conversion_run(project_id,account.account_key,run_id))
        state='OWNER_REVIEW_APPROVED';approval_digest=owner['approvalRecordDigest']
    reasons=[]
    from .source_registry import publication_review
    proof=publication_review(root,snapshot,conversion_run(project_id,account.account_key,run_id))
    approval_digest=proof['approvalRecordDigest']
    state='TASK_AUTHORIZED'
    required = set(snapshot['contracts']['runtimeRequirements']['requiredCapabilities'])
    from studio_runtime.device_runtime_capabilities import GENERATABLE_ARTIFACT_KINDS
    server_policy = snapshot['contracts']['runtimeRequirements'].get('publicationPolicy')
    if not server_policy and 'full-model-training' in required and 'full-model-training' not in GENERATABLE_ARTIFACT_KINDS:
        reasons.append('FULL_MODEL_TRAINING_ARTIFACTS_NOT_GENERATED')
    try:
        requirements=snapshot['contracts']['runtimeRequirements']
        if requirements.get('targetSelection') == 'selected':
            from studio_runtime.android_source_registry import registry_runtime
            target,evidence,_=registry_runtime(snapshot)
            runtime={'targetId':target['id'],'targetVersion':target['version'],'evidenceDigest':evidence['evidenceDigest'],
                'evidenceKind':evidence['scope'],'artifactCapabilities':evidence['capabilities'],
                'missingCapabilities':[],'capabilityCheckCode':None,'approvedTargetSelected':True,
                'diagnosticOnly':False,'deviceInferenceVerified':evidence['scope']=='device-runtime',
                'deviceTrainingVerified':evidence['scope']=='device-runtime' and 'full-model-training' in evidence['capabilities']}
        else:
            runtime = runtime_capability_gap(requirements)
        if not runtime['approvedTargetSelected']: reasons.append('RUNTIME_TARGET_REQUIRED')
        if runtime['capabilityCheckCode']: reasons.append(runtime['capabilityCheckCode'])
        if runtime.get('evidenceKind') == 'pinned-source-abi-audit':
            reasons.append('ANDROID_ABI_ORT_DEVICE_EVIDENCE_REQUIRED')
    except (ValueError,RuntimeError,OSError,KeyError) as error:
        code=str(error).split(':',1)[0]
        if code.isupper() and code.replace('_','').isalnum(): reasons.append(code)
        runtime = {'approvedTargetSelected':False,'artifactCapabilities':[],
            'missingCapabilities':snapshot['contracts']['runtimeRequirements']['requiredCapabilities'],
            'evidenceKind':'unavailable','evidenceDigest':None,'deviceInferenceVerified':False,
            'deviceTrainingVerified':False}
        reasons.append('RUNTIME_CAPABILITY_EVIDENCE_UNAVAILABLE')
    registry_reasons=[]
    try:
        from .source_registry import registry_capabilities
        discovered = registry_capabilities(session,identity['taskId'])
        if server_policy and 'server-artifact-publication-v1' not in discovered.get('publicationPolicies',[]):
            raise ValueError('REGISTRY_SERVER_PUBLICATION_POLICY_UNSUPPORTED')
    except (ValueError,PermissionError) as exc:
        registry_reasons.append(str(exc) if isinstance(exc,ValueError) else 'REGISTRY_ACCESS_DENIED')
    reasons.extend(registry_reasons)
    return {'reviewPolicy':'TASK_AUTHORIZED','ownerReview':owner,'runId':run_id,'sourceIdentityDigest':snapshot['sourceBinding']['sourceIdentityDigest'],
        'bundleSha256':snapshot['sourceBinding']['bundleSha256'],'model':identity,
        'provider':snapshot['executionEvidence']['provider'],
        'serverVerification': snapshot['contracts']['runtimeRequirements'].get('serverVerification'),
        'deviceCertification': {'status':'not-certified','reasonCodes':['ANDROID_ABI_ORT_DEVICE_EVIDENCE_REQUIRED'],
            'activationAllowed':False},
        'snapshot':{'schemaVersion':'2.0.0','snapshotDigest':snapshot['snapshotDigest'],
            'status':state,'reviewerEligible':False,'sourceBound':True,
            'approvalRecordDigest':approval_digest},'runtime':runtime,
        'verification':{'ready':True,'mode':'verified-release-bundle'},
        'publication':{'ready':not reasons,'reasonCodes':reasons,'status':'blocked' if reasons else 'ready-to-register'},
        'registry':{'status':'blocked' if reasons else 'ready-to-register','reasonCodes':registry_reasons,'artifactSetId':None},
        'deviceInferenceVerified':False,'deviceTrainingVerified':False}


def submit_source_review(project,account,session,project_id,run_id,snapshot_digest):
    snapshot, root = source_snapshot(project,account,session,project_id,run_id)
    if snapshot['snapshotDigest'] != snapshot_digest:
        raise ValueError('REVIEWED_SOURCE_SNAPSHOT_DIGEST_MISMATCH')
    submit_snapshot_review(project,account.user_id,session=session,store_root=root,
        source_snapshot=snapshot,
        source_revalidator=lambda:source_snapshot(project,account,session,project_id,run_id)[0])
    return source_review_status(project,account,session,project_id,run_id)


def approve_source_review(project,account,session,project_id,run_id,reviewed_digest,acknowledge):
    snapshot, root = source_snapshot(project,account,session,project_id,run_id)
    if snapshot['snapshotDigest'] != reviewed_digest:
        raise ValueError('REVIEWED_SOURCE_SNAPSHOT_DIGEST_MISMATCH')
    approve_snapshot_review(project,account.user_id,session=session,store_root=root,
        reviewed_digest=reviewed_digest,acknowledge=acknowledge,source_snapshot=snapshot,
        source_revalidator=lambda:source_snapshot(project,account,session,project_id,run_id)[0])
    return source_review_status(project,account,session,project_id,run_id)


def reviewer_source_snapshot(account, session, project_id, run_id, source_account_key, snapshot_digest):
    """Exact pending Snapshot access, never access to another account's mutable Workspace."""
    from ..federated_learning.device_contract_approval import _snapshot_account
    from ...integrations.fedops_web import fedops_request, quote_segment
    from ...server_profiles import session_server
    _snapshot_account(account.user_id, session, reviewer=True)
    if not re.fullmatch(r'account-[a-zA-Z0-9_-]+', source_account_key or ''):
        raise ValueError('SOURCE_REVIEW_ACCOUNT_INVALID')
    if source_account_key == account.account_key:
        raise PermissionError('INDEPENDENT_SNAPSHOT_REVIEW_REQUIRED')
    try:
        run = conversion_run(project_id, source_account_key, run_id)
    except KeyError:
        raise ValueError('SOURCE_REVIEW_RUN_NOT_FOUND') from None
    source = (run.get('result') or {}).get('sourceProvenance') or {}
    if (run.get('status') != 'succeeded' or source.get('accountKey') != source_account_key or
            source.get('localProjectId') != project_id or source.get('serverId') != session_server(session).id):
        raise PermissionError('SOURCE_REVIEW_SCOPE_MISMATCH')
    snapshot = build_source_snapshot(output_root(), run)
    if snapshot['snapshotDigest'] != snapshot_digest:
        raise ValueError('REVIEWED_SOURCE_SNAPSHOT_DIGEST_MISMATCH')
    root = source_snapshot_root(snapshot_store_root(), source)
    try:
        pending = load_pending_snapshot_record(root, task_id=source['taskId'],
            model_version_id=source['modelVersionId'], snapshot_digest=snapshot_digest)
    except FileNotFoundError:
        raise ValueError('SOURCE_SNAPSHOT_NOT_SUBMITTED') from None
    if pending['snapshot'] != snapshot:
        raise ValueError('SOURCE_PENDING_SNAPSHOT_CHANGED')
    from studio_runtime.device_contract_snapshot_records import revocation_path
    if revocation_path(root, task_id=source['taskId'], model_version_id=source['modelVersionId'], snapshot_digest=snapshot_digest).exists():
        raise ValueError('SOURCE_SNAPSHOT_REJECTED_OR_REVOKED')
    if pending['pendingRecord']['submissionAudit']['submittedByFedOpsUserId'] == account.user_id:
        raise PermissionError('INDEPENDENT_SNAPSHOT_REVIEW_REQUIRED')
    # Main enforces the reviewer's read permission using the reviewer's own session.
    remote = fedops_request(session, 'task-releases/tasks/' + quote_segment(source['taskId']) + '/published')
    task = remote.get('task') or {}; model = remote.get('model') or {}
    if (task.get('taskId') != source['taskId'] or remote.get('status') != 'published' or
            remote.get('releaseId') != source['releaseId'] or remote.get('revision') != source['revision'] or
            remote.get('bundleSha256') != source['sourceReleaseBundleSha256'] or
            remote.get('manifestSha256') != source['sourceReleaseManifestSha256'] or
            model.get('modelVersionId') != source['modelVersionId'] or
            model.get('sha256') != source['checkpointSha256'] or
            model.get('parameterSignatureFingerprint') != source['parameterSignatureFingerprint']):
        raise ValueError('SOURCE_REVIEW_PUBLISHED_IDENTITY_CHANGED')
    if (task.get('permissions') or {}).get('isOwner') is True:
        raise PermissionError('INDEPENDENT_SNAPSHOT_REVIEW_REQUIRED')
    return snapshot, root


def approve_reviewer_source(account, session, project_id, run_id, source_account_key, snapshot_digest, acknowledge):
    from pathlib import Path
    import os
    def current():
        return reviewer_source_snapshot(account, session, project_id, run_id, source_account_key, snapshot_digest)
    snapshot, root = current()
    # Source-native approval only needs immutable Snapshot evidence, never an Owner project directory.
    record = approve_snapshot_review(Path(os.environ.get('WORKSPACE_DIR', '/workspace')), account.user_id,
        session=session, store_root=root, reviewed_digest=snapshot_digest, acknowledge=acknowledge,
        source_snapshot=snapshot, source_revalidator=lambda: current()[0])
    return {'snapshot': {'snapshotDigest': snapshot_digest, 'status': 'approved',
        'approvalRecordDigest': record['approvalRecordDigest']},
        'deviceInferenceVerified': False, 'deviceTrainingVerified': False}
