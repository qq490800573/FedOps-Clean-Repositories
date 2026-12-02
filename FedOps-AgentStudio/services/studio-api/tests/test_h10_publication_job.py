import threading,time,copy
from types import SimpleNamespace
import pytest
from studio_runtime.jobs import WorkspaceRunManager
from studio_api.features.android_conversion import publication_job as job

@pytest.fixture
def setup(tmp_path,monkeypatch):
 manager=WorkspaceRunManager(tmp_path/'history');monkeypatch.setattr(job,'RUN_MANAGER',manager)
 account=SimpleNamespace(account_key='account-fixture',user_id='a'*24);source={'serverId':'canonical','taskId':'b'*24,'releaseId':'release','sourceIdentityDigest':'c'*64}
 monkeypatch.setattr(job,'conversion_run',lambda *a:{'result':{'sourceProvenance':source}})
 monkeypatch.setattr(job,'task_developer',lambda *a:{'currentPublishedReleaseId':source['releaseId'],'registryStatus':'published'})
 monkeypatch.setattr(job,'canonical_session_server_id',lambda s:'canonical')
 manifest={'artifactSetId':'source-'+'d'*64,'files':[{'path':'one'},{'path':'two'}]};remote={'status':'published','artifactSetId':manifest['artifactSetId'],'manifestSha256':job.registry.digest(manifest),'files':manifest['files']}
 monkeypatch.setattr(job.registry,'session_projection',lambda *a:(manifest,{}));counts={'register':0,'publish':0};gate=threading.Event()
 def register(*args):
  counts['register']+=1;args[-1]('inspect',[{'path':'one','state':'verified-existing'}],'two',2);gate.wait(2)
  args[-1]('upload',[{'path':'one','state':'verified-existing'},{'path':'two','state':'uploaded-verified'}],None,2)
 def publish(*args,**kwargs):counts['publish']+=1;return remote
 monkeypatch.setattr(job.registry,'register_source',register);monkeypatch.setattr(job.registry,'publish_source',publish);monkeypatch.setattr(job.registry,'read_registry',lambda *a:remote)
 def start(**kw):return job.start_job(None,account,{},'project','conversion','e'*64,confirm=True,**kw)['job']
 def wait(run):
  for _ in range(200):
   r=manager.get(run['runId'],account.account_key)
   if r['status'] not in ('queued','running'):return r
   time.sleep(.01)
  raise AssertionError('job did not finish')
 yield SimpleNamespace(**locals());gate.set()

def test_disconnected_caller_does_not_cancel_worker_and_click_reuses_persisted_job(setup):
 h=setup;t=time.monotonic();r=h.start();assert time.monotonic()-t<1
 assert h.start()['runId']==r['runId']
 read=job.read_job(None,h.account,{},'project','conversion')['job'];assert read['runId']==r['runId']
 h.gate.set();done=h.wait(r);assert done['status']=='succeeded' and done['result']['artifactSet']['status']=='published'
 assert done['result']['publicationProgress']['uploadedVerified']==1 and done['result']['publicationProgress']['verifiedExisting']==1
 assert h.start()['runId']==r['runId'] and h.counts=={'register':1,'publish':1}
 assert WorkspaceRunManager(h.tmp_path/'history').get(r['runId'],h.account.account_key)['status']=='succeeded'

def test_partial_upload_failure_is_not_auto_retried_and_explicit_resume_keeps_job_identity(setup,monkeypatch):
 h=setup
 def fail(*a):a[-1]('upload',[{'path':'one','state':'uploaded-verified'}],'two',2);raise ValueError('REGISTRY_NETWORK_UNAVAILABLE')
 monkeypatch.setattr(job.registry,'register_source',fail);first=h.wait(h.start());assert first['status']=='failed'
 assert h.start()['runId']==first['runId']
 monkeypatch.setattr(job.registry,'register_source',h.register);h.gate.set();second=h.wait(h.start(resume=True));assert second['status']=='succeeded'
 assert first['result']['binding']['jobId']==second['result']['binding']['jobId'] and second['result']['previousRunId']==first['runId']

def test_publish_timeout_after_server_commit_is_only_read_back_not_republished(setup,monkeypatch):
 h=setup;h.gate.set()
 def unknown(*a,**kwargs):h.counts['publish']+=1;raise ValueError('REGISTRY_NETWORK_UNAVAILABLE')
 monkeypatch.setattr(job.registry,'publish_source',unknown);first=h.wait(h.start());assert first['result']['error']['outcomeUnknown']
 assert WorkspaceRunManager(h.tmp_path/'history').get(first['runId'],h.account.account_key)['result']['commitAttempted'] is True
 second=h.wait(h.start(resume=True));assert second['status']=='succeeded' and h.counts=={'register':1,'publish':1}

