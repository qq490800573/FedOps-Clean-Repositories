"""FL-03B candidate, read-only original PY route. Joint deployment candidate; feature flag defaults closed."""
import json,re,time
HEX=r'[a-f0-9]{64}'; ID=r'[A-Za-z0-9_-]{1,128}'
def need(x,c):
 if not x: raise RuntimeError(c)

def match(p,s):return isinstance(s,str) and re.fullmatch(p,s) is not None

def one(rows,code):need(len(rows)==1,code);return rows[0]

def owner(obj,kind,uid):
 return any(x.get('controller') is True and x.get('kind')==kind and x.get('uid')==uid for x in obj['metadata'].get('ownerReferences',[]))

def annotation_binding(m,ta,run):
 ma=m.get('annotations') or {}; annotation=ma.get('fedops.io/campaign-run-id')
 if annotation:
  need(annotation==run and ma.get('fedops.io/campaign-state') not in ('completed','failed','stopped','stopping') and not ma.get('fedops.io/campaign-ended-at'),'CONTROLLER_CAMPAIGN_CONFLICT')
  return 'EXPLICIT_CONTROLLER_BINDING'
 need(not any(ta.get(x) for x in ('fedops.io/allocation-id','fedops.io/execution-contract','fedops.io/resume-descriptor')) and not any(ma.get(x) for x in ('fedops.io/campaign-snapshot','fedops.io/campaign-state','fedops.io/campaign-ended-at')),'MISSING_CONTROLLER_BINDING_NOT_LEGACY')
 return 'ORIGINAL_PY_PROCESS_BINDING'

def snapshot(d,key,a,k):
 m=d['metadata']; tm=d['spec']['template']['metadata'];ta=tm.get('annotations') or {};release=ta.get('fedops.io/release-id');bundle=ta.get('fedops.io/release-sha256')
 need(match(ID,release) and match(HEX,bundle),'DEPLOYMENT_RELEASE_IDENTITY_INVALID');need(a['releaseId']==release and a['bundleSha256']==bundle,'MANAGER_RELEASE_BINDING_MISMATCH')
 mode=annotation_binding(m,ta,a['runId']);need(mode=='ORIGINAL_PY_PROCESS_BINDING','ONLY_ORIGINAL_PY_MODE_SUPPORTED');need(tm.get('labels',{}).get('task_id')==key,'CONTROLLER_TASK_MISMATCH')
 c=one([c for c in d['spec']['template']['spec']['containers'] if c['name']=='fl-server'],'TEMPLATE_CONTAINER_NOT_UNIQUE');env={x['name']:x.get('value') for x in c.get('env',[]) if 'value' in x}
 need(all(env.get(k)==v for k,v in [('TASK_ID',key),('FEDOPS_RELEASE_ID',release),('FEDOPS_RELEASE_ARCHIVE_SHA256',bundle)]),'TEMPLATE_ENV_SCOPE_MISMATCH')
 rs=[r for r in k('get','replicasets','-l','task_id='+key)['items'] if owner(r,'Deployment',m['uid'])];ids={r['metadata']['uid'] for r in rs}
 pods=[p for p in k('get','pods','-l','app=fl-server,task_id='+key)['items'] if any(owner(p,'ReplicaSet',i) for i in ids)]
 p=one(pods,'CONTROLLED_POD_NOT_UNIQUE');pm=p['metadata'];st=p['status'];need(not pm.get('deletionTimestamp') and st['phase']=='Running' and st.get('podIP'),'POD_NOT_RUNNING')
 cs=one([x for x in st.get('containerStatuses',[]) if x['name']=='fl-server'],'RUNTIME_CONTAINER_NOT_UNIQUE');need(cs.get('ready') and cs.get('state',{}).get('running') and cs.get('containerID'),'RUNTIME_CONTAINER_NOT_READY')
 need(match(HEX,env.get('FEDOPS_INITIAL_MODEL_SHA256')),'INITIAL_MODEL_IDENTITY_MISSING');name='fl-server-service-'+key;svc=k('get','service',name);sp=svc['spec'];sm=svc['metadata'];need(not sm.get('deletionTimestamp') and sm.get('labels',{}).get('task_id')==key and sp.get('selector')=={'app':'fl-server','task_id':key},'SERVICE_SCOPE_MISMATCH')
 port=one(sp['ports'],'SERVICE_PORT_NOT_UNIQUE');need(port.get('port')==80 and port.get('targetPort')==8080 and port.get('protocol','TCP')=='TCP' and sp.get('clusterIP') not in (None,'None',''),'SERVICE_PORT_MISMATCH')
 ep=k('get','endpoints',name);sub=one(ep.get('subsets',[]),'ENDPOINT_SUBSET_NOT_UNIQUE');addr=one(sub.get('addresses',[]),'ENDPOINT_ADDRESS_NOT_UNIQUE');eport=one(sub.get('ports',[]),'ENDPOINT_PORT_NOT_UNIQUE');ref=addr.get('targetRef',{})
 need(not sub.get('notReadyAddresses') and eport.get('port')==8080 and eport.get('protocol','TCP')=='TCP','ENDPOINT_NOT_READY');need(ref.get('kind')=='Pod' and ref.get('uid')==pm['uid'] and ref.get('name')==pm['name'] and ref.get('namespace')=='fedops' and addr.get('ip')==st['podIP'],'ENDPOINT_POD_MISMATCH')
 row=dict(runtimeKey=key,campaignRunId=a['runId'],releaseId=release,bundleSha256=bundle,deploymentUid=m['uid'],generation=m['generation'],podUid=pm['uid'],containerId=cs['containerID'],restartCount=cs['restartCount'],serviceUid=sm['uid'],endpointUid=ep['metadata']['uid'],serviceHost=name+'.fedops.svc.cluster.local',servicePort=80,targetPort=8080,serviceClusterIp=sp['clusterIP'],podIp=st['podIP'])
 need(all(isinstance(row[x],str) and row[x] for x in ('deploymentUid','podUid','containerId','serviceUid','endpointUid')),'RUNTIME_IDENTITY_INCOMPLETE');return row,pm['name'],mode
