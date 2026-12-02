"""Python-only durable observations; no extra controller or Kubernetes calls."""
import unittest
from types import SimpleNamespace as NS
from unittest.mock import Mock,patch
from utils import runtime_control as control

class PythonIdentityObservationTests(unittest.TestCase):
    def test_campaign_evidence_only_added_for_python_contracts(self):
        for contract in ('main-python-legacy','maincompat-python/1','android-existing-contract',None):
            with self.subTest(contract=contract):
                annotations={'fedops.io/execution-contract':contract,'fedops.io/release-id':'release-a'}
                d=NS(metadata=NS(name='runtime',uid='uid-a',resource_version='7',annotations={
                    'fedops.io/campaign-run-id':'run-a','fedops.io/campaign-state':'completed',
                    'fedops.io/campaign-ended-at':'2026-11-10T00:00:00Z'}),
                    spec=NS(replicas=1,template=NS(metadata=NS(labels={'task_id':'task-a'},annotations=annotations),spec=NS(containers=[]))),
                    status=NS(ready_replicas=1))
                apps=Mock();apps.read_namespaced_deployment.return_value=d
                with patch.object(control,'apis',return_value=(apps,Mock())),patch.object(control,'validate_namespace'),patch.object(control,'credential_claims',return_value={}):
                    *_,proof=control.identity('task-a','fedops-h4-fl')
                if contract in ('main-python-legacy','maincompat-python/1'):
                    self.assertEqual(proof['campaignState'],'completed')
                    self.assertEqual(proof['campaignEndedAt'],'2026-11-10T00:00:00Z')
                else:
                    self.assertNotIn('campaignState',proof);self.assertNotIn('campaignEndedAt',proof)
                self.assertEqual(proof['campaignRunId'],'run-a')
                apps.patch_namespaced_deployment.assert_not_called()
