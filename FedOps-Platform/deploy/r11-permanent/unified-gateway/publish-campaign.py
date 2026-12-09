"""Publish an enrolled, authoritative Campaign to the existing fixed Flower Gateway."""
import base64
import fcntl
import hashlib
import json
import os
from pathlib import Path
import stat
import subprocess
import sys
import tempfile
import time
import urllib.parse
import urllib.request

HERE = Path(__file__).resolve().parent
SERVER = HERE.parents[2] / 'services/web/server'


def require(condition, code):
    if not condition:
        raise RuntimeError('FLOWER_ROUTE_' + code)


def protected(path):
    meta = path.lstat()
    require(stat.S_ISREG(meta.st_mode) and meta.st_uid == os.getuid() and not meta.st_mode & 0o077, 'FILE_UNSAFE')
    return json.loads(path.read_bytes())


def save(path, record):
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as f:
        f.write(json.dumps(record).encode())
        f.flush()
        os.fsync(f.fileno())
    os.replace(f.name, path)


def command(args, data=None, timeout=10):
    return subprocess.run(args, input=data, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                          check=True, timeout=timeout).stdout


def verify(task, runtime, pin=None):
    data = json.dumps(dict(taskId=task, runtime=runtime, pin=pin)).encode()
    try:
        command([os.environ['FEDOPS_ROUTE_NODE'], str(SERVER / 'scripts/verify-campaign-route.mjs')], data, 45)
    except subprocess.TimeoutExpired as exc:
        raise RuntimeError('FLOWER_ROUTE_AUTHORITY_READ_TIMEOUT') from exc
    except subprocess.CalledProcessError as exc:
        raise RuntimeError('FLOWER_ROUTE_AUTHORITY_REJECTED') from exc


def kube(policy, *args, data=None, timeout=10):
    return command(['kubectl', '--context', policy['context'], '-n', policy['namespace'], *args], data, timeout)


def resource(policy, kind, name):
    try:
        return json.loads(kube(policy, 'get', kind, name, '-o', 'json'))
    except subprocess.SubprocessError as exc:
        raise RuntimeError('FLOWER_ROUTE_KUBERNETES_READ_FAILED') from exc


def idle(policy, runtime):
    host = runtime['serviceHost'].split('.')
    require(host[1] == policy['namespace'], 'NAMESPACE_MISMATCH')
    service = resource(policy, 'service', host[0])
    ep = resource(policy, 'endpoints', host[0])
    ready = [a for subset in ep.get('subsets', []) for a in subset.get('addresses', [])]
    ports = [p['port'] for subset in ep.get('subsets', []) for p in subset['ports']]
    require(service['metadata']['uid'] == runtime['serviceUid'] and service['spec']['clusterIP'] == runtime['serviceClusterIp']
            and ep['metadata']['uid'] == runtime['endpointUid'] and len(ready) == 1 and ports == [runtime['targetPort']]
            and ready[0]['targetRef']['uid'] == runtime['podUid'] and ready[0]['ip'] == runtime['podIp'], 'WORKER_MISMATCH')
    deployments = json.loads(kube(policy, 'get', 'deployment', '-l', 'app=fl-server', '-o', 'json'))['items']
    require([v['metadata']['uid'] for v in deployments if v['spec']['replicas']] == [runtime['deploymentUid']], 'WORKER_CONFLICT')
    manager = os.environ['FL_SERVER_MANAGER_URL'].rstrip('/')
    with urllib.request.urlopen(manager+'/FLSe/GetTaskSummary/'+urllib.parse.quote(runtime['runtimeKey'],safe=''),timeout=4) as response:
        stats = json.load(response)['client_stats']
    require(stats['online'] == stats['training'] == 0, 'WORKER_BUSY')
    probe = """from pathlib import Path
import sys,os,stat
pid,port,ticks=sys.argv[1:]
proc=Path('/proc')/pid
assert (proc/'stat').read_text().rsplit(')',1)[1].split()[19]==ticks
for table in ('tcp','tcp6'):
 for line in Path('/proc/net/'+table).read_text().splitlines()[1:]:
  assert not (int(line.split()[1].split(':')[1],16)==int(port) and line.split()[3]=='01')
for fd in (proc/'fd').iterdir():
 try:
  name=os.readlink(fd)
  if stat.S_ISREG(fd.stat().st_mode) and name.startswith('/app/data/') and '/logs/' not in name:
   flags=next(l.split()[1] for l in (proc/'fdinfo'/fd.name).read_text().splitlines() if l.startswith('flags:'))
   assert int(flags,8)&3==0
 except FileNotFoundError:pass
log=Path('/app/data/logs/serverlog.txt')
with log.open('rb') as f:
 f.seek(max(0,log.stat().st_size-32768));lines=f.read().splitlines()
starts=[i for i,line in enumerate(lines) if b'[ROUND ' in line]
assert starts and not any(any(v in line for v in (b'configure_fit: strategy sampled',b'aggregate_fit:',b'aggregate_evaluate:')) for line in lines[starts[-1]:])
print(log.stat().st_size)
"""
    return kube(policy, 'exec', ready[0]['targetRef']['name'], '--', 'python','-c', probe,
                str(runtime['pid']), str(runtime['targetPort']), runtime['startTicks'])


