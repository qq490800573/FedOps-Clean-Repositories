"""Android Source evidence regression; no conversion, training or remote writes."""
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
import yaml
from studio_runtime.android_source import runtime_protocol_files, describe_source, allowed_configurations
from studio_runtime.device_contract_snapshot import digest
from studio_runtime import main_python_device_provider as native
from studio_runtime.android_conversion_contract import ConversionBlocked


class SourceEvidenceTests(unittest.TestCase):
    def fixture(self, root, width, regression=False):
        cfg={'model':{'output_size':width},'execution_contract':{
            'version':'maincompat-python/1','training_type':'regression' if regression else 'classification',
            'loss':'MSE' if regression else 'CrossEntropy',
            'output':{'semantic':'continuous' if regression else 'logits','dtype':'float32','width':width}}}
        manifest={'architecture':native.ARCHITECTURE,'framework':'pytorch','format':'safetensors','status':'ready'}
        for name in native.EVIDENCE:
            if name=='federated_task/runtime/execution_contract.py':continue
            p=root/name;p.parent.mkdir(parents=True,exist_ok=True)
            p.write_text(yaml.safe_dump(cfg) if name.endswith('config.yaml') else json.dumps(manifest) if name=='model_release/manifest.json' else '# immutable fixture\n')
        inventory=[{'path':str(p.relative_to(root)),'size':p.stat().st_size,'sha256':hashlib.sha256(p.read_bytes()).hexdigest()} for p in root.rglob('*') if p.is_file()]
        return inventory

    def test_two_descriptors_without_generated_module_use_published_contract(self):
        for width,regression in [(7,False),(1,True)]:
            with self.subTest(width=width,regression=regression),tempfile.TemporaryDirectory() as directory:
                root=Path(directory);inventory=self.fixture(root,width,regression)
                self.assertEqual([],runtime_protocol_files(root,inventory))
                self.assertNotIn('federated_task/runtime/execution_contract.py',native.contract_evidence_files(root))
                self.assertFalse((root/'federated_task/runtime/execution_contract.py').exists())

    def test_present_implementation_still_must_be_release_bound(self):
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory);inventory=self.fixture(root,3)
            p=root/'federated_task/runtime/execution_contract.py';p.parent.mkdir(parents=True,exist_ok=True);p.write_text('# generated locally\n')
            with self.assertRaisesRegex(ValueError,'PROVIDER_EVIDENCE_NOT_RELEASE_BOUND'):runtime_protocol_files(root,inventory)
            inventory.append({'path':str(p.relative_to(root)),'size':p.stat().st_size,'sha256':hashlib.sha256(p.read_bytes()).hexdigest()})
            self.assertEqual([],runtime_protocol_files(root,inventory))

    def test_required_source_is_never_optional(self):
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory);inventory=self.fixture(root,3)
            inventory=[row for row in inventory if row['path']!='federated_task/local_training/training.py']
            with self.assertRaisesRegex(ValueError,'PROVIDER_EVIDENCE_NOT_RELEASE_BOUND'):runtime_protocol_files(root,inventory)

    def test_contract_and_manifest_hash_fail_closed(self):
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory);inventory=self.fixture(root,3)
            cfg=root/'federated_task/conf/config.yaml';data=yaml.safe_load(cfg.read_text());data['execution_contract']['output']['width']=99;cfg.write_text(yaml.safe_dump(data))
            with self.assertRaises(ConversionBlocked):runtime_protocol_files(root,inventory)
            manifest=root/'model_release/manifest.json';manifest.write_text(manifest.read_text()+' ')
            with self.assertRaisesRegex(ValueError,'SOURCE_MODEL_MANIFEST_CHANGED'):runtime_protocol_files(root,inventory)

    def test_h6_configuration_remains_accepted_without_broad_digest_allowance(self):
        version=Path(native.__file__).parent/'source_versions/generic-converter-h6-20261110.json'
        if not version.exists():self.skipTest('H6 configuration already recorded under an earlier filename')
        self.assertIn(digest(json.loads(version.read_text())),allowed_configurations())
        self.assertNotIn('0'*64,allowed_configurations())

if __name__=='__main__':unittest.main()
