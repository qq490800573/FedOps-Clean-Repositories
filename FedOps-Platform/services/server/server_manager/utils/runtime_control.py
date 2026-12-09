"""Controller-proven lifecycle operations; never infer process exit from readiness."""
from utils.deployment_config import validate_namespace
import json, os, secrets, threading, time,base64,hashlib,hmac
from kubernetes import client, config
from fastapi import HTTPException

_locks = {}; _guard = threading.Lock()
def authorize(request):
    expected = os.getenv('FEDOPS_CONTROL_SECRET', '')
    if not expected or not secrets.compare_digest(request.headers.get('x-fedops-control', ''), expected):
        raise HTTPException(403, detail={'code': 'CONTROL_AUTH_REQUIRED'})

def authorize_runtime_callback(task,namespace,request,run_id=None):
    _,_,d,proof=identity(task,namespace)
    try:snapshot=json.loads((d.metadata.annotations or {}).get('fedops.io/campaign-snapshot','null'))
    except ValueError:raise HTTPException(409,detail={'code':'CAMPAIGN_SNAPSHOT_INVALID'})
    if not snapshot:
        if proof['releaseId']:raise HTTPException(409,detail={'code':'CAMPAIGN_NOT_BOUND'})
        return
    if snapshot.get('contractVersion')!='maincompat-python/1':
        pods=controlled_pods(*apis(),d,namespace,task)
        if not request.client or request.client.host not in {p.status.pod_ip for p in pods if not p.metadata.deletion_timestamp}:
            raise HTTPException(403,detail={'code':'LEGACY_RUNTIME_PEER_NOT_OWNED'})
        return
    try:
        body,signature=request.headers.get('x-fedops-runtime-capability','').split('.')
        key=os.environ['FEDOPS_RUNTIME_ARTIFACT_SECRET']
        expected=base64.urlsafe_b64encode(hmac.new(key.encode(),body.encode(),hashlib.sha256).digest()).decode().rstrip('=')
        if not hmac.compare_digest(signature,expected):raise ValueError('signature')
        claims=json.loads(base64.urlsafe_b64decode(body+'='*(-len(body)%4)))
        if run_id!=snapshot.get('runId'):raise ValueError('run')
        if claims.get('version')!=3 or claims.get('purpose')!='published-release-runtime' or claims.get('expiresAt',0)<=time.time():raise ValueError('expiry')
        for field in ['allocationId','taskId','releaseId']:
            if not claims.get(field) or claims[field]!=snapshot.get(field):raise ValueError(field)
        if claims['releaseId']!=proof['releaseId'] or proof['replicas']!=1:raise ValueError('controller')
        if proof.get('allocationId') and claims['allocationId'] != proof['allocationId']:raise ValueError('allocation controller')
    except (ValueError,KeyError,TypeError):
        raise HTTPException(403,detail={'code':'RUNTIME_CALLBACK_CAPABILITY_REQUIRED'})

def lock(task):
    with _guard: return _locks.setdefault(task, threading.RLock())

def apis():
    try: config.load_incluster_config()
    except config.ConfigException: config.load_kube_config()
    return client.AppsV1Api(), client.CoreV1Api()


def credential_claims(deployment):
    """Signature proof only for recovery; expiry never grants download access."""
    from urllib.parse import urlsplit
    env = {e.name:e.value for c in deployment.spec.template.spec.containers for e in (c.env or []) if e.value is not None}
    try:
        token = urlsplit(env['FEDOPS_RELEASE_ARCHIVE_URL']).path.split('/')[-2]
        body, signature = token.split('.')
        key = os.environ['FEDOPS_RUNTIME_ARTIFACT_SECRET']
        expected = base64.urlsafe_b64encode(hmac.new(key.encode(),body.encode(),hashlib.sha256).digest()).decode().rstrip('=')
        if not hmac.compare_digest(signature, expected): return {}
        claims = json.loads(base64.urlsafe_b64decode(body+'='*(-len(body)%4)))
        if claims.get('version') != 3 or claims.get('purpose') != 'published-release-runtime': return {}
        if claims.get('releaseId') != env.get('FEDOPS_RELEASE_ID'): return {}
        return claims
    except (ValueError, KeyError, TypeError): return {}

