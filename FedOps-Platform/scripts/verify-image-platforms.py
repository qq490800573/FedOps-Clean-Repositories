"""Fail publication unless every app index contains both executable platforms.

This checks registry manifests, not application runtime behavior. Attestations
with unknown/unknown platforms do not count as executable images.
"""
import argparse
import json
from pathlib import Path
import subprocess

REQUIRED = {'linux/amd64', 'linux/arm64'}


def verify(manifest):
    platforms = {
        f"{p.get('os')}/{p.get('architecture')}"
        for item in manifest.get('manifests', [])
        if (p := item.get('platform', {}))
    }
    missing = REQUIRED - platforms
    if missing:
        raise ValueError('Missing runnable platform manifests: ' + ', '.join(sorted(missing)))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('images', nargs='*')
    parser.add_argument('--release', type=Path)
    args = parser.parse_args()
    images = list(args.images)
    if args.release:
        images.extend(json.loads(args.release.read_text())['images'].values())
    if not images:
        parser.error('Provide image references or --release')
    for image in images:
        raw = subprocess.check_output(
            ['docker', 'buildx', 'imagetools', 'inspect', image, '--raw'], text=True)
        verify(json.loads(raw))
        print(f'AMD64 + ARM64 manifests verified: {image}')


if __name__ == '__main__':
    main()
