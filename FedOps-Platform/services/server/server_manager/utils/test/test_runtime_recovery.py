import importlib.util
import io
import hashlib
import json
import os
import socket
import socketserver
import tempfile
import threading
import unittest
import urllib.error
import zipfile
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from types import SimpleNamespace as NS
from unittest.mock import Mock, patch
from fastapi import HTTPException
from kubernetes import client
from utils import runtime_bootstrap as bootstrap, runtime_control as control, native_network as network

spec=importlib.util.spec_from_file_location('h4_routes',Path(__file__).resolve().parents[5]/'deploy/h4-fl/route_adapter.py')
routes=importlib.util.module_from_spec(spec);spec.loader.exec_module(routes)
proxy_spec=importlib.util.spec_from_file_location('h4_proxy',Path(__file__).resolve().parents[5]/'deploy/h4-fl/route_proxy.py')
proxy_module=importlib.util.module_from_spec(proxy_spec);proxy_spec.loader.exec_module(proxy_module)

def service(name,port,uid=None):
    return {'metadata':{'name':name,'uid':uid or name+'-uid','labels':{'task_id':name}},
        'spec':{'type':'NodePort','ports':[{'port':80,'targetPort':8080,'nodePort':port}]}}

class Process:
    def __init__(self):self.exited=False;self.fedops_listening=threading.Event();self.fedops_listening.set()
    def poll(self):return 0 if self.exited else None
    def terminate(self):self.exited=True
    def wait(self,timeout=None):return 0