def identity(task, namespace, expected=None):
    validate_namespace(namespace)
    apps, core = apis(); d = apps.read_namespaced_deployment('fl-server-deploy-'+task, namespace)
    if (d.spec.template.metadata.labels or {}).get('task_id') != task:
        raise HTTPException(409, detail={'code':'CONTROLLER_TASK_MISMATCH'})
    annotations = d.spec.template.metadata.annotations or {}
    env={e.name:e.value for container in d.spec.template.spec.containers for e in (container.env or []) if e.value is not None}
    result = {'taskId':task, 'deploymentName':d.metadata.name, 'deploymentUid':d.metadata.uid,
              'resourceVersion':d.metadata.resource_version, 'releaseId':annotations.get('fedops.io/release-id'),
              'bundleSha256':annotations.get('fedops.io/release-sha256'),
              'allocationId':annotations.get('fedops.io/allocation-id'),
              'contractVersion':annotations.get('fedops.io/execution-contract'),
              'checkpointSha256':env.get('FEDOPS_INITIAL_MODEL_SHA256'),
              'runtimeProfile':env.get('FEDOPS_RUNTIME_CONTRACT'),'sourceRevision':env.get('FEDOPS_SOURCE_REVISION'),
              'campaignRunId':(d.metadata.annotations or {}).get('fedops.io/campaign-run-id'),
              'replicas':d.spec.replicas, 'readyReplicas':d.status.ready_replicas or 0}
    if result['contractVersion'] in ('main-python-legacy','maincompat-python/1'):
        campaign_annotations=d.metadata.annotations or {}
        result.update(campaignState=campaign_annotations.get('fedops.io/campaign-state'),
                      campaignEndedAt=campaign_annotations.get('fedops.io/campaign-ended-at'))
    if result['allocationId']:
        result['readyReplicas']=sum(any(c.type == 'Ready' and c.status == 'True' for c in (p.status.conditions or []))
            for p in matching_runtime_pods(controlled_pods(apps,core,d,namespace,task),annotations))
    claims = credential_claims(d)
    result['credentialAllocationId'] = claims.get('allocationId')
    result['credentialTaskId'] = claims.get('taskId')
    result.update(_resume_readback(task, d))
    result['generation'] = d.metadata.generation
    result['observedGeneration'] = d.status.observed_generation
    for key in ['deploymentUid','releaseId','allocationId']:
        if expected and expected.get(key) and expected[key] != (result[key] or (result.get('credentialAllocationId') if key == 'allocationId' else None)):
            raise HTTPException(409, detail={'code':'RUNTIME_IDENTITY_MISMATCH','field':key})
    if expected and expected.get('runId') and result['campaignRunId'] != expected['runId']:
        raise HTTPException(409, detail={'code':'CAMPAIGN_IDENTITY_MISMATCH'})
    return apps, core, d, result

def controlled_pods(apps, core, deployment, namespace, task):
    sets=apps.list_namespaced_replica_set(namespace).items
    owned=set()
    for rs in sets:
        owners=[o for o in (rs.metadata.owner_references or []) if o.controller]
        if not any(o.uid==deployment.metadata.uid for o in owners) and (rs.metadata.labels or {}).get('task_id')!=task:
            continue
        if len(owners)!=1 or owners[0].kind!='Deployment' or owners[0].uid!=deployment.metadata.uid:
            raise HTTPException(409,detail={'code':'REPLICASET_OWNER_MISMATCH'})
        owned.add(rs.metadata.uid)
    pods=[p for p in core.list_namespaced_pod(namespace).items if
          (p.metadata.labels or {}).get('task_id')==task or any(o.uid in owned for o in (p.metadata.owner_references or []) if o.controller)]
    for pod in pods:
        owners=[o for o in (pod.metadata.owner_references or []) if o.controller]
        if len(owners)!=1 or owners[0].kind!='ReplicaSet' or owners[0].uid not in owned:
            raise HTTPException(409,detail={'code':'POD_OWNER_MISMATCH'})
    return pods

