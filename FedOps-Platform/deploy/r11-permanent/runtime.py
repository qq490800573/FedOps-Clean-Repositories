#!/usr/bin/env python3
"""Persistent FedOps R11 host launcher and Demo checks; no Campaign writes."""
import argparse, json, os, subprocess, sys, time, urllib.request, re, hashlib, ipaddress
import http.client, http.cookies, socket, ssl
from pathlib import Path

HOME=Path.home()
CONF=HOME/'.config/fedops/r11-permanent'

def check(ok,code):
    if not ok: raise RuntimeError(code)

def read(name): return json.loads((CONF/name).read_text())
def call(cmd, timeout=30):
    return subprocess.run(cmd,capture_output=True,text=True,errors='replace',timeout=timeout)

def sha(p): return hashlib.sha256(Path(p).read_bytes()).hexdigest()
def get(url):
    with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(url,timeout=8) as r:return json.load(r)
def listener(port):
    r=call(['ss','-H','-lntp',f'sport = :{port}']);check(r.returncode==0,'SS_FAILED')
    return r.stdout.strip()
def pid(port):
    a=set(re.findall(r'pid=(\d+)',listener(port)));check(len(a)==1,'LISTENER_IDENTITY_'+str(port));return int(next(iter(a)))

def config(): return read('runtime.json')

def addresses(interface):
    r=call(['ip','-j','-4','addr','show','dev',interface]);check(r.returncode==0,'GATEWAY_INTERFACE_MISSING')
    return [x['local'] for row in json.loads(r.stdout) for x in row.get('addr_info',[]) if x.get('scope')=='global' and x.get('family')=='inet']

def gateway_ip(c):
    rows=addresses(c['interface']);check(len(rows)==1,'GATEWAY_INTERFACE_IP_AMBIGUOUS');return rows[0]

def launch_spec(kind):
    c=read(kind+'.json');cwd=Path(c['cwd']);exe=Path(c['exe'])
    check(cwd.is_dir() and exe.is_file(),'LAUNCH_PATH_MISSING:'+kind)
    env=c['env'].copy();argv=c['argv'][:]
    if kind=='gateway':
        check(sha(argv[1])==c['sourceSha256'],'GATEWAY_SOURCE_DRIFT')
        env['R11_WSL_IP']=gateway_ip(c)
    return exe,argv,cwd,env

def launch(kind):
    exe,argv,cwd,env=launch_spec(kind)
    os.chdir(cwd);os.execve(exe,argv,env)

def same_process(kind,port):
    c=read(kind+'.json');p=Path('/proc')/str(pid(port));exe,argv,cwd,env=launch_spec(kind)
    check(os.path.samefile(p/'cwd',cwd) and os.path.samefile(p/'exe',exe),'PROCESS_SOURCE_IDENTITY:'+kind)
    a=[os.fsdecode(x) for x in (p/'cmdline').read_bytes().split(b'\0') if x]
    check(a[1:]==argv[1:],'PROCESS_ARGV_IDENTITY:'+kind)
    if kind=='gateway':
        live=dict(os.fsdecode(x).split('=',1) for x in (p/'environ').read_bytes().split(b'\0') if b'=' in x)
        check(all(live.get(k)==env[k] for k in ('R11_API_HOST','R11_TLS_KEY','R11_TLS_CERT','R11_WSL_IP')),'GATEWAY_CONFIG_IDENTITY')
    return int(p.name)

def gateway_health():
    c=read('gateway.json');host=c['env']['R11_API_HOST'];ip=gateway_ip(c)
    r=call(['curl','--noproxy','*','--cacert',str(CONF/'tls/ca.crt'),'--connect-to',f'{host}:8445:{ip}:18445','--max-time','12','-fsS',f'https://{host}:8445/fedops/api/health'])
    check(r.returncode==0 and json.loads(r.stdout)=={'status':'ok','service':'fedops-web-backend'},'STRICT_API_TLS_HEALTH')
    return ip

def compose(c):return ['docker','compose','--env-file','/dev/null','-p',c['project'],'--project-directory',c['studioRepository'],'-f',str(CONF/'studio.compose.json')]

