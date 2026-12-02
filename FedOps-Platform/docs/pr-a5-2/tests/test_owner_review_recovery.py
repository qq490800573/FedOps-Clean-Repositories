import json,os,tempfile,unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch
from studio_api.features.android_conversion.owner_review import confirm_owner_review,OwnerReviewFailure,review_path
from studio_runtime.device_contract_snapshot_records import record_paths

class OwnerRecoveryTest(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory();self.addCleanup(self.temp.cleanup)
        self.project=Path(self.temp.name)/'project';self.project.mkdir();self.root=Path(self.temp.name)/'store'
        rows=json.loads(Path(os.environ['FEDOPS_REVIEW_FIXTURES']).read_text())
        self.row=next(r for r in rows if r['run']['runId']=='20026eaa-46a9-4446-b1b9-9f804bab3d25')
        self.snapshot=self.row['snapshot'];s=self.snapshot['sourceBinding']['sourceProvenance'];self.account=SimpleNamespace(user_id='6aeaa8cddc6b63b77a188da5',account_key=s['accountKey']);self.project_id=s['localProjectId'];self.run_id=self.row['run']['runId']
        for target,value in [('studio_api.features.android_conversion.source_review.source_snapshot',(self.snapshot,self.root)),('studio_api.features.android_conversion.source_conversion.conversion_run',self.row['run']),('studio_api.features.android_conversion.owner_review.technical',self.row['artifact'])]:
            p=patch(target,return_value=value);p.start();self.addCleanup(p.stop)
        for target in ['studio_api.features.android_conversion.owner_review._snapshot_account','studio_api.features.federated_learning.device_contract_approval._snapshot_account']:
            p=patch(target);p.start();self.addCleanup(p.stop)
    def confirm(self,flag=True,digest=None):return confirm_owner_review(self.project,self.account,{},self.project_id,self.run_id,digest or self.snapshot['snapshotDigest'],flag)
    def test_missing_submission_is_created_only_under_explicit_confirm_and_review_is_idempotent(self):
        with self.assertRaises(OwnerReviewFailure) as error:self.confirm(False)
        self.assertEqual(error.exception.code,'OWNER_REVIEW_CONFIRMATION_REQUIRED');self.assertFalse(self.root.exists())
        first=self.confirm();path=review_path(self.root,self.snapshot);before=path.read_bytes();timestamp=path.stat().st_mtime_ns
        self.assertEqual(first['status'],'OWNER_REVIEW_APPROVED');self.assertEqual(self.confirm(),first);self.assertEqual(path.read_bytes(),before);self.assertEqual(path.stat().st_mtime_ns,timestamp)
    def test_wrong_snapshot_never_submits(self):
        with self.assertRaises(OwnerReviewFailure) as error:self.confirm(digest='0'*64)
        self.assertEqual(error.exception.code,'OWNER_REVIEW_SNAPSHOT_MISMATCH');self.assertFalse(self.root.exists())
    def test_approved_history_missing_submission_is_not_regenerated(self):
        self.confirm();s=self.snapshot['sourceBinding']['sourceProvenance'];paths=record_paths(self.root,s['taskId'],s['modelVersionId'],self.snapshot['snapshotDigest']);paths['snapshots'].unlink()
        with self.assertRaises(OwnerReviewFailure) as error:self.confirm()
        self.assertEqual(error.exception.code,'OWNER_REVIEW_APPROVED_SUBMISSION_EVIDENCE_MISSING');self.assertFalse(paths['snapshots'].exists())
    def test_write_failure_preserves_safe_original_class_and_stage(self):
        with patch('studio_api.features.android_conversion.owner_review._immutable_create',side_effect=OSError('private-secret-path')):
            with self.assertRaises(OwnerReviewFailure) as error:self.confirm()
        self.assertEqual(error.exception.exception_type,'OSError');self.assertEqual(error.exception.check,'owner-record-write');self.assertEqual(error.exception.status,503);self.assertNotIn('private-secret',str(error.exception))
    def test_main_owner_auth_failure_never_submits(self):
        with patch('studio_api.features.android_conversion.owner_review._snapshot_account',side_effect=PermissionError('FEDOPS_ACCOUNT_IDENTITY_MISMATCH')):
            with self.assertRaises(OwnerReviewFailure) as error:self.confirm()
        self.assertEqual(error.exception.status,403);self.assertEqual(error.exception.check,'main-owner-session');self.assertFalse(self.root.exists())