def live_campaign(task,namespace,run_id,release_id):
    """Positive proof only: exact source/Run process owns the gRPC listen socket."""
    from kubernetes.stream import stream
    apps,core,d,_=identity(task,namespace,{'runId':run_id,'releaseId':release_id})
    pods=controlled_pods(apps,core,d,namespace,task)
    if len(pods)!=1 or pods[0].metadata.deletion_timestamp:return False
    probe=r'''
import json,os,sys
from pathlib import Path
run,release,task=sys.argv[1:];inodes=set()
for table in ['/proc/net/tcp','/proc/net/tcp6']:
 for line in Path(table).read_text().splitlines()[1:]:
  f=line.split()
  if f[3]=='0A' and int(f[1].split(':')[1],16)==8080:inodes.add(f[9])
live=False
for proc in Path('/proc').glob('[0-9]*'):
 try:
  cmd=(proc/'cmdline').read_bytes().split(bytes([0]))
  if b'federated_task.federated_learning.server_main' not in cmd:continue
  env=dict(part.split(b'=',1) for part in (proc/'environ').read_bytes().split(bytes([0])) if b'=' in part)
  if env.get(b'FEDOPS_CAMPAIGN_RUN_ID')!=run.encode() or env.get(b'FEDOPS_RELEASE_ID')!=release.encode() or env.get(b'TASK_ID')!=task.encode():continue
  if any(os.readlink(fd) in {'socket:['+inode+']' for inode in inodes} for fd in (proc/'fd').iterdir()):live=True
 except (OSError,ValueError):continue
print('FEDOPS_RUNTIME_PROOF '+json.dumps({'live':live}))
'''
    result=stream(core.connect_get_namespaced_pod_exec,pods[0].metadata.name,namespace,
        container='fl-server',command=['python3','-c',probe,run_id,release_id,task],stderr=False,stdin=False,stdout=True,tty=False)
    # The pinned Kubernetes client deserializes bare JSON stdout, then returns
    # its Python repr. A framed record keeps stdout textual across SDK versions.
    prefix = 'FEDOPS_RUNTIME_PROOF '
    records = [line[len(prefix):] for line in result.splitlines() if line.startswith(prefix)]
    return len(records) == 1 and json.loads(records[0]).get('live') is True

def stop(task, namespace, expected, timeout=60):
    """CAS scale, then prove zero owned Pods; preserve Service/PVC/history."""
    with lock(task):
        apps,core,d,proof=identity(task,namespace,expected)
        initial=controlled_pods(apps,core,d,namespace,task)
        initial_uids={p.metadata.uid for p in initial}
        apps.patch_namespaced_deployment(d.metadata.name,namespace,
          [{'op':'test','path':'/metadata/resourceVersion','value':d.metadata.resource_version},
           {'op':'test','path':'/metadata/uid','value':d.metadata.uid},
           {'op':'replace','path':'/spec/replicas','value':0}])
        deadline=time.monotonic()+timeout
        while time.monotonic()<deadline:
            _,_,current,actual=identity(task,namespace,expected)
            if current.spec.replicas!=0:raise HTTPException(409,detail={'code':'CONTROLLER_CHANGED_DURING_STOP'})
            pods=controlled_pods(apps,core,current,namespace,task)
            all_pods=core.list_namespaced_pod(namespace).items
            retained_initial=any(p.metadata.uid in initial_uids for p in all_pods)
            sets=apps.list_namespaced_replica_set(namespace).items
            scaled_sets=all((rs.spec.replicas or 0)==0 for rs in sets if any(
                o.controller and o.uid==current.metadata.uid for o in (rs.metadata.owner_references or [])))
            observed=(current.status.observed_generation or 0)>=(current.metadata.generation or 0)
            if not pods and not retained_initial and scaled_sets and observed:
                return {**actual,'stopped':True,'proof':'CAS replicas=0 and no controller-owned or label-colliding Pods remain'}
            time.sleep(.5)
        raise HTTPException(409,detail={'code':'STOP_NOT_PROVEN','message':'Controller isolated but Pods still exist; retry with same identity'})

def bind_campaign(task,namespace,request):
    with lock(task):
        apps,_,d,proof=identity(task,namespace,{'releaseId':request.releaseId,'deploymentUid':request.deploymentUid})
        python_runtime=proof.get('contractVersion') in ('maincompat-python/1','main-python-legacy')
        if python_runtime:
            if not request.allocationId or request.allocationId != (proof['allocationId'] or proof.get('credentialAllocationId')):
                raise HTTPException(409,detail={'code':'RUNTIME_IDENTITY_MISMATCH','field':'allocationId'})
            # Only current owned Python Release/Allocation Pods count as Ready.
            ready=proof['replicas']==1 and proof['readyReplicas']>=1
        else:
            ready=d.spec.replicas==1 and (d.status.ready_replicas or 0)>=1
        if not ready:
            raise HTTPException(409,detail={'code':'RUNTIME_NOT_READY'})
        annotations=dict(d.metadata.annotations or {})
        annotations.pop('fedops.io/campaign-ended-at',None)
        annotations.update({'fedops.io/campaign-run-id':request.runId,
                            'fedops.io/campaign-snapshot':json.dumps(request.dict(),separators=(',',':')),
                            'fedops.io/campaign-state':'starting'})
        operations=[{'op':'test','path':'/metadata/resourceVersion','value':d.metadata.resource_version},
                    {'op':'add','path':'/metadata/annotations','value':annotations}]
        if python_runtime:
            operations.insert(0,{'op':'test','path':'/metadata/uid','value':d.metadata.uid})
        apps.patch_namespaced_deployment(d.metadata.name,namespace,operations)
        return proof

