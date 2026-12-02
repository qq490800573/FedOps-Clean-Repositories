import hashlib,json,tempfile,unittest
from pathlib import Path
from studio_runtime.federated_learning import participant_session_identity
from studio_runtime.federated_task import source_fingerprint, _persist_readiness
class IdentityTests(unittest.TestCase):
 def test_new_readiness_preserves_checker_digest_and_attests_only_verified_source(self):
  with tempfile.TemporaryDirectory() as d:
   root=Path(d);self.project(root);outputs=root/'local_model';outputs.mkdir();(outputs/'weights.pth').write_bytes(b'trained')
   raw=source_fingerprint(root,include_runtime_outputs=True);canonical=source_fingerprint(root)
   report={'ok':True,'mode':'participation','sourceFingerprint':raw,'checkerVersion':'5.0.0'}
   _persist_readiness(root,'participation',json.dumps(report))
   saved=json.loads((root/'.fedops-studio/readiness-participation.json').read_text())
   self.assertEqual(saved['sourceFingerprint'],canonical);self.assertEqual(saved['checkerSourceFingerprint'],raw)
   (root/'new-source.py').write_text('changed after checker')
   with self.assertRaisesRegex(ValueError,'Source changed during Readiness'):_persist_readiness(root,'participation',json.dumps(report))
 def project(self,root):
  (root/'model_release').mkdir(parents=True);(root/'.fedops-studio').mkdir()
  (root/'model_release/model.safetensors').write_bytes(b'unit-test-checkpoint-bytes')
  (root/'model_release/manifest.json').write_text(json.dumps({'parameterSignature':{'fingerprint':'abi-1'}}))
  (root/'.fedops-studio/task-binding.json').write_text(json.dumps({'schemaVersion':1,'releaseId':'R1','bundleSha256':'source-1'}))
 def manifest(self,root):
  return {'release':{'releaseId':'R1','bundleSha256':'source-1','sourceFingerprint':source_fingerprint(root)},
   'globalModel':{'sha256':hashlib.sha256(b'unit-test-checkpoint-bytes').hexdigest(),'parameterSignatureFingerprint':'abi-1'}}
 def test_same_project_stable_separate_projects_distinct_and_real_checkpoint_hashed(self):
  with tempfile.TemporaryDirectory() as d:
   one=Path(d)/'one';two=Path(d)/'two';self.project(one);self.project(two)
   a=participant_session_identity(one,self.manifest(one));b=participant_session_identity(one,self.manifest(one));c=participant_session_identity(two,self.manifest(two))
   self.assertEqual(a,b);self.assertNotEqual(a['runtimeInstanceId'],c['runtimeInstanceId'])
   self.assertEqual(a['checkpointSha256'],hashlib.sha256(b'unit-test-checkpoint-bytes').hexdigest())
 def test_missing_checkpoint_rejected_before_session_issue(self):
  with tempfile.TemporaryDirectory() as d:
   with self.assertRaises(FileNotFoundError):participant_session_identity(Path(d),{})
 def test_training_output_ignored_but_changed_source_and_checkpoint_rejected(self):
  with tempfile.TemporaryDirectory() as d:
   root=Path(d);self.project(root);(root/'model.py').write_text('original source')
   manifest=self.manifest(root)
   output=root/'local_model/task';output.mkdir(parents=True);(output/'weights.pth').write_bytes(b'not-source')
   participant_session_identity(root,manifest)
   (root/'model.py').write_text('Owner draft with same binding and ABI')
   with self.assertRaisesRegex(ValueError,'PUBLISHED_SOURCE_MISMATCH'):participant_session_identity(root,manifest)
   (root/'model.py').write_text('original source');(root/'model_release/model.safetensors').write_bytes(b'wrong-checkpoint')
   with self.assertRaisesRegex(ValueError,'PUBLISHED_CHECKPOINT_OR_ABI_MISMATCH'):participant_session_identity(root,manifest)
if __name__=='__main__':unittest.main()
