"""Offline change routing contracts, including runtime-file exceptions."""
import importlib.util
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location('plan', Path(__file__).resolve().parents[1]/'scripts/plan-ci.py')
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


class Changes(unittest.TestCase):
    def test_docs_only(self):
        self.assertEqual(module.classify(['README.md', 'docs/DEVELOPMENT.md']),
                         {'checks': False, 'publish': False, 'images': []})

    def test_chart_only(self):
        plan = module.classify(['charts/fedops/values.yaml', 'profiles/common.yaml'])
        self.assertTrue(plan['publish'])
        self.assertEqual(plan['images'], [])

    def test_one_service(self):
        plan = module.classify(['services/web/server/src/index.js', 'README.md'])
        self.assertEqual([i['role'] for i in plan['images']], ['backend'])

    def test_tutorial_service(self):
        plan = module.classify(['services/tutorial-data/app/split.py'])
        self.assertEqual(plan['images'], [{'role': 'tutorial', 'context': 'services/tutorial-data'}])
        self.assertTrue(plan['publish'])
        self.assertEqual(module.classify(['services/tutorial-data/README.md'])['images'], [])

    def test_tests_only(self):
        for path in ['tests/verify_release.py', 'services/web/server/test/auth.test.js',
                     'services/server/server_manager/tests/test_runtime_profiles.py',
                     'services/web/client/src/App.test.js',
                     'services/tutorial-data/tests/test_service.py',
                     'services/tutorial-data/requirements-test.txt']:
            plan = module.classify([path])
            self.assertTrue(plan['checks'])
            self.assertFalse(plan['publish'])

    def test_runtime_exceptions(self):
        for path, role in [
            ('services/web/server/assets/federated-task-baseline/0.19.1/files/README.md', 'backend'),
            ('services/server/server_manager/utils/test/server_operator_test.py', 'manager')]:
            self.assertEqual(module.classify([path])['images'][0]['role'], role)

    def test_automation_and_manual(self):
        self.assertEqual(len(module.classify(['.github/workflows/platform.yml'])['images']), 8)
        self.assertEqual(len(module.classify([], force=True)['images']), 8)


if __name__ == '__main__':
    unittest.main(verbosity=2)