def persist_state(task,namespace,run_id,state):
    with lock(task):
        apps,_,d,_=identity(task,namespace,{'runId':run_id})
        if (d.metadata.annotations or {}).get('fedops.io/campaign-run-id') != run_id:
            raise HTTPException(409,detail={'code':'CAMPAIGN_IDENTITY_MISMATCH'})
        annotations=dict(d.metadata.annotations or {});annotations['fedops.io/campaign-state']=state
        if state in ['completed','stopped','failed']:
            from datetime import datetime,timezone
            annotations.setdefault('fedops.io/campaign-ended-at',datetime.now(timezone.utc).isoformat())
        apps.patch_namespaced_deployment(d.metadata.name,namespace,
          [{'op':'test','path':'/metadata/resourceVersion','value':d.metadata.resource_version},
           {'op':'add','path':'/metadata/annotations','value':annotations}])

def reconcile(task,namespace,expected,release):
    if expected.get('resumeContract'):
        return resume(task, namespace, expected, release)
    with lock(task):
        proof=stop(task,namespace,expected)
        apps,_,d,_=identity(task,namespace,expected)
        values={'FEDOPS_RELEASE_ID':release['release_id'],'FEDOPS_RELEASE_ARCHIVE_URL':release['archive_url'],
                'FEDOPS_RELEASE_ARCHIVE_SHA256':release['archive_sha256'],'FEDOPS_INITIAL_MODEL_URL':release['model_url'],
                'FEDOPS_INITIAL_MODEL_SHA256':release['model_sha256'],'FEDOPS_INITIAL_MODEL_FORMAT':release['model_format'],
                'FEDOPS_SOURCE_REVISION':release['source_revision'],'FEDOPS_PACKAGE_VERSION':release['fedops_version']}
        annotations=dict(d.spec.template.metadata.annotations or {})
        annotations.update({'fedops.io/release-id':release['release_id'],'fedops.io/release-sha256':release['archive_sha256'],
            'fedops.io/allocation-id':release['allocation_id'],'fedops.io/execution-contract':release['execution_contract']})
        containers=apps.api_client.sanitize_for_serialization(d.spec.template.spec.containers)
        for container in containers:
            env={e['name']:e for e in container.get('env',[])}
            env.update({k:{'name':k,'value':v} for k,v in values.items()})
            container['env']=list(env.values())
            if container['name']=='fl-server':
                from utils.runtime_bootstrap import release_runtime_readiness_shell, release_credentials_shell
                args=container.get('args') or []
                if len(args)==1 and 'refresh-runtime-credentials.py' not in args[0]:
                    container['args']=[release_credentials_shell()+args[0]]
                container['readinessProbe']={'exec':{'command':['/bin/sh','-c',release_runtime_readiness_shell()]},
                    'initialDelaySeconds':2,'periodSeconds':10,'timeoutSeconds':5,'failureThreshold':3}
        metadata={k:v for k,v in (d.metadata.annotations or {}).items() if not k.startswith('fedops.io/campaign-')}
        apps.patch_namespaced_deployment(d.metadata.name,namespace,
          [{'op':'test','path':'/metadata/resourceVersion','value':d.metadata.resource_version},
           {'op':'test','path':'/metadata/uid','value':d.metadata.uid},
           {'op':'replace','path':'/spec/replicas','value':1},
           {'op':'add','path':'/metadata/annotations','value':metadata},
           {'op':'add','path':'/spec/template/metadata/annotations','value':annotations},
           {'op':'replace','path':'/spec/template/spec/containers','value':containers}])
        return {'priorExitProof':proof,'targetReleaseId':release['release_id'],'deploymentUid':d.metadata.uid,'state':'preparing'}

def bootstrap_credentials(task, namespace, request):
    """Only a Pod owned by the current Deployment can request fresh credentials."""
    import requests
    from utils.deployment_config import required_url
    with lock(task):
        apps,core,d,proof = identity(task,namespace)
        pods = controlled_pods(apps,core,d,namespace,task)
        if proof['replicas'] != 1 or not proof['allocationId'] or not request.client or not any(
            pod_matches_runtime(p,proof,request) for p in pods):
            raise HTTPException(403,detail={'code':'BOOTSTRAP_CONTROLLER_PEER_REQUIRED'})
        response = requests.post(required_url('WEB_BACKEND_SERVER')+'/fedops/api/task-releases/runtime-artifacts/refresh',
            json={'runtimeKey':task,'allocationId':proof['allocationId'],'deploymentUid':proof['deploymentUid']},
            headers={'X-FedOps-Control':os.environ.get('FEDOPS_CONTROL_SECRET','')},timeout=(5,20),allow_redirects=False)
        if response.status_code != 200:
            raise HTTPException(409,detail={'code':'BOOTSTRAP_CREDENTIAL_REFRESH_REJECTED','upstreamStatus':response.status_code})
        return response.json()