def render(config, pin, binding, folder, wasm_artifact=None):
    hcm = config['static_resources']['listeners'][0]['filter_chains'][0]['filters'][0]['typed_config']
    filters = {f['name']:f['typed_config'] for f in hcm['http_filters']}
    uri = urllib.parse.urlsplit(filters['envoy.filters.http.ext_authz']['http_service']['server_uri']['uri'])
    clusters = {c['name']:c for c in config['static_resources']['clusters']}
    def addr(key):
        return clusters[key]['load_assignment']['endpoints'][0]['lb_endpoints'][0]['endpoint']['address']['socket_address']
    wasm = folder/'stream.wasm'
    wasm.write_bytes(base64.b64decode(filters['envoy.filters.http.wasm']['config']['vm_config']['code']['local']['inline_bytes'],validate=True))
    if wasm_artifact:
        path = Path(wasm_artifact['path'])
        meta = path.lstat()
        require(path.is_absolute() and stat.S_ISREG(meta.st_mode) and meta.st_uid == os.getuid()
                and not meta.st_mode & 0o077 and 0 < meta.st_size <= 1048576, 'MODULE_UNSAFE')
        data = path.read_bytes()
        require(hashlib.sha256(data).hexdigest() == wasm_artifact['sha256'], 'MODULE_DRIFT')
        wasm.write_bytes(data)
    source = folder/'binding.json'
    source.write_text(json.dumps(binding))
    args = [sys.executable, str(HERE/'render.py'), '--hostname',pin['host'],'--backend-service',addr('backend')['address'],
            '--authorization-address',addr('flower_authorization')['address'],'--authorization-hostname',uri.hostname,
            '--authorization-port',str(addr('flower_authorization')['port_value']),'--authorization-authority',uri.netloc,
            '--stream-control-wasm',str(wasm),'--worker-binding',str(source)]
    routes = hcm['route_config']['virtual_hosts'][0]['routes']
    idle_seconds = next(r['route'].get('idle_timeout') for r in routes if r.get('route',{}).get('cluster')=='flower_worker_pinned')
    if idle_seconds:
        args.extend(['--flower-stream-idle-seconds',str(int(idle_seconds.removesuffix('s')))])
    return command(args).decode()


def gateway_proof(config):
    hcm=config['static_resources']['listeners'][0]['filter_chains'][0]['filters'][0]['typed_config']
    routes=hcm['route_config']['virtual_hosts'][0]['routes']
    row=next(r for r in routes if r['match'].get('path')=='/.well-known/fedops-flower-proof')
    return json.loads(row['direct_response']['body']['inline_string'])


def deploy(policy, cm, expected, desired):
    name=policy['gateway']
    require(cm['metadata']['uid']==policy['configmapUid'] and cm['data']['envoy.json']==expected,'GATEWAY_DRIFT')
    deployment=resource(policy,'deployment',name)
    require(deployment['metadata']['uid']==policy['deploymentUid'],'GATEWAY_DRIFT')
    before=deployment['spec']['template']
    after=json.loads(json.dumps(before))
    env=after['spec']['containers'][0]['env']
    setting=next(e for e in env if e['name']=='FEDOPS_ENVOY_CONFIG_SHA256')
    def digest(text):
        return hashlib.sha256((text+cm['data']['authorization-ca.crt']).encode()).hexdigest()
    require(setting['value']==digest(expected),'GATEWAY_DRIFT')
    setting['value']=digest(desired)
    cm['data']['envoy.json']=desired
    updated=json.loads(kube(policy,'replace','-f','-','-o','json',data=json.dumps(cm).encode()))
    patch=[dict(op='test',path='/spec/template',value=before),dict(op='replace',path='/spec/template',value=after)]
    try:
        kube(policy,'patch','deployment',name,'--type=json','-p',json.dumps(patch))
    except BaseException:
        updated['data']['envoy.json']=expected
        kube(policy,'replace','-f','-',data=json.dumps(updated).encode())
        raise
    kube(policy,'rollout','status','deployment/'+name,'--timeout=40s',timeout=45)