class RouteRecoveryTests(unittest.TestCase):
    def test_two_tasks_restart_service_change_and_delete_are_isolated(self):
        desired=[service('task-a',30001),service('task-b',30002)]
        processes=[]
        def start(route):p=Process();processes.append(p);return p
        agent=routes.Adapter('h4-router',reader=lambda:desired,starter=start,probe=lambda port:True)
        try:
            snapshot=agent.reconcile();self.assertEqual({r['port'] for r in snapshot['routes']},{30001,30002})
            self.assertTrue(all(r['ready'] for r in snapshot['routes']))
            first=processes[0];second=processes[1]
            desired[0]=service('task-a',30003,'replacement-uid')
            agent.reconcile();self.assertTrue(first.exited);self.assertFalse(second.exited)
            desired.pop(0);snapshot=agent.reconcile();self.assertEqual([r['taskId'] for r in snapshot['routes']],['task-b'])
            second.exited=True;agent.reconcile();self.assertEqual(len(processes),4)
            restarted=routes.Adapter('h4-router',reader=lambda:desired,starter=start,probe=lambda port:True)
            try:self.assertEqual(restarted.reconcile()['routes'][0]['port'],30002)
            finally:restarted.close()
        finally:agent.close()

    def test_list_failure_withdraws_ready_without_deleting_routes(self):
        agent=routes.Adapter('h4-router',reader=lambda:[service('a',30001)],starter=lambda _:Process(),probe=lambda _:True)
        try:
            agent.reconcile();agent.reader=Mock(side_effect=TimeoutError())
            with self.assertRaises(TimeoutError):agent.reconcile()
            self.assertFalse(agent.snapshot()['routes'][0]['ready'])
        finally:agent.close()

    def test_no_forward_listener_no_ready_even_when_another_listener_exists(self):
        process=Process();process.fedops_listening.clear()
        agent=routes.Adapter('h4-router',reader=lambda:[service('a',30001)],starter=lambda _:process,probe=lambda _:True)
        try:self.assertFalse(agent.reconcile()['routes'][0]['ready'])
        finally:agent.close()

    def test_publication_scope_and_duplicate_ports_are_rejected(self):
        with self.assertRaises(ValueError):routes.Adapter('p7h4e2e1108-fl-aggregation-1',scope='external')
        with self.assertRaises(ValueError):routes.desired_routes([service('a',30001),service('b',30001)])

    def test_native_publication_requires_exact_service_uid_and_nodeport(self):
        service_obj=client.V1Service(metadata=client.V1ObjectMeta(name='a',uid='uid',labels={'task_id':'a'}),
            spec=client.V1ServiceSpec(ports=[client.V1ServicePort(port=80,node_port=30001,target_port=8080)]))
        route={'serviceName':'a','serviceUid':'foreign','taskId':'a','nodePort':30001,'port':30001,'host':'h4-router','scope':'h4-internal','ready':True}
        with patch.object(network,'route_snapshot',return_value={'routes':[route]}):
            with self.assertRaises(ValueError):network.published_route(service_obj)
            route['serviceUid']='uid';route['ready']=False
            with self.assertRaises(TimeoutError):network.published_route(service_obj)

    def test_parallel_reconcile_keeps_exactly_two_independent_forwards(self):
        from concurrent.futures import ThreadPoolExecutor
        processes=[]
        def start(route):p=Process();processes.append(p);return p
        agent=routes.Adapter('router.example',reader=lambda:[service('a',30001),service('b',30002)],starter=start,probe=lambda _:True)
        try:
            with ThreadPoolExecutor(max_workers=8) as pool:list(pool.map(lambda _:agent.reconcile(),range(16)))
            self.assertEqual(len(processes),2)
            self.assertEqual(len(agent.snapshot()['routes']),2)
        finally:agent.close()

    def test_client_ack_is_identity_bound_and_expires(self):
        agent=routes.Adapter('h4-router',reader=lambda:[service('a',30001)],starter=lambda _:Process(),probe=lambda _:True,require_client_ack=True)
        try:
            self.assertFalse(agent.reconcile()['routes'][0]['ready'])
            with self.assertRaises(ValueError):agent.acknowledge([{'serviceName':'a','serviceUid':'other','nodePort':30001,'ready':True}])
            agent.acknowledge([{'serviceName':'a','serviceUid':'a-uid','nodePort':30001,'ready':True}])
            self.assertFalse(agent.snapshot()['routes'][0]['ready'])
            agent.acknowledge([{'serviceName':'a','serviceUid':'a-uid','nodePort':30001,'kind':'gateway','ready':True}])
            self.assertTrue(agent.snapshot()['routes'][0]['ready'])
            with patch.object(routes.time,'monotonic',return_value=10**12):self.assertFalse(agent.snapshot()['routes'][0]['ready'])
        finally:agent.close()

    def test_real_loopback_proxy_preserves_bytes_for_two_independent_tasks(self):
        class Echo(socketserver.BaseRequestHandler):
            def handle(self):self.request.sendall(self.request.recv(1024))
        servers=[];forwards=[]
        try:
            for _ in range(2):
                server=socketserver.ThreadingTCPServer(('127.0.0.1',0),Echo);servers.append(server)
                threading.Thread(target=server.serve_forever,daemon=True).start()
                forward=proxy_module.Forward(server.server_address[1],'127.0.0.1',bind='127.0.0.2');forwards.append(forward)
            for i,server in enumerate(servers):
                payload=('task-'+str(i)).encode()
                with socket.create_connection(('127.0.0.2',server.server_address[1]),timeout=2) as connection:
                    connection.sendall(payload);self.assertEqual(connection.recv(1024),payload)
        finally:
            for forward in forwards:forward.close()
            for server in servers:server.shutdown();server.server_close()

