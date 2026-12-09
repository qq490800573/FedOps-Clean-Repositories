"""Single global Android Artifact review rule. No deployment/client policy switch."""
import json, re, logging
from datetime import datetime, timezone
from studio_runtime.device_contract_snapshot import digest, verify_snapshot
from studio_runtime.device_contract_snapshot_records import record_paths, checked_path, load_pending_snapshot_record
from studio_runtime.android_source_jobs import verified_conversion_artifact
from ..federated_learning.device_contract_approval import _immutable_create, _snapshot_account
POLICY='OWNER_MANAGED'

def review_policy():return POLICY

def review_path(root,snapshot):
    m=snapshot['modelIdentity'];p=record_paths(root,m['taskId'],m['modelVersionId'],snapshot['snapshotDigest'])['pending']
    return p.parent.parent/'owner-reviews'/p.name

def technical(run,snapshot):
    from .source_conversion import output_root
    verify_snapshot(snapshot)
    artifact=verified_conversion_artifact(output_root(),run)
    source=snapshot['sourceBinding']['sourceProvenance'];b=snapshot['sourceBinding']
    if (artifact.get('conversionRunId')!=b['conversionRunId'] or run['runId']!=b['conversionRunId'] or
        artifact.get('sourceIdentityDigest')!=source['sourceIdentityDigest'] or artifact.get('archiveSha256')!=b['bundleSha256'] or
        not artifact.get('files') or any(f.get('status')!='verified' for f in artifact['files'])):
        raise ValueError('OWNER_REVIEW_ARTIFACT_INTEGRITY_REQUIRED')
    return artifact

def load_owner_review(root,snapshot,run):
    path=review_path(root,snapshot);checked_path(path.parent)
    if path.is_symlink():raise ValueError('OWNER_REVIEW_SYMLINK_REJECTED')
    record=json.loads(path.read_text());value={k:v for k,v in record.items() if k!='approvalRecordDigest'}
    s=snapshot['sourceBinding']['sourceProvenance'];a=technical(run,snapshot)
    expected={'schemaVersion':'1.0.0','reviewType':POLICY,'policy':POLICY,'decision':'APPROVED','status':'OWNER_REVIEW_APPROVED',
        'taskId':s['taskId'],'accountKey':s['accountKey'],'releaseId':s['releaseId'],'runId':run['runId'],
        'snapshotDigest':snapshot['snapshotDigest'],'sourceIdentityDigest':s['sourceIdentityDigest'],
        'verificationBundleId':a['verificationBundleId'],'modelVersionId':s['modelVersionId'],'artifactBundleSha256':a['archiveSha256'],'artifactInventoryDigest':digest(a['files'])}
    if (set(value)!=set(expected)|{'reviewerIdentity','timestamp'} or any(value.get(k)!=v for k,v in expected.items()) or
        not re.fullmatch('[a-f0-9]{24}',str(value.get('reviewerIdentity',''))) or record.get('approvalRecordDigest')!=digest(value)):
        raise ValueError('OWNER_REVIEW_RECORD_MISMATCH')
    datetime.fromisoformat(value['timestamp'])
    pending=load_pending_snapshot_record(root,task_id=s['taskId'],model_version_id=s['modelVersionId'],snapshot_digest=snapshot['snapshotDigest'])
    if pending['snapshot']!=snapshot or pending['pendingRecord']['submissionAudit']['submittedByFedOpsUserId']!=value['reviewerIdentity']:
        raise ValueError('OWNER_REVIEW_SOURCE_OWNER_MISMATCH')
    return record

class OwnerReviewFailure(ValueError):
    def __init__(self,code,check,exception_type,status=409):
        super().__init__(code)
        self.code,self.check,self.exception_type,self.status=code,check,exception_type,status