RESUME_CONTRACT = 'maincompat-python-resume/1'
_RESUME_DESCRIPTOR = 'fedops.io/resume-descriptor'
_RESUME_SIGNATURE = 'fedops.io/resume-signature'


def _resume_canonical(value):
    return json.dumps(value, sort_keys=True, separators=(',', ':'), ensure_ascii=False)


def _resume_reject(code):
    raise HTTPException(409, detail={'code': code})


def _resume_env(deployment):
    servers = [c for c in deployment.spec.template.spec.containers if c.name == 'fl-server']
    if len(servers) != 1:
        _resume_reject('RESUME_SERVER_CONTAINER_REQUIRED')
    return {e.name: e.value for e in (servers[0].env or []) if e.value is not None}


def _resume_token(url, suffix, require_current=True):
    from urllib.parse import urlsplit
    try:
        parsed = urlsplit(url)
        if parsed.scheme not in ('http', 'https') or not parsed.netloc or parsed.username or parsed.password or parsed.query or parsed.fragment:
            raise ValueError()
        path = parsed.path.rstrip('/').split('/')
        if path[-1] != suffix:
            raise ValueError()
        token = path[-2]
        body, signature = token.split('.')
        key = os.environ['FEDOPS_RUNTIME_ARTIFACT_SECRET']
        expected = base64.urlsafe_b64encode(hmac.new(key.encode(), body.encode(), hashlib.sha256).digest()).decode().rstrip('=')
        if not hmac.compare_digest(signature, expected):
            raise ValueError()
        claims = json.loads(base64.urlsafe_b64decode(body + '=' * (-len(body) % 4)))
        if claims.get('version') != 3 or claims.get('purpose') != 'published-release-runtime':
            raise ValueError()
        if not all(isinstance(claims.get(k), str) and claims[k] for k in ('taskId', 'releaseId', 'modelVersionId', 'allocationId')):
            raise ValueError()
        expiry = claims.get('expiresAt')
        if type(expiry) is not int or (require_current and (expiry <= time.time() or expiry > time.time() + 86401)):
            raise ValueError()
        return claims, (parsed.scheme, parsed.netloc, '/'.join(path[:-2]))
    except (ValueError, KeyError, TypeError, IndexError):
        _resume_reject('RESUME_TOKEN_PROOF_REQUIRED')


def _resume_descriptor(release, require_current=True):
    import re
    descriptor = release.get('resume_descriptor')
    keys = {'contract', 'operationId', 'taskId', 'runtimeKey', 'releaseId', 'modelVersionId',
            'allocationId', 'previousAllocationId', 'bundleSha256', 'checkpointSha256',
            'parameterSignatureFingerprint', 'runtimeProfile', 'sourceRevision', 'executionContract', 'expiresAt'}
    if not isinstance(descriptor, dict) or set(descriptor) != keys or descriptor.get('contract') != RESUME_CONTRACT:
        _resume_reject('RESUME_CONTRACT_REQUIRED')
    if any(not isinstance(v, str) or not v for k, v in descriptor.items() if k != 'expiresAt'):
        _resume_reject('RESUME_DESCRIPTOR_INVALID')
    for field in ('operationId', 'allocationId', 'previousAllocationId'):
        if not re.fullmatch(r'[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}', descriptor[field]):
            _resume_reject('RESUME_DESCRIPTOR_INVALID')
    for field in ('taskId', 'modelVersionId'):
        if not re.fullmatch(r'[a-f0-9]{24}', descriptor[field]):
            _resume_reject('RESUME_DESCRIPTOR_INVALID')
    for field in ('bundleSha256', 'checkpointSha256'):
        if not re.fullmatch(r'[a-f0-9]{64}', descriptor[field]):
            _resume_reject('RESUME_DESCRIPTOR_INVALID')
    if not re.fullmatch(r'[a-f0-9]{40}', descriptor['sourceRevision']) or descriptor['runtimeProfile'] != 'federated-task-v3':
        _resume_reject('RESUME_DESCRIPTOR_INVALID')
    if descriptor['allocationId'] == descriptor['previousAllocationId'] or descriptor['executionContract'] not in ('maincompat-python/1', 'main-python-legacy'):
        _resume_reject('RESUME_NEW_ALLOCATION_REQUIRED')
    try:
        signature = release.get('resume_signature', '')
        expected = hmac.new(os.environ['FEDOPS_RUNTIME_ARTIFACT_SECRET'].encode(),
            ('fedops-resume-v1\0' + _resume_canonical(descriptor)).encode(), hashlib.sha256).hexdigest()
        if not isinstance(signature, str) or not hmac.compare_digest(signature, expected):
            raise ValueError()
    except (KeyError, ValueError, TypeError):
        _resume_reject('RESUME_DESCRIPTOR_SIGNATURE_REQUIRED')
    archive, archive_base = _resume_token(release.get('archive_url', ''), 'archive', require_current)
    model, model_base = _resume_token(release.get('model_url', ''), 'model', require_current)
    if archive != model or archive_base != model_base:
        _resume_reject('RESUME_ARTIFACT_TOKEN_MISMATCH')
    for field in ('taskId', 'releaseId', 'modelVersionId', 'allocationId', 'expiresAt'):
        if archive[field] != descriptor[field]:
            _resume_reject('RESUME_TOKEN_DESCRIPTOR_MISMATCH')
    mapping = {'allocation_id': 'allocationId', 'release_id': 'releaseId', 'archive_sha256': 'bundleSha256',
               'model_sha256': 'checkpointSha256', 'source_revision': 'sourceRevision', 'execution_contract': 'executionContract'}
    if any(release.get(key) != descriptor[field] for key, field in mapping.items()):
        _resume_reject('RESUME_DESCRIPTOR_FIELD_MISMATCH')
    return descriptor, hashlib.sha256(_resume_canonical(descriptor).encode()).hexdigest()


