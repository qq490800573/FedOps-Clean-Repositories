import os,sys,unittest,json,base64,hashlib,hmac,time,tempfile,subprocess
from pathlib import Path
from types import SimpleNamespace as N
from unittest.mock import patch,Mock
sys.path.insert(0,'/source/services/server/server_manager')
from utils import runtime_control as c
from utils.runtime_bootstrap import release_runtime_readiness_shell
class ControlTests(unittest.TestCase):
 def test_stop_route_rejects_wrong_controller_before_mutating_run(self):
  import ast
  tree=ast.parse(Path('/source/services/server/server_manager/app.py').read_text())
  function=next(n for n in tree.body if isinstance(n,ast.FunctionDef) and n.name=='runtime_stop');function.decorator_list=[]
  control=Mock();control.lock.return_value=__import__('threading').RLock()
  control.identity.side_effect=c.HTTPException(409,detail={'code':'RUNTIME_IDENTITY_MISMATCH'})
  load=Mock();namespace={'runtime_control':control,'TARGET_NAMESPACE':'ns','get_or_create_FLSe':load,'Request':object,'HTTPException':c.HTTPException}
  exec(compile(ast.fix_missing_locations(ast.Module(body=[function],type_ignores=[])),'runtime_stop','exec'),namespace)
  with self.assertRaises(c.HTTPException):namespace['runtime_stop']('test',{'deploymentUid':'wrong','releaseId':'R1'},N())
  load.assert_not_called()
 def test_live_process_proof_survives_sdk_stdout_deserialization(self):
  pod=N(metadata=N(name='pod',deletion_timestamp=None))
  for stdout,expected in [('FEDOPS_RUNTIME_PROOF {"live": true}\n',True),('FEDOPS_RUNTIME_PROOF {"live": false}\n',False),("{'live': True}",False)]:
   with patch.object(c,'identity',return_value=(None,Mock(),None,{})),patch.object(c,'controlled_pods',return_value=[pod]),patch('kubernetes.stream.stream',return_value=stdout):
    self.assertEqual(c.live_campaign('test','ns','run','R1'),expected)
 def deployment(self):return N(metadata=N(name='fl-server-deploy-test',uid='deployment-1',resource_version='7',annotations={}),
  spec=N(replicas=1,template=N(metadata=N(labels={'task_id':'test'},annotations={'fedops.io/release-id':'R1'}),spec=N(containers=[]))),status=N(ready_replicas=0))
 def test_wrong_uid_never_scales(self):
  apps,core=Mock(),Mock();apps.read_namespaced_deployment.return_value=self.deployment()
  with patch.object(c,'apis',return_value=(apps,core)):
   with self.assertRaises(c.HTTPException):c.stop('test','ns',{'deploymentUid':'wrong','releaseId':'R1'})
  apps.patch_namespaced_deployment.assert_not_called()
 def test_ready_false_not_exit_proof(self):
  apps,core=Mock(),Mock();apps.read_namespaced_deployment.return_value=self.deployment()
  with patch.object(c,'apis',return_value=(apps,core)),patch.object(c,'controlled_pods',return_value=[N(metadata=N(uid='pod-1'))]):
   with self.assertRaises(c.HTTPException) as error:c.stop('test','ns',{'deploymentUid':'deployment-1','releaseId':'R1'},timeout=0)
   self.assertEqual(error.exception.detail['code'],'STOP_NOT_PROVEN')
  body=apps.patch_namespaced_deployment.call_args.args[2]
  self.assertEqual(body[0],{'op':'test','path':'/metadata/resourceVersion','value':'7'})
  self.assertEqual(body[-1],{'op':'replace','path':'/spec/replicas','value':0})
 def test_foreign_controller_is_rejected(self):
  apps,core=Mock(),Mock();d=self.deployment()
  apps.list_namespaced_replica_set.return_value=N(items=[N(metadata=N(uid='rs',labels={'task_id':'test'},owner_references=[N(controller=True,kind='Deployment',uid='foreign')]))])
  with self.assertRaises(c.HTTPException) as error:c.controlled_pods(apps,core,d,'ns','test')
  self.assertEqual(error.exception.detail['code'],'REPLICASET_OWNER_MISMATCH')
 def test_missing_control_credential_rejected(self):
  with patch.dict(os.environ,{'FEDOPS_CONTROL_SECRET':'test-only-key'}):
   with self.assertRaises(c.HTTPException):c.authorize(N(headers={}))
 def test_modern_runtime_callback_rejects_missing_wrong_run_and_expired_capability(self):
  snapshot={'contractVersion':'maincompat-python/1','taskId':'task1','allocationId':'alloc1','releaseId':'R1','runId':'run1'}
  d=self.deployment();d.metadata.annotations={'fedops.io/campaign-snapshot':json.dumps(snapshot)}
  proof={'releaseId':'R1','replicas':1}
  claims={**snapshot,'version':3,'purpose':'published-release-runtime','expiresAt':time.time()+60}
  def request():
   body=base64.urlsafe_b64encode(json.dumps(claims).encode()).decode().rstrip('=')
   signature=base64.urlsafe_b64encode(hmac.new(b'test-key',body.encode(),hashlib.sha256).digest()).decode().rstrip('=')
   return N(headers={'x-fedops-runtime-capability':body+'.'+signature})
  with patch.object(c,'identity',return_value=(None,None,d,proof)),patch.dict(os.environ,{'FEDOPS_RUNTIME_ARTIFACT_SECRET':'test-key'}):
   c.authorize_runtime_callback('test','ns',request(),'run1')
   with self.assertRaises(c.HTTPException):c.authorize_runtime_callback('test','ns',N(headers={}),'run1')
   with self.assertRaises(c.HTTPException):c.authorize_runtime_callback('test','ns',request(),'old-run')
   claims['expiresAt']=1
   with self.assertRaises(c.HTTPException):c.authorize_runtime_callback('test','ns',request(),'run1')
 def test_release_probe_checks_exact_bootstrap_identity_without_reimporting_torch(self):
  with tempfile.TemporaryDirectory() as directory:
   root=Path(directory)/'app';python=root/'code/.venv/bin/python';python.parent.mkdir(parents=True)
   python.write_text('#!/bin/sh\nexit 99\n');python.chmod(0o700)
   marker=root/'data/release.identity';marker.parent.mkdir();marker.write_text('a'*64+'  R1\n')
   command=release_runtime_readiness_shell().replace('/app/',str(root)+'/')
   env={**os.environ,'FEDOPS_RELEASE_ARCHIVE_SHA256':'a'*64,'FEDOPS_RELEASE_ID':'R1'}
   self.assertEqual(subprocess.run(['/bin/sh','-c',command],env=env).returncode,0)
   marker.write_text('b'*64+'  R1\n');self.assertNotEqual(subprocess.run(['/bin/sh','-c',command],env=env).returncode,0)
   marker.unlink();self.assertNotEqual(subprocess.run(['/bin/sh','-c',command],env=env).returncode,0)
if __name__=='__main__':unittest.main()