PROBE="\nimport os,sys,json\nfrom pathlib import Path\nrun,release,task,bundle,base,target=sys.argv[1:];sockets=set()\nfor table in ('/proc/net/tcp','/proc/net/tcp6'):\n    for line in Path(table).read_text().splitlines()[1:]:\n        f=line.split()\n        if f[3]=='0A' and int(f[1].split(':')[1],16)==8080:sockets.add('socket:['+f[9]+']')\nfound=[]\nfor p in Path('/proc').glob('[0-9]*'):\n    try:\n        cmd=(p/'cmdline').read_bytes().split(b'\\0')\n        if b'federated_task.federated_learning.server_main' not in cmd:continue\n        env=dict(x.split(b'=',1) for x in (p/'environ').read_bytes().split(b'\\0') if b'=' in x)\n        if any(env.get(k)!=v.encode() for k,v in ((b'FEDOPS_CAMPAIGN_RUN_ID',run),(b'FEDOPS_RELEASE_ID',release),(b'TASK_ID',task),(b'FEDOPS_RELEASE_ARCHIVE_SHA256',bundle),(b'FEDOPS_BASE_GLOBAL_MODEL_VERSION',base),(b'FEDOPS_TARGET_GLOBAL_MODEL_VERSION',target))):continue\n        owns=False\n        for fd in (p/'fd').iterdir():\n            try:owns=owns or os.readlink(fd) in sockets\n            except OSError:continue\n        if not owns:continue\n        ticks=(p/'stat').read_text().rsplit(')',1)[1].split()[19]\n        found.append(dict(pid=int(p.name),startTicks=ticks))\n    except (OSError,ValueError,IndexError):continue\nmarker=Path('/app/data/release.identity').read_text().split() if Path('/app/data/release.identity').is_file() else []\nprint('FL03_PROCESS '+json.dumps(dict(matches=found,releaseIdentityMatches=marker==[bundle,release])))\n"