def _resume_readback(task, deployment):
    annotations = deployment.spec.template.metadata.annotations or {}
    metadata = deployment.metadata.annotations or {}
    encoded = annotations.get(_RESUME_DESCRIPTOR)
    if not encoded:
        return {}
    try:
        descriptor = json.loads(encoded)
        env = _resume_env(deployment)
        release = {'resume_descriptor': descriptor, 'resume_signature': annotations.get(_RESUME_SIGNATURE),
            'allocation_id': annotations.get('fedops.io/allocation-id'),
            'execution_contract': annotations.get('fedops.io/execution-contract'),
            'release_id': env.get('FEDOPS_RELEASE_ID'), 'archive_url': env.get('FEDOPS_RELEASE_ARCHIVE_URL'),
            'archive_sha256': env.get('FEDOPS_RELEASE_ARCHIVE_SHA256'), 'model_url': env.get('FEDOPS_INITIAL_MODEL_URL'),
            'model_sha256': env.get('FEDOPS_INITIAL_MODEL_SHA256'), 'source_revision': env.get('FEDOPS_SOURCE_REVISION')}
        verified, fingerprint = _resume_descriptor(release, require_current=False)
        if verified['runtimeKey'] != task or metadata.get('fedops.io/resume-operation-id') != verified['operationId']:
            raise ValueError()
        if annotations.get('fedops.io/release-id') != verified['releaseId'] or annotations.get('fedops.io/release-sha256') != verified['bundleSha256']:
            raise ValueError()
        if env.get('FEDOPS_RUNTIME_CONTRACT') != verified['runtimeProfile']:
            raise ValueError()
        return {'resumeContract': RESUME_CONTRACT, 'resumeOperationId': verified['operationId'],
            'descriptorFingerprint': fingerprint, 'installedModelVersionId': verified['modelVersionId'],
            'installedTaskId': verified['taskId'], 'resumePredecessorAllocationId': verified['previousAllocationId']}
    except (ValueError, KeyError, TypeError):
        _resume_reject('RESUME_INSTALLED_DESCRIPTOR_INVALID')


