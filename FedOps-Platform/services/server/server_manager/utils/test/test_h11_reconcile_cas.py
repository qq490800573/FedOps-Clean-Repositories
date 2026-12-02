import copy
from types import SimpleNamespace as NS
from unittest.mock import Mock, patch

import pytest
from kubernetes.client.exceptions import ApiException
from utils import runtime_control as control


def deployment(suffix):
    return NS(
        metadata=NS(uid='uid-'+suffix, resource_version='42', name='runtime-'+suffix, annotations={}),
        spec=NS(template=NS(
            metadata=NS(annotations={'fedops.io/release-id': 'release-old-'+suffix}),
            spec=NS(containers=[{'name': 'fl-server', 'args': ['echo ready'], 'env': []}]),
        )),
    )


@pytest.mark.parametrize('suffix', ['alpha', 'independent'])
@pytest.mark.parametrize('conflict', [False, True])
def test_reconcile_cas_reuses_controller_without_touching_service_or_pvc(suffix, conflict):
    apps=Mock()
    apps.api_client.sanitize_for_serialization=copy.deepcopy
    d=deployment(suffix)
    expected={'deploymentUid': d.metadata.uid, 'allocationId': 'old-allocation-'+suffix}
    release={
        'release_id': 'new-release-'+suffix, 'allocation_id': 'new-allocation-'+suffix,
        'archive_url': 'http://fixture.invalid/archive', 'archive_sha256': 'a'*64,
        'model_url': 'http://fixture.invalid/model', 'model_sha256': 'b'*64,
        'model_format': 'safetensors', 'source_revision': 'source-revision',
        'fedops_version': 'fixture-version', 'execution_contract': 'maincompat-python/1',
    }
    if conflict:
        apps.patch_namespaced_deployment.side_effect=ApiException(status=409)
    with patch.object(control, 'stop', return_value={'stopped': True}) as stop,          patch.object(control, 'identity', return_value=(apps, Mock(), d, {})):
        if conflict:
            with pytest.raises(ApiException):
                control.reconcile('task-'+suffix, 'fedops-h4-fl', expected, release)
        else:
            result=control.reconcile('task-'+suffix, 'fedops-h4-fl', expected, release)
            assert result['deploymentUid']==d.metadata.uid
            assert result['targetReleaseId']==release['release_id']
        stop.assert_called_once_with('task-'+suffix, 'fedops-h4-fl', expected)
    operations=apps.patch_namespaced_deployment.call_args.args[2]
    assert operations[:2]==[
        {'op': 'test', 'path': '/metadata/resourceVersion', 'value': '42'},
        {'op': 'test', 'path': '/metadata/uid', 'value': d.metadata.uid},
    ]
    assert all('volume' not in row['path'].lower() for row in operations)
    assert not apps.delete_namespaced_deployment.called