def publish(enrollment, task, runtime):
    policy=protected(enrollment)
    lifecycle = policy.get('mode') == 'campaign-lifecycle'
    require(policy.get('mode') in (None, 'campaign-lifecycle'), 'POLICY_INVALID')
    if not lifecycle and (task,runtime['runtimeKey'],runtime['releaseId']) != (policy['taskId'],policy['runtimeKey'],policy['releaseId']):
        return {'status':'OUTSIDE_ENROLLMENT'}
    if not lifecycle:
        require(policy['expiresAt']>int(time.time()*1000),'ENROLLMENT_EXPIRED')
    run=runtime['campaignRunId']
    prior=policy['binding']
    pin_path=Path(os.environ['FEDOPS_FIXED_FLOWER_PIN_FILE'])
    window_path=Path(os.environ['FEDOPS_FLOWER_CAMPAIGN_WINDOW_FILE'])
    pin=protected(pin_path)
    verify(task,runtime)
    def active_record(revision):
        return {'schemaVersion':2, 'taskId':task, 'runtimeKey':runtime['runtimeKey'],
                'releaseId':runtime['releaseId'], 'campaignRunId':run, 'routeRevision':revision}

    if lifecycle and prior == runtime:
        require(all(pin[k] == runtime[k] for k in ('runtimeKey','releaseId','campaignRunId')), 'PIN_DRIFT')
        # Verify current authority and TLS again before repairing a lost publication marker.
        refreshed = {**pin, 'expiresAt':int(time.time()*1000)+300000}
        verify(task,runtime,refreshed)
        record = active_record(gateway_proof(json.loads(resource(policy,'configmap',policy['gateway'])['data']['envoy.json']))['routeRevision'])
        if not window_path.exists() or protected(window_path) != record:
            save(window_path,record)
        return {'status':'READY','campaignRunId':run,'routeRevision':record['routeRevision']}
    if not lifecycle:
        if run in policy['issuedRuns']:
            return {'status':'ALREADY_PUBLISHED','campaignRunId':run}
        require(len(policy['issuedRuns'])<policy['maxRuns'] and run!=prior['campaignRunId'],'BUDGET_EXHAUSTED')
        require(0<policy['windowMs']<=720000,'WINDOW_INVALID')
    require((pin['runtimeKey'],pin['campaignRunId'],pin['releaseId'])==
            (prior['runtimeKey'],prior['campaignRunId'],prior['releaseId']),'PIN_DRIFT')
    before=idle(policy,runtime)
    time.sleep(1)
    require(before==idle(policy,runtime),'WORKER_BUSY')
    cm=resource(policy,'configmap',policy['gateway'])
    old=cm['data']['envoy.json']
    config=json.loads(old)
    old_proof=gateway_proof(config)
    require(all(old_proof[key]==pin[key] for key in ('host','runtimeDigest','gatewayRevision')),'PIN_DRIFT')
    with tempfile.TemporaryDirectory() as folder:
        require(json.loads(render(config,pin,prior,Path(folder)))==config,'GATEWAY_DRIFT')
        new=render(config,pin,runtime,Path(folder),policy.get('streamControl'))
    proof=gateway_proof(json.loads(new))
    now=lambda:int(time.time()*1000)
    candidate={**pin,**{k:runtime[k] for k in ('runtimeKey','campaignRunId','releaseId')},
               **{k:proof[k] for k in ('runtimeDigest','gatewayRevision')},'expiresAt':now()+300000}
    # Before touching the live Gateway, persist the exact rollback identity.
    save(enrollment.with_suffix('.rollback.json'),{'config':old,'pin':pin,'policy':policy})
    try:
        deploy(policy,cm,old,new)
        verify(task,runtime,candidate)
        current=protected(pin_path)
        require({k:v for k,v in current.items() if k!='expiresAt'}=={k:v for k,v in pin.items() if k!='expiresAt'},'PIN_DRIFT')
        if not lifecycle:
            require(now()<policy['expiresAt'],'ENROLLMENT_EXPIRED')
        save(pin_path,candidate)
        save(enrollment,{**policy,'issuedRuns':[*policy['issuedRuns'],run],'binding':runtime})
        if lifecycle:
            window=active_record(proof['routeRevision'])
        else:
            opened=now()
            window={'schemaVersion':1,'runtimeKey':runtime['runtimeKey'],'campaignRunId':run,'releaseId':runtime['releaseId'],
                    'routeRevision':proof['routeRevision'],'openedAt':opened,'expiresAt':min(opened+policy['windowMs'],policy['expiresAt'])}
            require(opened<window['expiresAt']<=opened+720000,'WINDOW_INVALID')
        save(window_path,window)
    except BaseException:
        active=resource(policy,'configmap',policy['gateway'])
        if active['data']['envoy.json']==new:
            deploy(policy,active,new,old)
        if protected(pin_path)==candidate:save(pin_path,pin)
        persisted=protected(enrollment)
        if persisted.get('binding')==runtime and persisted.get('issuedRuns')==[*policy['issuedRuns'],run]:
            save(enrollment,policy)
        raise
    return {'status':'READY','campaignRunId':run,'routeRevision':proof['routeRevision'],**({'expiresAt':window['expiresAt']} if not lifecycle else {})}


if __name__=='__main__':
    try:
        enrollment=Path(sys.argv[1])
        require(enrollment.is_absolute() and enrollment.parent.stat().st_uid==os.getuid()
                and not enrollment.parent.stat().st_mode&0o077,'ENROLLMENT_UNSAFE')
        with enrollment.with_suffix('.lock').open('a') as lock:
            fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
            print(json.dumps(publish(enrollment,sys.argv[2],json.loads(sys.argv[3]))))
    except Exception as error:
        print(str(error) if isinstance(error,RuntimeError) and str(error).startswith('FLOWER_ROUTE_')
              else 'FLOWER_ROUTE_OPERATOR_CHECK_FAILED',file=sys.stderr)
        sys.exit(1)