def resume(task, namespace, expected, release):
    """Install a fresh signed allocation; persist its operation in the Controller CAS."""
    descriptor, fingerprint = _resume_descriptor(release)
    if expected.get('resumeContract') != RESUME_CONTRACT or expected.get('operationId') != descriptor['operationId']:
        _resume_reject('RESUME_CONTRACT_REQUIRED')
    if descriptor['runtimeKey'] != task or expected.get('allocationId') != descriptor['previousAllocationId']:
        _resume_reject('RESUME_PREDECESSOR_MISMATCH')
    with lock(task):
        apps, _, deployment, proof = identity(task, namespace)
        if expected.get('deploymentUid') != proof['deploymentUid'] or expected.get('releaseId') != proof['releaseId']:
            _resume_reject('RUNTIME_IDENTITY_MISMATCH')
        if proof.get('resumeOperationId') == descriptor['operationId']:
            if proof.get('descriptorFingerprint') != fingerprint or proof.get('allocationId') != descriptor['allocationId']:
                _resume_reject('RESUME_OPERATION_CONFLICT')
            return {**proof, 'state': 'ready' if proof['readyReplicas'] == 1 else 'preparing', 'idempotent': True}
        if not expected.get('resourceVersion') or expected['resourceVersion'] != proof['resourceVersion']:
            _resume_reject('RESUME_RESOURCE_VERSION_CHANGED')
        env = _resume_env(deployment)
        original, old_base = _resume_token(env.get('FEDOPS_RELEASE_ARCHIVE_URL', ''), 'archive', require_current=False)
        new_claims, new_base = _resume_token(release['archive_url'], 'archive')
        if old_base != new_base or any(original[k] != descriptor[k] for k in ('taskId', 'releaseId', 'modelVersionId')):
            _resume_reject('RESUME_SOURCE_TOKEN_MISMATCH')
        if original['allocationId'] != descriptor['previousAllocationId'] or proof.get('credentialAllocationId') != original['allocationId']:
            _resume_reject('RESUME_PREDECESSOR_MISMATCH')
        if (proof.get('allocationId') and proof['allocationId'] != original['allocationId']):
            _resume_reject('RESUME_PREDECESSOR_MISMATCH')
        if any(proof[key] != descriptor[field] for key, field in
               [('releaseId','releaseId'), ('bundleSha256','bundleSha256'), ('checkpointSha256','checkpointSha256'),
                ('runtimeProfile','runtimeProfile'), ('sourceRevision','sourceRevision')]):
            _resume_reject('RESUME_RELEASE_IDENTITY_MISMATCH')
        if release.get('model_format') != env.get('FEDOPS_INITIAL_MODEL_FORMAT') or release.get('fedops_version') != env.get('FEDOPS_PACKAGE_VERSION'):
            _resume_reject('RESUME_PROFILE_MISMATCH')
        metadata = deployment.metadata.annotations or {}
        if metadata.get('fedops.io/campaign-state') in ('starting','running','stopping','recovering'):
            _resume_reject('ACTIVE_CAMPAIGN_REQUIRES_STOP')
        # Normal Stop can preserve its Pod. Prove full exit before installing new credentials.
        stop(task, namespace, {**expected, 'allocationId': descriptor['previousAllocationId']})
        apps, _, deployment, _ = identity(task, namespace, {**expected, 'allocationId': descriptor['previousAllocationId']})
        containers = apps.api_client.sanitize_for_serialization(deployment.spec.template.spec.containers)
        servers = [c for c in containers if c.get('name') == 'fl-server']
        if len(servers) != 1:
            _resume_reject('RESUME_SERVER_CONTAINER_REQUIRED')
        values = {e['name']: e for e in servers[0].get('env', [])}
        values.update({key: {'name': key, 'value': value} for key, value in {
            'FEDOPS_RELEASE_ARCHIVE_URL': release['archive_url'], 'FEDOPS_INITIAL_MODEL_URL': release['model_url']}.items()})
        servers[0]['env'] = list(values.values())
        annotations = dict(deployment.spec.template.metadata.annotations or {})
        annotations.update({'fedops.io/allocation-id': descriptor['allocationId'],
            'fedops.io/execution-contract': descriptor['executionContract'],
            _RESUME_DESCRIPTOR: _resume_canonical(descriptor), _RESUME_SIGNATURE: release['resume_signature']})
        metadata = dict(deployment.metadata.annotations or {})
        metadata['fedops.io/resume-operation-id'] = descriptor['operationId']
        apps.patch_namespaced_deployment(deployment.metadata.name, namespace, [
            {'op':'test','path':'/metadata/uid','value':deployment.metadata.uid},
            {'op':'test','path':'/metadata/resourceVersion','value':deployment.metadata.resource_version},
            {'op':'replace','path':'/spec/template/spec/containers','value':containers},
            {'op':'add','path':'/spec/template/metadata/annotations','value':annotations},
            {'op':'add','path':'/metadata/annotations','value':metadata},
            {'op':'replace','path':'/spec/replicas','value':1}])
        actual = identity(task, namespace)[3]
        if actual['deploymentUid'] != expected['deploymentUid'] or actual.get('resumeOperationId') != descriptor['operationId'] or actual.get('descriptorFingerprint') != fingerprint:
            _resume_reject('RESUME_OPERATION_OUTCOME_UNKNOWN')
        return {**actual, 'state':'ready' if actual['readyReplicas'] == 1 else 'preparing'}


