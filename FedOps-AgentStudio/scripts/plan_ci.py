"""Classify changes without skipping the stable PR result check."""
import json
import os
from pathlib import Path
import subprocess


def classify(paths):
    checks = publish = False
    for path in paths:
        # Only explicitly known documentation is ignored. Runtime Markdown is code input.
        if path in {'README.md', 'AGENTS.md', 'LICENSE', 'LICENSE.md', '.gitignore'} or path.startswith('docs/'):
            continue
        checks = True
        if path.startswith(('scripts/tests/', 'services/studio-api/tests/',
                            'services/studio-runtime/tests/', 'contracts/')):
            continue
        if path.startswith('scripts/') and path not in {'scripts/plan_ci.py', 'scripts/release_metadata.py'}:
            continue
        if path in {'Makefile', 'compose.dev.yml'}:
            continue
        # Unknown paths fail safe: verify and rebuild, including workflow changes.
        publish = True
    return {'checks': checks, 'publish': publish}


def output(*args):
    return subprocess.check_output(args, text=True).strip()


def changed(base, head):
    # --no-renames includes the old path too, so moving code into docs is not ignored.
    raw = subprocess.check_output(['git', 'diff', '--no-renames', '--name-only', '-z', base, head])
    return [p for p in raw.decode().split('\0') if p]


def publication_base(repo, current_run):
    """Find the last successful main image publication, not merely a docs check."""
    page = 1
    while True:
        data = json.loads(output('gh', 'api',
            f'repos/{repo}/actions/workflows/docker-publish.yml/runs?branch=main&status=success&per_page=100&page={page}'))
        runs = data['workflow_runs']
        if not runs:
            return None
        for run in runs:
            if str(run['id']) == str(current_run) or run['event'] not in ('push', 'workflow_dispatch'):
                continue
            if run['head_branch'] != 'main':
                continue
            pages = json.loads(output('gh', 'api', '--paginate', '--slurp',
                f"repos/{repo}/actions/runs/{run['id']}/jobs?per_page=100"))
            if any(j['name'] == 'publish' and j['conclusion'] == 'success'
                   for batch in pages for j in batch['jobs']):
                return run['head_sha']
        page += 1


def plan(event_name, ref, event, head, repo, run_id):
    if event_name == 'workflow_dispatch' or ref.startswith('refs/tags/v'):
        return {'checks': True, 'publish': True}
    if event_name == 'pull_request':
        base = event['pull_request']['base']['sha']
        pr_head = event['pull_request']['head']['sha']
        base = output('git', 'merge-base', base, pr_head)
        return classify(changed(base, pr_head))
    base = publication_base(repo, run_id)
    if base is None:
        return {'checks': True, 'publish': True}
    return classify(changed(base, head))


def main():
    result = plan(os.environ['GITHUB_EVENT_NAME'], os.environ['GITHUB_REF'],
                  json.loads(Path(os.environ['GITHUB_EVENT_PATH']).read_text()),
                  os.environ['GITHUB_SHA'], os.environ['GITHUB_REPOSITORY'],
                  os.environ['GITHUB_RUN_ID'])
    with open(os.environ['GITHUB_OUTPUT'], 'a') as target:
        for key, value in result.items():
            target.write(f'{key}={str(value).lower()}\n')
    print(json.dumps(result))


if __name__ == '__main__':
    main()