class RecoverySecurityTests(unittest.TestCase):
    def test_foreign_pod_cannot_refresh_even_with_current_allocation(self):
        proof={'replicas':1,'allocationId':'a','deploymentUid':'uid'}
        pod=NS(metadata=NS(deletion_timestamp=None),status=NS(pod_ip='10.0.0.1'))
        with patch.object(control,'identity',return_value=(Mock(),Mock(),Mock(),proof)),patch.object(control,'controlled_pods',return_value=[pod]),patch('requests.post') as post:
            with self.assertRaises(HTTPException) as error:control.bootstrap_credentials('task','fedops-h4-fl',NS(client=NS(host='10.0.0.2')))
            self.assertEqual(error.exception.status_code,403);post.assert_not_called()

    def test_old_pod_from_same_deployment_cannot_refresh_new_allocation(self):
        proof={'replicas':1,'allocationId':'new','releaseId':'r','deploymentUid':'uid'}
        pod=NS(metadata=NS(deletion_timestamp=None,annotations={'fedops.io/allocation-id':'old','fedops.io/release-id':'r'}),status=NS(pod_ip='10.0.0.1'))
        request=NS(client=NS(host='10.0.0.1'))
        with patch.object(control,'identity',return_value=(Mock(),Mock(),Mock(),proof)),patch.object(control,'controlled_pods',return_value=[pod]),patch('requests.post') as post:
            with self.assertRaises(HTTPException):control.bootstrap_credentials('task','fedops-h4-fl',request)
            post.assert_not_called()

    def test_rolling_update_selects_only_current_allocation_pods(self):
        old=NS(metadata=NS(deletion_timestamp=None,annotations={'fedops.io/release-id':'r','fedops.io/allocation-id':'old'}))
        new=NS(metadata=NS(deletion_timestamp=None,annotations={'fedops.io/release-id':'r','fedops.io/allocation-id':'new'}))
        selected=control.matching_runtime_pods([old,new],{'fedops.io/release-id':'r','fedops.io/allocation-id':'new'})
        self.assertEqual(selected,[new])

    def test_resume_rejects_wrong_release_or_allocation_before_any_patch(self):
        proof={'releaseId':'r','bundleSha256':'a','checkpointSha256':'b','allocationId':'allocation'}
        apps=Mock()
        release={'release_id':'r','archive_sha256':'a','model_sha256':'b','allocation_id':'foreign'}
        with patch.object(control,'identity',return_value=(apps,Mock(),Mock(),proof)):
            with self.assertRaises(HTTPException):control.resume('t','fedops-h4-fl',{},release)
            release['allocation_id']='allocation';release['release_id']='other'
            with self.assertRaises(HTTPException):control.resume('t','fedops-h4-fl',{},release)
        apps.patch_namespaced_deployment.assert_not_called()

    def test_resume_cas_preserves_uid_and_allocation_and_renews_urls(self):
        proof={'releaseId':'r','bundleSha256':'a','checkpointSha256':'b','allocationId':'allocation'}
        apps=Mock();apps.api_client.sanitize_for_serialization=lambda x:x
        deployment=NS(metadata=NS(uid='uid',resource_version='42',name='runtime'),spec=NS(template=NS(
            metadata=NS(annotations={'fedops.io/release-id':'r'}),spec=NS(containers=[{'name':'fl-server','env':[],'args':['echo ready']}]))))
        release={'release_id':'r','archive_sha256':'a','model_sha256':'b','allocation_id':'allocation',
            'execution_contract':'maincompat-python/1','archive_url':'http://mock.invalid/new/archive','model_url':'http://mock.invalid/new/model'}
        with patch.object(control,'identity',return_value=(apps,Mock(),deployment,proof)):
            result=control.resume('t','fedops-h4-fl',{},release)
        body=apps.patch_namespaced_deployment.call_args.args[2]
        self.assertEqual(body[0],{'op':'test','path':'/metadata/uid','value':'uid'})
        self.assertEqual(body[-1]['value'],1)
        self.assertEqual(body[-2]['value']['fedops.io/allocation-id'],'allocation')
        self.assertIn('refresh-runtime-credentials.py',body[2]['value'][0]['args'][0])
        self.assertEqual(result['state'],'preparing')

class CampaignStopAlignmentTests(unittest.TestCase):
    def test_main_stop_proves_current_run_exit_without_scaling_or_deleting(self):
        proof={'replicas':1,'releaseId':'r','allocationId':'a'}
        apps=Mock();core=Mock();deployment=NS(spec=NS(replicas=1,template=NS(metadata=NS(annotations={'fedops.io/release-id':'r','fedops.io/allocation-id':'a'}))))
        pod=NS(metadata=NS(name='pod',deletion_timestamp=None,annotations={'fedops.io/release-id':'r','fedops.io/allocation-id':'a'}))
        with patch.object(control,'identity',return_value=(apps,core,deployment,proof)),patch.object(control,'controlled_pods',return_value=[pod]),patch('kubernetes.stream.stream',return_value='FEDOPS_STOP_PROOF {"stopped":true}') as stream:
            for _ in range(2):
                result=control.stop_campaign_process('task','fedops-h4-fl',{'runId':'run-a'})
                self.assertEqual(result['replicas'],1);self.assertTrue(result['stopped'])
            self.assertIn('run-a',stream.call_args.kwargs['command'])
            apps.patch_namespaced_deployment.assert_not_called();core.delete_namespaced_pod.assert_not_called()
            stream.return_value='FEDOPS_STOP_PROOF {"stopped":false}'
            with self.assertRaises(HTTPException):control.stop_campaign_process('task','fedops-h4-fl',{'runId':'run-a'})

    def test_stale_pid_file_never_kills_an_unrelated_process(self):
        import sys
        from contextlib import redirect_stdout
        with tempfile.TemporaryDirectory() as directory:
            pid=Path(directory)/'server.pid';pid.write_text(str(os.getpid()))
            output=io.StringIO()
            with patch.object(sys,'argv',['probe','other-task','r','run-a',str(pid)]),patch('os.kill') as kill,redirect_stdout(output):
                with self.assertRaises(SystemExit):exec(compile(control.STOP_CAMPAIGN_PROGRAM,'stop-probe','exec'),{})
            self.assertIn('PID_IDENTITY_MISMATCH',output.getvalue());kill.assert_not_called()

