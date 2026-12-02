import hashlib
import importlib
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch
from studio_runtime.agent_builder import resolve_local_model_source

module = importlib.import_module('studio_api.features.agent_builder.router')


class GlobalModelPrepareTest(unittest.TestCase):
    def test_new_model_checksum_replaces_initial_checksum(self):
        with tempfile.TemporaryDirectory() as root:
            project = Path(root)
            account = SimpleNamespace(workspace_root=project, display_workspace_root=project)
            source = {'localProjectId': 'local:task', 'runtimeKey': 'task',
                      'modelVersionId': 'initial-1', 'projectName': 'task', 'ready': True,
                      'modelSha256': 'initial-checksum', 'sourceFingerprint': 'source-fingerprint'}
            model = {'id': 'global-1', 'role': 'global', 'name': 'model.bin',
                     'format': 'bin', 'size': 6, 'version': 1}
            def download(url, destination, size, *, session):
                destination.write_bytes(b'global')
            def cached_sources(*args):
                return [{**source, 'availableModelVersions': [{
                    'modelVersionId': 'global-1', 'version': 1, 'cached': True,
                    'format': 'bin', 'sha256': hashlib.sha256(b'global').hexdigest(),
                    'modelArtifactPath': '.fedops-studio/model-versions/global-1/download.bin',
                }]}]
            with patch.object(module, 'model_sources', return_value=[source]), \
                 patch.object(module, '_source_hub', return_value={'models': [model]}), \
                 patch.object(module, 'fedops_request', return_value={'url': 'https://example.org/model'}), \
                 patch.object(module, 'find_project', return_value=(None, project)), \
                 patch.object(module, 'download_fedops_artifact', side_effect=download), \
                 patch('studio_runtime.agent_builder.list_local_model_sources', side_effect=cached_sources):
                result = module._download_model_version(account, {}, 'local:task', 'global-1')
                self.assertEqual(result['modelVersionId'], 'global-1')
                self.assertEqual(result['modelSha256'], hashlib.sha256(b'global').hexdigest())
                self.assertEqual(result['sourceFingerprint'], 'source-fingerprint')
                # Still reject actual drift rather than disabling identity validation.
                with self.assertRaisesRegex(ValueError, 'changed after selection'):
                    resolve_local_model_source(project, {**source, 'modelVersionId': 'global-1'})


if __name__ == '__main__':
    unittest.main()
