"""Materialize frozen inputs outside version control, with exact-byte verification."""
import argparse
import hashlib
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
REVISION = 'ca72111144843e81bbcab2836d7ca8d0c471864a'
ASSET = 'FedOps-AgentEdge/SBA/app/src/main/assets/device_releases/ecgtoolai/dynamic_v1'
INPUTS = {
    'edge': {
        f'{ASSET}/weights/global-v26_ordered14.npz': '3a71f39a688c4f1e2f570fc793bad3338fae34d6d9071bbace2c4a71f17aed0b',
        f'{ASSET}/validation/verification_report.json': '889f6d01823d89e7cd6c0b05ed76921173edd8295cc3efebe654e456baa1ff68',
    },
    'tutorial': {
        'FedOps-Platform/services/tutorial-data/data/dataset.csv': '7134d6c7397f8ae0db41a23f5ed1dce436a8fb18f3e2144042e518d39a7c3cde',
    },
}

def prepare(group):
    for path, expected in INPUTS[group].items():
        target = ROOT / path
        if target.exists():
            if hashlib.sha256(target.read_bytes()).hexdigest() != expected:
                raise SystemExit(f'Conflicting local input: {path}')
            continue
        result = subprocess.run(['git', 'show', f'{REVISION}:{path}'], cwd=ROOT, capture_output=True)
        if result.returncode:
            raise SystemExit('Missing pinned source object. Fetch full origin/main history and retry.')
        if hashlib.sha256(result.stdout).hexdigest() != expected:
            raise SystemExit(f'Input checksum mismatch: {path}')
        target.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.NamedTemporaryFile(dir=target.parent, delete=False) as stream:
            stream.write(result.stdout)
        Path(stream.name).replace(target)

if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('group', choices=sorted(INPUTS))
    prepare(parser.parse_args().group)
