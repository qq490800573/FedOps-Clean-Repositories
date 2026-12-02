import importlib.util
import json
from pathlib import Path
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location('plan_ci', Path(__file__).resolve().parents[1] / 'plan_ci.py')
ci = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ci)


class PlanTests(unittest.TestCase):
    def test_docs_only(self):
        self.assertEqual(ci.classify(['README.md', 'docs/product-guide.md', 'AGENTS.md']),
                         {'checks': False, 'publish': False})

    def test_test_and_tool_changes(self):
        for path in ['scripts/tests/test_ci_plan.py', 'services/studio-runtime/tests/test_x.py',
                     'services/studio-api/tests/test_x.py', 'scripts/fedops_agent_studio_runner.py',
                     'contracts/studio-api.v1.yaml', 'Makefile', 'compose.dev.yml']:
            with self.subTest(path=path):
                self.assertEqual(ci.classify([path]), {'checks': True, 'publish': False})

    def test_image_inputs_and_unknown(self):
        for path in ['apps/studio-web/src/main.tsx', 'services/studio-api/src/runtime/README.md',
                     'services/studio-runtime/requirements.txt', 'services/studio-api/Dockerfile',
                     'package-lock.json', '.dockerignore', '.github/workflows/docker-publish.yml',
                     'scripts/plan_ci.py', 'scripts/release_metadata.py', 'future-component/config.json']:
            with self.subTest(path=path):
                self.assertEqual(ci.classify(['README.md', path]), {'checks': True, 'publish': True})

    def test_forced_runs(self):
        for event, ref in [('workflow_dispatch','refs/heads/main'), ('push','refs/tags/v1.0.0')]:
            self.assertEqual(ci.plan(event, ref, {}, 'head', 'org/repo', '1'),
                             {'checks': True, 'publish': True})

    @patch.object(ci, 'changed', return_value=['services/studio-api/src/server.py', 'README.md'])
    @patch.object(ci, 'publication_base', return_value='last-published')
    def test_unpublished_changes_not_lost(self, base, changed):
        self.assertTrue(ci.plan('push', 'refs/heads/main', {}, 'head', 'org/repo', '1')['publish'])
        changed.assert_called_once_with('last-published', 'head')

    @patch.object(ci, 'publication_base', return_value=None)
    def test_first_publication(self, base):
        self.assertTrue(ci.plan('push', 'refs/heads/main', {}, 'head', 'org/repo', '1')['publish'])

    @patch.object(ci, 'publication_base', side_effect=RuntimeError('API failure'))
    def test_api_error_fails_closed(self, base):
        with self.assertRaises(RuntimeError):
            ci.plan('push', 'refs/heads/main', {}, 'head', 'org/repo', '1')

    @patch.object(ci, 'output')
    def test_skip_successful_docs_run(self, output):
        runs = [{'id':n, 'event':'push', 'head_branch':'main', 'head_sha':str(n)} for n in [3,2]]
        output.side_effect = [json.dumps({'workflow_runs':runs}),
                              json.dumps([{'jobs':[{'name':'publish','conclusion':'skipped'}]}]),
                              json.dumps([{'jobs':[{'name':'publish','conclusion':'success'}]}])]
        self.assertEqual(ci.publication_base('org/repo', '4'), '2')

    @patch.object(ci, 'changed', return_value=['docs/readme.md'])
    @patch.object(ci, 'output', return_value='merge-base')
    def test_pr_uses_merge_base(self, output, changed):
        event = {'pull_request':{'base':{'sha':'base'},'head':{'sha':'pr-head'}}}
        self.assertEqual(ci.plan('pull_request','refs/pull/1/merge',event,'merge','org/repo','1'),
                         {'checks':False,'publish':False})
        changed.assert_called_once_with('merge-base','pr-head')


if __name__ == '__main__':
    unittest.main()
