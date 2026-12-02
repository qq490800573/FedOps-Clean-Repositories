"""Offline guards for multi-platform publication; not ARM runtime tests."""
import importlib.util
from pathlib import Path
import unittest
import yaml

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location('platforms', ROOT/'scripts/verify-image-platforms.py')
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


def index(*arches):
    return {'manifests': [{'platform': {'os': 'linux', 'architecture': a}} for a in arches]}


class Platforms(unittest.TestCase):
    def test_both_architectures(self):
        module.verify(index('amd64', 'arm64'))

    def test_single_arch_and_attestations_rejected(self):
        for manifest in ({}, index('amd64'), index('arm64'), index('amd64', 'unknown')):
            with self.assertRaises(ValueError):
                module.verify(manifest)

    def test_ci_publication_contract(self):
        jobs = yaml.safe_load((ROOT/'.github/workflows/platform.yml').read_text())['jobs']
        steps = jobs['images']['steps']
        build = next(s for s in steps if s.get('id') == 'image')
        self.assertEqual(build['with']['platforms'], 'linux/amd64,linux/arm64')
        self.assertTrue(any(s.get('uses', '').startswith('docker/setup-qemu-action@') for s in steps))
        digest = next(s for s in steps if s.get('name') == 'Record immutable digest')
        self.assertLess(digest['run'].index('verify-image-platforms.py'), digest['run'].index('mkdir'))
        helm_steps = '\n'.join(s.get('run', '') for s in jobs['helm']['steps'])
        self.assertLess(helm_steps.index('verify-image-platforms.py'), helm_steps.index('helm push'))

    def test_registry_only_copies_portable_build_output(self):
        dockerfile = (ROOT/'services/registry/Dockerfile').read_text()
        self.assertIn('FROM --platform=$BUILDPLATFORM ${BASE_IMAGE} AS builder', dockerfile)
        runtime = dockerfile.split('FROM ${BASE_IMAGE}\n', 1)[1]
        self.assertIn('RUN npm ci --omit=dev', runtime)
        copies = [line for line in runtime.splitlines() if line.startswith('COPY --from=builder')]
        self.assertEqual(copies, ['COPY --from=builder /build/dist ./dist'])

    def test_home_only_copies_static_assets(self):
        dockerfile = (ROOT/'services/web-home/Dockerfile').read_text()
        self.assertIn('FROM --platform=$BUILDPLATFORM node:20-alpine AS build', dockerfile)
        self.assertIn('FROM nginx:1.27-alpine\n', dockerfile)
        copies = [line for line in dockerfile.splitlines() if line.startswith('COPY --from=build')]
        self.assertEqual(copies, ['COPY --from=build /app/dist /usr/share/nginx/html/fedops'])


if __name__ == '__main__':
    unittest.main(verbosity=2)
