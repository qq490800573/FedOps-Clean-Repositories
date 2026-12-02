"""Classify Git changes; never infer image reuse from mutable tags."""
import json
import os
from pathlib import Path
import subprocess

CONTEXTS = {
    'home': 'services/web-home', 'frontend': 'services/web/client',
    'backend': 'services/web/server', 'manager': 'services/server/server_manager',
    'performance': 'services/server/fl_performance',
    'registry': 'services/registry', 'gateway': 'services/mail-auth',
    'tutorial': 'services/tutorial-data',
}


def classify(paths, force=False):
    roles = set(CONTEXTS) if force else set()
    checks = publish = force
    for path in paths:
        if path.startswith('.github/workflows/') or path == 'scripts/plan-ci.py':
            roles.update(CONTEXTS)
            checks = publish = True
        elif path.startswith(('README.md', 'docs/')) and (
                path == 'README.md' or path.startswith('docs/')):
            continue
        elif path.startswith('tests/') or path.startswith('charts/fedops/tests/'):
            checks = True
        elif path.startswith(('charts/fedops/', 'profiles/', 'sites/', 'scripts/')):
            checks = publish = True
        else:
            for role, context in CONTEXTS.items():
                if not path.startswith(context + '/'):
                    continue
                relative = path[len(context) + 1:]
                # Baseline README/assets and Manager utils/test are runtime inputs.
                if relative in ('README.md', 'AGENTS.md') or relative.startswith('docs/'):
                    break
                test_only = (
                    role == 'backend' and relative.startswith('test/') or
                    role == 'manager' and relative.startswith('tests/') or
                    role == 'tutorial' and (relative.startswith('tests/') or
                                            relative == 'requirements-test.txt') or
                    role == 'frontend' and relative.endswith(('.test.js', '.test.jsx')))
                checks = True
                if not test_only:
                    roles.add(role)
                    publish = True
                break
    return {'checks': checks, 'publish': publish,
            'images': [{'role': r, 'context': c} for r, c in CONTEXTS.items() if r in roles]}


def main():
    event = json.loads(Path(os.environ['GITHUB_EVENT_PATH']).read_text())
    name = os.environ['GITHUB_EVENT_NAME']
    previous = {}
    if name != 'pull_request':
        releases = json.loads(subprocess.check_output([
            'gh', 'release', 'list', '--limit', '100', '--json', 'tagName,isDraft,isPrerelease']))
        tag = next((r['tagName'] for r in releases if not r['isDraft']
                    and not r['isPrerelease'] and r['tagName'].startswith('helm-')), None)
        if tag:
            Path('.ci/previous').mkdir(parents=True, exist_ok=True)
            subprocess.run(['gh', 'release', 'download', tag, '--pattern', 'release.json',
                            '--dir', '.ci/previous'], check=True)
            previous = json.loads(Path('.ci/previous/release.json').read_text())
    base = (event['pull_request']['base']['sha'] if name == 'pull_request'
            else previous.get('sourceCommit'))
    force = name == 'workflow_dispatch' or not base
    if base and subprocess.run(['git', 'merge-base', '--is-ancestor', base, 'HEAD'],
                               capture_output=True).returncode:
        if name != 'pull_request':
            raise SystemExit('Previous release is not an ancestor; refuse stale publication')
    paths = [] if force else subprocess.check_output(
        ['git', 'diff', '--name-only', '--no-renames', '-z', base + '...HEAD'],
    ).decode().rstrip('\0').split('\0')
    plan = classify(paths, force)
    Path('.ci').mkdir(exist_ok=True)
    Path('.ci/previous.json').write_text(json.dumps(previous))
    Path('.ci/plan.json').write_text(json.dumps(plan))
    with open(os.environ['GITHUB_OUTPUT'], 'a') as output:
        for key in ('checks', 'publish'):
            output.write(f'{key}={str(plan[key]).lower()}\n')
        output.write(f'has_images={str(bool(plan["images"])).lower()}\n')
        output.write('matrix=' + json.dumps({'include': plan['images']}) + '\n')
    print(json.dumps(plan, indent=2))


if __name__ == '__main__':
    main()