def studio_identity(c):
    r=call(['docker','inspect',c['studioContainer']]);check(r.returncode==0,'STUDIO_MISSING');v=json.loads(r.stdout)[0]
    check(v['State']['Running'] and v['Image']==c['studioImageId'],'STUDIO_IMAGE_OR_RUNNING')
    check(v['Config']['Labels'].get('com.docker.compose.project')==c['project'],'STUDIO_PROJECT_IDENTITY')
    for dest,expected in c['studioVolumes'].items():
        a=next((m for m in v['Mounts'] if m['Destination']==dest),{});check(a.get('Name')==expected,'STUDIO_VOLUME_IDENTITY')
    check(v['Config']['Labels'].get('com.docker.compose.config-hash')==c['studioComposeHash'],'STUDIO_CONFIG_HASH')
    rows=v['Config'].get('Env') or []; pairs=[x.split('=',1) for x in rows]
    check(all(len(x)==2 for x in pairs) and len({x[0] for x in pairs})==len(rows) and dict(pairs)==c['studioEnvironment'],'STUDIO_ENV_IDENTITY')
    check(sorted(v['NetworkSettings']['Networks'])==c['studioNetworkNames'],'STUDIO_NETWORK_IDENTITY')
    return v

INVENTORY=r'''import json,hashlib,sys
from pathlib import Path
base=Path(sys.argv[1]);r={};c=[]
for p in base.rglob('*'):
 rel=p.relative_to(base)
 if p.is_symlink():raise RuntimeError('SOURCE_SYMLINK_REVIEW')
 if p.is_file():
  if p.suffix=='.pyc':c.append(str(rel));continue
  if '__pycache__' in rel.parts:continue
  r[str(rel)]=hashlib.sha256(p.read_bytes()).hexdigest()
print(json.dumps({'files':r,'bytecode':sorted(c)},sort_keys=True))'''

def source_identity(c):
    expected=read('studio-source-inventory.json')
    for dest,inv in expected.items():
        for cmd in ([sys.executable,'-B','-c',INVENTORY,c['studioSourceRoots'][dest]],['docker','exec',c['studioContainer'],'python3','-B','-c',INVENTORY,dest]):
            r=call(cmd,90);check(r.returncode==0,'STUDIO_INVENTORY_UNREADABLE');v=json.loads(r.stdout);check(v['files']==inv and not v['bytecode'],'STUDIO_SOURCE_INVENTORY_DRIFT')
    return True

def studio_openapi(c):
    for path in ('/openapi.json','/api/openapi.json'):
        try:
            if get(f"http://127.0.0.1:{c['studioPort']}"+path).get('paths'):return True
        except Exception:pass
    raise RuntimeError('STUDIO_OPENAPI_UNAVAILABLE')

def proxy_rows():
    r=call(['netsh.exe','interface','portproxy','show','v4tov4']);check(r.returncode==0,'WINDOWS_PORTPROXY_READ')
    pairs=[]
    for line in r.stdout.splitlines():
        p=line.split()
        if len(p)==4 and p[1].isdigit() and p[3].isdigit():pairs.append(p)
    return pairs

def proxy_baseline():
    rows=proxy_rows();result={}
    for port,dest in (('8445','18445'),('443','10443')):
        found=[p for p in rows if p[1]==port]
        check(len(found)==1 and found[0][3]==dest,'PORTPROXY_IDENTITY_'+port)
        for value in (found[0][0],found[0][2]):ipaddress.IPv4Address(value)
        result[port]=found[0]
    return result

def windows_proxy(c,ip):
    actual=proxy_baseline();baseline=c.get('windowsProxyBaseline')
    check(baseline is not None,'PORTPROXY_BASELINE_MISSING')
    for port,row in actual.items():
        check(row[0]==baseline[port][0] and row[3]==baseline[port][3] and row[2]==ip,'PORTPROXY_DRIFT_'+port)
    return True

def repair_proxy(c,ip):
    # Explicit opt-in only. Update connectaddress of the same two existing mappings.
    ipaddress.IPv4Address(ip);actual=proxy_baseline();baseline=c.get('windowsProxyBaseline')
    check(baseline is not None,'PORTPROXY_BASELINE_MISSING')
    for port,row in actual.items():check(row[0]==baseline[port][0] and row[3]==baseline[port][3],'PORTPROXY_LISTENER_IDENTITY_'+port)
    changed=[]
    def set_row(row,target):
        return call(['netsh.exe','interface','portproxy','set','v4tov4','listenaddress='+row[0],'listenport='+row[1],'connectaddress='+target,'connectport='+row[3]],20).returncode==0
    try:
        for row in actual.values():
            if row[2]!=ip:
                check(set_row(row,ip),'WINDOWS_PORTPROXY_ADMIN_OR_SET_FAILED');changed.append(row)
        return windows_proxy(c,ip)
    except Exception:
        for row in reversed(changed):set_row(row,row[2])
        raise

def wait(fn,timeout=75):
    end=time.monotonic()+timeout
    while time.monotonic()<end:
        try:return fn()
        except Exception:time.sleep(2)
    raise RuntimeError('RECOVERY_HEALTH_TIMEOUT')