def authorize_runtime_peer(task,namespace,request):
    apps,core,d,proof=identity(task,namespace)
    if proof['replicas'] != 1 or not request.client or not any(
        pod_matches_runtime(pod,proof,request)
        for pod in controlled_pods(apps,core,d,namespace,task)):
        raise HTTPException(403,detail={'code':'RUNTIME_PEER_NOT_OWNED'})


def pod_matches_runtime(pod,proof,request):
    annotations=getattr(pod.metadata,'annotations',None) or {}
    return (not pod.metadata.deletion_timestamp and request.client is not None
        and pod.status.pod_ip == request.client.host
        and all(not proof.get(field) or annotations.get(key) == proof[field] for field,key in (
            ('releaseId','fedops.io/release-id'),('allocationId','fedops.io/allocation-id'))))


def matching_runtime_pods(pods,annotations):
    keys=('fedops.io/release-id','fedops.io/allocation-id')
    return [p for p in pods if not p.metadata.deletion_timestamp and all(
        not annotations.get(k) or (p.metadata.annotations or {}).get(k) == annotations[k] for k in keys)]


# Main Campaign Stop stops the exact server process, while Pause scales the
# Deployment to zero. Both remain under this controller's identity/lock.
STOP_CAMPAIGN_PROGRAM = r"""
import json,os,signal,sys,time
from pathlib import Path
task,release,run,pid_path=sys.argv[1:]
def matches(pid):
 try:
  proc=Path('/proc')/str(pid);cmd=(proc/'cmdline').read_bytes().split(b'\0')
  env=dict(v.split(b'=',1) for v in (proc/'environ').read_bytes().split(b'\0') if b'=' in v)
  return (b'-m' in cmd and cmd[cmd.index(b'-m')+1]==b'federated_task.federated_learning.server_main'
    and env.get(b'TASK_ID')==task.encode() and env.get(b'FEDOPS_RELEASE_ID')==release.encode()
    and env.get(b'FEDOPS_CAMPAIGN_RUN_ID',b'')==run.encode())
 except (OSError,ValueError,IndexError):return False
path=Path(pid_path)
if path.exists():
 pid=int(path.read_text().strip())
 if matches(pid):
  os.kill(pid,signal.SIGTERM)
  for _ in range(10):
   if not matches(pid):break
   time.sleep(.5)
  if matches(pid):os.kill(pid,signal.SIGKILL)
 elif Path('/proc',str(pid)).exists() and (Path('/proc',str(pid))/'stat').read_text().rsplit(')',1)[-1].strip().split()[0] != 'Z':
  print('FEDOPS_STOP_PROOF '+json.dumps({'stopped':False,'reason':'PID_IDENTITY_MISMATCH'}));sys.exit(0)
live=any(matches(p.name) for p in Path('/proc').glob('[0-9]*'))
listening=False
for table in ['/proc/net/tcp','/proc/net/tcp6']:
 for line in Path(table).read_text().splitlines()[1:]:
  fields=line.split()
  if fields[3]=='0A' and int(fields[1].split(':')[1],16)==8080:listening=True
stopped=not live and not listening
if stopped:path.unlink(missing_ok=True)
print('FEDOPS_STOP_PROOF '+json.dumps({'stopped':stopped,'reason':'owned Run process exited and port 8080 closed' if stopped else 'process or socket remains'}))
"""


def stop_campaign_process(task,namespace,expected):
    from kubernetes.stream import stream
    with lock(task):
        apps,core,d,proof=identity(task,namespace,expected)
        pods=matching_runtime_pods(controlled_pods(apps,core,d,namespace,task),d.spec.template.metadata.annotations or {})
        if d.spec.replicas == 0 and not pods: return {**proof,'stopped':True,'proof':'already paused; no owned Pod'}
        if len(pods)!=1: raise HTTPException(409,detail={'code':'SINGLE_RUNTIME_POD_REQUIRED'})
        result=stream(core.connect_get_namespaced_pod_exec,pods[0].metadata.name,namespace,
            container='fl-server',command=['python3','-c',STOP_CAMPAIGN_PROGRAM,task,proof['releaseId'],expected.get('runId') or '', '/app/data/fl-server.pid'],
            stderr=False,stdin=False,stdout=True,tty=False)
        records=[line[len('FEDOPS_STOP_PROOF '):] for line in result.splitlines() if line.startswith('FEDOPS_STOP_PROOF ')]
        if len(records)!=1 or json.loads(records[0]).get('stopped') is not True:
            raise HTTPException(409,detail={'code':'CAMPAIGN_PROCESS_STOP_NOT_PROVEN'})
        identity(task,namespace,expected)  # Reject a controller/Run change during exec.
        return {**proof,'stopped':True,'proof':'Main Run process exited; Deployment replicas preserved'}