def test_unknown_commit_not_published_remains_blocked_without_retry(setup,monkeypatch):
 h=setup;h.gate.set();monkeypatch.setattr(job.registry,'publish_source',lambda *a,**kw:(_ for _ in ()).throw(ValueError('REGISTRY_NETWORK_UNAVAILABLE')))
 h.wait(h.start());monkeypatch.setattr(job.registry,'read_registry',lambda *a:h.remote|{'status':'ready'})
 assert h.wait(h.start(resume=True))['result']['error']['code']=='REGISTRY_PUBLICATION_OUTCOME_UNKNOWN'
 assert h.counts['register']==1

@pytest.mark.parametrize('field',['releaseId','sourceIdentityDigest','snapshotDigest','manifest'])
def test_changed_scope_or_manifest_never_resumes_old_job(setup,monkeypatch,field):
 h=setup;h.gate.set();first=h.wait(h.start())
 # Failed attempt is required for explicit resume identity verification.
 manager=h.manager;manager._runs[first['runId']].status='failed'
 if field in ('releaseId','sourceIdentityDigest'):h.source[field]='different'
 elif field=='manifest':h.manifest['artifactSetId']='source-'+'f'*64
 else:
  with pytest.raises(ValueError):job.start_job(None,h.account,{},'project','conversion','0'*64,confirm=True,resume=True)
  return
 with pytest.raises(ValueError):h.start(resume=True)

def test_revoked_current_authority_cannot_read_or_start(setup,monkeypatch):
 h=setup;monkeypatch.setattr(job,'task_developer',lambda *a:(_ for _ in ()).throw(PermissionError('TASK_DEVELOPER_REQUIRED')))
 with pytest.raises(PermissionError):h.start()
 with pytest.raises(PermissionError):job.read_job(None,h.account,{},'project','conversion')

def test_publication_workers_do_not_replace_original_conversion_run_list(monkeypatch):
 from studio_api.features.android_conversion import source_conversion
 monkeypatch.delenv('FEDOPS_DEVICE_CONVERSION_OUTPUT_DIR',raising=False)
 monkeypatch.setattr(source_conversion,'RUN_MANAGER',SimpleNamespace(list_for=lambda *a,**k:[{'runId':'original','kind':'generic-device-artifact-verify'},{'runId':'job','kind':'artifactset-publication'}]))
 assert [r['runId']for r in source_conversion.conversion_runs('project','account')]==['original']

@pytest.mark.parametrize('timeout',[10,60])
def test_bounded_rpc_timeout_is_explicit_and_default_remains_ten(monkeypatch,timeout):
 from studio_api.integrations import fedops_web
 seen=[]
 class Response:
  status=200;headers={}
  def __enter__(self):return self
  def __exit__(self,*a):pass
  def read(self):return b'{}'
 monkeypatch.setattr(fedops_web,'_auth_open',lambda req,session,timeout:(seen.append(timeout)or Response()))
 assert fedops_web.request_fedops_json({},'http://example.invalid',timeout=timeout)=={}
 assert seen==[timeout]

def test_rpc_timeout_cannot_be_unbounded():
 from studio_api.integrations import fedops_web
 with pytest.raises(ValueError,match='INVALID_HTTP_TIMEOUT'):fedops_web.request_fedops_json({},'http://example.invalid',timeout=999999)


def test_origin_bound_authority_preserves_existing_job_source_scope(setup, monkeypatch):
 h=setup;h.source['serverId']='historical-label'
 monkeypatch.setattr(job,'session_authority',lambda s:{'canonicalServerId':'canonical','historicalServerIds':['historical-label']})
 scope=job._scope(h.account,{},'project','conversion')
 assert scope['serverId']=='historical-label'
 assert scope['sourceIdentityDigest']==h.source['sourceIdentityDigest']

@pytest.mark.parametrize('authority',[None,{'canonicalServerId':'other','historicalServerIds':['historical-label']},{'canonicalServerId':'canonical','historicalServerIds':['unrelated']}])
def test_untrusted_cross_authority_scope_is_rejected(setup,monkeypatch,authority):
 h=setup;h.source['serverId']='historical-label'
 monkeypatch.setattr(job,'session_authority',lambda s:authority)
 with pytest.raises(ValueError,match='REGISTRY_JOB_SCOPE_CHANGED'):
  job._scope(h.account,{},'project','conversion')

def test_source_authority_backend_error_retains_code_and_http_status(monkeypatch):
 import urllib.error
 from studio_api.features.android_conversion import source_registry as registry
 def rejected(*a,**kw):
  cause=urllib.error.HTTPError('http://example.invalid',409,'Conflict',{},None)
  raise RuntimeError('{"code":"ARTIFACT_SOURCE_SERVER_MISMATCH"}') from cause
 monkeypatch.setattr(registry,'fedops_request',rejected)
 with pytest.raises(registry.RegistryRecoveryError) as caught:
  registry.registry_http({},'/unused')
 assert str(caught.value)=='ARTIFACT_SOURCE_SERVER_MISMATCH'
 assert caught.value.http_status==409
 assert caught.value.stage=='backend-validation'