def manager_scope(summary, task, run, release):
    need(match(r'[a-z0-9][a-z0-9-]{0,44}',task) and match(ID,run) and match(ID,release),'INVALID_SCOPE')
    st=summary.get('server_status') or {}; info=summary.get('fl_server_info') or {}
    need(summary.get('task_id')==task and st.get('release_id')==release and st.get('campaign_release_id')==release,'MANAGER_RELEASE_MISMATCH')
    need(st.get('campaign_run_id')==run and info.get('campaign_run_id')==run and st.get('campaign_status')==info.get('campaign_status')=='running' and info.get('ready') is True and not st.get('campaign_ended_at') and not info.get('campaign_ended_at'),'MANAGER_RUN_MISMATCH')
    base=info.get('base_global_model_version'); target=info.get('target_global_model_version'); bundle=st.get('release_sha256')
    need(type(base) is int and base>=0 and type(target) is int and target>base and st.get('base_global_model_version')==base and st.get('target_global_model_version')==target and match(HEX,bundle),'MANAGER_MODEL_OR_BUNDLE_INVALID')
    return dict(runId=run,releaseId=release,bundleSha256=bundle,base=base,target=target)

def inspect_original_py_route(task, namespace, run, release, summary, k, probe):
    need(namespace=='fedops','NAMESPACE_NOT_ADMITTED')
    def take():
        a=manager_scope(summary(task),task,run,release)
        d=k('get','deployment','fl-server-deploy-'+task); s=d.get('status',{}); m=d['metadata']
        need(d['spec'].get('replicas')==s.get('replicas')==s.get('readyReplicas')==1 and m['generation']==s.get('observedGeneration'),'RUNTIME_NOT_READY')
        row,pod,mode=snapshot(d,task,a,k)
        v=probe(pod,row,a)
        need(v.get('releaseIdentityMatches') is True,'RUNTIME_RELEASE_MARKER_MISMATCH')
        proc=one(v.get('matches',[]),'FLOWER_LISTENER_PROCESS_NOT_UNIQUE')
        need(type(proc.get('pid')) is int and proc['pid']>0 and match(r'[0-9]+',proc.get('startTicks')),'PROCESS_IDENTITY_INVALID')
        return a,row,proc
    before=take(); after=take(); need(before==after,'RUNTIME_ROUTE_CHANGED')
    _,row,proc=before
    return dict(schemaVersion='standard-runtime-route-v1',scope='standard-communication-observation',**row,**proc,observedAtMs=time.time_ns()//1_000_000)


def observe_route(task, namespace, run, release, summary):
    from kubernetes import client, config
    from kubernetes.stream import stream
    cfg = client.Configuration()
    config.load_incluster_config(client_configuration=cfg)

    def k(*args):
        need(args[0]=='get','READ_ONLY_METHOD'); kind=args[1]; name=args[2] if len(args)>2 and args[2]!='-l' else None
        selector=args[-1] if '-l' in args else None
        with client.ApiClient(configuration=cfg) as api:
            apps=client.AppsV1Api(api); core=client.CoreV1Api(api)
            if kind=='deployment': v=apps.read_namespaced_deployment(name,'fedops',_request_timeout=5)
            elif kind=='replicasets': v=apps.list_namespaced_replica_set('fedops',label_selector=selector,_request_timeout=5)
            elif kind=='pods': v=core.list_namespaced_pod('fedops',label_selector=selector,_request_timeout=5)
            elif kind=='service': v=core.read_namespaced_service(name,'fedops',_request_timeout=5)
            elif kind=='endpoints': v=core.read_namespaced_endpoints(name,'fedops',_request_timeout=5)
            else: raise RuntimeError('UNSUPPORTED_KIND')
            return api.sanitize_for_serialization(v)

    def probe(pod,row,a):
        with client.ApiClient(configuration=cfg) as api:
            core=client.CoreV1Api(api)
            v=stream(core.connect_get_namespaced_pod_exec,pod,'fedops',container='fl-server',command=['python3','-B','-c',PROBE,row['campaignRunId'],row['releaseId'],row['runtimeKey'],row['bundleSha256'],str(a['base']),str(a['target'])],stderr=False,stdin=False,stdout=True,tty=False,_request_timeout=8)
            need(isinstance(v,str) and len(v)<=4096,'PROCESS_OUTPUT_INVALID');return one([json.loads(s[len('FL03_PROCESS '):]) for s in v.splitlines() if s.startswith('FL03_PROCESS ')],'PROCESS_RECEIPT_MISSING')
    return inspect_original_py_route(task, namespace, run, release, summary, k, probe)