def wait_backend_ready(owner_credentials=None, *, timeout=150):
    """Poll the existing process and TLS path within one cold-start budget."""
    started = time.monotonic()
    phases = {}
    def elapsed():
        return round(time.monotonic() - started, 3)

    def attempt(name, probe):
        if name in phases:
            return
        delay = None
        while time.monotonic() - started < timeout:
            if config()['systemdManaged']:
                state = call(['systemctl', '--user', 'show', 'fedops-r11-backend.service',
                              '-p', 'ActiveState', '--value'], timeout=5).stdout.strip()
                check(state not in ('failed', 'inactive'), 'BACKEND_PROCESS_' + state.upper())
            try:
                probe()
                phases[name] = elapsed()
                return
            except (OSError, RuntimeError, ValueError, subprocess.TimeoutExpired) as error:
                delay = error
            time.sleep(.5)
        raise RuntimeError('BACKEND_READINESS_TIMEOUT:' + name) from delay

    if config()['systemdManaged']:
        def process():
            result = call(['systemctl', '--user', 'show', 'fedops-r11-backend.service',
                           '-p', 'MainPID', '--value'], timeout=5)
            check(result.returncode == 0 and int(result.stdout or '0') > 0, 'BACKEND_PROCESS_PENDING')
        attempt('process', process)
    attempt('listen4000', lambda: same_process('backend', 4000))
    attempt('httpHealth', lambda: check(
        get('http://127.0.0.1:4000/fedops/api/health') ==
        {'status': 'ok', 'service': 'fedops-web-backend'}, 'BACKEND_HEALTH'))
    attempt('tlsHealth', gateway_health)
    if owner_credentials is not None:
        attempt('ownerLoginAndTaskQuery', lambda: authenticated_gateway_check(owner_credentials))
    return phases


class BackendAuthenticationRejected(Exception):
    pass


def authenticated_gateway_check(credential_path):
    gateway = read('gateway.json')
    host, ip = gateway['env']['R11_API_HOST'], gateway_ip(gateway)
    context = ssl.create_default_context(cafile=str(CONF / 'tls/ca.crt'))
    credentials = json.loads(Path(credential_path).read_text())
    payload = json.dumps({field: credentials[field] for field in ('username', 'password')})

    class GatewayConnection(http.client.HTTPSConnection):
        def connect(self):
            with socket.create_connection((ip, 18445), timeout=5) as upstream:
                self.sock = context.wrap_socket(upstream, server_hostname=host)

    connection = GatewayConnection(host, 8445, timeout=8, context=context)
    try:
        connection.request('POST', '/fedops/api/auth/login', payload,
                           {'Content-Type': 'application/json'})
        response = connection.getresponse()
        response.read()
        if 400 <= response.status < 500:
            raise BackendAuthenticationRejected('BACKEND_OWNER_LOGIN_' + str(response.status))
        check(response.status == 200, 'BACKEND_OWNER_LOGIN_' + str(response.status))
        cookies = http.cookies.SimpleCookie()
        for key, value in response.getheaders():
            if key.lower() == 'set-cookie':
                cookies.load(value)
        check(bool(cookies), 'BACKEND_OWNER_SESSION_MISSING')
        connection.request('GET', '/fedops/api/tasks/me', headers={
            'Cookie': '; '.join(f'{key}={morsel.value}' for key, morsel in cookies.items())})
        response = connection.getresponse()
        response.read()
        if 400 <= response.status < 500:
            raise BackendAuthenticationRejected('BACKEND_TASK_QUERY_' + str(response.status))
        check(response.status == 200, 'BACKEND_TASK_QUERY_' + str(response.status))
    finally:
        connection.close()