class MainApiAlignmentTests(unittest.TestCase):
    def test_main_pause_and_legacy_resume_keep_replica_semantics_modern_resume_requires_identity(self):
        import ast
        from utils import scalable_server_operator as operator
        source=Path(__file__).resolve().parents[2]/'app.py'
        tree=ast.parse(source.read_text())
        selected=[n for n in tree.body if isinstance(n,ast.FunctionDef) and n.name in ('pause_server_web','resume_server_web')]
        server=NS(FLSeReady=True);cache={}
        scope={'app':NS(post=lambda *_:lambda f:f),'runtime_control':Mock(),'TARGET_NAMESPACE':'fedops',
            'HTTPException':HTTPException,'logger':Mock(),'FLSe_dict':{'task':server},'fl_server_status':cache}
        exec(compile(ast.Module(body=selected,type_ignores=[]),str(source),'exec'),scope)
        with patch.object(operator,'pause_fl_server',return_value=True),patch.object(operator,'resume_fl_server',return_value=True) as resume:
            scope['pause_server_web']('task');self.assertFalse(server.FLSeReady);self.assertEqual(cache['task']['status'],'FL Server Paused')
            scope['runtime_control'].identity.return_value=(None,None,None,{'runtimeProfile':'legacy-v1'})
            scope['resume_server_web']('task');resume.assert_called_once();self.assertEqual(cache['task']['status'],'FL Server Creating')
            resume.reset_mock();scope['runtime_control'].identity.return_value=(None,None,None,{'runtimeProfile':'federated-task-v3'})
            with self.assertRaises(HTTPException) as error:scope['resume_server_web']('task')
            self.assertEqual(error.exception.status_code,409);resume.assert_not_called()

