"""Assemble a publishable chart; no registry credentials or cluster access."""
import argparse
import json
from pathlib import Path
import re
import shutil
import yaml

parser = argparse.ArgumentParser()
parser.add_argument('--version', required=True)
parser.add_argument('--commit', required=True)
parser.add_argument('--plan', type=Path)
parser.add_argument('--previous', type=Path)
args = parser.parse_args()
if not re.fullmatch(r'\d+\.\d+\.\d+(?:-[a-zA-Z0-9.-]+)?', args.version):
    raise SystemExit('Invalid chart version')
if not re.fullmatch(r'[a-f0-9]{40}', args.commit):
    raise SystemExit('Expected exact source commit')
root = Path(__file__).resolve().parents[1]
out = root / '.release'
roles = ['home', 'frontend', 'backend', 'manager', 'performance', 'registry', 'gateway', 'tutorial']
images = {}
selected = set(roles)
previous = {}
if args.plan:
    selected = {item['role'] for item in json.loads(args.plan.read_text())['images']}
    if not selected <= set(roles):
        raise SystemExit('Unknown image role in plan')
    if args.previous:
        previous = json.loads(args.previous.read_text())
for role in roles:
    if role in selected:
        digest = (out / 'digests' / f'{role}.txt').read_text().strip()
    else:
        if not {'linux/amd64', 'linux/arm64'} <= set(previous.get('platforms', [])):
            raise SystemExit('Previous release is not multi-platform; rebuild all app images')
        image = previous.get('images', {}).get(role, '')
        prefix = f'docker.io/gachonccl/fedops-{role}@'
        if not image.startswith(prefix):
            raise SystemExit(f'Missing/invalid previous image: {role}')
        digest = image[len(prefix):]
    if not re.fullmatch(r'sha256:[a-f0-9]{64}', digest):
        raise SystemExit(f'Missing/invalid image digest: {role}')
    images[role] = f'docker.io/gachonccl/fedops-{role}@{digest}'
chart = out / 'chart'
if chart.exists():
    shutil.rmtree(chart)
shutil.copytree(root / 'charts/fedops', chart, dirs_exist_ok=True)
# Explicit install-input allowlist; never copy arbitrary local folders.
install_inputs = {
    'profiles': ['common.yaml', 'onpremise-single-node.yaml',
                 'onpremise-multi-node.yaml', 'kakaocloud-single-node.yaml',
                 'kakaocloud-multi-node.yaml'],
    'sites': ['onpremise-single-node.example.yaml',
              'onpremise-multi-node.example.yaml',
              'kakaocloud-single-node.example.yaml', 'kakaocloud-multi-node.example.yaml'],
    'scripts': ['bootstrap.py', 'render-ingress-values.py'],
}
for directory, filenames in install_inputs.items():
    (chart / directory).mkdir(exist_ok=True)
    for filename in filenames:
        shutil.copy2(root / directory / filename, chart / directory / filename)
values = yaml.safe_load((chart / 'values.yaml').read_text())
values['images'].update(images)
values['images']['minio'] = yaml.safe_load((root / 'profiles/common.yaml').read_text())['images']['minio']
(chart / 'values.yaml').write_text(yaml.safe_dump(values, sort_keys=False))
metadata = yaml.safe_load((chart / 'Chart.yaml').read_text())
metadata.update(version=args.version, appVersion=args.commit)
(chart / 'Chart.yaml').write_text(yaml.safe_dump(metadata, sort_keys=False))
(out / 'images.yaml').write_text(yaml.safe_dump({'images': images, 'imagePullSecrets': []}, sort_keys=False))
record = {'sourceCommit': args.commit, 'chartVersion': args.version,
          'platforms': ['linux/amd64', 'linux/arm64'],
          'platformScope': 'app-images-only', 'arm64RuntimeValidation': 'pending',
          'images': images, 'autoDeploy': False,
          'rebuiltImages': sorted(selected),
          'reusedFromChart': previous.get('chartVersion') if len(selected) < len(roles) else None}
(out / 'release.json').write_text(json.dumps(record, indent=2) + '\n')
print(f'Prepared FedOps {args.version}; {len(images)} digest-pinned images; no deployment performed.')