def recover(repair_network=False):
    c=config();check(sha(CONF/'studio.compose.json')==c['studioConfigSha256'],'STUDIO_CONFIG_DRIFT')
    signer = c.get('studioSignerService')
    if signer:
        for name in c['studioSignerVolumes']:
            check(call(['docker','volume','inspect',name]).returncode==0,'SIGNER_VOLUME_MISSING')
        check(call(compose(c)+['up','-d','--no-deps','--no-build','--pull','never','--no-recreate',signer],90).returncode==0,'STUDIO_SIGNER_RECOVER_FAILED')
    # No pull, build, remove, campaign command or scaling. Refuse foreign container.
    r=call(['docker','inspect',c['studioContainer']])
    if r.returncode==0:
        v=json.loads(r.stdout)[0];check(v['Config']['Labels'].get('com.docker.compose.config-hash')==c['studioComposeHash'] and v['Image']==c['studioImageId'],'FOREIGN_STUDIO_CONTAINER')
        if not v['State']['Running']:
            check(call(['docker','start',c['studioContainer']],90).returncode==0,'STUDIO_START_FAILED')
    else:
        r=call(['docker','image','inspect',c['studioImageTag']]);check(r.returncode==0 and json.loads(r.stdout)[0]['Id']==c['studioImageId'],'STUDIO_IMAGE_TAG_DRIFT')
        for name in c['studioVolumes'].values():check(call(['docker','volume','inspect',name]).returncode==0,'PERSISTENT_VOLUME_MISSING')
        check(call(compose(c)+['up','-d','--no-deps','--no-build','--pull','never','--no-recreate',c['studioService']],180).returncode==0,'STUDIO_RECOVER_FAILED')
    wait(lambda:studio_identity(c));source_identity(c)
    for kind,port in [('backend',4000),('gateway',18445)]:
        if listener(port):same_process(kind,port);continue
        if c['systemdManaged']:
            check(call(['systemctl','--user','start','fedops-r11-'+kind+'.service'],90).returncode==0,'SYSTEMD_START_FAILED:'+kind)
        else:
            with (CONF/(kind+'.log')).open('ab') as log:
                subprocess.Popen([sys.executable,'-B',__file__,'--launch',kind],stdin=subprocess.DEVNULL,stdout=log,stderr=subprocess.STDOUT,start_new_session=True,close_fds=True)
        wait(lambda:same_process(kind,port), timeout=150 if kind=='backend' else 75)
    wait_backend_ready()
    if repair_network:repair_proxy(c,gateway_ip(read('gateway.json')))
    return demo()

def demo():
    c=config();result={}
    def test(name,fn):
        try:fn();result[name]='PASS'
        except Exception as e:result[name]='BLOCKED:'+ (str(e) if isinstance(e,RuntimeError) else type(e).__name__)
    test('studio_config',lambda:check(sha(CONF/'studio.compose.json')==c['studioConfigSha256'],'CONFIG_CHANGED'))
    test('studio',lambda:studio_identity(c))
    test('backend',lambda:(same_process('backend',4000),check(get('http://127.0.0.1:4000/fedops/api/health')=={'status':'ok','service':'fedops-web-backend'},'BACKEND_HEALTH')))
    test('backend_source_guard',lambda:check(all(sha(Path(read('backend.json')['cwd'])/p)==h for p,h in c['backendGuardHashes'].items()),'BACKEND_SOURCE_DRIFT'))
    test('studio_api',lambda:studio_openapi(c))
    test('studio_source_inventory',lambda:source_identity(c))
    test('api_tls',lambda:(same_process('gateway',18445),gateway_health()))
    test('manager_listener',lambda:check(bool(listener(18000)),'MANAGER_DOWN'))
    for p in c['preservedListeningPorts']:
        test('port_'+str(p),lambda p=p:check(bool(listener(p)),'LISTENER_MISSING'))
    test('flower_gateway_10443',lambda:check(bool(listener(10443)),'FLOWER_GATEWAY_NOT_LISTENING'))
    test('windows_portproxy',lambda:windows_proxy(c,gateway_ip(read('gateway.json'))))
    result['systemd_user_services']='PASS' if c['systemdManaged'] and all(call(['systemctl','--user','is-active','fedops-r11-'+k+'.service']).stdout.strip()=='active' for k in ('backend','gateway')) else 'PENDING'
    result['windows_boot_recovery']='NOT_YET_TESTED';result['real_fl']='MANUAL_CERTIFICATION_REQUIRED'
    print(json.dumps(result,indent=2));return 0 if all(v=='PASS' for k,v in result.items() if k not in ('windows_boot_recovery','real_fl')) else 2

def main():
    p = argparse.ArgumentParser()
    actions = p.add_mutually_exclusive_group(required=True)
    actions.add_argument('--launch', choices=['backend','gateway'])
    actions.add_argument('--demo', action='store_true')
    actions.add_argument('--recover', action='store_true')
    actions.add_argument('--backend-ready', action='store_true')
    p.add_argument('--owner-credentials', type=Path, help='Existing operator credential file for the TLS readiness check')
    p.add_argument('--repair-network', action='store_true',
                   help='Explicitly update only existing 8445 and 443 Windows PortProxy connect addresses')
    a = p.parse_args()
    os.umask(0o077)
    try:
        check(a.owner_credentials is None or a.backend_ready, 'OWNER_CREDENTIALS_REQUIRE_BACKEND_READY')
        check(not a.repair_network or a.recover,'REPAIR_NETWORK_REQUIRES_RECOVER')
        if a.backend_ready:
            print(json.dumps(wait_backend_ready(a.owner_credentials), indent=2))
            return 0
        if a.launch:launch(a.launch)
        return recover(a.repair_network) if a.recover else demo()
    except Exception as e:print('BLOCKED='+ (str(e) if isinstance(e,(RuntimeError, BackendAuthenticationRejected)) else type(e).__name__),file=sys.stderr);return 1
if __name__=='__main__':sys.exit(main())
