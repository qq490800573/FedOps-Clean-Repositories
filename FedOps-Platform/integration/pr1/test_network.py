"""Directed unit checks; these do not substitute for real E2E."""
import ast,os,unittest
from pathlib import Path
from types import SimpleNamespace as NS
from unittest.mock import patch
ROOT=Path(__file__).resolve().parents[2]
def function(path,name,scope):
 tree=ast.parse((ROOT/path).read_text());node=next(n for n in tree.body if isinstance(n,ast.FunctionDef) and n.name==name)
 exec(compile(ast.Module(body=[node],type_ignores=[]),str(path),'exec'),scope)
 return scope[name]
class NetworkTests(unittest.TestCase):
 @patch.dict(os.environ,{'FEDOPS_TASK_NETWORK_MODE':'clusterip'})
 def test_direct_route_uses_service_port_and_namespace_without_istio(self):
  scope={'os':os,'TARGET_NAMESPACE':'isolated','EXTERNAL_IP_TIMEOUT_SECONDS':60,'VIRTUAL_SERVICE_NAME':'unused'}
  p='charts/fedops/files/manager-network/scalable_server_operator.py'
  wait=function(p,'wait_for_external_ip',scope);port=function(p,'get_unused_port',scope);route=function(p,'update_virtual_service',scope)
  for task in ['alpha','numeric-42','timeseries']:
   self.assertEqual(wait('fl-server-service-'+task,'isolated'),'fl-server-service-'+task+'.isolated.svc.cluster.local')
   self.assertEqual(port(task,'isolated'),80);self.assertEqual(route(task,task,41026,'isolated','unused'),80)
 @patch.dict(os.environ,{'FEDOPS_TASK_NETWORK_MODE':'clusterip'})
 def test_recovery_uses_same_service_identity(self):
  fn=function('charts/fedops/files/manager-network/runtime_reconciler.py','service_external_ip',{'Any':object,'Optional':__import__('typing').Optional})
  self.assertEqual(fn(NS(metadata=NS(name='task-service',namespace='isolated'))),'task-service.isolated.svc.cluster.local')
if __name__=='__main__':unittest.main()