class DownloadIntegrationTests(unittest.TestCase):
    def test_bootstrap_refresh_replaces_stale_urls_without_an_expired_bearer(self):
        credentials={'release_id':'r','archive_sha256':'a','model_sha256':'b',
            'archive_url':'http://mock.invalid/fresh/archive','model_url':'http://mock.invalid/fresh/model'}
        original_open=os.open
        with tempfile.TemporaryDirectory() as directory:
            output=Path(directory)/'credentials.env'
            def opened(path,flags,mode):
                self.assertEqual(path,'/app/data/runtime-credentials.env')
                self.assertEqual(mode,0o600)
                self.assertTrue(flags & os.O_NOFOLLOW)
                return original_open(output,flags,mode)
            with patch.dict(os.environ,{'SERVER_MANAGER_URL':'http://manager.invalid','TASK_ID':'generic-task',
                'FEDOPS_RELEASE_ID':'r','FEDOPS_RELEASE_ARCHIVE_SHA256':'a','FEDOPS_INITIAL_MODEL_SHA256':'b',
                'FEDOPS_RELEASE_ARCHIVE_URL':'http://expired.invalid/archive'}),patch('os.open',side_effect=opened),patch('urllib.request.urlopen',return_value=io.StringIO(json.dumps(credentials))) as request:
                exec(compile(bootstrap.REFRESH_CREDENTIALS_PROGRAM,'refresh','exec'),{})
            self.assertEqual(len(output.read_text().splitlines()),2)
            self.assertIn('fresh/archive',output.read_text());self.assertNotIn('expired',output.read_text())
            self.assertTrue(request.call_args.args[0].full_url.endswith('/generic-task/bootstrap-credentials'))


    def test_refresh_rejects_changed_release_before_writing_credentials(self):
        values={'SERVER_MANAGER_URL':'http://manager.invalid','TASK_ID':'task','FEDOPS_RELEASE_ID':'correct',
            'FEDOPS_RELEASE_ARCHIVE_SHA256':'a','FEDOPS_INITIAL_MODEL_SHA256':'b'}
        with patch.dict(os.environ,values),patch('os.open') as opened,patch('urllib.request.urlopen',return_value=io.StringIO(json.dumps({'release_id':'foreign'}))):
            with self.assertRaisesRegex(RuntimeError,'identity mismatch'):
                exec(compile(bootstrap.REFRESH_CREDENTIALS_PROGRAM,'refresh','exec'),{})
            opened.assert_not_called()

    def test_first_bootstrap_valid_and_expired_http_download_and_sha_mismatch(self):
        buffer=io.BytesIO()
        with zipfile.ZipFile(buffer,'w') as archive:archive.writestr('generic.py','MODEL=1')
        bundle=buffer.getvalue();model=b'model-bytes'
        class Handler(BaseHTTPRequestHandler):
            def log_message(self,*_):pass
            def do_GET(self):
                if self.path.startswith('/expired'):
                    self.send_error(403);return
                raw=bundle if self.path.endswith('/archive') else model
                self.send_response(200);self.end_headers();self.wfile.write(raw)
        server=ThreadingHTTPServer(('127.0.0.1',0),Handler)
        thread=threading.Thread(target=server.serve_forever,daemon=True);thread.start()
        base='http://127.0.0.1:'+str(server.server_port)
        try:
            with tempfile.TemporaryDirectory() as directory:
                root=Path(directory);code=root/'code';code.mkdir()
                args=[hashlib.sha256(bundle).hexdigest(),hashlib.sha256(model).hexdigest(),root/'archive.zip',root/'model',code]
                bootstrap.download_release(base+'/fresh/archive',base+'/fresh/model',*args)
                self.assertTrue((code/'generic.py').exists())
                with self.assertRaises(urllib.error.HTTPError):bootstrap.download_release(base+'/expired/archive',base+'/fresh/model',*args)
                args[0]='0'*64
                with self.assertRaisesRegex(ValueError,'SHA256'):bootstrap.download_release(base+'/fresh/archive',base+'/fresh/model',*args)
        finally:server.shutdown();server.server_close();thread.join(2)

if __name__=='__main__':unittest.main()


