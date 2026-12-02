"""H5: bind Campaign only to the currently authorized ready Python runtime."""
import unittest
from types import SimpleNamespace as NS
from unittest.mock import Mock, patch
from fastapi import HTTPException
from utils import runtime_control as control

class CampaignReadyTests(unittest.TestCase):
    def test_two_task_allocations_use_current_pod_proof_and_cas(self):
        for task, release, allocation in [('task-a','release-a','allocation-a'),('task-b','release-b','allocation-b')]:
            with self.subTest(task=task):
                apps=Mock()
                deployment=NS(metadata=NS(name=task,uid=task+'-uid',resource_version='9',annotations={}),spec=NS(replicas=1),status=NS(ready_replicas=1))
                request=NS(releaseId=release,deploymentUid=task+'-uid',allocationId=allocation,runId=task+'-run',dict=lambda:{'allocationId':allocation,'contractVersion':'maincompat-python/1'})
                proof={'replicas':1,'readyReplicas':0,'allocationId':allocation,'contractVersion':'maincompat-python/1'}
                with patch.object(control,'identity',return_value=(apps,None,deployment,proof)) as identity:
                    with self.assertRaises(HTTPException) as error:control.bind_campaign(task,'fedops-h4-fl',request)
                    self.assertEqual(error.exception.detail['code'],'RUNTIME_NOT_READY')
                    apps.patch_namespaced_deployment.assert_not_called()
                    identity.assert_called_with(task,'fedops-h4-fl',{'releaseId':release,'deploymentUid':task+'-uid'})
                    proof['readyReplicas']=1
                    self.assertEqual(control.bind_campaign(task,'fedops-h4-fl',request),proof)
                    operations=apps.patch_namespaced_deployment.call_args.args[2]
                    self.assertEqual(operations[:2],[{'op':'test','path':'/metadata/uid','value':task+'-uid'},{'op':'test','path':'/metadata/resourceVersion','value':'9'}])
                    request.allocationId=None;apps.reset_mock()
                    with self.assertRaises(HTTPException) as missing:control.bind_campaign(task,'fedops-h4-fl',request)
                    self.assertEqual(missing.exception.detail['field'],'allocationId')
                    apps.patch_namespaced_deployment.assert_not_called();request.allocationId=allocation
                    proof['replicas']=0;apps.reset_mock()
                    with self.assertRaises(HTTPException):control.bind_campaign(task,'fedops-h4-fl',request)
                    apps.patch_namespaced_deployment.assert_not_called()

    def test_wrong_allocation_rejected_before_campaign_write(self):
        request=NS(releaseId='r',deploymentUid='uid',allocationId='foreign')
        apps=Mock()
        proof={'contractVersion':'main-python-legacy','allocationId':'current'}
        with patch.object(control,'identity',return_value=(apps,None,None,proof)):
            with self.assertRaises(HTTPException) as error:control.bind_campaign('task-a','fedops-h4-fl',request)
            self.assertEqual(error.exception.detail['field'],'allocationId')
        apps.patch_namespaced_deployment.assert_not_called()

    def test_non_python_contract_keeps_existing_campaign_behavior(self):
        apps=Mock()
        d=NS(metadata=NS(name='server',uid='uid',resource_version='1',annotations={}),spec=NS(replicas=1),status=NS(ready_replicas=1))
        proof={'contractVersion':'android-contract-fixture','allocationId':'other','replicas':1,'readyReplicas':0}
        request=NS(releaseId='r',deploymentUid='uid',allocationId=None,runId='run',dict=lambda:{})
        with patch.object(control,'identity',return_value=(apps,None,d,proof)):
            control.bind_campaign('task','fedops-h4-fl',request)
        self.assertEqual(apps.patch_namespaced_deployment.call_args.args[2][0]['path'],'/metadata/resourceVersion')
