import importlib.util
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location('release_metadata', Path(__file__).resolve().parents[1] / 'release_metadata.py')
release = importlib.util.module_from_spec(spec)
spec.loader.exec_module(release)


class ReleaseTests(unittest.TestCase):
    def identity(self):
        return release.release_identity('refs/heads/main', '0.1.0', '42', '2')

    def manifest(self):
        return {'digest': 'sha256:' + 'a' * 64, 'manifests': [
            {'digest': 'sha256:' + 'b' * 64, 'platform': {'os': 'linux', 'architecture': 'amd64'}},
            {'digest': 'sha256:' + 'c' * 64, 'platform': {'os': 'linux', 'architecture': 'arm64'}},
            {'digest': 'sha256:' + 'd' * 64, 'platform': {'os': 'unknown', 'architecture': 'unknown'}},
        ]}

    def record(self, manifest):
        return release.release_record(self.identity(), manifest, 'gachonccl/fedops-agent-studio',
                                      'gachon-CCLab/FedOps-AgentStudio', 'e' * 40, '123')

    def test_main_release_and_rerun_are_unique(self):
        self.assertEqual(self.identity(), {'version': '0.1.0-main.42.2', 'tag': 'studio-0.1.0-main.42.2'})
        self.assertNotEqual(self.identity(), release.release_identity('refs/heads/main', '0.1.0', '42', '1'))

    def test_explicit_version_tag(self):
        self.assertEqual(release.release_identity('refs/tags/v1.2.3', '0.1.0', '42', '1'),
                         {'version': '1.2.3', 'tag': 'v1.2.3'})

    def test_pr_has_no_release_identity(self):
        self.assertEqual(release.release_identity('refs/pull/1/merge', '0.1.0', '42', '1'),
                         {'version': '', 'tag': ''})

    def test_invalid_identity(self):
        for ref, version, run, attempt in [('refs/heads/main', 'bad', '1', '1'),
                                         ('refs/heads/main', '0.1.0', '0', '1'),
                                         ('refs/tags/vbad', '0.1.0', '1', '1')]:
            with self.subTest(ref=ref, version=version, run=run):
                with self.assertRaises(ValueError):
                    release.release_identity(ref, version, run, attempt)

    def test_multiarch_record_is_pinned_and_ignores_provenance(self):
        record = self.record(self.manifest())
        self.assertEqual(record['image']['platforms'], ['linux/amd64', 'linux/arm64'])
        self.assertEqual(record['image']['reference'], 'gachonccl/fedops-agent-studio@sha256:' + 'a' * 64)
        self.assertEqual(record['source']['commit'], 'e' * 40)

    def test_missing_or_duplicate_platform_fails(self):
        for rows in [self.manifest()['manifests'][:1],
                     self.manifest()['manifests'] + self.manifest()['manifests'][:1]]:
            with self.subTest(rows=rows):
                manifest = self.manifest()
                manifest['manifests'] = rows
                with self.assertRaises(ValueError):
                    self.record(manifest)

    def test_invalid_digest_fails(self):
        manifest = self.manifest()
        manifest['digest'] = 'invalid'
        with self.assertRaises(ValueError):
            self.record(manifest)


if __name__ == '__main__':
    unittest.main()
