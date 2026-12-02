import os
import unittest
from types import SimpleNamespace as NS
from unittest.mock import Mock, patch
from kubernetes import client
from utils import deployment_config as config, native_network as network
from utils import scalable_server_operator as operator, runtime_reconciler as reconciler
from utils import runtime_control


class H4NetworkTests(unittest.TestCase):
    def setUp(self):
        self.env = patch.dict(os.environ, {'FEDOPS_FL_NETWORK_MODE':'native-k8s',
            'FEDOPS_FL_NODE_HOST':'node.example.invalid', 'FEDOPS_TASK_STORAGE_CLASS':'standard'})
        self.env.start(); self.addCleanup(self.env.stop)
        self.route = patch.object(network,'published_route',return_value=('node.example.invalid',30081))
        self.route.start();self.addCleanup(self.route.stop)
        self.snapshot=patch.object(network,'route_snapshot',return_value={'namespace':'fedops-h4-fl','routes':[]})
        self.snapshot.start();self.addCleanup(self.snapshot.stop)
        self.route_env = patch.dict(os.environ,{'FEDOPS_H4_ROUTE_ADAPTER_URL':'http://route.invalid','FEDOPS_H4_ROUTE_SECRET':'mock-route-secret'})
        self.route_env.start();self.addCleanup(self.route_env.stop)
        self.namespace = patch.object(config, 'TARGET_NAMESPACE', 'fedops-h4-fl')
        self.namespace.start()
        self.addCleanup(self.namespace.stop)

    def service(self):
        return client.V1Service(metadata=client.V1ObjectMeta(name='task',labels={'task_id':'t'}),
            spec=client.V1ServiceSpec(type='NodePort',selector={'task_id':'t'},
                ports=[client.V1ServicePort(port=80,target_port=8080,node_port=30081)]))

    def core(self):
        core=Mock(); core.read_namespaced_service.return_value=self.service()
        core.read_namespaced_endpoints.return_value=NS(subsets=[NS(addresses=[NS(ip='10.0.0.2')],ports=[NS(port=8080)])])
        return core

    def test_default_remains_istio_and_unknown_mode_rejected(self):
        with patch.dict(os.environ, {}, clear=True): self.assertFalse(config.native_k8s())
        with patch.dict(os.environ, {'FEDOPS_FL_NETWORK_MODE':'typo'}):
            with self.assertRaises(ValueError): config.native_k8s()

    def test_native_requires_exact_target_namespace(self):
        with patch.object(config,'TARGET_NAMESPACE','fedops'):
            with self.assertRaises(ValueError): config.native_k8s()

    def test_namespace_escape_rejected_before_kubernetes(self):
        with patch.object(runtime_control,'apis') as apis, patch.object(operator,'load_config') as load:
            for namespace in ['fedops','default','', 'fedops-h4-fl/../fedops']:
                with self.assertRaises(ValueError): runtime_control.identity('t',namespace)
                with self.assertRaises(ValueError): operator.delete_fl_stack('t',namespace)
            apis.assert_not_called(); load.assert_not_called()

    def test_host_is_required_and_not_an_invented_fallback(self):
        for host in ['', 'http://host', 'host:8080', 'u@host', 'host/path']:
            with patch.dict(os.environ,{'FEDOPS_FL_NODE_HOST':host}):
                with self.assertRaises(ValueError): network.advertised_host()

    def test_nodeport_and_ready_endpoints_return_actual_allocated_port(self):
        self.assertEqual(network.connection(self.core(),'task','fedops-h4-fl'),('node.example.invalid',30081))

    def test_retry_reuses_service_without_replacing_allocated_port(self):
        core=self.core(); core.create_namespaced_service.side_effect=client.exceptions.ApiException(status=409)
        first=network.ensure_service(core,self.service(),'fedops-h4-fl')
        second=network.ensure_service(core,self.service(),'fedops-h4-fl')
        self.assertEqual(first.spec.ports[0].node_port,second.spec.ports[0].node_port)
        core.replace_namespaced_service.assert_not_called()
        core.patch_namespaced_service.assert_not_called()

    def test_conflicting_service_is_not_reused(self):
        core=self.core();core.create_namespaced_service.side_effect=client.exceptions.ApiException(status=409)
        core.read_namespaced_service.return_value.spec.selector={'task_id':'other'}
        with self.assertRaises(ValueError): network.ensure_service(core,self.service(),'fedops-h4-fl')

    def test_missing_endpoints_timeout_is_bounded_and_diagnostic(self):
        core=self.core();core.read_namespaced_endpoints.return_value=NS(subsets=[])
        with patch.object(network.time,'monotonic',side_effect=[0,3]), patch.object(network.time,'sleep') as sleep:
            with self.assertRaisesRegex(TimeoutError,'no ready TCP 8080 Endpoints'):
                network.wait_connection(core,'task','fedops-h4-fl',timeout_seconds=2)
            sleep.assert_not_called()

    def test_forbidden_api_is_not_retried_or_hidden(self):
        core=self.core(); core.read_namespaced_service.side_effect=client.exceptions.ApiException(status=403)
        with self.assertRaises(client.exceptions.ApiException): network.wait_connection(core,'task','fedops-h4-fl')

    def test_dynamic_pvc_does_not_create_hostpath_or_cluster_pv(self):
        core=Mock()
        with patch.object(operator.client,'CoreV1Api',return_value=core):
            self.assertEqual(operator.create_persistent_volume_and_claim('t','fedops-h4-fl'),'fl-data-t')
        core.create_persistent_volume.assert_not_called()
        pvc=core.create_namespaced_persistent_volume_claim.call_args.args[1]
        self.assertEqual(pvc.spec.storage_class_name,'standard')
        self.assertIsNone(pvc.spec.volume_name)

    def test_native_reclaim_never_calls_cluster_pv_or_istio(self):
        core=Mock();core.read_namespaced_persistent_volume_claim.return_value=self.service()
        with patch.object(operator,'load_config'),patch.object(operator.client,'CoreV1Api',return_value=core),patch.object(operator.client,'AppsV1Api'),patch.object(operator.client,'CustomObjectsApi') as istio:
            report=operator.delete_fl_stack('t','fedops-h4-fl',delete_pv=True)
        core.delete_namespaced_service.assert_called_once()
        core.delete_namespaced_persistent_volume_claim.assert_called_once()
        core.list_persistent_volume.assert_not_called();core.delete_persistent_volume.assert_not_called();istio.assert_not_called()
        self.assertEqual(report['errors'],[])

    def test_recovery_reads_nodeport_without_istio(self):
        core=self.core()
        with patch.object(reconciler,'load_kubernetes_config'),patch('kubernetes.client.CoreV1Api',return_value=core),patch('kubernetes.client.AppsV1Api') as apps,patch('kubernetes.client.CustomObjectsApi') as custom,patch.object(reconciler,'build_runtime_status',return_value={}):
            apps.return_value.read_namespaced_deployment.return_value=NS(spec=NS(replicas=1),status=NS(ready_replicas=1))
            result=reconciler.recover_runtime_status('t','fedops-h4-fl')
        self.assertEqual(result['external_ip'],'node.example.invalid')
        custom.return_value.get_namespaced_custom_object.assert_not_called()

    def test_paused_allocation_recovers_port_without_claiming_ready_endpoints(self):
        core=self.core(); core.read_namespaced_endpoints.return_value=NS(subsets=[])
        self.assertEqual(network.connection(core,'task','fedops-h4-fl',require_ready=False)[1],30081)
        core.read_namespaced_endpoints.assert_not_called()

    def test_recovered_network_failure_clears_stale_running_state(self):
        current={'status':'FL Server Running','port':30081,'external_ip':'old'}
        result=reconciler.merge_runtime_status(current,{'status':'FL Server Error','port':None,'external_ip':None})
        self.assertEqual(result['status'],'FL Server Error');self.assertIsNone(result['port'])

    def test_full_native_creation_keeps_api_fields_and_disables_runtime_sa_token(self):
        core=self.core(); apps=Mock(); state={}
        with patch.dict(os.environ,{'FEDOPS_SERVER_MANAGER_URL':'http://manager.invalid',
                'FEDOPS_CLIENT_PERFORMANCE_URL':'http://perf.invalid'}), patch.object(operator,'load_config'), patch.object(operator,'create_persistent_volume_and_claim',return_value='fl-data-t'), patch.object(operator.client,'CoreV1Api',return_value=core), patch.object(operator.client,'AppsV1Api',return_value=apps), patch.object(operator.client,'CustomObjectsApi') as custom:
            operator.create_scalable_fl_server('t',state,'',namespace='fedops-h4-fl')
        self.assertEqual(state['t']['port'],30081)
        self.assertEqual(state['t']['external_ip'],'node.example.invalid')
        self.assertEqual(state['t']['service_name'],'fl-server-service-t')
        service=core.create_namespaced_service.call_args.args[1]
        self.assertEqual(service.spec.type,'NodePort')
        deployment=apps.create_namespaced_deployment.call_args.args[1]
        self.assertFalse(deployment.spec.template.spec.automount_service_account_token)
        custom.assert_not_called()

    def test_controller_stop_requires_zero_owned_pods_and_preserves_service_pvc(self):
        apps=Mock();core=Mock()
        deployment=NS(metadata=NS(name='fl-server-deploy-t',uid='uid',resource_version='42',generation=2),
            spec=NS(replicas=0),status=NS(observed_generation=2))
        core.list_namespaced_pod.return_value=NS(items=[])
        apps.list_namespaced_replica_set.return_value=NS(items=[])
        with patch.object(runtime_control,'identity',return_value=(apps,core,deployment,{'replicas':0})), patch.object(runtime_control,'controlled_pods',return_value=[]):
            proof=runtime_control.stop('t','fedops-h4-fl',{},timeout=1)
        self.assertTrue(proof['stopped'])
        patch_body=apps.patch_namespaced_deployment.call_args.args[2]
        self.assertEqual(patch_body[0]['op'],'test')
        core.delete_namespaced_service.assert_not_called()
        core.delete_namespaced_persistent_volume_claim.assert_not_called()

    def test_h4_manifest_has_only_scoped_rbac_and_no_host_mounts(self):
        from pathlib import Path
        import yaml
        path=Path(__file__).resolve().parents[5]/'deploy/h4-fl/manager.template.yaml'
        docs=list(yaml.safe_load_all(path.read_text()))
        for doc in docs:
            self.assertNotIn(doc['kind'],('ClusterRole','ClusterRoleBinding','PersistentVolume'))
            if doc['kind']!='Namespace': self.assertEqual(doc['metadata']['namespace'],'fedops-h4-fl')
        role=next(doc for doc in docs if doc['kind']=='Role')
        for rule in role['rules']:
            self.assertNotIn('*',rule['resources']);self.assertNotIn('persistentvolumes',rule['resources'])
        deployment=next(doc for doc in docs if doc['kind']=='Deployment')
        pod=deployment['spec']['template']['spec']
        self.assertEqual(pod['serviceAccountName'],'h4-fl-manager')
        self.assertNotIn('volumes',pod)

if __name__=='__main__': unittest.main()


