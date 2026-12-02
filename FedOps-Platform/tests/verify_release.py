"""Release assembly test with synthetic digests in an isolated temporary tree."""
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
import yaml

ROOT = Path(__file__).resolve().parents[1]
class Release(unittest.TestCase):
    def test_exact_pins_and_packaged_install_inputs(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for directory in ['charts', 'profiles', 'sites', 'scripts']:
                shutil.copytree(ROOT/directory, root/directory)
            (root/'.release/digests').mkdir(parents=True)
            for role in ['home','frontend','backend','manager','performance','registry','gateway','tutorial']:
                (root/'.release/digests'/f'{role}.txt').write_text('sha256:'+'a'*64)
            (root/'sites/my-site.yaml').write_text('not-for-publication: true')
            (root/'sites/private').mkdir()
            (root/'sites/private/local.yaml').write_text('exclude: true')
            (root/'scripts/local-helper.py').write_text('# exclude')
            (root/'.release/chart/scripts').mkdir(parents=True)
            (root/'.release/chart/scripts/stale.py').write_text('# stale')
            result = subprocess.run([sys.executable, str(root/'scripts/package-release.py'),
                '--version','0.4.0-main.1.1','--commit','b'*40], capture_output=True, text=True)
            self.assertEqual(result.returncode, 0, result.stderr)
            values = yaml.safe_load((root/'.release/chart/values.yaml').read_text())
            self.assertTrue(values['images']['home'].startswith('docker.io/gachonccl/fedops-home@sha256:'))
            self.assertFalse((root/'.release/chart/sites/my-site.yaml').exists())
            self.assertFalse((root/'.release/chart/sites/private').exists())
            self.assertFalse((root/'.release/chart/examples').exists())
            self.assertEqual({p.name for p in (root/'.release/chart/scripts').iterdir()},
                             {'bootstrap.py', 'render-ingress-values.py'})
            self.assertTrue((root/'.release/chart/profiles/kakaocloud-multi-node.yaml').exists())
            self.assertTrue((root/'.release/chart/scripts/bootstrap.py').exists())
            self.assertFalse(json.loads((root/'.release/release.json').read_text())['autoDeploy'])
            previous = json.loads((root/'.release/release.json').read_text())
            self.assertEqual(previous['platforms'], ['linux/amd64', 'linux/arm64'])
            self.assertEqual(previous['platformScope'], 'app-images-only')
            self.assertEqual(previous['arm64RuntimeValidation'], 'pending')
            (root/'previous.json').write_text(json.dumps(previous))
            (root/'plan.json').write_text(json.dumps({'images': []}))
            shutil.rmtree(root/'.release/digests')
            reuse_cmd = [sys.executable, str(root/'scripts/package-release.py'),
                '--version', '0.4.0-main.2.1', '--commit', 'c'*40,
                '--plan', str(root/'plan.json'), '--previous', str(root/'previous.json')]
            reused = subprocess.run(reuse_cmd, capture_output=True, text=True)
            self.assertEqual(reused.returncode, 0, reused.stderr)
            record = json.loads((root/'.release/release.json').read_text())
            self.assertEqual(record['images'], previous['images'])
            self.assertEqual(record['rebuiltImages'], [])
            self.assertEqual(record['reusedFromChart'], previous['chartVersion'])
            legacy = dict(previous, platforms=['linux/amd64'])
            (root/'previous.json').write_text(json.dumps(legacy))
            self.assertNotEqual(subprocess.run(reuse_cmd, capture_output=True).returncode, 0)
            (root/'previous.json').write_text(json.dumps(previous))
            (root/'plan.json').write_text(json.dumps({'images': [{'role': 'backend'}]}))
            missing = subprocess.run(reuse_cmd, capture_output=True, text=True)
            self.assertNotEqual(missing.returncode, 0)  # Must not reuse a failed new build.
            (root/'.release/digests').mkdir()
            (root/'.release/digests/backend.txt').write_text('sha256:'+'d'*64)
            rebuilt = subprocess.run(reuse_cmd, capture_output=True, text=True)
            self.assertEqual(rebuilt.returncode, 0, rebuilt.stderr)
            record = json.loads((root/'.release/release.json').read_text())
            self.assertTrue(record['images']['backend'].endswith('d'*64))
            self.assertEqual(record['images']['home'], previous['images']['home'])
            for profile in ['onpremise-single-node','onpremise-multi-node','kakaocloud-single-node','kakaocloud-multi-node']:
                cmd = [shutil.which('helm') or '/opt/homebrew/bin/helm', 'template', 'fedops', str(root/'.release/chart'),
                    '-f', str(ROOT/'charts/fedops/tests/static-values.yaml'),
                    '-f', str(root/'.release/images.yaml'),
                    '-f', str(root/'.release/chart/profiles/common.yaml'),
                    '-f', str(root/'.release/chart/profiles'/f'{profile}.yaml'), '--kube-version', '1.35.4']
                rendered = subprocess.run(cmd, capture_output=True, text=True)
                self.assertEqual(rendered.returncode, 0, rendered.stderr)
                self.assertIn('gachonccl/fedops-home@sha256:', rendered.stdout)
                self.assertNotIn(':unpublished', rendered.stdout)
if __name__ == '__main__': unittest.main(verbosity=2)
