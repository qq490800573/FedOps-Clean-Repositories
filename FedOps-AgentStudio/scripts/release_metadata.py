"""Identify a publication and record the verified multi-architecture image."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess


def release_identity(ref, base_version, run_number, attempt):
    if ref == 'refs/heads/main':
        if not re.fullmatch(r'\d+\.\d+\.\d+', base_version):
            raise ValueError('Invalid package version')
        if int(run_number) < 1 or int(attempt) < 1:
            raise ValueError('Invalid workflow run identity')
        version = f'{base_version}-main.{int(run_number)}.{int(attempt)}'
        return {'version': version, 'tag': f'studio-{version}'}
    if ref.startswith('refs/tags/v'):
        tag = ref.removeprefix('refs/tags/')
        version = tag.removeprefix('v')
        if not re.fullmatch(r'\d+\.\d+\.\d+(?:-[A-Za-z0-9.-]+)?', version):
            raise ValueError('Use a vX.Y.Z version tag')
        return {'version': version, 'tag': tag}
    return {'version': '', 'tag': ''}


def release_record(identity, manifest, image, repository, commit, run_id):
    digest = manifest.get('digest', '')
    if not re.fullmatch(r'sha256:[0-9a-f]{64}', digest):
        raise ValueError('Published image digest missing or invalid')
    platforms = {}
    for item in manifest.get('manifests', []):
        platform = item.get('platform', {})
        if platform.get('os') == 'unknown' and platform.get('architecture') == 'unknown':
            continue  # BuildKit provenance is not an executable platform.
        name = f"{platform.get('os')}/{platform.get('architecture')}"
        if name in platforms or not re.fullmatch(r'sha256:[0-9a-f]{64}', item.get('digest', '')):
            raise ValueError('Invalid or duplicate platform manifest')
        platforms[name] = item['digest']
    if set(platforms) != {'linux/amd64', 'linux/arm64'}:
        raise ValueError('Both linux/amd64 and linux/arm64 are required')
    if not identity['version'] or not re.fullmatch(r'[0-9a-f]{40}', commit):
        raise ValueError('Publication identity missing or invalid')
    return {
        'schemaVersion': 1,
        'version': identity['version'],
        'releaseTag': identity['tag'],
        'source': {'repository': repository, 'commit': commit},
        'image': {
            'repository': image,
            'tag': identity['version'],
            'digest': digest,
            'reference': f'{image}@{digest}',
            'platforms': sorted(platforms),
            'platformDigests': platforms,
        },
        'workflowRunUrl': f'https://github.com/{repository}/actions/runs/{run_id}',
    }


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('mode', choices=['identity', 'record'])
    args = parser.parse_args()
    package = json.loads((Path(__file__).resolve().parents[1] / 'package.json').read_text())
    identity = release_identity(os.environ['GITHUB_REF'], package['version'],
                                os.environ['GITHUB_RUN_NUMBER'], os.environ['GITHUB_RUN_ATTEMPT'])
    if args.mode == 'identity':
        with open(os.environ['GITHUB_OUTPUT'], 'a') as target:
            for key, value in identity.items():
                target.write(f'{key}={value}\n')
        return
    image = os.environ['IMAGE_NAME']
    manifest = json.loads(subprocess.check_output([
        'docker', 'buildx', 'imagetools', 'inspect', f"{image}:{identity['version']}",
        '--format', '{{json .Manifest}}',
    ], text=True))
    record = release_record(identity, manifest, image, os.environ['GITHUB_REPOSITORY'],
                            os.environ['GITHUB_SHA'], os.environ['GITHUB_RUN_ID'])
    target = Path('.release/release.json')
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(json.dumps(record, indent=2) + '\n')
    print(f"Verified release {identity['version']}: {record['image']['reference']}")


if __name__ == '__main__':
    main()