class ArchitectureConvergenceTests(unittest.TestCase):
    def test_native_two_services_need_no_route_api_secret_or_ack(self):
        from utils import deployment_config
        def obj(name,uid,port):
            return client.V1Service(metadata=client.V1ObjectMeta(name=name,uid=uid,labels={'task_id':name}),
                spec=client.V1ServiceSpec(type='NodePort',selector={'app':'fl-server','task_id':name},
                    ports=[client.V1ServicePort(port=80,target_port=8080,node_port=port)]))
        services={'identity-a':obj('identity-a','uid-a',30111),'identity-b':obj('identity-b','uid-b',30112)}
        core=Mock();core.read_namespaced_service.side_effect=lambda name,namespace,**kw:services[name]
        core.read_namespaced_endpoints.return_value=NS(subsets=[NS(addresses=[NS(ip='10.0.0.1')],ports=[NS(port=8080)])])
        with patch.dict(os.environ,{'FEDOPS_FL_NETWORK_MODE':'native-k8s','FEDOPS_FL_NODE_HOST':'verified-relay.example','FEDOPS_FL_CLIENT_SCOPE':'h4-internal'},clear=True),patch.object(deployment_config,'TARGET_NAMESPACE','fedops-h4-fl'),patch.object(network,'route_snapshot',side_effect=AssertionError('No independent route control plane')),patch.object(network,'published_route',side_effect=AssertionError('No ACK control plane')):
            one=network.connection(core,'identity-a','fedops-h4-fl')
            two=network.connection(core,'identity-b','fedops-h4-fl')
            self.assertEqual(one,('verified-relay.example',30111));self.assertEqual(two,('verified-relay.example',30112))
            core.create_namespaced_service.side_effect=client.exceptions.ApiException(status=409)
            self.assertEqual(network.ensure_service(core,services['identity-a'],'fedops-h4-fl').metadata.uid,'uid-a')
            self.assertEqual(network.connection(core,'identity-a','fedops-h4-fl',require_ready=False),one)
        core.replace_namespaced_service.assert_not_called()

    def test_optional_forwarding_manifest_is_network_only_and_tracks_wsl_ip(self):
        processes=[]
        def start(_):p=Process();processes.append(p);return p
        desired=[service('service-a',30111,'uid-a'),service('service-b',30112,'uid-b')]
        adapter=routes.Adapter('unused-deployment-name',reader=lambda:desired,starter=start)
        try:
            with tempfile.TemporaryDirectory() as directory:
                path=Path(directory)/'routes.json'
                routes.write_manifest(path,adapter.reconcile(),'192.0.2.10')
                snapshot=proxy_module.read_manifest(path)
                self.assertEqual(set(snapshot['routes'][0]),{'serviceName','serviceUid','nodePort','port'})
                self.assertNotIn('taskId',json.dumps(snapshot));self.assertNotIn('allocationId',json.dumps(snapshot))
                fake_forward=Mock();fake_forward.ready.return_value=True
                with patch.object(proxy_module,'Forward',return_value=fake_forward) as factory:
                    proxy=proxy_module.Proxy(None)
                    proxy.reconcile(snapshot);self.assertEqual(factory.call_count,2)
                    routes.write_manifest(path,adapter.reconcile(),'192.0.2.11')
                    proxy.reconcile(proxy_module.read_manifest(path));self.assertEqual(proxy.host,'192.0.2.11')
                    self.assertEqual(factory.call_count,4)
                    desired.pop();routes.write_manifest(path,adapter.reconcile(),'192.0.2.11')
                    proxy.reconcile(proxy_module.read_manifest(path));self.assertEqual(len(proxy.routes),1)
                    proxy.close()
                self.assertTrue(processes[1].exited)
                routes.write_manifest(path,{'error':'API unavailable','routes':[]},'')
                with self.assertRaises(ValueError):proxy_module.read_manifest(path)
        finally:adapter.close()

    def test_bootstrap_two_distinct_release_and_model_contracts_never_cross(self):
        artifacts={};records=[]
        for name,width in [('source-a',2),('source-b',5)]:
            archive=io.BytesIO()
            with zipfile.ZipFile(archive,'w') as bundle:bundle.writestr('contract.json',json.dumps({'identity':name,'width':width}))
            artifacts['http://fixture.invalid/'+name+'/archive']=archive.getvalue()
            artifacts['http://fixture.invalid/'+name+'/model']=('parameters:'+name).encode()
            records.append((name,width,hashlib.sha256(archive.getvalue()).hexdigest(),hashlib.sha256(('parameters:'+name).encode()).hexdigest()))
        with tempfile.TemporaryDirectory() as directory,patch('urllib.request.urlopen',side_effect=lambda url,timeout:io.BytesIO(artifacts[url])):
            root=Path(directory)
            for name,width,archive_sha,model_sha in records:
                code=root/name;code.mkdir()
                bootstrap.download_release('http://fixture.invalid/'+name+'/archive','http://fixture.invalid/'+name+'/model',archive_sha,model_sha,root/(name+'.zip'),root/(name+'.model'),code)
                self.assertEqual(json.loads((code/'contract.json').read_text()),{'identity':name,'width':width})
            with self.assertRaisesRegex(ValueError,'SHA256'):
                bootstrap.download_release('http://fixture.invalid/source-b/archive','http://fixture.invalid/source-b/model',records[0][2],records[0][3],root/'wrong.zip',root/'wrong.model',root)

    def test_two_runtime_identities_share_main_stop_resume_without_cross_binding(self):
        import copy
        objects={}
        for suffix in ('a','b'):
            annotations={'fedops.io/release-id':'release-'+suffix,'fedops.io/allocation-id':'allocation-'+suffix}
            apps=Mock();apps.api_client.sanitize_for_serialization=lambda value:copy.deepcopy(value)
            d=NS(metadata=NS(uid='controller-'+suffix,resource_version='1',name='runtime-'+suffix),spec=NS(replicas=1,template=NS(metadata=NS(annotations=annotations),spec=NS(containers=[{'name':'fl-server','args':['echo ready'],'env':[]}]))))
            proof={'releaseId':'release-'+suffix,'allocationId':'allocation-'+suffix,'bundleSha256':suffix*64,'checkpointSha256':suffix*64,'replicas':1}
            pod=NS(metadata=NS(name='pod-'+suffix,deletion_timestamp=None,annotations=annotations))
            objects['identity-'+suffix]=(apps,Mock(),d,proof,pod)
        def identity(task,namespace,expected):
            row=objects[task]
            if expected.get('deploymentUid') != row[2].metadata.uid:raise HTTPException(409,'foreign UID')
            return row[:4]
        with patch.object(control,'identity',side_effect=identity),patch.object(control,'controlled_pods',side_effect=lambda apps,core,d,namespace,task:[objects[task][4]]),patch('kubernetes.stream.stream',return_value='FEDOPS_STOP_PROOF {"stopped":true}') as stream:
            for suffix in ('a','b'):
                task='identity-'+suffix;expected={'deploymentUid':'controller-'+suffix,'allocationId':'allocation-'+suffix,'runId':'run-'+suffix}
                control.stop_campaign_process(task,'fedops-h4-fl',expected)
                self.assertIn('release-'+suffix,stream.call_args.kwargs['command']);self.assertIn('run-'+suffix,stream.call_args.kwargs['command'])
                release={'release_id':'release-'+suffix,'allocation_id':'allocation-'+suffix,'archive_sha256':suffix*64,'model_sha256':suffix*64,'execution_contract':'maincompat-python/1','archive_url':'http://fixture.invalid/'+suffix+'/archive','model_url':'http://fixture.invalid/'+suffix+'/model'}
                control.resume(task,'fedops-h4-fl',expected,release)
                self.assertEqual(objects[task][0].patch_namespaced_deployment.call_count,1)
            with self.assertRaises(HTTPException):control.stop_campaign_process('identity-a','fedops-h4-fl',{'deploymentUid':'controller-b'})

    def test_runtime_has_no_network_auth_service_or_windows_dependency(self):
        import inspect
        text=inspect.getsource(network)
        self.assertNotIn('FEDOPS_H4_ROUTE_SECRET',text)
        self.assertNotIn('FEDOPS_H4_ROUTE_ADAPTER_URL',text)
        self.assertNotIn('requests.get',text)
        adapter_text=Path(routes.__file__).read_text()
        self.assertNotIn('ThreadingHTTPServer',adapter_text);self.assertNotIn('FEDOPS_H4_ROUTE_SECRET',adapter_text)
        self.assertNotIn('FEDOPS_H4_ROUTE_SECRET',Path(proxy_module.__file__).read_text())

    def test_istio_default_still_uses_main_loadbalancer_without_native_forwarder(self):
        from utils import scalable_server_operator as operator
        with patch.dict(os.environ,{},clear=True),patch.object(operator.client,'CoreV1Api') as core,patch.object(network,'ensure_service',side_effect=AssertionError('Default Main must not use H4 forwarding')):
            operator.create_service_for_deployment('generic-service',namespace='fedops')
            namespace,body=core.return_value.create_namespaced_service.call_args.args
            self.assertEqual(namespace,'fedops');self.assertEqual(body.spec.type,'LoadBalancer')

    def test_existing_client_transport_builder_consumes_two_manifests(self):
        import ast
        from urllib.parse import urlsplit,urlunsplit
        fixture=os.environ.get('CONVERGENCE_CLIENT_FIXTURE')
        if not fixture:self.skipTest('Backend-generated manifest fixture not supplied')
        studio=Path(__file__).resolve().parents[6]/'FedOps-AgentStudio-main-compatible/services/studio-runtime/src/studio_runtime/federated_learning.py'
        tree=ast.parse(studio.read_text())
        function=next(n for n in tree.body if isinstance(n,ast.FunctionDef) and n.name=='_participation_transport_environment')
        scope={'Any':object,'urlsplit':urlsplit,'urlunsplit':urlunsplit}
        exec(compile(ast.Module(body=[function],type_ignores=[]),str(studio),'exec'),scope)
        rows=json.loads(Path(fixture).read_text());self.assertEqual(len(rows),2)
        targets=[]
        for row in rows:
            env=scope['_participation_transport_environment'](row['server'])
            self.assertEqual(env['FEDOPS_AGGREGATION_SERVER'],row['server']['aggregationServer'])
            self.assertEqual(env['FEDOPS_AGGREGATION_HOST'],row['server']['host'])
            self.assertNotIn('127.0.0.1:9',row['server']['managerUrl'])
            targets.append(env['FEDOPS_AGGREGATION_SERVER'])
        self.assertNotEqual(*targets)