def confirm_owner_review(project,account,session,project_id,run_id,snapshot_digest,confirmed):
    stage='confirmation'
    try:
        if confirmed is not True:raise ValueError('OWNER_REVIEW_CONFIRMATION_REQUIRED')
        from .source_review import source_snapshot
        from .source_conversion import conversion_run
        from ..federated_learning.device_contract_approval import submit_snapshot_review,ApprovalError
        stage='source-context'
        snapshot,root=source_snapshot(project,account,session,project_id,run_id)
        s=snapshot['sourceBinding']['sourceProvenance']
        if snapshot['snapshotDigest']!=snapshot_digest:raise ValueError('OWNER_REVIEW_SNAPSHOT_MISMATCH')
        if s['accountKey']!=account.account_key or s['localProjectId']!=project_id:raise PermissionError('OWNER_REVIEW_ACCOUNT_MISMATCH')
        stage='main-owner-session';_snapshot_account(account.user_id,session)
        stage='artifact-integrity';run=conversion_run(project_id,account.account_key,run_id);a=technical(run,snapshot)
        path=review_path(root,snapshot)
        paths=record_paths(root,s['taskId'],s['modelVersionId'],snapshot_digest)
        stage='stored-submission'
        if not paths['snapshots'].exists() or not paths['pending'].exists():
            # Never reconstruct past audit evidence beneath an existing approval.
            if path.exists() or path.is_symlink():raise ValueError('OWNER_REVIEW_APPROVED_SUBMISSION_EVIDENCE_MISSING')
            if paths['pending'].exists():raise ValueError('OWNER_REVIEW_STORED_SNAPSHOT_MISSING')
            stage='snapshot-submission'
            # This runs only under the real explicit Confirm Review action. Reuse formal audit writer.
            try:
                submit_snapshot_review(project,account.user_id,session=session,store_root=root,
                    source_snapshot=snapshot,source_revalidator=lambda:source_snapshot(project,account,session,project_id,run_id)[0])
            except ApprovalError as error:
                if str(error)!='SNAPSHOT_REVIEW_ALREADY_SUBMITTED':raise
        stage='pending-record'
        pending=load_pending_snapshot_record(root,task_id=s['taskId'],model_version_id=s['modelVersionId'],snapshot_digest=snapshot_digest)
        if pending['snapshot']!=snapshot or pending['pendingRecord']['submissionAudit']['submittedByFedOpsUserId']!=account.user_id:
            raise PermissionError('OWNER_REVIEW_SOURCE_OWNER_MISMATCH')
        stage='existing-owner-record'
        if path.exists() or path.is_symlink():return load_owner_review(root,snapshot,run)
        stage='source-recheck'
        if source_snapshot(project,account,session,project_id,run_id)[0]!=snapshot:raise ValueError('OWNER_REVIEW_SOURCE_CHANGED')
        record={'schemaVersion':'1.0.0','reviewType':POLICY,'policy':POLICY,'decision':'APPROVED','status':'OWNER_REVIEW_APPROVED',
            'reviewerIdentity':account.user_id,'timestamp':datetime.now(timezone.utc).isoformat(),
            'taskId':s['taskId'],'accountKey':s['accountKey'],'releaseId':s['releaseId'],'runId':run_id,
            'snapshotDigest':snapshot_digest,'sourceIdentityDigest':s['sourceIdentityDigest'],
            'verificationBundleId':a['verificationBundleId'],'modelVersionId':s['modelVersionId'],'artifactBundleSha256':a['archiveSha256'],'artifactInventoryDigest':digest(a['files'])}
        record['approvalRecordDigest']=digest(record);stage='owner-record-write';checked_path(path.parent,create=True)
        try:_immutable_create(path,record)
        except FileExistsError:pass
        stage='owner-record-readback';return load_owner_review(root,snapshot,run)
    except (PermissionError,ValueError,RuntimeError,OSError,KeyError) as error:
        code=str(error).split(':',1)[0]
        if not code.startswith(('OWNER_','SOURCE_','SNAPSHOT_','VERIFIED_','FEDOPS_','AUTHENTICATED_','INVALID_SNAPSHOT_','CONTRACT_')) or not code.isupper() or not code.replace('_','').isalnum() or len(code)>100:
            code='OWNER_REVIEW_'+('EVIDENCE_MISSING' if isinstance(error,FileNotFoundError) else 'EVIDENCE_INVALID' if isinstance(error,(ValueError,KeyError)) else 'STORAGE_UNAVAILABLE' if isinstance(error,OSError) else 'UPSTREAM_UNAVAILABLE')
        status=403 if isinstance(error,PermissionError) else 503 if isinstance(error,OSError) and not isinstance(error,FileNotFoundError) else 409
        logging.getLogger(__name__).warning('owner-review rejected project=%s run=%s check=%s exception=%s code=%s',project_id,run_id,stage,type(error).__name__,code)
        raise OwnerReviewFailure(code,stage,type(error).__name__,status) from None
